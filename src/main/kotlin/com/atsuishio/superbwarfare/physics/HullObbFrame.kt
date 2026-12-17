package com.atsuishio.superbwarfare.physics

import net.minecraft.world.phys.Vec3
import org.joml.Matrix4d
import org.joml.Quaterniond
import org.joml.Quaternionf
import org.joml.Vector3d
import kotlin.math.abs

/** One game-thread OBB update. Scratch vectors never escape into the physics snapshot. */
internal class HullObbFrame(worldFromBody: Matrix4d, private val origin: Vec3) {
    private val inverse = worldFromBody.getUnnormalizedRotation(Quaterniond()).normalize().conjugate()
    private val translation = worldFromBody.getTranslation(Vector3d())
    private val local = Vector3d()
    private val rotation = Quaterniond()

    fun sample(center: Vector3d, half: Vector3d, worldRotation: Quaterniond,
               previous: CollisionPart, heightFraction: Double): CollisionPart {
        if (!half.isFinite || !center.isFinite || !worldRotation.isFinite) return previous
        val y = half.y * heightFraction
        if (minOf(half.x, y, half.z) <= .001) return previous.disabled()
        inverse.transform(local.set(center).sub(translation))
        local.sub(origin.x, origin.y, origin.z)
        local.y += half.y - y
        rotation.set(inverse).mul(worldRotation).normalize()
        if (!local.isFinite || !rotation.isFinite) return previous

        // Ignore roundoff from the world-space round trip, including equivalent q / -q.
        val q = previous.rotation
        if (rotation.x * q.x + rotation.y * q.y + rotation.z * q.z + rotation.w * q.w < 0) {
            rotation.set(-rotation.x, -rotation.y, -rotation.z, -rotation.w)
        }
        val h = previous.half
        val sameSize = abs(half.x - h.x) < 1e-7 && abs(y - h.y) < 1e-7 && abs(half.z - h.z) < 1e-7
        val p = previous.center
        if (sameSize && local.distanceSquared(p.x, p.y, p.z) < 1e-10 &&
            abs(rotation.x - q.x) < 1e-6 && abs(rotation.y - q.y) < 1e-6 &&
            abs(rotation.z - q.z) < 1e-6 && abs(rotation.w - q.w) < 1e-6) return previous
        return CollisionPart(if (sameSize) h else Vec3(half.x, y, half.z),
            Vec3(local.x, local.y, local.z), Quaternionf(rotation))
    }
}
