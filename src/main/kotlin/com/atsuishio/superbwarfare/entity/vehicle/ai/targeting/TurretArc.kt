package com.atsuishio.superbwarfare.entity.vehicle.ai.targeting

import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity
import net.minecraft.util.Mth
import net.minecraft.world.phys.Vec3
import org.joml.Matrix4d
import org.joml.Vector3d
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.sqrt

/** 单次扫描的安装坐标系快照，不随候选数量重复求逆。 */
class TurretArc(
    mount: Matrix4d,
    private val minYaw: Float, private val maxYaw: Float,
    private val minPitch: Float, private val maxPitch: Float,
) {
    private val inverse = Matrix4d(mount).invert()

    fun contains(direction: Vec3): Boolean {
        val local = inverse.transformDirection(Vector3d(direction.x, direction.y, direction.z))
        val lengthSq = local.lengthSquared()
        if (!lengthSq.isFinite() || lengthSq < 1e-8) return false
        val horizontalSq = local.x * local.x + local.z * local.z
        // 与自动瞄准一致，运行时负俯仰表示抬头，垂直方向保持原偏航。
        val pitch = Math.toDegrees(atan2(-local.y, sqrt(horizontalSq))).toFloat()
        if (pitch !in minPitch..maxPitch) return false
        val span = maxYaw - minYaw
        if (span >= 360f || horizontalSq <= lengthSq * 1e-8) return true
        val yaw = Math.toDegrees(atan2(local.x, local.z)).toFloat()
        // 限位已包含默认朝向，允许例如 [-30, 210] 穿过 ±180°。
        val half = span * 0.5f
        return abs(Mth.wrapDegrees(yaw - (minYaw + half))) <= half
    }

    companion object {
        fun capture(vehicle: VehicleEntity, turretId: String): TurretArc? {
            val turret = vehicle.turretRuntime(turretId) ?: return null
            val (minYaw, maxYaw) = vehicle.turretYawRangeFor(turret)
            val (minPitch, maxPitch) = vehicle.turretPitchRangeFor(turret)
            return TurretArc(vehicle.getTurretMountTransformById(turretId, 1f), minYaw, maxYaw, minPitch, maxPitch)
        }
    }
}
