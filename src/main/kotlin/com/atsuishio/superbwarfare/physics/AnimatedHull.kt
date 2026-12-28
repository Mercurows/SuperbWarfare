package com.atsuishio.superbwarfare.physics

import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity
import com.atsuishio.superbwarfare.entity.vehicle.model.VehicleSkeleton
import com.jme3.bullet.collision.shapes.CompoundCollisionShape
import com.jme3.bullet.objects.PhysicsRigidBody
import com.jme3.math.Quaternion
import com.jme3.math.Transform
import com.jme3.math.Vector3f
import org.joml.Quaterniond
import org.joml.Vector3d
import kotlin.math.abs

/** Moving collision children. Any authored mass is accounted for once in the hull's bind pose. */
internal class AnimatedHull private constructor(
    private val sources: List<Source>,
    private val center: Vector3d,
) {
    private data class Source(val bone: String, val index: Int, val box: NativeHullBox)

    val bindBoxes = sources.map { it.box }
    private var published = bindBoxes
    private lateinit var compound: CompoundCollisionShape
    private lateinit var children: List<com.jme3.bullet.collision.shapes.CollisionShape>

    private fun sample(entity: VehicleEntity): List<NativeHullBox> {
        val poses = sources.map { it.bone }.distinct().associateWith(entity.boneRuntime::collisionCubes)
        return sources.mapIndexed { i, source ->
            val cube = poses[source.bone]?.getOrNull(source.index)
            if (cube == null) published[i] else posedBox(cube) ?: published[i]
        }
    }

    fun initialPlan(entity: VehicleEntity, plan: NativeHullPlan): NativeHullPlan {
        published = sample(entity)
        // Keep the fixed mass boxes, COM and joint coordinates unchanged.
        return plan.copy(boxes = plan.boxes + published)
    }

    fun bind(body: PhysicsRigidBody) {
        compound = body.collisionShape as CompoundCollisionShape
        children = compound.listChildren().takeLast(sources.size).map { it.shape }
    }

    fun update(entity: VehicleEntity, body: VehicleBody) {
        val next = sample(entity)
        val changed = next.indices.filter { i ->
            val old = published[i]
            old.center.distanceSquared(next[i].center) > 1e-12 ||
                abs(old.rotation.dot(next[i].rotation)) < 1.0 - 1e-12
        }
        if (changed.isEmpty()) return
        // Submit even for sleeping hulls. A deploying support may be the only reason to wake up.
        if (body.submitPhysicsChecked("animated hull") { _, _ ->
                for (i in changed) compound.setChildTransform(children[i], localTransform(next[i], center))
                body.wakeAllBodiesOnPhysicsThread()
            }) published = next
    }

    companion object {
        fun create(entity: VehicleEntity, plan: NativeHullPlan): AnimatedHull? {
            val data = entity.computed()
            if (data.syncedBones.isEmpty() && entity.movingHullBones.isEmpty()) return null
            val runtime = entity.boneRuntime
            val allowed = runtime.allowedSyncedBones()
            val sources = buildList {
                for (info in data.obb) {
                    val bone = info.bone ?: continue
                    val moving = entity.movingHullBones.isNotEmpty() && runtime.isBoneUnder(bone, entity.movingHullBones)
                    if (!moving && (info.mass != 0.0 || !runtime.isBoneUnder(bone, allowed))) continue
                    runtime.bindCubes(bone)?.forEachIndexed { index, cube ->
                        posedBox(cube)?.let { add(Source(bone, index, it)) }
                    }
                }
            }
            return if (sources.isEmpty()) null else AnimatedHull(sources, plan.massCenter)
        }

        internal fun posedBox(cube: VehicleSkeleton.BindCube): NativeHullBox? {
            val h = cube.halfExtents
            if (!h.isFinite || minOf(h.x, h.y, h.z) <= 0.001 || !cube.center.isFinite ||
                !cube.rotation.isFinite || cube.rotation.lengthSquared() <= 1e-12) return null
            return NativeHullBox(Vector3d(cube.center), Vector3d(h), Quaterniond(cube.rotation).normalize())
        }

        internal fun localTransform(box: NativeHullBox, center: Vector3d): Transform {
            val p = box.center.sub(center, Vector3d())
            val q = box.rotation
            return Transform(Vector3f(p.x.toFloat(), p.y.toFloat(), p.z.toFloat()),
                Quaternion(q.x.toFloat(), q.y.toFloat(), q.z.toFloat(), q.w.toFloat()))
        }
    }
}
