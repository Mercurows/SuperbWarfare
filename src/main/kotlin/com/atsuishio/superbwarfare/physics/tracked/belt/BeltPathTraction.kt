package com.atsuishio.superbwarfare.physics.tracked.belt

import cn.solarmoon.spark_core.physics.articulation.MultiBodyQueries
import cn.solarmoon.spark_core.physics.articulation.Vector3d
import com.atsuishio.superbwarfare.physics.tracked.TrackedContactDrive
import com.atsuishio.superbwarfare.physics.tracked.TreeImpulses
import com.atsuishio.superbwarfare.physics.tracked.toArticulation
import com.jme3.bullet.MultiBody
import com.jme3.bullet.MultiBodySpace
import net.minecraft.world.phys.Vec3
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.sqrt

/** One side, one solved substep. The animated path has no mass or contact rows.
 * All budgets are impulses in N·s. Only static terrain contributes grip. */
internal class BeltPathTraction(
    wheelCount: Int,
    private val targetMps: Double,
    private val budgetNs: Double,
    private val friction: Double,
    private val lateralFriction: Double,
    private val axle: Vec3,
    private val forward: Vec3,
    /** 单步允许路径助推施加的最大速度增量（m/s）；正有限值可防止在坡顶后置猛踹制造离坡暴走加速。 */
    private val maxStepDeltaMps: Double = Double.POSITIVE_INFINITY,
) {
    private val remainingGrip = DoubleArray(wheelCount)
    private var spentNs = 0.0
    private var gripNs = 0.0
    private var weightedPoint = Vec3.ZERO
    private var weightedDirection = Vec3.ZERO
    var speedMps = 0.0
        private set
    var appliedNs = 0.0
        private set

    /** Core has already used part of the friction ellipse at this contact.
     * Opposing longitudinal impulses still consume the side's drive budget. */
    private fun remainingCapacity(normalNs: Double, longitudinalNs: Double, lateralNs: Double): Double {
        spentNs += abs(longitudinalNs)
        val lateralLimit = min(friction, lateralFriction) * normalNs
        if (normalNs <= 0.0 || lateralLimit <= 0.0) return 0.0
        val used = (lateralNs / lateralLimit).coerceIn(-1.0, 1.0)
        val available = friction * normalNs * sqrt(1.0 - used * used)
        return (available - abs(longitudinalNs)).coerceAtLeast(0.0)
    }

    fun recordWheel(index: Int, normalNs: Double, longitudinalNs: Double, lateralNs: Double, supported: Boolean) {
        val capacity = remainingCapacity(normalNs, longitudinalNs, lateralNs)
        if (supported) remainingGrip[index] += capacity
    }

    /** Each wheel can lend half its unused longitudinal grip to either adjoining
     * run. The measured fraction of the strip in contact limits that transfer. */
    fun includeSurfaces(contacts: List<BeltSurfaceContact>) {
        if (contacts.isEmpty()) return
        val coverage = DoubleArray(remainingGrip.size - 1)
        for (patch in contacts) coverage[patch.span] += patch.coverage
        for (patch in contacts) {
            val grip = 0.5 * (remainingGrip[patch.span] + remainingGrip[patch.span + 1])
            if (grip <= 0.0) continue
            val tangent = TrackedContactDrive.beltDirection(patch.normal, axle, forward) ?: continue
            // Overlapping projections of different planes share this run's allowance.
            val fraction = patch.coverage / coverage[patch.span].coerceAtLeast(1.0)
            include(patch.point, tangent, grip * fraction)
        }
    }

    /** The difference of the two unit directions at a taut crest is normal to
     * their bisector. Its support can drive a belt even with both wheels unloaded. */
    fun includeCrest(
        point: Vec3, gradient: BeltPoint, normalNs: Double, longitudinalNs: Double, lateralNs: Double,
    ) {
        val capacity = remainingCapacity(normalNs, longitudinalNs, lateralNs)
        if (capacity <= 0.0) return
        val local = gradient.unitOrNull() ?: return
        val normal = forward.cross(axle).scale(local.y).add(forward.scale(local.z))
        if (!TrackedContactDrive.hasSupport(normal.y, 0f)) return
        val tangent = TrackedContactDrive.beltDirection(normal, axle, forward) ?: return
        include(point, tangent, capacity)
    }

    private fun include(point: Vec3, tangent: Vec3, capacity: Double) {
        if (capacity <= 0.0) return
        gripNs += capacity
        weightedPoint = weightedPoint.add(point.scale(capacity))
        weightedDirection = weightedDirection.add(tangent.scale(capacity))
    }

    /** Unit hull wrench at the path's centre of pressure. The inverse mass and
     * velocity include the moment arm of this side, including during pivot turns. */
    fun request(query: MultiBodyQueries, base: MultiBodyQueries.PointState): Request? {
        if (gripNs <= 0.0) return null
        val point = weightedPoint.scale(1.0 / gripNs)
        val tangent = weightedDirection.scale(1.0 / gripNs)
        val direction = tangent.normalize()
        val unit = direction.toArticulation()
        val moment = point.toArticulation().subtract(base.position()).cross(unit)
        // 剔除绕轮轴（axle）的俯仰角速度寄生项：
        // - 离坡点头（ω_pitch > 0）会把轮底点速度拉低 ω_pitch·h，制造虚假正滑移导致离坡暴走加速；
        // - 上坡撞坡脚抬头（ω_pitch < 0）会把轮底点速度抬高 |ω_pitch|·h，误判超速并掐断爬坡牵引；
        // 仅保留平动与偏航/侧倾角速度（原地中心转向左右履带差速 100% 保持）。
        val axleArt = axle.toArticulation()
        val angVel = base.angularVelocity()
        val pitchRate = angVel.dot(axleArt)
        val angVelNoPitch = Vector3d(
            angVel.x() - axleArt.x() * pitchRate,
            angVel.y() - axleArt.y() * pitchRate,
            angVel.z() - axleArt.z() * pitchRate,
        )
        speedMps = base.velocity().dot(unit) + angVelNoPitch.dot(moment)
        val rawSlip = targetMps - speedMps
        if (abs(rawSlip) < 1e-9 || rawSlip * targetMps <= 0.0) return null
        val slip = if (maxStepDeltaMps.isFinite() && maxStepDeltaMps > 0.0) {
            rawSlip.coerceIn(-maxStepDeltaMps, maxStepDeltaMps)
        } else {
            rawSlip
        }
        val capacity = min(budgetNs - spentNs, gripNs * tangent.length())
        if (capacity <= 0.0) return null
        val wrench = MultiBodyQueries.Wrench(ORIGIN, unit, moment)
        val response = query.response(listOf(wrench))
        if (response.inverseMass() <= 0.0) return null
        val impulse = (slip / response.inverseMass()).coerceIn(-capacity, capacity)
        return Request(this, point, direction, response, slip, impulse)
    }

    internal class Request(
        val path: BeltPathTraction, val point: Vec3, val direction: Vec3,
        val response: MultiBodyQueries.Response, val slip: Double, val impulse: Double,
    ) {
        fun scaleFor(other: Request, cross: Double): Double {
            val change = response.inverseMass() * impulse + cross * other.impulse
            return if (change * slip > 0.0 && abs(change) > abs(slip)) slip / change else 1.0
        }
    }

    companion object {
        private val ORIGIN = MultiBodyQueries.Point(TreeImpulses.BASE_LINK, Vector3d.ZERO)

        /** Use the same pre-impulse state for both tracks. J_left M^-1 J_right^T
         * accounts for the speed gained at one track when the other assists. */
        fun apply(space: MultiBodySpace, tree: MultiBody, query: MultiBodyQueries, left: Request?, right: Request?) {
            val scale = if (left != null && right != null) {
                val jacobian = left.response.jacobian()
                val delta = right.response.deltaVelocity()
                var cross = 0.0
                for (i in jacobian.indices) cross += jacobian[i] * delta[i]
                min(left.scaleFor(right, cross), right.scaleFor(left, cross))
            } else 1.0
            fun push(request: Request) {
                val impulse = request.impulse * scale
                TreeImpulses.point(space, tree, query, TreeImpulses.BASE_LINK,
                    request.direction.scale(impulse), request.point)
                request.path.appliedNs = impulse
            }
            if (left != null) push(left)
            if (right != null) push(right)
        }
    }
}
