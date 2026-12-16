package com.atsuishio.superbwarfare.physics.tracked

import com.jme3.bullet.collision.shapes.CompoundCollisionShape
import com.jme3.bullet.collision.shapes.EmptyShape
import com.jme3.bullet.collision.shapes.HullCollisionShape
import com.jme3.bullet.objects.PhysicsRigidBody
import com.jme3.math.Vector3f

/** Frozen native hulls, independent of target/render geometry. Two-way samples
 * include vertices, edges, faces and interiors; this is not an exact Hausdorff proof. */
internal class TrackedInstalledBoundary(bodies: List<PhysicsRigidBody>) {
    private data class Face(val a: Vector3f, val b: Vector3f, val c: Vector3f, val normal: Vector3f)
    private class Hull(val vertices: List<Vector3f>, val margin: Float) {
        val faces = buildList {
            for (a in vertices.indices) for (b in a + 1 until vertices.size) for (c in b + 1 until vertices.size) {
                val p = vertices[a]; val q = vertices[b]; val r = vertices[c]
                val n = q.subtract(p).cross(r.subtract(p))
                if (n.lengthSquared() < 1e-16f) continue
                n.divideLocal(n.length())
                val distances = vertices.map { n.dot(it.subtract(p)) }
                if (distances.min() < -1e-6f && distances.max() > 1e-6f) continue
                if (distances.max() > 1e-6f) n.negateLocal()
                add(Face(p, q, r, n))
            }
        }
        fun samples(): List<Vector3f> = buildList {
            addAll(vertices)
            for (a in vertices) for (b in vertices) add(a.add(b).mult(.5f))
            for (f in faces) add(f.a.add(f.b).addLocal(f.c).divideLocal(3f))
            add(vertices.fold(Vector3f()) { sum, p -> sum.addLocal(p) }.divideLocal(vertices.size.toFloat()))
        }
        fun distance(p: Vector3f): Float {
            if (faces.all { it.normal.dot(p.subtract(it.a)) <= 1e-7f }) return 0f
            return (faces.minOf { triangleDistance(p, it) } - margin).coerceAtLeast(0f)
        }
    }
    private val hulls = bodies.flatMap { body ->
        val frame = body.getPhysicsRotation(null).toRotationMatrix()
        val origin = body.getPhysicsLocation(null)
        (body.collisionShape as CompoundCollisionShape).listChildren().mapNotNull { child ->
            if (child.shape is EmptyShape) return@mapNotNull null
            val shape = child.shape as HullCollisionShape
            val rotation = child.copyRotationMatrix(null)
            val offset = child.copyOffset(null)
            val vertices = shape.copyHullVertices()
            Hull(vertices.indices.step(3).map { i ->
                origin.add(frame.mult(offset.add(rotation.mult(Vector3f(vertices[i], vertices[i + 1], vertices[i + 2]), Vector3f())), Vector3f()))
            }, shape.margin)
        }
    }

    fun distanceTo(other: TrackedInstalledBoundary): Float = maxOf(directed(other), other.directed(this))
    private fun directed(other: TrackedInstalledBoundary): Float = hulls.maxOfOrNull { hull ->
        hull.samples().maxOf { p -> other.hulls.minOfOrNull { it.distance(p) } ?: Float.POSITIVE_INFINITY }
    } ?: 0f

    companion object {
        private fun triangleDistance(p: Vector3f, f: Face): Float {
            val ab = f.b.subtract(f.a); val ac = f.c.subtract(f.a); val ap = p.subtract(f.a)
            val d1 = ab.dot(ap); val d2 = ac.dot(ap)
            if (d1 <= 0 && d2 <= 0) return ap.length()
            val bp = p.subtract(f.b); val d3 = ab.dot(bp); val d4 = ac.dot(bp)
            if (d3 >= 0 && d4 <= d3) return bp.length()
            val vc = d1 * d4 - d3 * d2
            if (vc <= 0 && d1 >= 0 && d3 <= 0) return p.distance(f.a.add(ab.mult(d1 / (d1 - d3))))
            val cp = p.subtract(f.c); val d5 = ab.dot(cp); val d6 = ac.dot(cp)
            if (d6 >= 0 && d5 <= d6) return cp.length()
            val vb = d5 * d2 - d1 * d6
            if (vb <= 0 && d2 >= 0 && d6 <= 0) return p.distance(f.a.add(ac.mult(d2 / (d2 - d6))))
            val va = d3 * d6 - d5 * d4
            if (va <= 0 && d4 - d3 >= 0 && d5 - d6 >= 0)
                return p.distance(f.b.add(f.c.subtract(f.b).mult((d4 - d3) / ((d4 - d3) + (d5 - d6)))))
            return p.distance(f.a.add(ab.mult(vb / (va + vb + vc))).addLocal(ac.mult(vc / (va + vb + vc))))
        }
    }
}
