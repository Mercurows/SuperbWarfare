package com.atsuishio.superbwarfare.entity.vehicle.turret

import org.joml.Matrix4d

private fun assertEquals(expected: Float, actual: Float, tolerance: Float) {
    check(kotlin.math.abs(expected - actual) <= tolerance) { "Expected $expected, got $actual" }
}

fun main() {
    DirectAimMathTest().run {
        `small mouse input preserves opposite hull compensation`()
        `mouse cancelling hull motion does not jump to half turn`()
        `genuine half turn overflow retains direction`()
        `crossing angle representation boundary is not overflow`()
        `slow aiming remains world relative while mount keeps turning`()
        `stationary coast decays without reversing`()
        `coast path is independent of changing full mount rotation`()
        `compensation never becomes false coast velocity`()
        `pitch input release does not create yaw inertia`()
        `mechanical stops cancel blocked coast only`()
        `direct mode reentry discards stale velocity`()
        `near vertical stabilization stays finite`()
        `stabilization and user inertia share physical slew limits`()
        `rolled mount stop preserves unblocked motor inertia`()
    }
    println("Direct aim regression checks passed (14 scenarios).")
    DirectAimPoleSimulationChecks.run()
}

private class DirectAimMathTest {
    fun `small mouse input preserves opposite hull compensation`() {
        // Hull moved +2 degrees; the world-space aim needs -2 degrees locally.
        // A +0.1 degree mouse movement must not turn this into a +179 degree target.
        assertEquals(-1.9f, DirectAimMath.yawLead(-2f, -1.9f, 0f), 0.0001f)
        assertEquals(1.9f, DirectAimMath.yawLead(2f, 1.9f, 0f), 0.0001f)
    }

    fun `mouse cancelling hull motion does not jump to half turn`() {
        assertEquals(0f, DirectAimMath.yawLead(-0.1f, 0f, 0f), 0.0001f)
        assertEquals(0f, DirectAimMath.yawLead(0.1f, 0f, 0f), 0.0001f)
    }

    fun `genuine half turn overflow retains direction`() {
        assertEquals(181f, DirectAimMath.yawLead(178f, -179f, 0f), 0.0001f)
        assertEquals(-181f, DirectAimMath.yawLead(-178f, 179f, 0f), 0.0001f)
    }

    fun `crossing angle representation boundary is not overflow`() {
        assertEquals(3f, DirectAimMath.yawLead(179f, -179f, 178f), 0.0001f)
        assertEquals(-3f, DirectAimMath.yawLead(-179f, 179f, -178f), 0.0001f)
        assertEquals(3f, DirectAimMath.yawLead(179f, -179f, 538f), 0.0001f)
    }

    fun `stationary coast decays without reversing`() {
        for (sign in listOf(-1f, 1f)) {
            val frame = Matrix4d()
            val coast = DirectAimCoast(frame, 0f, 0f, sign, 0f)
            var expected = 0f
            var yaw = 0f
            for (step in listOf(0.8f, 0.6f, 0.4f, 0.2f, 0f, 0f, 0f)) {
                val next = coast.step(frame, yaw, 0.2f, 0.2f)
                expected += step * sign
                assertEquals(expected, next.yaw, 0.0001f)
                assertEquals(0f, next.pitch, 0.0001f)
                coast.accept(frame, next.yaw, next.pitch)
                yaw = next.yaw
            }
        }
    }

    fun `coast path is independent of changing full mount rotation`() {
        // Fixed station mounting angles plus a moving parent turret/hull. Reverse the
        // parent mid-coast and keep moving long after the user inertia has reached zero.
        val release = Matrix4d().rotateY(0.5).rotateX(-0.2).rotateZ(0.3)
        for (sign in listOf(-1.0, 1.0)) {
            val movingCoast = DirectAimCoast(release, 175f, -12f, 1f, -0.5f)
            val controlCoast = DirectAimCoast(release, 175f, -12f, 1f, -0.5f)
            var previousFrame = Matrix4d(release)
            var yaw = 175f
            var pitch = -12f
            var yawVelocity = 1f
            var pitchVelocity = -0.5f
            repeat(80) { tick ->
                val turn = if (tick < 3) tick.toDouble() else 6.0 - tick
                val mount = Matrix4d().rotateY(sign * turn * 0.04)
                    .rotateX(Math.sin(tick * 0.2) * 0.1).rotateZ(Math.sin(tick * 0.3) * 0.2)
                    .mul(release)
                val stable = DirectAimMath.stabilize(previousFrame, mount, yaw, pitch, yawVelocity, pitchVelocity)
                val next = movingCoast.step(mount, stable.angles.yaw, 0.18f, 0.09f)
                val control = controlCoast.step(release, 175f, 0.18f, 0.09f)
                val worldMoving = DirectAimMath.rebase(mount, Matrix4d(), next.yaw, next.pitch, 175f)
                val worldControl = DirectAimMath.rebase(release, Matrix4d(), control.yaw, control.pitch, 175f)
                assertEquals(worldControl.yaw, worldMoving.yaw, 0.001f)
                assertEquals(worldControl.pitch, worldMoving.pitch, 0.001f)
                movingCoast.accept(mount, next.yaw, next.pitch)
                controlCoast.accept(release, control.yaw, control.pitch)
                yawVelocity = next.yaw - stable.angles.yaw
                pitchVelocity = next.pitch - stable.angles.pitch
                yaw = next.yaw
                pitch = next.pitch
                previousFrame = mount
            }
        }
    }

    fun `compensation never becomes false coast velocity`() {
        val previous = Matrix4d()
        val mount = Matrix4d().rotateY(0.1).rotateX(-0.05).rotateZ(0.08)
        val stable = DirectAimMath.stabilize(previous, mount, 30f, -10f, 0f, 0f)
        assertEquals(0f, stable.yawVelocity, 0.0001f)
        assertEquals(0f, stable.pitchVelocity, 0.0001f)
        val coast = DirectAimCoast(mount, stable.angles.yaw, stable.angles.pitch, stable.yawVelocity, stable.pitchVelocity)
        val next = coast.step(Matrix4d().rotateY(-0.1), stable.angles.yaw, 0.18f, 0.18f)
        val world = DirectAimMath.rebase(Matrix4d().rotateY(-0.1), Matrix4d(), next.yaw, next.pitch)
        assertEquals(30f, world.yaw, 0.0001f)
        assertEquals(-10f, world.pitch, 0.0001f)
    }

    fun `pitch input release does not create yaw inertia`() {
        val mount = Matrix4d().rotateY(0.5)
        val stable = DirectAimMath.stabilize(Matrix4d(), mount, 0f, -5f, 0f, -0.5f)
        assertEquals(0f, stable.yawVelocity, 0.0001f)
        val coast = DirectAimCoast(mount, stable.angles.yaw, stable.angles.pitch, stable.yawVelocity, stable.pitchVelocity)
        repeat(10) { tick ->
            val current = Matrix4d().rotateY(0.5 + tick * 0.1)
            val next = coast.step(current, stable.angles.yaw, 0.1f, 0.1f)
            val world = DirectAimMath.rebase(current, Matrix4d(), next.yaw, next.pitch, 0f)
            assertEquals(0f, world.yaw, 0.0001f)
            coast.accept(current, next.yaw, next.pitch)
        }
    }

    fun `mechanical stops cancel blocked coast only`() {
        val frame = Matrix4d()
        val coast = DirectAimCoast(frame, 0f, 0f, 2f, 1f)
        val first = coast.step(frame, 0f, 0.2f, 0.2f)
        assertEquals(1.8f, first.yaw, 0.0001f)
        coast.accept(frame, 1f, first.pitch) // yaw hit the stop; pitch is unblocked
        val second = coast.step(frame, 1f, 0.2f, 0.2f)
        assertEquals(1f, second.yaw, 0.0001f)
        assertEquals(1.4f, second.pitch, 0.0001f)
        coast.accept(frame, second.yaw, 1f) // now pitch hits its own stop
        val third = coast.step(frame, 1f, 0.2f, 0.2f)
        assertEquals(1f, third.yaw, 0.0001f)
        assertEquals(1f, third.pitch, 0.0001f)
    }

    fun `direct mode reentry discards stale velocity`() {
        val reset = DirectAimMath.stabilize(null, Matrix4d().rotateY(1.0), 12f, -3f, 4f, -2f)
        assertEquals(12f, reset.angles.yaw, 0f)
        assertEquals(-3f, reset.angles.pitch, 0f)
        assertEquals(0f, reset.yawVelocity, 0f)
        assertEquals(0f, reset.pitchVelocity, 0f)
    }

    fun `rolled mount stop preserves unblocked motor inertia`() {
        val mount = Matrix4d().rotateZ(Math.PI / 4.0)
        val coast = DirectAimCoast(Matrix4d(), 0f, 0f, 2f, 1f)
        val first = coast.step(mount, 0f, 0.2f, 0.2f)
        val yawStop = first.yaw - 0.2f
        coast.accept(mount, yawStop, first.pitch)
        val second = coast.step(mount, yawStop, 0.2f, 0.2f)
        assertEquals(yawStop, second.yaw, 0.0001f)
        check(kotlin.math.abs(second.pitch - first.pitch) > 0.1f) { "Yaw stop cancelled unblocked pitch inertia" }
    }

    fun `stabilization and user inertia share physical slew limits`() {
        for (sign in listOf(-1f, 1f)) {
            val stopped = DirectAimMath.limitSlew(0f, 0f, 10f * sign, 5f * sign, 0f, 0f)
            assertEquals(0f, stopped.yaw, 0f)
            assertEquals(0f, stopped.pitch, 0f)
            val slow = DirectAimMath.limitSlew(0f, 0f, 10f * sign, 5f * sign, 0.2f, 0.1f)
            assertEquals(0.2f * sign, slow.yaw, 0.0001f)
            assertEquals(0.1f * sign, slow.pitch, 0.0001f)
        }
        val wrapped = DirectAimMath.limitSlew(179f, 0f, -179f, 0f, 1f, 1f)
        assertEquals(180f, wrapped.yaw, 0.0001f)
    }

    fun `near vertical stabilization stays finite`() {
        for (pitch in listOf(-90f, -89.999f, 89.999f, 90f)) {
            val stable = DirectAimMath.stabilize(Matrix4d(), Matrix4d().rotateY(0.2), 179f, pitch, 0f, 0f)
            check(stable.angles.yaw.isFinite() && stable.angles.pitch.isFinite())
            assertEquals(pitch, stable.angles.pitch, 0.0001f)
            assertEquals(0f, stable.yawVelocity, 0f)
            assertEquals(0f, stable.pitchVelocity, 0f)
        }
    }

    fun `slow aiming remains world relative while mount keeps turning`() {
        for (hullStep in listOf(-2f, 2f)) {
            for (mouseStep in listOf(-0.1f, 0f, 0.1f)) {
                var worldAim = 0f
                var hullYaw = 0f
                var turretYaw = 0f
                repeat(100) {
                    hullYaw += hullStep
                    val before = worldAim - hullYaw
                    worldAim += mouseStep
                    val lead = DirectAimMath.yawLead(before, worldAim - hullYaw, turretYaw)
                    check(kotlin.math.abs(lead) < 179f)
                    turretYaw += lead
                    assertEquals(worldAim, hullYaw + turretYaw, 0.001f)
                }
            }
        }
    }
}
