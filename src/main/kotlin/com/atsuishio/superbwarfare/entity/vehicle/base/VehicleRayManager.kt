package com.atsuishio.superbwarfare.entity.vehicle.base

import com.atsuishio.superbwarfare.api.event.VehicleRayEvent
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
import net.minecraft.server.level.ServerPlayer
import net.minecraft.world.level.ClipContext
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
            val block = level.clip(ClipContext(origin, end, ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, vehicle))
            val rectangle = ray.shape == "Rectangle" && ray.width > 0.0
            val transform = if (rectangle && bone.isNotEmpty()) vehicle.getBoneTransform(bone, 1f) else null
            val trace = BeamTraceContext(vehicle, shot.shooter, origin, block.location, ray.width,
                height = if (rectangle) ray.height ?: ray.width else null,
                up = transform?.let { Vec3(it.m10(), it.m11(), it.m12()) } ?: Vec3(0.0, 1.0, 0.0),
                rotation = ray.rotation, compensatePlayers = ray.compensatePlayers && shot.shooter is ServerPlayer,
                playerCache = if (ray.compensatePlayers && shot.shooter is ServerPlayer) playerCache else null,
                extraObbMargin = 8.0)
            val entity = BeamCollision.nearest(trace) {
                val root = it.multipartRoot
                it.isAlive && root.isAlive && !root.isSpectator && root !== vehicle && root !== shot.shooter &&
                    !root.isPassengerOfSameVehicle(vehicle)
            }?.takeIf { block.type == HitResult.Type.MISS ||
                origin.distanceToSqr(it.axis) < origin.distanceToSqr(block.location) }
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
