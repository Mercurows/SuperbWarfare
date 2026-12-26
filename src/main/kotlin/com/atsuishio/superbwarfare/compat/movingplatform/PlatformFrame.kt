package com.atsuishio.superbwarfare.compat.movingplatform

import com.atsuishio.superbwarfare.physics.DeckMotion
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.Vec3
import org.joml.Quaterniond
import org.joml.Quaterniondc
import org.joml.Vector3d
import kotlin.math.abs

data class PlatformKey(val dimension: String, val id: Long, val generation: Long)
data class Region(val key: PlatformKey, val x: Int, val y: Int, val z: Int) {
    val center = Vec3(x * 16.0 + 8, y * 16.0 + 8, z * 16.0 + 8)
}
data class CollisionSection(val region: Region, val revision: Long, val boxes: List<AABB>)

class Rotation(q: Quaterniondc) {
    private val value = Quaterniond(q).normalize()
    fun copy() = Quaterniond(value)
    fun rotate(v: Vec3): Vec3 = value.transform(Vector3d(v.x, v.y, v.z)).mc()
    fun inverse(v: Vec3): Vec3 = value.transformInverse(Vector3d(v.x, v.y, v.z)).mc()
    fun dot(other: Rotation) = abs(value.dot(other.value))
    fun blend(other: Rotation, t: Double) = Rotation(copy().slerp(other.value, t))
    fun advance(w: Vec3, dt: Double) = Rotation(copy().integrate(dt, w.x, w.y, w.z))
}

private fun Vector3d.mc() = Vec3(x, y, z)

/** Immutable, in blocks and simulation seconds. Velocity is measured at worldPivot. */
data class PlatformFrame @JvmOverloads constructor(
    val key: PlatformKey, val sequence: Long, val seconds: Double, val paused: Boolean,
    val localPivot: Vec3, val worldPivot: Vec3, val rotation: Rotation,
    val velocity: Vec3, val omega: Vec3, val revision: Long, val scale: Double = 1.0,
) {
    val motion = DeckMotion(worldPivot, velocity, omega)
    fun world(local: Vec3) = worldPivot.add(rotation.rotate(local.subtract(localPivot)))
    fun local(world: Vec3) = localPivot.add(rotation.inverse(world.subtract(worldPivot)))

    fun continuousFrom(old: PlatformFrame): Boolean {
        if (paused || old.paused) return paused && old.paused && key == old.key &&
            worldPivot == old.worldPivot && localPivot == old.localPivot && rotation.dot(old.rotation) > 1 - 1e-12
        val dt = seconds - old.seconds
        return key == old.key && dt in 0.000001..0.15 && rotation.dot(old.rotation) > 0.85 &&
            old.world(localPivot).add(old.motion.velocityAt(old.world(localPivot)).scale(dt))
                .distanceToSqr(worldPivot) < 16.0
    }

    fun sample(previous: PlatformFrame?, elapsed: Double): PlatformFrame {
        if (paused) return copy(velocity = Vec3.ZERO, omega = Vec3.ZERO)
        val period = if (previous == null) 0.05 else seconds - previous.seconds
        if (previous != null && elapsed < period) {
            val t = (elapsed / period).coerceIn(0.0, 1.0)
            val start = previous.world(localPivot)
            return copy(worldPivot = start.lerp(worldPivot, t), rotation = previous.rotation.blend(rotation, t),
                velocity = previous.motion.velocityAt(start).lerp(velocity, t), omega = previous.omega.lerp(omega, t))
        }
        val age = (elapsed - period).coerceAtLeast(0.0)
        if (age > period) return copy(worldPivot = worldPivot.add(velocity.scale(period)),
            rotation = rotation.advance(omega, period), velocity = Vec3.ZERO, omega = Vec3.ZERO)
        return copy(worldPivot = worldPivot.add(velocity.scale(age)), rotation = rotation.advance(omega, age))
    }
}

data class PlatformSnapshot(
    val frames: Map<PlatformKey, PlatformFrame>, val sections: List<CollisionSection>,
    val complete: Boolean, val tick: Long,
)

interface PlatformSource {
    fun collect(sequence: Long, sweeps: Collection<AABB>): PlatformSnapshot
    fun dirty(pos: net.minecraft.core.BlockPos)
}
