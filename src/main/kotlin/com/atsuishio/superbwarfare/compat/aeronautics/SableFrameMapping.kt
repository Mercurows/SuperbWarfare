package com.atsuishio.superbwarfare.compat.aeronautics

import com.atsuishio.superbwarfare.compat.movingplatform.PlatformFrame
import com.atsuishio.superbwarfare.compat.movingplatform.PlatformKey
import com.atsuishio.superbwarfare.compat.movingplatform.Rotation
import dev.ryanhcode.sable.companion.math.Pose3dc
import net.minecraft.world.phys.Vec3
import org.joml.Vector3dc
import kotlin.math.abs
import kotlin.math.atan2

internal fun Vector3dc.minecraft() = Vec3(x(), y(), z())

internal fun Pose3dc.rigid(): Boolean =
    rotationPoint().isFinite && position().isFinite && scale().distanceSquared(1.0, 1.0, 1.0) <= 1e-12 &&
        abs(orientation().lengthSquared() - 1.0) <= 1e-6

internal fun Pose3dc.heading(): Double? {
    val forward = Rotation(orientation()).rotate(Vec3(0.0, 0.0, 1.0))
    if (forward.horizontalDistanceSqr() < 1e-12) return null
    return Math.toDegrees(atan2(-forward.x, forward.z))
}

internal fun Pose3dc.frame(
    key: PlatformKey, sequence: Long, seconds: Double, paused: Boolean,
    linear: Vec3, angular: Vec3
): PlatformFrame? {
    if (!rigid() || !seconds.isFinite() || !linear.lengthSqr().isFinite() || !angular.lengthSqr().isFinite()) return null
    val pivot = rotationPoint().minecraft()
    val center = transformPosition(pivot)
    if (!center.lengthSqr().isFinite()) return null
    return PlatformFrame(key, sequence, seconds, paused, pivot, center, Rotation(orientation()),
        if (paused) Vec3.ZERO else linear, if (paused) Vec3.ZERO else angular, 0)
}
