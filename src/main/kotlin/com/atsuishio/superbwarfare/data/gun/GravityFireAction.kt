package com.atsuishio.superbwarfare.data.gun

import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity
import com.atsuishio.superbwarfare.network.message.receive.GravityGripMessage
import com.atsuishio.superbwarfare.physics.*
import com.atsuishio.superbwarfare.tools.EntityFindUtil
import com.atsuishio.superbwarfare.tools.sendPacket
import com.atsuishio.superbwarfare.tools.sendPacketToTrackingThis
import net.minecraft.server.level.ServerPlayer
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.entity.player.Player
import net.minecraft.world.level.ClipContext
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.HitResult
import net.minecraft.world.phys.Vec3
import net.minecraft.world.entity.ai.attributes.Attributes
import org.joml.Quaternionf

class GravityFireAction private constructor(
    private val player: ServerPlayer,
    private val request: Int,
    private val config: FireActionInfo,
    private val target: Entity,
    private val body: VehicleBody?,
    hit: Vec3,
) : ContinuousFireAction {
    private val localHit = body?.currentSample?.let {
        Quaternionf(it.rotation).conjugate().rotate(hit.subtract(it.position))
    } ?: hit.subtract(target.position())
    private var previousGoal = hit
    private var distance = player.eyePosition.distanceTo(hit).coerceIn(config.minDistance, config.maxDistance)
    private var secondary = false
    private var anchor = localHit
    private var offset = Vec3.ZERO
    private var refresh = 0
    private var blocked = 0

    private fun rayPoint() = player.eyePosition.add(player.lookAngle.scale(distance))

    private fun grab(modifier: Boolean) {
        secondary = modifier
        val grip = if (modifier) config.secondary else config.primary
        anchor = if (grip.anchor == FireActionInfo.Anchor.HitPoint) localHit
        else body?.localCenter ?: target.boundingBox.center.subtract(target.position())
        previousGoal = anchorPoint()
        offset = previousGoal.subtract(rayPoint())
        if (body != null) {
            val rotation = body.currentSample.rotation.takeIf { grip.rotation == FireActionInfo.Rotation.KeepRotation }
            body.grip = VehicleGrip(config.physics, anchor.subtract(body.localCenter), rotation, previousGoal)
        }
        sync()
    }

    private fun anchorPoint() = body?.currentSample?.let { it.position.add(it.rotation.rotate(anchor)) }
        ?: target.position().add(anchor)

    private fun sync() {
        val data = ActiveGun.dataOf(player) ?: return
        val color = data.get(GunProp.PROJECTILE).color ?: data.get(GunProp.LASER_EFFECT)?.color ?: 0xFFFFFF
        val message = GravityGripMessage(player.id, request, target.id, anchor, color)
        player.sendPacket(message)
        player.sendPacketToTrackingThis(message)
    }

    override fun update(modifier: Boolean, scroll: Int) {
        if (config.allowModeSwitchWhileHolding && secondary != modifier) grab(modifier)
        distance = (distance + scroll * config.scrollStep).coerceIn(config.minDistance, config.maxDistance)
    }

    override fun tick(): Boolean {
        if (!eligible(player, target, config)) return false
        val point = anchorPoint()
        val goal = rayPoint().add(offset)
        val eye = player.eyePosition
        val obstruction = clip(player, point)
        val hidden = obstruction.type == HitResult.Type.BLOCK && if (target is VehicleEntity) {
            body?.clipHull(eye, obstruction.location) == null && target.clipVehicleParts(eye, obstruction.location) == null
        } else !target.boundingBox.clip(eye, obstruction.location).isPresent
        blocked = if (hidden) blocked + 1 else 0
        val destination = clip(player, goal).location
        if (blocked > 4 || point.distanceToSqr(destination) > config.breakDistance * config.breakDistance) return false
        if (body != null) {
            if (target !is VehicleEntity || VehiclePhysics.readyBody(target) !== body) return false
            val grip = body.grip ?: return false
            grip.target = destination
        } else if (target is LivingEntity) {
            val gravity = if (target.isNoGravity) 0.0 else target.getAttribute(Attributes.GRAVITY)?.value ?: 0.08
            target.deltaMovement = velocity(config.vanilla, target.deltaMovement, destination.subtract(point),
                destination.subtract(previousGoal), gravity)
            target.hasImpulse = true
            target.hurtMarked = true
            previousGoal = destination
        }
        if (++refresh >= 10) {
            refresh = 0
            sync()
        }
        return true
    }

    override fun stop(released: Boolean) {
        body?.grip = null
        if (target is VehicleEntity) target.endGravityControl(player)
        if (body == null && target is LivingEntity) GravityImpact.release(target, released)
        val message = GravityGripMessage(player.id, request)
        player.sendPacket(message)
        player.sendPacketToTrackingThis(message)
    }

    companion object {
        private fun clip(player: ServerPlayer, end: Vec3) = player.level().clip(
            ClipContext(player.eyePosition, end, ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, player)
        )

        fun velocity(tuning: FireActionInfo.Vanilla, current: Vec3, error: Vec3, movement: Vec3, gravity: Double): Vec3 {
            val desired = error.scale(tuning.strength).add(movement.limited(tuning.maxSpeed))
            return current.lerp(desired, tuning.damping)
                .add(0.0, gravity * tuning.gravityCompensation, 0.0).limited(tuning.maxSpeed)
        }

        private fun eligible(player: ServerPlayer, target: Entity, config: FireActionInfo): Boolean {
            if (target.level() !== player.level() || !target.isAlive || target.isRemoved || target.isSpectator ||
                player.isPassengerOfSameVehicle(target) || (!config.target.allowOccupied && target.isVehicle)) return false
            return when (target) {
                is VehicleEntity -> config.motion != FireActionInfo.Motion.Vanilla &&
                        FireActionInfo.TargetType.PhysicsVehicle in config.target.types
                is LivingEntity -> target !is Player && !target.isPassenger && config.motion != FireActionInfo.Motion.Physics &&
                        FireActionInfo.TargetType.Living in config.target.types
                else -> false
            }
        }

        fun start(player: ServerPlayer, request: Int, config: FireActionInfo, modifier: Boolean): GravityFireAction? {
            val eye = player.eyePosition
            val end = clip(player, eye.add(player.lookAngle.scale(config.range))).location
            val bounds = AABB(eye, end).inflate(1e-6)
            var nearest = eye.distanceToSqr(end)
            var target: Entity? = null
            var hit = end
            for (entity in EntityFindUtil.getEntities(player.level())?.all ?: return null) {
                if (entity === player || entity.isSpectator || !entity.isAlive) continue
                val part = if (bounds.intersects(entity.boundingBox) && entity.isPickable) {
                    if (entity is VehicleEntity && entity.physicsBoundsOnly) entity.clipVehicleParts(eye, end)
                    else entity.boundingBox.clip(eye, end).orElse(null)
                } else null
                val hull = if (entity is VehicleEntity) VehiclePhysics.readyBody(entity)?.clipHull(eye, end) else null
                val point = when {
                    hull == null -> part ?: continue
                    part == null || eye.distanceToSqr(hull) < eye.distanceToSqr(part) -> hull
                    else -> part
                }
                val distance = eye.distanceToSqr(point)
                if (distance >= nearest) continue
                nearest = distance
                target = entity
                hit = point
            }
            target ?: return null
            if (!eligible(player, target, config)) return null
            val body = when (target) {
                is VehicleEntity -> {
                    val vehicleBody = VehiclePhysics.readyBody(target) ?: return null
                    if (vehicleBody.grip != null) return null
                    vehicleBody.submitPhysics("gravity") { _, _ -> vehicleBody.wakeAllBodiesOnPhysicsThread() }
                    vehicleBody
                }
                is LivingEntity -> {
                    if (!GravityImpact.acquire(target, player, config.impact)) return null
                    null
                }
                else -> return null
            }
            return GravityFireAction(player, request, config, target, body, hit).also {
                it.grab(modifier)
                if (target is VehicleEntity) target.beginGravityControl(player)
            }
        }
    }
}
