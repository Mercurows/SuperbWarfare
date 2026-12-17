package com.atsuishio.superbwarfare.physics.tracked

import cn.solarmoon.spark_core.physics.articulation.MultiBodyQueries
import com.atsuishio.superbwarfare.physics.CollisionPart
import com.atsuishio.superbwarfare.physics.VehiclePhysicsSpec
import com.jme3.bullet.MultiBody
import com.jme3.math.Quaternion
import com.jme3.math.Vector3f
import kotlinx.serialization.Serializable
import org.joml.Quaternionf
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/**
 * Edges of the collision shapes a tracked vehicle actually has, in the chassis
 * body frame.
 *
 * This is display data. It is built from the physics-thread pose and the
 * compiled shape, then copied out as plain floats. A renderer must not turn
 * it back into a body, and reading it must not wake or move anything.
 *
 * The edges are chassis-local on purpose. The client draws them through the
 * same interpolated vehicle transform as the model, with [Snapshot.originX]..
 * as the body origin in the vehicle data frame, so the wireframe stays on the
 * rendered vehicle instead of lagging or leading it in world space.
 */
object TrackedCollisionDebug {
    const val FLOATS_PER_SEGMENT = 8
    const val CHUNK_SEGMENTS = 800
    const val MAX_SEGMENTS = 4_096
    const val KIND_HULL = 1f
    const val KIND_WHEEL = 2f
    const val KIND_RUN = 3f
    const val KIND_ARTICULATION = 4f

    @Serializable
    class Snapshot(
        val epoch: Long,
        val segments: FloatArray,
        val truncated: Boolean,
        /** Chassis body origin in the vehicle data frame, metres. */
        val originX: Float = 0f,
        val originY: Float = 0f,
        val originZ: Float = 0f,
        /** Same completed Bullet update as the enclosing tracked render state. */
        val update: Long = 0L,
    ) {
        val segmentCount: Int get() = segments.size / FLOATS_PER_SEGMENT

        fun finite(): Boolean = update >= 0 && segments.size % FLOATS_PER_SEGMENT == 0 &&
            segmentCount <= MAX_SEGMENTS && segments.all(Float::isFinite) &&
            listOf(originX, originY, originZ).all(Float::isFinite)

        fun interpolate(target: Snapshot, alpha: Double): Snapshot {
            if (segments.size != target.segments.size || segments.indices.any {
                    it % FLOATS_PER_SEGMENT >= 6 && segments[it] != target.segments[it]
                }) return target
            val t = alpha.coerceIn(0.0, 1.0).toFloat()
            val out = FloatArray(segments.size)
            var cursor = 0
            while (cursor + FLOATS_PER_SEGMENT <= segments.size) {
                val kind = target.segments[cursor + 6]
                var useNearest = false
                if (kind > 3.5f) {
                    // 炮塔/炮管等大半径旋转件：跨大角位移时端点线性插值会产生弦长塌缩畸变，检测并回退最近端避免炮管变扁。
                    val ax0 = segments[cursor]
                    val ay0 = segments[cursor + 1]
                    val az0 = segments[cursor + 2]
                    val bx0 = segments[cursor + 3]
                    val by0 = segments[cursor + 4]
                    val bz0 = segments[cursor + 5]
                    val ax1 = target.segments[cursor]
                    val ay1 = target.segments[cursor + 1]
                    val az1 = target.segments[cursor + 2]
                    val bx1 = target.segments[cursor + 3]
                    val by1 = target.segments[cursor + 4]
                    val bz1 = target.segments[cursor + 5]
                    val l0Sq = (bx0 - ax0) * (bx0 - ax0) + (by0 - ay0) * (by0 - ay0) + (bz0 - az0) * (bz0 - az0)
                    val l1Sq = (bx1 - ax1) * (bx1 - ax1) + (by1 - ay1) * (by1 - ay1) + (bz1 - az1) * (bz1 - az1)
                    if (l0Sq > 0.04f && l1Sq > 0.04f) {
                        val ix0 = ax0 + (ax1 - ax0) * t
                        val iy0 = ay0 + (ay1 - ay0) * t
                        val iz0 = az0 + (az1 - az0) * t
                        val ix1 = bx0 + (bx1 - bx0) * t
                        val iy1 = by0 + (by1 - by0) * t
                        val iz1 = bz0 + (bz1 - bz0) * t
                        val liSq = (ix1 - ix0) * (ix1 - ix0) + (iy1 - iy0) * (iy1 - iy0) + (iz1 - iz0) * (iz1 - iz0)
                        val refSq = (l0Sq + l1Sq) * 0.5f
                        if (liSq < refSq * 0.90f) useNearest = true
                    }
                }
                if (useNearest) {
                    val src = if (t < 0.5f) segments else target.segments
                    for (k in 0 until 6) out[cursor + k] = src[cursor + k]
                } else {
                    for (k in 0 until 6) {
                        out[cursor + k] = segments[cursor + k] + (target.segments[cursor + k] - segments[cursor + k]) * t
                    }
                }
                out[cursor + 6] = target.segments[cursor + 6]
                out[cursor + 7] = target.segments[cursor + 7]
                cursor += FLOATS_PER_SEGMENT
            }
            return Snapshot(
                target.epoch,
                out,
                target.truncated,
                originX + (target.originX - originX) * t,
                originY + (target.originY - originY) * t,
                originZ + (target.originZ - originZ) * t,
                target.update,
            )
        }
    }

    /** Twelve edges of one oriented box. [half] is the local half extents. */
    fun appendBox(
        out: ArrayList<Float>,
        center: Vector3f,
        rotation: Quaternion,
        half: Vector3f,
        kind: Float,
        startShear: Float = 0f,
        endShear: Float = 0f,
    ) {
        if (out.size / FLOATS_PER_SEGMENT >= MAX_SEGMENTS) return
        val corners = Array(8) { index ->
            val x = if (index and 1 == 0) -half.x else half.x
            val y = if (index and 2 == 0) -half.y else half.y
            val z = if (index and 4 == 0) -half.z + y * startShear else half.z + y * endShear
            world(center, rotation, x, y, z)
        }
        val edges = intArrayOf(
            0, 1, 2, 3, 4, 5, 6, 7,
            0, 2, 1, 3, 4, 6, 5, 7,
            0, 4, 1, 5, 2, 6, 3, 7,
        )
        var cursor = 0
        while (cursor + 1 < edges.size) {
            append(out, corners[edges[cursor]], corners[edges[cursor + 1]], kind)
            cursor += 2
        }
    }

    /**
     * Boxes of one multibody link's collision [parts] (link frame), re-expressed in the chassis
     * body frame given by [baseLocation] and [baseRotation]. All poses are world poses.
     */
    internal fun appendLinkBoxes(
        out: ArrayList<Float>,
        linkLocation: Vector3f,
        linkRotation: Quaternion,
        parts: List<CollisionPart>,
        baseLocation: Vector3f,
        baseRotation: Quaternion,
        kind: Float,
    ) {
        val toBase = Quaternion(baseRotation).inverse()
        val toBaseMatrix = toBase.toRotationMatrix()
        val linkMatrix = linkRotation.toRotationMatrix()
        for (part in parts) {
            val partCenter = Vector3f(part.center.x.toFloat(), part.center.y.toFloat(), part.center.z.toFloat())
            val worldCenter = linkMatrix.mult(partCenter, Vector3f()).addLocal(linkLocation)
            val worldRotation = Quaternion(linkRotation)
                .mult(Quaternion(part.rotation.x, part.rotation.y, part.rotation.z, part.rotation.w))
            appendBox(
                out,
                toBaseMatrix.mult(worldCenter.subtract(baseLocation), Vector3f()),
                Quaternion(toBase).mult(worldRotation),
                Vector3f(part.half.x.toFloat(), part.half.y.toFloat(), part.half.z.toFloat()),
                kind,
            )
        }
    }

    /**
     * Wireframe of a cylinder whose axis is local X.
     *
     * That is the wheel shape installed in Bullet: half-width along X, radius
     * in Y and Z. Eight segments are enough to see the cylinder without
     * pretending the display is the contact manifold.
     */
    fun appendCylinder(
        out: ArrayList<Float>,
        center: Vector3f,
        rotation: Quaternion,
        halfWidth: Float,
        radius: Float,
        kind: Float,
        segments: Int = 8,
    ) {
        if (out.size / FLOATS_PER_SEGMENT >= MAX_SEGMENTS) return
        val left = Array(segments) { index ->
            val angle = index * Math.PI.toFloat() * 2f / segments
            world(center, rotation, -halfWidth, cos(angle) * radius, sin(angle) * radius)
        }
        val right = Array(segments) { index ->
            val angle = index * Math.PI.toFloat() * 2f / segments
            world(center, rotation, halfWidth, cos(angle) * radius, sin(angle) * radius)
        }
        for (index in 0 until segments) {
            val next = (index + 1) % segments
            append(out, left[index], left[next], kind)
            append(out, right[index], right[next], kind)
        }
        val stride = (segments / 4).coerceAtLeast(1)
        for (index in 0 until segments step stride) {
            append(out, left[index], right[index], kind)
        }
    }

    /**
     * Wireframe of a multibody wheel/gear cylinder in world pose, re-expressed in the chassis
     * body frame given by [baseLocation] and [baseRotation].
     */
    internal fun appendLinkCylinder(
        out: ArrayList<Float>,
        linkLocation: Vector3f,
        linkRotation: Quaternion,
        halfWidth: Float,
        radius: Float,
        baseLocation: Vector3f,
        baseRotation: Quaternion,
        kind: Float = KIND_WHEEL,
        segments: Int = 12,
    ) {
        val toBase = Quaternion(baseRotation).inverse()
        val toBaseMatrix = toBase.toRotationMatrix()
        val localCenter = toBaseMatrix.mult(linkLocation.subtract(baseLocation), Vector3f())
        val localRotation = Quaternion(toBase).mult(linkRotation)
        appendCylinder(out, localCenter, localRotation, halfWidth, radius, kind, segments)
    }

    /**
     * Captures a chassis-local debug wireframe snapshot for any multibody vehicle runtime
     * (wheeled, air, ship, static/towed turret) from its real Bullet collision shapes:
     * yellow hull OBBs, blue articulated turret/barrel OBBs, plus optional extra shapes
     * (e.g., white wheel/gear cylinders) via [appendExtra].
     */
    internal fun captureTreeSnapshot(
        epoch: Long,
        update: Long,
        vehicle: VehiclePhysicsSpec,
        tree: MultiBody,
        base: MultiBodyQueries.PointState,
        rotation: Quaternionf,
        gunAssembly: GunMountAssembly?,
        appendExtra: ((out: ArrayList<Float>, basePos: Vector3f, baseRot: Quaternion) -> Unit)? = null,
    ): Snapshot {
        val segments = ArrayList<Float>(256)
        val basePos = base.position()
        val basePosF = Vector3f(basePos.x().toFloat(), basePos.y().toFloat(), basePos.z().toFloat())
        val baseRotJme = Quaternion(rotation.x, rotation.y, rotation.z, rotation.w)

        // 1. 车体/机身/船体/底座 OBB（黄色，与 VehicleBody.createHullShape 100% 同源）
        val hullParts = if (vehicle.collisionParts.isNotEmpty()) {
            vehicle.collisionParts
        } else {
            listOf(CollisionPart(vehicle.half, vehicle.settings.centerOfMassOffset.scale(-1.0)))
        }
        for (bind in hullParts) {
            val part = bind.appliedPose ?: bind
            if (part.half.lengthSqr() == 0.0) continue
            appendBox(
                segments,
                Vector3f(part.center.x.toFloat(), part.center.y.toFloat(), part.center.z.toFloat()),
                Quaternion(part.rotation.x, part.rotation.y, part.rotation.z, part.rotation.w),
                Vector3f(part.half.x.toFloat(), part.half.y.toFloat(), part.half.z.toFloat()),
                KIND_HULL,
            )
        }

        // 2. 可动炮塔/炮架/炮管 OBB（蓝色）
        if (gunAssembly != null) {
            for (art in gunAssembly.parts) {
                val collider = tree.getLink(art.link).collider ?: continue
                appendLinkBoxes(
                    segments,
                    collider.getPhysicsLocation(null),
                    collider.getPhysicsRotation(null),
                    art.parts,
                    basePosF,
                    baseRotJme,
                    KIND_ARTICULATION,
                )
            }
        }

        // 3. 车轮/起落架/牵引轮等附加碰撞体（白色）
        appendExtra?.invoke(segments, basePosF, baseRotJme)

        val frameOrigin = vehicle.localCenter.add(0.0, vehicle.pivot, 0.0)
        val truncated = segments.size / FLOATS_PER_SEGMENT >= MAX_SEGMENTS
        return Snapshot(
            epoch = epoch,
            segments = FloatArray(segments.size) { segments[it] },
            truncated = truncated,
            originX = frameOrigin.x.toFloat(),
            originY = frameOrigin.y.toFloat(),
            originZ = frameOrigin.z.toFloat(),
            update = update,
        )
    }

    fun worldHalf(rotation: Quaternion, half: Vector3f): Vector3f {
        val matrix = rotation.toRotationMatrix()
        val ax = matrix.mult(Vector3f(1f, 0f, 0f), Vector3f())
        val ay = matrix.mult(Vector3f(0f, 1f, 0f), Vector3f())
        val az = matrix.mult(Vector3f(0f, 0f, 1f), Vector3f())
        return Vector3f(
            abs(ax.x) * half.x + abs(ay.x) * half.y + abs(az.x) * half.z,
            abs(ax.y) * half.x + abs(ay.y) * half.y + abs(az.y) * half.z,
            abs(ax.z) * half.x + abs(ay.z) * half.y + abs(az.z) * half.z,
        )
    }

    private fun world(center: Vector3f, rotation: Quaternion, x: Float, y: Float, z: Float): Vector3f =
        rotation.toRotationMatrix().mult(Vector3f(x, y, z), Vector3f()).addLocal(center)

    private fun append(out: ArrayList<Float>, a: Vector3f, b: Vector3f, kind: Float) {
        if (out.size / FLOATS_PER_SEGMENT >= MAX_SEGMENTS) return
        if (!a.x.isFinite() || !a.y.isFinite() || !a.z.isFinite()) return
        if (!b.x.isFinite() || !b.y.isFinite() || !b.z.isFinite()) return
        out += a.x
        out += a.y
        out += a.z
        out += b.x
        out += b.y
        out += b.z
        out += kind
        out += 0f
    }
}
