package com.atsuishio.superbwarfare.physics.ground

import net.minecraft.world.phys.Vec3
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.sign

/** A driven contact supplies pitch on land and bounded upward friction while afloat. */
internal class WallClimb {
    var shoreForceN = 0.0
        private set
    private var spinNs = 0.0
    private var origin = Vec3.ZERO
    private var forward = Vec3.ZERO
    private var direction = 0.0
    private var normalNs = 0.0
    private var momentNms = 0.0

    fun clear() {
        shoreForceN = 0.0
        spinNs = 0.0
        direction = 0.0
        normalNs = 0.0
        momentNms = 0.0
    }

    /** Called only for driven wheel colliders. Steep lips already have their own grouser friction. */
    fun record(point: Vec3, normal: Vec3, impulseNs: Double, treadMps: Double) {
        if (direction == 0.0 || abs(normal.y) >= 0.25 || impulseNs <= 0.0) return
        val facing = -normal.dot(forward) * direction
        val spin = ((treadMps * direction - 0.08) / 1.2).coerceIn(0.0, 1.0)
        if (facing <= 0.55 || spin <= 0.0) return
        val arm = point.subtract(origin).dot(forward) * direction
        if (arm <= 0.0) return
        val load = impulseNs * facing
        normalNs += load
        spinNs += load * spin
        momentNms += load * arm * spin
    }

    /** Consume the previous solve once. Share one force budget across all manifold points and axles. */
    fun step(
        base: Vec3, nose: Vec3, pitchRate: Double, speed: Double, throttle: Double,
        tx: GroundTransmissionOutput, weightN: Double, dt: Double, supported: Boolean,
        floating: Boolean = false,
    ): Double {
        val dir = throttle.sign
        val armed = (supported || floating) && abs(throttle) > 0.02 && tx.gear * dir > 0 && !tx.reversingBrake &&
            tx.effectiveThrottle * dir > 0.02 && dt > 0.0
        var torque = 0.0
        var lift = 0.0
        if (armed && dir == direction && normalNs > 0.0) {
            val grip = min(0.75 * normalNs / dt, 0.48 * weightN)
            val force = min(grip, tx.maxDriveForceN * abs(tx.effectiveThrottle))
            val blocked = ((3.0 - abs(speed)) / 2.0).coerceIn(0.0, 1.0)
            val incline = ((0.62 - nose.y * dir) / 0.32).coerceIn(0.0, 1.0)
            val rate = (1.0 + pitchRate * dir / 0.85).coerceIn(0.0, 1.0)
            // +Z forward, +Y up: lifting the nose produces torque about -X.
            val traction = force * blocked * incline * rate
            torque = -dir * traction * (momentNms / normalNs)
            if (floating) lift = traction * (spinNs / normalNs)
        }
        clear()
        if (lift.isFinite()) shoreForceN = lift
        origin = base
        forward = nose
        if (armed) direction = dir
        return torque.takeIf { it.isFinite() } ?: 0.0
    }
}
