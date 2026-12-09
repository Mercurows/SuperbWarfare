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
    checkRenderedShotDirections()
    println("Vehicle render-frame shot pose and world-velocity direction checks passed.")
}

/** Exercise the same pure helper that VehicleBoneCamera calls, not a separate production formula. */
private fun checkRenderedShotDirections() {
    val logicalHull = Matrix4d().translation(150.0, 80.0, -320.0).rotateYXZ(0.73, -0.31, 0.22)
    // Different yaw plus visual pitch/roll: the nose and travel axis deliberately disagree.
    val renderedHull = Matrix4d().translation(-420.0, 15.0, 210.0).rotateYXZ(0.91, 0.42, -0.37)
    val logicalSnapshot = Matrix4d(logicalHull)
    val renderedSnapshot = Matrix4d(renderedHull)
    val shiftedLogical = Matrix4d(logicalHull).setTranslation(30_000_000.0, -200.0, 900.0)
    val shiftedRendered = Matrix4d(renderedHull).setTranslation(-30_000_000.0, 400.0, -600.0)
    val velocities = listOf(
        Vector3d(0.8, -0.2, 0.3),
        Vector3d(-0.1, 0.4, -0.9),
        Vector3d(0.0, -0.75, 0.0),
    )
    for (velocity in velocities) {
        val direction = Vector3d(velocity).normalize()
        val snapshot = Vector3d(direction)
        val output = VehicleShotDirection.toRenderedWorld("DeltaMovement", direction, logicalHull, renderedHull)
        check(output !== direction && output == snapshot) { "Velocity must remain exactly world-aligned in a fresh vector" }
        check(output.dot(Vector3d(velocity).normalize()) > 1.0 - 1e-12)
        check(output == VehicleShotDirection.toRenderedWorld("DeltaMovement", direction, shiftedLogical, shiftedRendered)) {
            "World velocity must be independent of either hull's translation"
        }
        val compensated = renderedHull.transformDirection(
            Matrix4d(logicalHull).invert().transformDirection(Vector3d(direction))
        )
        check(compensated.distance(direction) > 0.01) { "The test pose must detect unwanted inertia compensation" }
        for (source in listOf("Default", "Barrel:main", "Bomb")) {
            val mapped = VehicleShotDirection.toRenderedWorld(source, direction, logicalHull, renderedHull)
            check(mapped.distance(compensated) < 1e-12) { "$source must retain the original hull mapping" }
            check(mapped.distance(VehicleShotDirection.toRenderedWorld(source, direction, shiftedLogical, shiftedRendered)) < 1e-12) {
                "Translations must not affect $source direction transforms"
            }
            check(direction == snapshot) { "Direction inputs must not be modified for $source" }
        }
        check(direction == snapshot)
        check(logicalHull == logicalSnapshot && renderedHull == renderedSnapshot) { "Hull inputs must not be modified" }
    }
    val rawVelocity = Vector3d(2.4, -0.6, 0.9)
    check(VehicleShotDirection.toRenderedWorld("DeltaMovement", rawVelocity, logicalHull, renderedHull) == rawVelocity) {
        "The helper must not normalize or rescale a supplied world direction"
    }
}
