package com.atsuishio.superbwarfare.entity.vehicle.base

import com.atsuishio.superbwarfare.api.event.VehicleRayEvent
import com.atsuishio.superbwarfare.config.server.ExplosionConfig
import com.atsuishio.superbwarfare.config.server.ProjectileConfig
import com.atsuishio.superbwarfare.tools.TerrainVoxelDestruction
import com.atsuishio.superbwarfare.tools.postEvent
import com.atsuishio.superbwarfare.data.gun.GunProp
import com.atsuishio.superbwarfare.data.gun.ShootParameters
import com.atsuishio.superbwarfare.data.gun.melee.ProjectileMarker
import com.atsuishio.superbwarfare.data.gun.melee.normalizeProjectileMarker
import com.atsuishio.superbwarfare.network.message.receive.VehicleLaserMessage
import com.atsuishio.superbwarfare.tools.sendPacketToTrackingThis
import com.atsuishio.superbwarfare.entity.multipartRoot
import com.atsuishio.superbwarfare.entity.projectile.BeamCollision
import com.atsuishio.superbwarfare.entity.projectile.BeamTraceContext
import com.atsuishio.superbwarfare.entity.projectile.BeamPlayerCache
import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.server.level.ServerPlayer
import net.minecraft.world.level.ClipContext
import net.minecraft.world.phys.BlockHitResult
import net.minecraft.world.phys.HitResult
import net.minecraft.world.phys.Vec3

/** Owned by one vehicle, never retained in a global scheduler or written to NBT. */
internal class VehicleRayManager(private val vehicle: VehicleEntity) {
    private val active = mutableListOf<Beam>()
    private var serial = 0L
    private val playerCache by lazy(LazyThreadSafetyMode.NONE) { BeamPlayerCache() }

    fun start(shot: ShootParameters, resolve: (ShootParameters, HitResult) -> Unit): Boolean {
        if (closed || vehicle.isRemoved || vehicle.isWreck) return false
        val name = vehicle.gunDataMap.entries.firstOrNull { it.value === shot.data }?.key ?: return false
        val beam = Beam(name, shot, resolve)
        postEvent(VehicleRayEvent.Started(beam.context))
        if (!closed) beam.sample(0)
        if (beam.sustained && !closed) active.add(beam) else beam.finish()
        return true
    }

    private var closed = false

    fun clear() {
        closed = true
        active.forEach { it.finish() }
        active.clear()
    }

    fun tick() {
        if (active.isEmpty()) return
        // Impact callbacks may remove the vehicle or start additional beams.
        for (beam in active.toList()) {
            if (closed) return
            if (!beam.advance() && active.remove(beam)) beam.finish()
        }
    }

    private inner class Beam(
        val name: String, val shot: ShootParameters,
        val resolve: (ShootParameters, HitResult) -> Unit,
    ) {
        val data = shot.data
        val config = data.get(GunProp.RAY)
        val ray = config.bounded()
        val sustained = ray.mode == "Sustained" && ray.duration > 1
        val instance = ++serial
        val ammoType = data.selectedAmmoType.get()
        val born = shot.level.gameTime
        var lastAge = 0
        val positions = data.get(GunProp.SHOOT_POS)
        val slot = shot.vehicleSlot ?: positions.positionIndex(data.fireIndex.get(), data.ammo.get())
        val bone = positions.positions.getOrNull(slot)?.trim().orEmpty()
        val context = VehicleRayEvent.Context(vehicle, name, slot, instance, shot)
        val style = data.get(GunProp.LASER_EFFECT)?.takeIf { it.enabled }?.bounded()
        var lastMessage: VehicleLaserMessage? = null

        fun advance(): Boolean {
            val age = shot.level.gameTime - born
            if (age !in 0L until ray.duration.toLong() || !vehicle.isAlive || vehicle.isWreck ||
                vehicle.level() !== shot.level || vehicle.getGunData(name) !== data ||
                data.selectedAmmoType.get() != ammoType || data.get(GunProp.RAY) != config ||
                data.get(GunProp.PROJECTILE).itemId.normalizeProjectileMarker() != ProjectileMarker.RAY) return false
            if (age > lastAge) {
                lastAge = age.toInt()
                sample(lastAge)
            }
            return true
        }

        fun sample(age: Int) {
            val apply = age % ray.interval == 0
            val show = style != null && (age == 0 || style.mode == "Continuous")
            if (!apply && !show) return
            val origin = if (age == 0 || bone.isEmpty()) shot.shootPosition else vehicle.getBonePosition(bone, 1f) ?: return
            val direction = if (age == 0) shot.shootDirection else when (val explicit = positions.directionAt(slot)) {
                null -> vehicle.getBoneDirection(bone, 1f) ?: shot.shootDirection
                else -> vehicle.resolveShootDirection(explicit, 1f) ?: vehicle.getShootVec(name, 1f)
            }
            val end = origin.add(direction.scale(data.get(GunProp.RANGE).toDouble()))
            val level = shot.level
            var block = level.clip(ClipContext(origin, end, ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, vehicle))
            val rectangle = ray.shape == "Rectangle" && ray.width > 0.0
            val transform = if (rectangle && bone.isNotEmpty()) vehicle.getBoneTransform(bone, 1f) else null
            // 在当前光束有效终点前检测最近实体目标（烧蚀穿墙后也会复用该函数重检墙后目标）
            fun traceNearestEntity(beamEnd: Vec3, blockHit: BlockHitResult) =
                BeamCollision.nearest(
                    BeamTraceContext(
                        vehicle, shot.shooter, origin, beamEnd, ray.width,
                        height = if (rectangle) ray.height ?: ray.width else null,
                        up = transform?.let { Vec3(it.m10(), it.m11(), it.m12()) } ?: Vec3(0.0, 1.0, 0.0),
                        rotation = ray.rotation, compensatePlayers = ray.compensatePlayers && shot.shooter is ServerPlayer,
                        playerCache = if (ray.compensatePlayers && shot.shooter is ServerPlayer) playerCache else null,
                        extraObbMargin = 8.0
                    )
                ) {
                    val root = it.multipartRoot
                    it.isAlive && root.isAlive && !root.isSpectator && root !== vehicle && root !== shot.shooter &&
                        !root.isPassengerOfSameVehicle(vehicle)
                }?.takeIf {
                    blockHit.type == HitResult.Type.MISS ||
                        origin.distanceToSqr(it.axis) < origin.distanceToSqr(blockHit.location)
                }

            var entity = traceNearestEntity(block.location, block)
            // 仅在伤害生效帧、未先命中近处实体且撞击方块时尝试微体素光束烧蚀
            if (apply && entity == null && block.type == HitResult.Type.BLOCK) {
                // 爆炸型光束（如歼灭者）复用爆炸破坏开关，普通激光（如激光塔）复用弹丸破坏方块开关并排除零伤害光束
                val canAblate = if (ray.impact == "Blast") {
                    ExplosionConfig.EXPLOSION_DESTROY.get() &&
                        ExplosionConfig.EXTRA_EXPLOSION_EFFECT.get() &&
                        data.get(GunProp.EXPLOSION_DESTROY)
                } else {
                    ProjectileConfig.PROJECTILE_DESTROY_BLOCKS.get() && data.get(GunProp.DAMAGE) > 0.0
                }
                if (canAblate) {
                    val radius = (if (ray.width > 0.0) ray.width * 0.5 else 0.12).toFloat()
                    val budget = TerrainVoxelDestruction.computeBeamEnergyBudget(
                        damage = data.get(GunProp.DAMAGE).toFloat(),
                        sustained = sustained
                    )
                    // 爆炸型高能炮束带轻微边缘毛刺，普通激光保持平整切口
                    val roughness = if (ray.impact == "Blast") 0.15f else 0f
                    val ablation = TerrainVoxelDestruction.ablateBeam(level, origin, end, radius, budget, roughness)
                    if (ablation.carved) {
                        val revDir = origin.subtract(end)
                        // 若整段掩体已被完全烧穿，则构造射程末端的 MISS 结果以驱动光束视觉延伸
                        block = ablation.stopBlockHit ?: BlockHitResult.miss(
                            ablation.endPosition,
                            Direction.getNearest(revDir.x, revDir.y, revDir.z),
                            BlockPos.containing(ablation.endPosition)
                        )
                        // 本 tick 烧穿掩体后立即检测后方暴露目标
                        entity = traceNearestEntity(ablation.endPosition, block)
                    }
                }
            }
            val hit = entity ?: block
            val sample = if (age == 0) shot else shot.copy(shootPosition = origin, shootDirection = direction)
            postEvent(VehicleRayEvent.Updated(context, age, sample, hit))
            if (closed) return
            if (show && style != null) {
                // Instant shots with Continuous visuals share a slot, e.g. automatic fire.
                val message = VehicleLaserMessage(vehicle.id, name, slot, bone, origin, entity?.axis ?: block.location,
                    hit.type != HitResult.Type.MISS, style, if (sustained) instance else 0L)
                lastMessage = message
                vehicle.sendPacketToTrackingThis(message)
            }
            if (apply) {
                if (hit.type != HitResult.Type.MISS) resolve(sample, hit)
                if (!closed) postEvent(VehicleRayEvent.Resolved(context, age, sample, hit))
            }
        }

        fun finish() {
            postEvent(VehicleRayEvent.Finished(context))
            if (!sustained) return
            lastMessage?.takeIf { it.effect.mode == "Continuous" && !vehicle.isRemoved }?.let {
                vehicle.sendPacketToTrackingThis(it.copy(stop = true))
            }
        }
    }
}
