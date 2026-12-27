package com.atsuishio.superbwarfare.data.gun

import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity
import com.atsuishio.superbwarfare.network.message.receive.GravityGripMessage
import com.atsuishio.superbwarfare.physics.VehicleBody
import com.atsuishio.superbwarfare.physics.VehicleGrip
import com.atsuishio.superbwarfare.physics.VehiclePhysics
import com.atsuishio.superbwarfare.physics.rotate
import com.atsuishio.superbwarfare.tools.EntityFindUtil
import com.atsuishio.superbwarfare.tools.sendPacket
import com.atsuishio.superbwarfare.tools.sendPacketToTrackingThis
import net.minecraft.server.level.ServerPlayer
import net.minecraft.world.level.ClipContext
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.HitResult
import net.minecraft.world.phys.Vec3
import org.joml.Quaternionf

class GravityFireAction private constructor(
    private val player: ServerPlayer,
    private val request: Int,
    private val config: FireActionInfo,
    private val vehicle: VehicleEntity,
    private val body: VehicleBody,
    hit: Vec3,
) : ContinuousFireAction {
    private val localHit = body.currentSample.let { Quaternionf(it.rotation).conjugate().rotate(hit.subtract(it.position)) }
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
        val pose = body.currentSample
        anchor = if (grip.anchor == FireActionInfo.Anchor.HitPoint) localHit else body.localCenter
        val point = pose.position.add(pose.rotation.rotate(anchor))
        offset = point.subtract(rayPoint())
        val rotation = pose.rotation.takeIf { grip.rotation == FireActionInfo.Rotation.KeepRotation }
        body.grip = VehicleGrip(config.physics, anchor.subtract(body.localCenter), rotation, point)
        sync()
    }

    private fun sync() {
        val message = GravityGripMessage(player.id, request, vehicle.id, anchor, secondary)
        player.sendPacket(message)
        player.sendPacketToTrackingThis(message)
    }

    override fun update(modifier: Boolean, scroll: Int) {
        if (config.allowModeSwitchWhileHolding && secondary != modifier) grab(modifier)
        distance = (distance + scroll * config.scrollStep).coerceIn(config.minDistance, config.maxDistance)
    }

    override fun tick(): Boolean {
        if (!eligible(player, vehicle, config) || VehiclePhysics.readyBody(vehicle) !== body) return false
        val grip = body.grip ?: return false
        val pose = body.currentSample
        val point = pose.position.add(pose.rotation.rotate(anchor))
        val goal = rayPoint().add(offset)
        val eye = player.eyePosition
        val obstruction = clip(player, point)
        val hidden = obstruction.type == HitResult.Type.BLOCK &&
                body.clipHull(eye, obstruction.location) == null &&
                vehicle.clipVehicleParts(eye, obstruction.location) == null
        blocked = if (hidden) blocked + 1 else 0
        val destination = clip(player, goal).location
        if (blocked > 4 || point.distanceToSqr(destination) > config.breakDistance * config.breakDistance) return false
        grip.target = destination
        if (++refresh >= 10) {
            refresh = 0
            sync()
        }
        return true
    }

    override fun stop() {
        body.grip = null
        val message = GravityGripMessage(player.id, request)
        player.sendPacket(message)
        player.sendPacketToTrackingThis(message)
    }

    companion object {
        private fun clip(player: ServerPlayer, end: Vec3) = player.level().clip(
            ClipContext(player.eyePosition, end, ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, player)
        )

        private fun eligible(player: ServerPlayer, vehicle: VehicleEntity, config: FireActionInfo) =
            vehicle.level() === player.level() && vehicle.isAlive && !vehicle.isRemoved &&
                    !player.isPassengerOfSameVehicle(vehicle) && (config.target.allowOccupied || !vehicle.isVehicle)

        fun start(player: ServerPlayer, request: Int, config: FireActionInfo, modifier: Boolean): GravityFireAction? {
            val eye = player.eyePosition
            val end = clip(player, eye.add(player.lookAngle.scale(config.range))).location
            val bounds = AABB(eye, end).inflate(1e-6)
            var nearest = eye.distanceToSqr(end)
            var target: VehicleEntity? = null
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
                target = entity as? VehicleEntity
                hit = point
            }
            val vehicle = target ?: return null
            if (!eligible(player, vehicle, config)) return null
            val body = VehiclePhysics.readyBody(vehicle) ?: return null
            if (body.grip != null) return null
            body.submitPhysics("gravity") { _, _ -> body.wakeAllBodiesOnPhysicsThread() }
            return GravityFireAction(player, request, config, vehicle, body, hit).also { it.grab(modifier) }
        }
    }
}
