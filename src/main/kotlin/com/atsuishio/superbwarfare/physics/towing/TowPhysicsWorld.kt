package com.atsuishio.superbwarfare.physics.towing

import com.jme3.bullet.PhysicsSpace
import com.jme3.bullet.objects.PhysicsRigidBody
import com.jme3.math.Matrix3f
import com.jme3.math.Quaternion
import com.jme3.math.Vector3f
import com.simsilica.mathd.Vec3d
import net.minecraft.world.phys.Vec3
import org.joml.Vector3d
import kotlin.math.max

/** 车体重建后原挂点绑定失效 */
internal class TowHull(
    private val body: PhysicsRigidBody, val space: PhysicsSpace, val center: Vec3,
    private val wake: () -> Unit, val setTowed: (Boolean) -> Unit
) : TowMass(1.0 / body.mass) {
    @Volatile var live = true
    private var inertiaFrame = Long.MIN_VALUE
    private val rotation = Quaternion()
    private val orientation = org.joml.Quaterniond()
    private val position = Vec3d()
    private val tensor = Matrix3f()
    private val temp = Vector3f()
    private var frame = Long.MIN_VALUE

    fun sample(step: Long) {
        if (frame == step) return
        frame = step
        reset()
        body.getPhysicsLocationDp(position)
        body.getPhysicsRotation(rotation)
        orientation.set(rotation.x.toDouble(), rotation.y.toDouble(), rotation.z.toDouble(), rotation.w.toDouble())
        body.getLinearVelocity(temp)
        velocity.set(temp.x.toDouble(), temp.y.toDouble(), temp.z.toDouble())
        body.getAngularVelocity(temp)
        spin.set(temp.x.toDouble(), temp.y.toDouble(), temp.z.toDouble())
    }

    override fun loadInertia() {
        if (inertiaFrame == frame) return
        inertiaFrame = frame
        body.getInverseInertiaWorld(tensor)
        for (c in 0..2) for (r in 0..2) inverseInertia.set(c, r, tensor.get(r, c).toDouble())
    }

    fun locate(end: TowEnd, offset: Vector3f) {
        orientation.transform(end.arm.set(offset.x.toDouble(), offset.y.toDouble(), offset.z.toDouble()))
        end.point.set(position.x, position.y, position.z).add(end.arm)
    }

    fun apply(end: TowEnd, axis: Vector3d, sign: Double) {
        if (!body.isActive) wake()
        val n = end.arm
        offsetStore.set(n.x.toFloat(), n.y.toFloat(), n.z.toFloat())
        body.applyImpulse(temp.set((axis.x * sign).toFloat(), (axis.y * sign).toFloat(),
            (axis.z * sign).toFloat()), offsetStore)
    }

    private val offsetStore = Vector3f()
}

/** 物理子步累积冲量，游戏线程每 tick 取走一次 */
internal class TowProxy(kg: Double, private val maxDeltaV: Double) : TowMass(1.0 / kg) {
    private val samplePoint = Vector3d()
    private val sampleVelocity = Vector3d()
    private val pending = Vector3d()
    private val point = Vector3d()
    private var sequence = 0L
    private var consumed = 0L
    private var age = 1.0

    @Synchronized
    fun exchange(position: Vec3, motion: Vec3): Vec3 {
        val change = Vec3(pending.x, pending.y, pending.z).scale(inverseMass / 20.0)
        pending.zero()
        samplePoint.set(position.x, position.y, position.z)
        sampleVelocity.set(motion.x + change.x, motion.y + change.y, motion.z + change.z).mul(20.0)
        sequence++
        return change
    }

    @Synchronized
    fun locate(end: TowEnd): Boolean {
        if (sequence != consumed) {
            consumed = sequence
            age = 0.0
            point.set(samplePoint)
            velocity.set(sampleVelocity)
            speedBudget = maxDeltaV / inverseMass
        }
        if (age >= 0.075) return false
        end.point.set(point)
        reset()
        return true
    }

    @Synchronized
    fun finish(dt: Double) {
        age += dt
        point.fma(dt, velocity)
        if (sequence != consumed) sampleVelocity.fma(inverseMass, impulse)
        pending.add(impulse)
        speedBudget = max(0.0, speedBudget - impulse.length())
    }
}

internal class TowBinding(
    val hullA: TowHull?, val hullB: TowHull?,
    val proxyA: TowProxy?, val proxyB: TowProxy?,
    localA: Vec3, localB: Vec3, length: Double
) {
    private val a = TowEnd(hullA ?: requireNotNull(proxyA))
    private val b = TowEnd(hullB ?: requireNotNull(proxyB))
    private val row = TowConstraint(a, b, length)
    private val offsetA = offset(hullA, localA)
    private val offsetB = offset(hullB, localB)
    private var ready = false
    @Volatile var enabled = true

    private fun offset(h: TowHull?, local: Vec3): Vector3f {
        val r = local.subtract(h?.center ?: Vec3.ZERO)
        return Vector3f(r.x.toFloat(), r.y.toFloat(), r.z.toFloat())
    }

    private fun valid(h: TowHull?, space: PhysicsSpace?) =
        h == null || (h.space === space && h.live)

    fun prepare(space: PhysicsSpace?, step: Long, dt: Double) {
        ready = false
        if (!enabled || !valid(hullA, space) || !valid(hullB, space)) return
        if (proxyA?.locate(a) == false || proxyB?.locate(b) == false) return
        hullA?.sample(step)
        hullB?.sample(step)
        hullA?.locate(a, offsetA)
        hullB?.locate(b, offsetB)
        ready = row.prepare(dt)
        if (ready) {
            a.mass.degree++
            b.mass.degree++
        }
    }

    fun solve(pass: Int) {
        if (ready && (pass == 0 || a.mass.degree > 1 || b.mass.degree > 1)) row.solve()
    }

    fun finish(dt: Double) {
        if (!ready) return
        if (row.lambda > 0) {
            hullA?.apply(a, row.direction, row.lambda)
            hullB?.apply(b, row.direction, -row.lambda)
        }
        proxyA?.finish(dt)
        proxyB?.finish(dt)
    }
}

/** 只有连接变化时才替换物理线程读取的数组 */
internal class TowPhysicsWorld {
    @Volatile var rows = emptyArray<TowBinding>()
    private var step = 0L

    fun prePhysicsTick(space: PhysicsSpace, timeStep: Float) {
        val batch = rows
        if (batch.isEmpty() || timeStep <= 0f || !timeStep.isFinite()) return
        val dt = timeStep.toDouble()
        step++
        for (link in batch) link.prepare(space, step, dt)
        repeat(3) { pass -> for (link in batch) link.solve(pass) }
        for (link in batch) link.finish(dt)
    }
}
