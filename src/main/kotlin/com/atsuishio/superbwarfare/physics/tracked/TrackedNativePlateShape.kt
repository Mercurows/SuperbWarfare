package com.atsuishio.superbwarfare.physics.tracked

import cn.solarmoon.spark_core.physics.constraint.NativeConstraintRows
import com.jme3.bullet.collision.shapes.CollisionShape
import com.jme3.bullet.collision.shapes.EmptyShape
import com.jme3.bullet.collision.shapes.HullCollisionShape
import com.jme3.math.Vector3f
import kotlin.math.abs

/** One convex intersection of the material section and its three endpoint cuts. */
internal object TrackedNativePlateShape {
    const val MARGIN = .0001f
    fun create(length: Float, startSlope: Float, startWidth: Float, endSlope: Float, endWidth: Float,
               capNormal: Vector3f?, capOffset: Float, halfWidth: Float, halfThickness: Float): CollisionShape {
        if (length == 0f) return EmptyShape(false)
        require(length > 0f && length.isFinite() && halfWidth > 0f && halfThickness > 0f)
        val normals = arrayListOf(Vector3f.UNIT_X, Vector3f.UNIT_X.negate(), Vector3f.UNIT_Y, Vector3f.UNIT_Y.negate(),
            Vector3f(-startWidth, -startSlope, -1f), Vector3f(endWidth, endSlope, 1f))
        val offsets = arrayListOf(halfWidth, halfWidth, halfThickness, halfThickness, length / 2, length / 2)
        if (capNormal != null) { normals += capNormal; offsets += capOffset }
        val points = arrayListOf<Vector3f>()
        for (i in normals.indices) for (j in i + 1 until normals.size) for (k in j + 1 until normals.size) {
            val a = normals[i]; val b = normals[j]; val c = normals[k]
            val determinant = a.dot(b.cross(c))
            if (abs(determinant) < 1e-7f) continue
            val p = b.cross(c).mult(offsets[i]).addLocal(c.cross(a).mult(offsets[j]))
                .addLocal(a.cross(b).mult(offsets[k])).divideLocal(determinant)
            if (normals.indices.all { normals[it].dot(p) - offsets[it] <= 1e-6f } &&
                points.none { it.subtract(p).lengthSquared() < 1e-12f }) points += p
        }
        require(points.size >= 4) { "Endpoint cuts have no finite collision volume" }
        val shape = HullCollisionShape(points)
        val vertices = FloatArray(points.size * 3) { points[it / 3][it % 3] }
        NativeConstraintRows.preserveClippedHullVertices(shape, vertices)
        shape.margin = MARGIN
        return shape
    }
}
