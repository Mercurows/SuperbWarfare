package com.atsuishio.superbwarfare.physics.towing

import org.joml.Matrix3d
import org.joml.Vector3d
import kotlin.math.max
import kotlin.math.min

/** 同一车体的多条链共用迭代速度，单位为 m/s 和 rad/s */
internal open class TowMass(val inverseMass: Double) {
    val velocity = Vector3d()
    val spin = Vector3d()
    val inverseInertia = Matrix3d().zero()
    val impulse = Vector3d()
    val angularImpulse = Vector3d()
    var speedBudget = Double.POSITIVE_INFINITY
    var degree = 0

    open fun loadInertia() = Unit

    fun reset() {
        impulse.zero()
        angularImpulse.zero()
        degree = 0
    }
}

internal class TowEnd(val mass: TowMass) {
    val point = Vector3d()
    val arm = Vector3d()
    private val torque = Vector3d()
    private val angularResponse = Vector3d()

    fun orient(n: Vector3d) {
        arm.cross(n, torque)
    }

    fun effectiveMass(): Double {
        mass.loadInertia()
        mass.inverseInertia.transform(torque, angularResponse)
        return mass.inverseMass + torque.dot(angularResponse)
    }

    fun speed(n: Vector3d) = n.dot(mass.velocity) + torque.dot(mass.spin)

    fun push(n: Vector3d, j: Double) {
        mass.velocity.fma(j * mass.inverseMass, n)
        mass.spin.fma(j, angularResponse)
        mass.impulse.fma(j, n)
        mass.angularImpulse.fma(j, torque)
    }
}

internal class TowConstraint(val a: TowEnd, val b: TowEnd, val length: Double) {
    val direction = Vector3d()
    private var bias = 0.0
    private var k = 0.0
    private var limit = 0.0
    private var valid = false
    var lambda = 0.0
        private set

    fun prepare(dt: Double, forceCap: Double = Double.POSITIVE_INFINITY): Boolean {
        lambda = 0.0
        valid = false
        k = 0.0
        b.point.sub(a.point, direction)
        val distance = direction.length()
        if (!distance.isFinite() || distance < 1e-7 || !dt.isFinite() || dt <= 0 ||
            !length.isFinite() || length <= 0 || !(forceCap > 0)) return false
        direction.div(distance)
        val error = distance - length
        bias = if (error < 0) error / dt else min(2.0, 0.15 * max(error - 0.01, 0.0) / dt)
        a.orient(direction)
        b.orient(direction)
        valid = true
        limit = forceCap * dt
        return true
    }

    private fun loadMass(): Boolean {
        val inverse = a.effectiveMass() + b.effectiveMass()
        if (!inverse.isFinite() || inverse < 1e-12 || !bias.isFinite()) return false
        k = inverse
        // 限制单步分离速度修正，防止高速绷紧时冲量过大
        limit = min(limit, min(20.0 / k, min(a.mass.speedBudget, b.mass.speedBudget)))
        return true
    }

    fun solve() {
        if (!valid) return
        val rhs = b.speed(direction) - a.speed(direction) + bias
        if (!rhs.isFinite() || (rhs <= 0 && lambda == 0.0)) return
        if (k == 0.0 && !loadMass()) return
        val next = (lambda + rhs / k).coerceIn(0.0, limit)
        val delta = next - lambda
        if (delta == 0.0) return
        a.push(direction, delta)
        b.push(direction, -delta)
        lambda = next
    }
}
