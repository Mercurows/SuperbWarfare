package com.atsuishio.superbwarfare.physics.tracked

import com.atsuishio.superbwarfare.data.vehicle.subdata.WheelSide
import com.atsuishio.superbwarfare.physics.WheelRenderState
import kotlinx.serialization.Serializable
import kotlin.math.abs
import org.joml.Quaterniond
import org.joml.Vector3d

/** A rigid span, including its own two pin ends; residual gaps are never averaged away. */
@Serializable
data class TrackedBeltRenderSegment(
    val id: String = "",
    val x: Double = 0.0, val y: Double = 0.0, val z: Double = 0.0,
    val qx: Double = 0.0, val qy: Double = 0.0, val qz: Double = 0.0, val qw: Double = 1.0,
    val length: Double = 0.0,
    val wheelIndex: Int? = null,
    /** Axial displacement per unit plate-normal offset at each mitred face. */
    val startShear: Double = 0.0,
    val endShear: Double = 0.0,
) {
    fun rotation(): Quaterniond = Quaterniond(qx, qy, qz, qw).normalize()
    fun point(along: Double): Vector3d = rotation().transform(Vector3d(0.0, 0.0, along)).add(x, y, z)
    fun finite(): Boolean = listOf(x, y, z, qx, qy, qz, qw, length, startShear, endShear).all(Double::isFinite) &&
        length >= 0.0 && qx*qx + qy*qy + qz*qz + qw*qw > 1e-8

    fun interpolate(target: TrackedBeltRenderSegment, alpha: Double): TrackedBeltRenderSegment {
        val q = rotation().slerp(target.rotation(), alpha)
        return target.copy(x = x + (target.x - x) * alpha, y = y + (target.y - y) * alpha,
            z = z + (target.z - z) * alpha, qx = q.x, qy = q.y, qz = q.z, qw = q.w,
            length = length + (target.length - length) * alpha,
            startShear = startShear + (target.startShear - startShear) * alpha,
            endShear = endShear + (target.endShear - endShear) * alpha)
    }
}

/**
 * Immutable wheel-group snapshot shared by the visible plate sampler.
 *
 * It is not a Bullet pose and not a closed shoe chain. The client rebuilds the
 * visible envelope from these wheel centres; it must not write the result back.
 */
@Serializable
data class TrackedWheelRenderPose(
    val index: Int = 0,
    val bone: String = "",
    val x: Double = 0.0,
    val y: Double = 0.0,
    val z: Double = 0.0,
    val radius: Double = 0.0,
    val outside: Boolean = true,
    /** True only for a sprung road wheel. Idler and drive wheels are not suspended. */
    val suspended: Boolean = false,
    val suspension: Double = 0.0,
    val tension: Double = 0.0,
    /** Continuous wheel rotation, radians. Not derived from the wrapped belt phase. */
    val spin: Double = 0.0,
    /** Bone pivot minus body centre, metres; added only when placing the bone. */
    val boneOffsetX: Double = 0.0,
    val boneOffsetY: Double = 0.0,
    val boneOffsetZ: Double = 0.0,
    /** Native cylinder half-width, metres, for the same-snapshot collision view. */
    val halfWidth: Double = 0.0,
    val qx: Double = 0.0, val qy: Double = 0.0, val qz: Double = 0.0, val qw: Double = 1.0,
) {
    fun finite(): Boolean = listOf(x, y, z, radius, suspension, tension, spin, boneOffsetX, boneOffsetY, boneOffsetZ,
        halfWidth, qx, qy, qz, qw).all(Double::isFinite) && halfWidth >= 0.0 && qx*qx + qy*qy + qz*qz + qw*qw > 1e-8 &&
        (!suspended || suspension.isFinite())
}

/**
 * Network-synced geometric inputs for the R1 animated belt renderer.
 *
 * The client reconstructs the identical [com.atsuishio.superbwarfare.physics.tracked.belt.BeltLoopSolver]
 * path from the interpolated wheel poses, authored cube offsets, return supports,
 * and these few active world-space terrain crest points (re-projected into the
 * interpolated chassis frame so crests stay pinned to static blocks between snapshots).
 */
@Serializable
data class AnimatedBeltRenderData(
    val beltLengthM: Double = 0.0,
    val restSagM: Double = 0.0,
    val maxSagM: Double = 0.0,
    val crestContactMarginM: Double = 0.002,
    /** Reference-cube Y/Z offset from each road wheel centre, front to rear, metres. */
    val anchorOffsetY: List<Double> = emptyList(),
    val anchorOffsetZ: List<Double> = emptyList(),
    /** Return-support top centre-line points in the belt plane, flattened `[y0, z0, ...]`. */
    val supportYZ: List<Double> = emptyList(),
    val chassisWorldX: Double = 0.0,
    val chassisWorldY: Double = 0.0,
    val chassisWorldZ: Double = 0.0,
    val chassisQx: Double = 0.0,
    val chassisQy: Double = 0.0,
    val chassisQz: Double = 0.0,
    val chassisQw: Double = 1.0,
    /** Active terrain crest contact points in world coordinates, flattened `[x0, y0, z0, ...]`. */
    val worldCrestXYZ: List<Double> = emptyList(),
) {
    fun finite(): Boolean = beltLengthM.isFinite() && beltLengthM > 0.0 &&
        restSagM.isFinite() && restSagM >= 0.0 &&
        maxSagM.isFinite() && maxSagM >= restSagM &&
        crestContactMarginM.isFinite() && crestContactMarginM >= 0.0 &&
        anchorOffsetY.size == anchorOffsetZ.size &&
        anchorOffsetY.all(Double::isFinite) && anchorOffsetZ.all(Double::isFinite) &&
        supportYZ.size % 2 == 0 && supportYZ.all(Double::isFinite) &&
        chassisWorldX.isFinite() && chassisWorldY.isFinite() && chassisWorldZ.isFinite() &&
        chassisQx.isFinite() && chassisQy.isFinite() && chassisQz.isFinite() && chassisQw.isFinite() &&
        chassisQx * chassisQx + chassisQy * chassisQy + chassisQz * chassisQz + chassisQw * chassisQw > 1.0e-8 &&
        worldCrestXYZ.size % 3 == 0 && worldCrestXYZ.all(Double::isFinite)

    fun interpolate(target: AnimatedBeltRenderData, alpha: Double): AnimatedBeltRenderData {
        val q = Quaterniond(chassisQx, chassisQy, chassisQz, chassisQw).normalize()
            .slerp(Quaterniond(target.chassisQx, target.chassisQy, target.chassisQz, target.chassisQw).normalize(), alpha)
        return target.copy(
            chassisWorldX = chassisWorldX + (target.chassisWorldX - chassisWorldX) * alpha,
            chassisWorldY = chassisWorldY + (target.chassisWorldY - chassisWorldY) * alpha,
            chassisWorldZ = chassisWorldZ + (target.chassisWorldZ - chassisWorldZ) * alpha,
            chassisQx = q.x,
            chassisQy = q.y,
            chassisQz = q.z,
            chassisQw = q.w,
            worldCrestXYZ = mergeWorldCrests(worldCrestXYZ, target.worldCrestXYZ),
        )
    }

    companion object {
        private const val MERGE_TOLERANCE_SQ = 1.0e-6

        /** Deduplicated union of world crest points so crests do not pop across 20 Hz packets. */
        private fun mergeWorldCrests(first: List<Double>, second: List<Double>): List<Double> {
            if (first.isEmpty()) return second
            if (second.isEmpty()) return first
            val merged = ArrayList<Double>(first.size + second.size)
            for (i in 0 until second.size - 2 step 3) {
                merged += second[i]
                merged += second[i + 1]
                merged += second[i + 2]
            }
            for (i in 0 until first.size - 2 step 3) {
                val x = first[i]
                val y = first[i + 1]
                val z = first[i + 2]
                var duplicate = false
                for (j in 0 until merged.size - 2 step 3) {
                    val dx = merged[j] - x
                    val dy = merged[j + 1] - y
                    val dz = merged[j + 2] - z
                    if (dx * dx + dy * dy + dz * dz <= MERGE_TOLERANCE_SQ) {
                        duplicate = true
                        break
                    }
                }
                if (!duplicate) {
                    merged += x
                    merged += y
                    merged += z
                }
            }
            return merged
        }
    }
}

@Serializable
data class TrackedSideRenderState(
    val phase: Double = 0.0,
    val beltSpeed: Double = 0.0,
    val planeX: Double = 0.0,
    val visibleCount: Int = 0,
    val restPitch: Double = 0.0,
    val templateBone: String = "",
    val thickness: Double = 0.0,
    val seatAlong: Double = 0.0,
    val seatNormal: Double = 0.0,
    val seatAngle: Double = 0.0,
    val wheels: List<TrackedWheelRenderPose> = emptyList(),
    /** Compile-only marker bones; the renderer keeps them invisible. */
    val hiddenBones: List<String> = emptyList(),
    /**
     * Physical belt pins, chassis Y and Z, in loop order. Empty for the wheel-pair
     * topology; when present the visible plates follow this polyline.
     */
    val beltY: List<Double> = emptyList(),
    val beltZ: List<Double> = emptyList(),
    /** Exact rigid spans and wrap chords, in persistent loop order. */
    val segments: List<TrackedBeltRenderSegment> = emptyList(),
    /** Unwrapped measured belt travel; avoids phase aliasing across slow packets. */
    val travelM: Double = 0.0,
    val widthM: Double = 0.0,
    /** Present for the R1 animated-belt runtime; null for legacy/D7 runtimes. */
    val animated: AnimatedBeltRenderData? = null,
) {
    fun finite(): Boolean = phase.isFinite() && beltSpeed.isFinite() && planeX.isFinite() &&
        restPitch.isFinite() && thickness.isFinite() && seatAlong.isFinite() &&
        seatNormal.isFinite() && seatAngle.isFinite() && visibleCount >= 0 && wheels.all { it.finite() } &&
        travelM.isFinite() && widthM.isFinite() && widthM >= 0.0 && segments.all { it.finite() } && beltY.size == beltZ.size &&
        beltY.all(Double::isFinite) && beltZ.all(Double::isFinite) && (animated == null || animated.finite())
}

@Serializable
data class TrackedRenderState(
    val frame: Long = 0L,
    val originX: Double = 0.0,
    val originY: Double = 0.0,
    val originZ: Double = 0.0,
    val renderScale: Double = 1.0,
    val left: TrackedSideRenderState = TrackedSideRenderState(),
    val right: TrackedSideRenderState = TrackedSideRenderState(),
    val update: Long = 0L,
    val simulationSeconds: Double = 0.0,
    /** Changes when the assembly is reset, even if the chassis stays in place. */
    val revision: Long = 0L,
    /** Hull/articulation edges captured atomically with this pose, only for debug subscribers. */
    val collision: TrackedCollisionDebug.Snapshot? = null,
) {
    fun finite(): Boolean = listOf(originX, originY, originZ, renderScale).all(Double::isFinite) &&
        renderScale > 0.0 && simulationSeconds.isFinite() && left.finite() && right.finite() &&
        (collision == null || collision.finite() && collision.update == update)

    fun side(side: TrackedSide): TrackedSideRenderState = when (side) {
        TrackedSide.LEFT -> left
        TrackedSide.RIGHT -> right
    }

    fun interpolate(target: TrackedRenderState, alpha: Float): TrackedRenderState {
        if (revision != target.revision) return target
        val t = alpha.toDouble().coerceIn(0.0, 1.0)
        return copy(
            frame = target.frame,
            update = target.update,
            simulationSeconds = lerp(simulationSeconds, target.simulationSeconds, t),
            originX = lerp(originX, target.originX, t),
            originY = lerp(originY, target.originY, t),
            originZ = lerp(originZ, target.originZ, t),
            renderScale = target.renderScale,
            left = left.interpolate(target.left, t),
            right = right.interpolate(target.right, t),
            collision = when {
                collision == null -> target.collision
                target.collision == null -> null
                else -> collision.interpolate(target.collision, t)
            },
        )
    }

    /** Compatibility projection for renderers that still read per-wheel travel. */
    fun wheelStates(): List<WheelRenderState> = listOf(TrackedSide.LEFT to left, TrackedSide.RIGHT to right)
        .flatMap { (side, state) ->
            val wheelSide = if (side == TrackedSide.LEFT) WheelSide.LEFT else WheelSide.RIGHT
            state.wheels.map { wheel ->
                WheelRenderState(
                    index = wheel.index,
                    side = wheelSide,
                    suspensionTravel = wheel.suspension.toFloat(),
                    spin = (-wheel.spin).toFloat(),
                )
            }
        }

    private fun TrackedSideRenderState.interpolate(target: TrackedSideRenderState, alpha: Double): TrackedSideRenderState {
        if (target.wheels.size != wheels.size || target.visibleCount != visibleCount) return target
        if (segments.map { it.id } != target.segments.map { it.id }) return target
        val previous = wheels.associateBy { it.index }
        val materialTravel = lerp(travelM, target.travelM, alpha)
        val hasAnimated = animated != null && target.animated != null
        val unwrapTravel = (segments.isNotEmpty() || hasAnimated) && restPitch > 1e-6 && visibleCount > 0
        return target.copy(
            phase = if (unwrapTravel) {
                val value = phase + (materialTravel - travelM) / restPitch
                ((value % visibleCount) + visibleCount) % visibleCount
            } else wrapLerp(phase, target.phase, alpha, target.visibleCount.toDouble()),
            beltSpeed = lerp(beltSpeed, target.beltSpeed, alpha),
            planeX = lerp(planeX, target.planeX, alpha),
            travelM = materialTravel,
            segments = segments.zip(target.segments) { old, next -> old.interpolate(next, alpha) },
            beltY = if (beltY.size == target.beltY.size) beltY.indices.map { lerp(beltY[it], target.beltY[it], alpha) } else target.beltY,
            beltZ = if (beltZ.size == target.beltZ.size) beltZ.indices.map { lerp(beltZ[it], target.beltZ[it], alpha) } else target.beltZ,
            animated = if (hasAnimated) animated!!.interpolate(target.animated!!, alpha) else target.animated,
            wheels = target.wheels.map { next ->
                val old = previous[next.index] ?: return@map next
                val rotation = Quaterniond(old.qx, old.qy, old.qz, old.qw)
                    .slerp(Quaterniond(next.qx, next.qy, next.qz, next.qw), alpha)
                next.copy(
                    x = lerp(old.x, next.x, alpha),
                    y = lerp(old.y, next.y, alpha),
                    z = lerp(old.z, next.z, alpha),
                    qx = rotation.x, qy = rotation.y, qz = rotation.z, qw = rotation.w,
                    suspension = lerp(old.suspension, next.suspension, alpha),
                    tension = lerp(old.tension, next.tension, alpha),
                    spin = if ((hasAnimated || (segments.isNotEmpty() && !segments.first().id.startsWith("material_"))) && next.radius > 1e-6)
                        old.spin - (materialTravel - travelM) / next.radius
                    else wrapLerp(old.spin, next.spin, alpha, Math.PI * 2.0),
                )
            },
        )
    }

    private fun lerp(from: Double, to: Double, alpha: Double): Double = from + (to - from) * alpha

    private fun wrapLerp(from: Double, to: Double, alpha: Double, cycle: Double): Double {
        if (cycle <= 1.0e-6) return to
        var delta = (to - from) % cycle
        if (delta > cycle * 0.5) delta -= cycle
        if (delta < -cycle * 0.5) delta += cycle
        var value = from + delta * alpha
        value %= cycle
        if (value < 0.0) value += cycle
        return if (abs(value - cycle) < 1.0e-5) 0.0 else value
    }
}
