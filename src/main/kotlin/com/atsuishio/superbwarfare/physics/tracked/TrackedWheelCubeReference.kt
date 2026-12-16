package com.atsuishio.superbwarfare.physics.tracked

import net.minecraft.world.phys.Vec3
import org.joml.Vector3d
import java.util.Collections
import kotlin.math.hypot

/** Authored reference geometry, not a solved tangent or a wheel-spin attachment. */
class TrackedWheelCubeReference(
    val bone: String,
    ancestry: List<String>,
    val wheelPivot: Vec3,
    val center: Vec3,
    corners: List<Vec3>,
) {
    val ancestry: List<String> = Collections.unmodifiableList(ArrayList(ancestry))
    val corners: List<Vec3> = Collections.unmodifiableList(ArrayList(corners))
    val offsetFromPivot: Vec3 get() = center.subtract(wheelPivot)
    val min: Vec3 get() = Vec3(corners.minOf { it.x }, corners.minOf { it.y }, corners.minOf { it.z })
    val max: Vec3 get() = Vec3(corners.maxOf { it.x }, corners.maxOf { it.y }, corners.maxOf { it.z })

    /** Diagnostic only: no projection to the belt plane or radial snapping. */
    fun centerLineRadialError(radius: Double, thickness: Double): Double {
        require(radius.isFinite() && radius > 0.0 && thickness.isFinite() && thickness > 0.0)
        val offset = offsetFromPivot
        return hypot(offset.y, offset.z) - radius - thickness * 0.5
    }
}

/** Explicit selection by configured wheel group; Bedrock exports no cube names. */
object TrackedWheelCubeReferences {
    fun read(
        geometry: BedrockModelGeometry,
        wheelBones: List<String>,
        renderScale: Double,
        chassisOrigin: Vec3 = Vec3.ZERO,
    ): List<TrackedWheelCubeReference> {
        require(renderScale.isFinite() && renderScale > 0.0) { "reference render scale must be positive and finite" }
        require(listOf(chassisOrigin.x, chassisOrigin.y, chassisOrigin.z).all(Double::isFinite))
        require(wheelBones.distinct().size == wheelBones.size) { "duplicate wheel reference group" }
        fun physical(point: Vector3d): Vec3 {
            val p = geometry.toPhysicsLocal(point, renderScale)
            return Vec3(p.x, p.y, p.z).subtract(chassisOrigin)
        }
        return wheelBones.map { name ->
            val bone = geometry.bones[name] ?: throw TrackedGeometryException("missing wheel reference group $name")
            if (bone.cubes.size != 1) throw TrackedGeometryException(
                "$name needs exactly one direct reference cube, found ${bone.cubes.size}; descendants are wheel meshes",
            )
            val cube = bone.cubes.single()
            if (listOf(cube.size.x, cube.size.y, cube.size.z).any { it <= 0.0 } ||
                listOf(cube.size.x, cube.size.y, cube.size.z).any { it + 2.0 * cube.inflate <= 0.0 }
            ) throw TrackedGeometryException("$name has a degenerate reference cube")
            val ancestry = ArrayList<String>()
            var current: BedrockModelGeometry.Bone? = bone
            while (current != null) {
                ancestry += current.name
                current = current.parent?.let { geometry.bones.getValue(it) }
            }
            val center = geometry.localTransform(name).transformPosition(geometry.localCubeCentre(cube), Vector3d())
            TrackedWheelCubeReference(
                name, ancestry.asReversed().toList(), physical(geometry.worldPivot(name)), physical(center),
                geometry.ownCorners(name).map(::physical),
            )
        }
    }
}
