package com.atsuishio.superbwarfare.entity.vehicle.utils

import org.joml.Matrix4d
import org.joml.Vector3d

fun main() {
    val hull = Vector3d(30_000_000.125, 70.0, -30_000_000.375)
    val muzzle = Vector3d(hull).add(0.0, 2.0, -5.0)
    val forward = Vector3d(0.0, 0.0, -1.0)
    fun accepts(position: Vector3d = Vector3d(muzzle), direction: Vector3d = Vector3d(forward), speed: Double = 0.0) =
        VehicleShotPoseValidation.isPlausible(position, direction, muzzle, forward, hull, speed)

    check(accepts()) { "A stationary muzzle must be accepted, including at large world coordinates" }
    val rotatingHull = Matrix4d().translate(hull).rotateY(Math.toRadians(35.0))
    val renderPosition = rotatingHull.transformPosition(Vector3d(0.0, 2.0, -5.0))
    val renderDirection = rotatingHull.transformDirection(Vector3d(forward))
    check(accepts(renderPosition, renderDirection)) { "Same-frame turn compensation should be accepted" }
    check(accepts(Vector3d(muzzle).add(-12.0, 0.0, 0.0), speed = 3.0)) { "Allow bounded moving origins" }
    check(!accepts(Vector3d(muzzle).add(1000.0, 0.0, 0.0))) { "Reject remote projectile origins" }
    check(!accepts(Vector3d(muzzle).add(1000.0, 0.0, 0.0), speed = 10000.0)) { "Speed allowance must be capped" }
    check(!accepts(direction = Vector3d(0.0, 0.0, 1.0))) { "Reject reversed aim" }
    check(!accepts(direction = Vector3d(1.0, 0.0, 0.0))) { "Reject sideways aim" }
    check(!accepts(direction = Vector3d())) { "Reject zero directions" }
    check(!accepts(direction = Vector3d(0.0, 0.0, -3.0))) { "Reject abnormal direction lengths" }
    check(!accepts(direction = Vector3d(Double.NaN, 0.0, -1.0)))
    check(!accepts(position = Vector3d(Double.POSITIVE_INFINITY, 0.0, 0.0)))
    check(!accepts(speed = Double.NaN))
    check(!accepts(speed = -1.0))
    check(!VehicleShotPoseValidation.isPlausible(muzzle, forward, muzzle, Vector3d(), hull, 0.0))
    println("Vehicle render-frame shot pose checks passed (14 scenarios).")
}
