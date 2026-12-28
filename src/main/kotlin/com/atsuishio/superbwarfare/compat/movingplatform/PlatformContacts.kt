package com.atsuishio.superbwarfare.compat.movingplatform

import cn.solarmoon.spark_core.physics.body.owner
import cn.solarmoon.spark_core.physics.terrain.PhysicsChunkSection
import com.atsuishio.superbwarfare.physics.wheeled.ContactSum
import com.jme3.bullet.collision.ManifoldPoints
import com.jme3.bullet.collision.PersistentManifolds
import com.jme3.bullet.collision.PhysicsCollisionObject
import com.jme3.bullet.objects.PhysicsRigidBody
import com.jme3.math.Vector3f
import com.simsilica.mathd.Vec3d
import net.minecraft.world.phys.Vec3

internal data class SupportSample(
    val station: Int, val surface: PlatformKey?, val point: Vec3, val normal: Vec3,
    val weight: Double, val velocity: Vec3, val omega: Vec3,
)

/** Reused per registered body. Read after solve for telemetry and on the following pre-step for control. */
internal class BodySupport(val assembly: PlatformAssembly, val body: PhysicsRigidBody, val station: Int) {
    val sum = ContactSum()
    var platformContact = false
    var surface: PlatformFrame? = null
    private var strongest = 0.0
    private var previous: PlatformFrame? = null
    private val position = Vec3d()
    val supported get() = sum.impulseNs > 0.0

    fun clear() {
        previous = surface
        surface = null
        strongest = 0.0
        platformContact = false
        sum.clear()
    }

    fun add(sample: SupportSample, frame: PlatformFrame?) {
        sum.add(sample.normal, sample.weight, sample.point, frame?.motion)
        assembly.total.add(sample.normal, sample.weight, sample.point, frame?.motion)
        val score = if (previous?.key == sample.surface) sample.weight * 1.15 else sample.weight
        if (score > strongest) {
            strongest = score
            surface = frame
        }
    }

    fun velocity(at: PhysicsRigidBody = body): Vec3 {
        val contacts = if (station == 0) assembly.total else sum
        if (contacts.deckImpulseNs <= 0.0) return Vec3.ZERO
        val p = at.getPhysicsLocationDp(position)
        return contacts.weightedVelocity(Vec3(p.x, p.y, p.z)).scale(1.0 / contacts.impulseNs)
    }

    fun angular(): Vec3 {
        val contacts = if (station == 0) assembly.total else sum
        if (contacts.deckImpulseNs <= 0.0) return Vec3.ZERO
        return contacts.omegaSum.scale(1.0 / contacts.impulseNs)
    }

    /** Map the previous hub through the two actual deck poses, without integrating tyre spin. */
    fun transport(point: Vec3): Vec3? {
        val before = previous ?: return null
        val after = surface ?: return null
        if (before.key != after.key) return null
        return after.world(before.local(point))
    }

    val changedSurface get() = surface?.key != previous?.key
    val onDeck get() = surface != null
}

internal class PlatformAssembly(
    val session: com.atsuishio.superbwarfare.physics.VehicleBody,
    val radius: Double,
    bodies: List<PhysicsRigidBody>,
) {
    val parts = bodies.mapIndexed { i, body -> BodySupport(this, body, i) }
    var driveDirection = Vec3.ZERO
    val total = ContactSum()
    fun clear() {
        total.clear()
        for (part in parts) part.clear()
    }
    fun wake() {
        for (part in parts) if (!part.body.isActive) part.body.activate(true)
    }
}

internal class ContactReader(private val reactions: PlatformReactions) {
    private val normal = Vector3f()
    private val lateral = Vector3f()
    private val point = Vec3d()

    fun read(manifold: Long, part: BodySupport, other: PhysicsCollisionObject, isA: Boolean) {
        val deck = other as? DeckBody
        if (deck == null && other.owner !is PhysicsChunkSection) return
        val frame = deck?.pose
        for (i in 0 until PersistentManifolds.countPoints(manifold)) {
            val id = PersistentManifolds.getPointId(manifold, i)
            if (ManifoldPoints.getDistance1(id) > 0.01f) continue
            if (deck != null) part.platformContact = true
            ManifoldPoints.getNormalWorldOnB(id, normal)
            val sign = if (isA) 1.0 else -1.0
            if (frame == null && normal.y * sign < 0.5) continue
            val impulse = ManifoldPoints.getAppliedImpulse(id).toDouble()
            if (!impulse.isFinite() || impulse <= 0.0) continue
            if (isA) ManifoldPoints.getPositionWorldOnBDp(id, point)
            else ManifoldPoints.getPositionWorldOnADp(id, point)
            val p = Vec3(point.x, point.y, point.z)
            val n = Vec3(normal.x * sign, normal.y * sign, normal.z * sign)
            // Bullet reports impulses on A. Include side/ceiling hits before filtering support.
            if (frame != null) {
                var vehicleImpulse = n.scale(impulse)
                val first = ManifoldPoints.getAppliedImpulseLateral1(id)
                if (first != 0f && first.isFinite()) {
                    ManifoldPoints.getLateralFrictionDir1(id, lateral)
                    vehicleImpulse = vehicleImpulse.addFriction(sign * first)
                }
                val second = ManifoldPoints.getAppliedImpulseLateral2(id)
                if (second != 0f && second.isFinite()) {
                    ManifoldPoints.getLateralFrictionDir2(id, lateral)
                    vehicleImpulse = vehicleImpulse.addFriction(sign * second)
                }
                reactions.add(frame.key, p.subtract(frame.worldPivot), vehicleImpulse)
            }
            if (n.y < 0.5) continue
            part.add(SupportSample(part.station, frame?.key, p, n, impulse,
                frame?.motion?.velocityAt(p) ?: Vec3.ZERO, frame?.omega ?: Vec3.ZERO), frame)
        }
    }

    private fun Vec3.addFriction(amount: Double) =
        add(lateral.x * amount, lateral.y * amount, lateral.z * amount)
}
