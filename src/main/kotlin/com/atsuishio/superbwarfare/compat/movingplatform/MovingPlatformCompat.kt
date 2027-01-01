package com.atsuishio.superbwarfare.compat.movingplatform

import cn.solarmoon.spark_core.physics.platform.MovingPlatforms
import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity
import com.atsuishio.superbwarfare.physics.VehiclePhysics
import com.atsuishio.superbwarfare.physics.VehicleRigidBody
import com.atsuishio.superbwarfare.physics.wheeled.ContactSum
import com.jme3.bullet.objects.PhysicsRigidBody
import com.simsilica.mathd.Vec3d
import net.minecraft.core.BlockPos
import net.minecraft.server.level.ServerLevel
import net.minecraft.world.entity.Entity
import net.minecraft.world.level.Level
import net.minecraft.world.phys.Vec3
import org.joml.Vector3d

/** 载具特有的支撑、滚动与部署规则。平台的采样、碰撞和反馈由 Spark 负责。 */
object MovingPlatformCompat {
    /** 主线程在载具的初始 OBB 和物理装配取样前，把存储空间的部署位姿转换到世界空间。 */
    internal fun placeVehicle(vehicle: VehicleEntity, level: ServerLevel) {
        val frame = MovingPlatforms.frameAt(level, vehicle.blockPosition()) ?: return
        if (!VehiclePhysics.supportsPhysics(vehicle)) return
        val point = frame.toWorld(vehicle.position())
        val angles = frame.rotation()
            .rotateYXZ(Math.toRadians(-vehicle.yRot.toDouble()), Math.toRadians(vehicle.xRot.toDouble()),
                Math.toRadians(vehicle.roll.toDouble())).getEulerAnglesYXZ(Vector3d())
        if (!angles.isFinite) return
        val yaw = Math.toDegrees(-angles.y).toFloat()
        val pitch = Math.toDegrees(angles.x).toFloat()
        vehicle.moveTo(point.x, point.y, point.z, yaw, pitch)
        vehicle.yRotO = yaw
        vehicle.xRotO = pitch
        vehicle.serverYaw = yaw
        vehicle.serverPitch = pitch
        vehicle.roll = Math.toDegrees(angles.z).toFloat()
        vehicle.prevRoll = vehicle.roll
    }

    internal fun support(body: PhysicsRigidBody) = (body as? VehicleRigidBody)?.platformSupport

    internal fun drive(hull: PhysicsRigidBody, forward: Vector3d, throttle: Double, supported: Boolean) {
        val direction = support(hull)?.assembly?.driveDirection ?: return
        val sign = if (supported && kotlin.math.abs(throttle) > 0.01) kotlin.math.sign(throttle) else 0.0
        direction.set(forward.x * sign, forward.y * sign, forward.z * sign)
    }

    internal fun grounded(body: PhysicsRigidBody, fallback: Boolean): Boolean {
        val support = support(body) ?: return fallback
        return if (support.deckContact) support.supported else fallback
    }

    internal fun parkingGrip(hull: PhysicsRigidBody): Double =
        support(hull)?.motion?.parkingGrip ?: ContactSum.BASE_GRIP

    internal fun relativeLinear(body: PhysicsRigidBody, result: Vec3d): Vec3d {
        body.getLinearVelocityDp(result)
        val v = support(body)?.velocity() ?: return result
        return result.set(result.x - v.x, result.y - v.y, result.z - v.z)
    }

    internal fun relativeAngular(body: PhysicsRigidBody, result: Vec3d): Vec3d {
        body.getAngularVelocityDp(result)
        return support(body)?.motion?.subtractAngular(result) ?: result
    }

    /** Apply the difference between the common reference twist and this wheel's own surface. */
    internal fun rollingOffset(body: PhysicsRigidBody, forward: Vector3d): Double {
        val part = support(body) ?: return 0.0
        if (!part.supported || part.assembly.total.deckImpulseNs == 0.0) return 0.0
        val common = part.assembly.parts.first().velocity(body)
        val wheel = part.velocity()
        return (common.x - wheel.x) * forward.x + (common.y - wheel.y) * forward.y + (common.z - wheel.z) * forward.z
    }

    @JvmStatic
    fun toWorldSpace(level: Level, pos: Vec3): Vec3 = MovingPlatforms.toWorld(level, pos)

    @JvmStatic
    fun toWorldSpace(entity: Entity): Vec3 = toWorldPos(entity.position(), entity)

    /** 插值点可能越过区块边界，归属以实体锚点为准。 */
    @JvmStatic
    fun toWorldPos(pos: Vec3, entity: Entity): Vec3 =
        MovingPlatforms.frameAt(entity.level(), entity.blockPosition())?.toWorld(pos) ?: pos

    @JvmStatic
    fun toWorldDirection(level: Level, pos: Vec3, direction: Vec3): Vec3 =
        MovingPlatforms.frameAt(level, BlockPos.containing(pos))?.toWorldDirection(direction) ?: direction

    @JvmStatic
    fun toWorldDirection(entity: Entity, direction: Vec3): Vec3 =
        MovingPlatforms.frameAt(entity.level(), entity.blockPosition())?.toWorldDirection(direction) ?: direction

    @JvmStatic
    fun platformYaw(level: Level, pos: Vec3): Double? =
        MovingPlatforms.frameAt(level, BlockPos.containing(pos))?.yaw()

    @JvmStatic
    fun platformYaw(entity: Entity): Float? =
        MovingPlatforms.frameAt(entity.level(), entity.blockPosition())?.yaw()?.toFloat()
}
