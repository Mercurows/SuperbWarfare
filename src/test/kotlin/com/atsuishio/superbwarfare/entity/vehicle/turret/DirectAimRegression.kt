package com.atsuishio.superbwarfare.entity.vehicle.turret

import org.joml.Matrix4d
import org.joml.Vector3d
import kotlin.math.abs

class DirectAimRegression {
    @org.junit.jupiter.api.Test
    fun directAim() = main()
}

/** Standalone checks. Compile with DirectAimMath.kt and JOML, without starting Minecraft. */
fun main() {
    fun near(actual: Float, expected: Float) {
        check(abs(actual - expected) < 0.0002f) { "Expected $expected, got $actual" }
    }

    // PLZ-05: yaw 1.5 and pitch 2 degrees/tick. Split a tick into arbitrarily sized frames.
    for (rate in listOf(1.5f, 2f)) {
        for (steps in listOf(listOf(1f), listOf(.4f, .5f, .1f), List(12) { 1f / 12 })) {
            val axis = DirectAimMath.MouseAxis()
            var angle = 0f
            fun move(input: Float, dt: Float) {
                angle = axis.command(angle, angle, angle + input, rate, dt, -65f, 3f)
            }
            repeat(10) { steps.forEach { move(-100f, it) } }
            near(angle, -10f * rate)
            steps.forEach { move(0f, it) }
            near(angle, -10.5f * rate)
            val stopped = angle
            repeat(20) { move(0f, 1f) }
            near(angle, stopped)
            move(-90f, .25f)
            move(.1f, .25f)
            near(angle, stopped - rate * .25f + .1f)
            move(0f, 1f)
            near(angle, stopped - rate * .25f + .1f)
        }
    }

    // Each quarter tick after release must travel less than the previous one.
    // A fine input should finish at its exact endpoint. Reversing cancels the tail.
    for (input in listOf(0.4f, 35f)) {
        val axis = DirectAimMath.MouseAxis()
        var current = axis.command(0f, 0f, input, 2f, .25f, -90f, 90f)
        check(current > 0f)
        var last = Float.POSITIVE_INFINITY
        repeat(4) {
            val next = axis.command(current, current, current, 2f, .25f, -90f, 90f)
            check(next > current && next - current < last)
            last = next - current
            current = next
        }
        near(current, if (input < 1f) input else 1.5f)
        near(axis.command(current, current, current, 2f, 1f, -90f, 90f), current)
    }
    val reverse = DirectAimMath.MouseAxis()
    val fast = reverse.command(0f, 0f, 40f, 2f, .25f, -90f, 90f)
    val braking = reverse.command(fast, fast, fast, 2f, .25f, -90f, 90f)
    near(reverse.command(braking, braking, braking - .1f, 2f, .25f, -90f, 90f), braking - .1f)

    // Holding a world aim can require more travel than is currently available.
    val yaw = DirectAimMath.MouseAxis()
    near(yaw.command(0f, 25f, 25f, 1.5f, .25f, -180f, 180f), 25f)
    near(yaw.command(0f, 25f, 120f, 1.5f, .25f, -180f, 180f), 25f)
    yaw.reset()
    near(yaw.command(0f, 0f, 0f, 1.5f, 1f, -180f, 180f), 0f)
    near(yaw.command(0f, 0f, 30f, 0f, 1f, -180f, 180f), 0f)

    val mount = Matrix4d().rotateXYZ(.37, -.16, .53)
    val aim = DirectAimMath.aimRotation(mount, 179.9f, -25f)
    val world = aim.transform(Vector3d(0.0, 0.0, 1.0))
    val limits = DirectAimMath.Limits(-720f, 720f, -90f, 90f)
    var joints = DirectAimMath.Angles(179.9f, -25f)
    repeat(240) {
        val next = Matrix4d(mount).rotateY(it * .001).rotateZ(it * .0005)
        joints = DirectAimMath.applyInput(aim, next, joints, 0f, 0f,
            next.transformDirection(Vector3d(0.0, 1.0, 0.0)), false, limits).angles
        check(world.distance(aim.transform(Vector3d(0.0, 0.0, 1.0))) < 1e-5)
    }

    for (pole in listOf(-90f, 90f)) for (camera in listOf(false, true)) {
        val view = DirectAimMath.viewAngles(DirectAimMath.aimRotation(Matrix4d(), 73f, pole))
        near(view.yaw, -73f)
        near(view.pitch, pole)
        val rotation = DirectAimMath.aimRotation(mount, 179.9f, pole)
        val up = Vector3d(0.0, 1.0, 0.0)
        if (camera) rotation.transform(up) else mount.transformDirection(up)
        val right = rotation.transform(Vector3d(1.0, 0.0, 0.0))
        val target = DirectAimMath.applyInput(rotation, mount, DirectAimMath.Angles(179.9f, pole),
            -.3f, pole / 90f, up, camera, limits, right)
        near(target.angles.yaw, 180.2f)
        near(target.angles.pitch, pole)
    }
    println("Direct aim regression checks passed")
}
