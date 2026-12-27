package com.atsuishio.superbwarfare.physics.ground

import com.atsuishio.superbwarfare.physics.terrain.SmoothTerrainContact
import com.jme3.bullet.objects.PhysicsRigidBody
import com.simsilica.mathd.Vec3d
import kotlinx.serialization.Serializable
import org.joml.Vector3d
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

@Serializable
enum class WheelDrive {
    All, Front, Rear;

    fun drives(front: Boolean, driven: Boolean? = null) = driven ?: when (this) {
        All -> true
        Front -> front
        Rear -> !front
    }
}

/** One pass over the previous solve. Unloaded tyres cannot take traction from loaded ones. */
internal class GroundContactBudget(count: Int, private val weightN: Double, private val friction: Float) {
    private val grip = DoubleArray(count)
    private val loads = DoubleArray(count)
    private val motor = BooleanArray(count)
    private val scratch = Vec3d()
    private var loadN = 0.0
    private var weightedSlope = 0.0
    private var totalGrip = 0.0
    private var drivenCount = 0
    private var groundedCount = 0
    val support get() = (loadN / weightN).coerceIn(0.0, 1.0)
    val slopeSin get() = if (loadN > 0.0) (weightedSlope / loadN).coerceIn(-1.0, 1.0) else 0.0
    val groundedFraction get() = groundedCount.toDouble() / drivenCount.coerceAtLeast(1)
    // Allow limited free spin when airborne, never redistribute unloaded torque to the hull.
    val gripLimitN get() = if (loadN <= 0.0 && drivenCount > 0) weightN * 0.025 else totalGrip

    fun clear() {
        loadN = 0.0
        weightedSlope = 0.0
        totalGrip = 0.0
        drivenCount = 0
        groundedCount = 0
    }

    fun sample(
        i: Int, body: PhysicsRigidBody, contact: SmoothTerrainContact, driven: Boolean,
        staticLoadN: Double, suspension: ResolvedCornerSuspension?, travelM: Float, radiusM: Float,
        forward: Vector3d, axle: Vector3d, floatSupport: Double,
    ) {
        if (!contact.grounded && !body.isColliding) return record(i, driven, 0.0, 0.0, 0.0, 0.0)
        // Spring compression already reflects flotation. Only rigid stations need a buoyancy estimate.
        val normalLoad = if (suspension == null || suspension.rigid) {
            staticLoadN * (1.0 - floatSupport).coerceIn(0.0, 1.0)
        } else {
            ((travelM - suspension.restPositionM) * suspension.stiffnessNPerM).coerceIn(0.0, suspension.maxForceN)
        }
        val slope = if (contact.grounded) {
            -(contact.lastGroundNormalX * forward.x + contact.lastGroundNormalZ * forward.z) /
                hypot(forward.x, forward.z).coerceAtLeast(1e-6)
        } else forward.y
        // The hub velocity includes yaw: turning and counter-rotating tracks must not appear to slip.
        val v = body.getLinearVelocityDp(scratch)
        val road = v.x * forward.x + v.y * forward.y + v.z * forward.z
        val w = body.getAngularVelocityDp(scratch)
        val tread = (w.x * axle.x + w.y * axle.y + w.z * axle.z) * radiusM
        record(i, driven, normalLoad, slope, road, tread)
    }

    fun record(i: Int, driven: Boolean, load: Double, slope: Double, road: Double, tread: Double) {
        motor[i] = driven
        loads[i] = load
        loadN += load
        weightedSlope += slope * load
        if (driven) drivenCount++
        if (driven && load > 0.0) groundedCount++
        val slip = (abs(tread) - abs(road)) / max(abs(road), 2.0)
        val traction = 1.0 / (1.0 + 2.0 * (slip - 0.2).coerceAtLeast(0.0))
        grip[i] = if (driven) load * friction * traction else 0.0
        totalGrip += grip[i]
    }

    fun driveN(i: Int, forceN: Double): Double = when {
        !motor[i] -> 0.0
        totalGrip > 0.0 -> min(forceN / totalGrip, 1.0) * grip[i]
        loadN <= 0.0 && drivenCount > 0 -> min(forceN, gripLimitN) / drivenCount
        else -> 0.0
    }

    fun brakeN(i: Int, forceN: Double): Double = if (loadN > 0.0) {
        min(forceN / loadN, friction.toDouble()) * loads[i]
    } else forceN / loads.size
}
