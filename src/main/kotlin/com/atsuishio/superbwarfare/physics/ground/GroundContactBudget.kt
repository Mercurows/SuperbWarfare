package com.atsuishio.superbwarfare.physics.ground

import com.atsuishio.superbwarfare.compat.movingplatform.MovingPlatformCompat
import com.atsuishio.superbwarfare.physics.terrain.SmoothTerrainContact
import com.jme3.bullet.objects.PhysicsRigidBody
import com.jme3.math.Vector3f
import com.simsilica.mathd.Vec3d
import kotlinx.serialization.Serializable
import org.joml.Vector3d
import kotlin.math.*

@Serializable
enum class WheelDrive {
    All, Front, Rear;

    fun drives(front: Boolean, driven: Boolean? = null) = driven ?: when (this) {
        All -> true
        Front -> front
        Rear -> !front
    }
}

/** One continuous belt owns half the vehicle weight, even at a single guide contact. */
internal class TrackGrip(private val sideWeightN: Double, private val roadWheels: Int) {
    var contacts = 0
        private set
    fun clear() { contacts = 0 }
    fun touch() { contacts++ }
    fun loadAt(touching: Boolean) = if (!touching || contacts == 0) 0.0 else sideWeightN / contacts
    // Bullet still limits motor torque by the local normal impulse. Increase only
    // longitudinal friction at sparse contacts, bounded to avoid snagging a step.
    val longitudinalScale get() = if (contacts == 0) 1f else
        (roadWheels.toFloat() / contacts).coerceIn(1f, 3f)
}

/** One pass over the previous solve. Unloaded tyres cannot take traction from loaded ones. */
internal class GroundContactBudget(
    count: Int, private val weightN: Double, private val friction: Float,
    private val trackRoadWheels: Int = 0,
) {
    private val grip = DoubleArray(count)
    private val loads = DoubleArray(count)
    private val motor = BooleanArray(count)
    private val scratch = Vec3d()
    private val assist = GroundStepAssist()
    private val wallClimbAssist = GroundWallClimbAssist()
    private val recovery = GroundRecovery()
    private var supportedMotors = 0
    private var terrainSupport = false
    private var unevenContact = false
    private var loadN = 0.0
    private var weightedSlope = 0.0
    private var totalGrip = 0.0
    private var drivenCount = 0
    private var groundedCount = 0
    private var minRiser = 0.0
    private var maxRiser = 0.0
    private var gripScale = 1.0
    var stepContact = 0.0
        private set
    /** 0..1：车轮与前方墙体/台阶面的接触强度（含斜角法线），供墙边辅助抬头使用。 */
    var wallFacing = 0.0
        private set
    var driveSlope = 0.0
        private set
    val support get() = (loadN / weightN).coerceIn(0.0, 1.0)
    val slopeSin get() = if (loadN > 0.0) (weightedSlope / loadN).coerceIn(-1.0, 1.0) else 0.0
    val groundedFraction get() = groundedCount.toDouble() / drivenCount.coerceAtLeast(1)
    // Allow limited free spin when airborne, never redistribute unloaded torque to the hull.
    val gripLimitN get() = if (loadN <= 0.0 && drivenCount > 0) weightN * 0.025 else totalGrip * gripScale

    fun clear() {
        supportedMotors = 0
        terrainSupport = false
        unevenContact = false
        loadN = 0.0
        weightedSlope = 0.0
        totalGrip = 0.0
        drivenCount = 0
        groundedCount = 0
        minRiser = 0.0
        maxRiser = 0.0
        gripScale = 1.0
        stepContact = 0.0
        wallFacing = 0.0
        driveSlope = 0.0
    }

    private fun observeTerrain(contact: SmoothTerrainContact, forward: Vector3d): Double {
        if (contact.grounded) {
            terrainSupport = true
            // Opposing contact normals can cancel in the load-weighted slope on broken ground.
            if (contact.lastGroundNormalY < 0.98f) unevenContact = true
        }
        val riser = contact.riserAgainst(forward.x, forward.z)
        minRiser = min(minRiser, riser)
        maxRiser = max(maxRiser, riser)
        val facing = contact.pushFaceAgainst(forward.x, forward.z)
        if (facing > wallFacing) wallFacing = facing
        return if (contact.grounded) {
            -(contact.lastGroundNormalX * forward.x + contact.lastGroundNormalZ * forward.z) /
                hypot(forward.x, forward.z).coerceAtLeast(1e-6)
        } else forward.y
    }

    fun sampleTrack(i: Int, contact: SmoothTerrainContact, forward: Vector3d, loadN: Double,
                    supported: Boolean = contact.grounded) {
        if (supported) supportedMotors++
        // Individual roller slip and spring travel do not reduce continuous belt traction.
        record(i, true, loadN, observeTerrain(contact, forward), 0.0, 0.0)
    }

    fun sample(
        i: Int, body: PhysicsRigidBody, contact: SmoothTerrainContact, driven: Boolean,
        staticLoadN: Double, suspension: ResolvedCornerSuspension?, travelM: Float, radiusM: Float,
        forward: Vector3d, axle: Vector3d, floatSupport: Double,
    ) {
        val slope = observeTerrain(contact, forward)
        if (driven && MovingPlatformCompat.grounded(body, contact.grounded)) supportedMotors++
        if (!MovingPlatformCompat.grounded(body, contact.grounded || body.isColliding)) return record(i, driven, 0.0, 0.0, 0.0, 0.0)
        // Spring compression already reflects flotation. Only rigid stations need a buoyancy estimate.
        val normalLoad = if (suspension == null || suspension.rigid) {
            staticLoadN * (1.0 - floatSupport).coerceIn(0.0, 1.0)
        } else {
            ((travelM - suspension.restPositionM) * suspension.stiffnessNPerM).coerceIn(0.0, suspension.maxForceN)
        }
        // The hub velocity includes yaw: turning and counter-rotating tracks must not appear to slip.
        val v = MovingPlatformCompat.relativeLinear(body, scratch)
        val road = v.x * forward.x + v.y * forward.y + v.z * forward.z
        val w = MovingPlatformCompat.relativeAngular(body, scratch)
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

    /** Stair treads can give a vertical support normal even while the chassis is climbing. */
    fun prepareClimb(throttle: Double, noseY: Double, hullRiser: Double, ramp: RampClearance? = null) {
        val dir = throttle.sign
        driveSlope = slopeSin
        if (dir == 0.0) return
        val face = if (dir > 0) max(maxRiser, hullRiser) else -min(minRiser, hullRiser)
        stepContact = ((face - 0.30) / 0.50).coerceIn(0.0, 1.0)
        if (ramp?.continuous == true) stepContact = max(stepContact, ramp.strength)
        if (totalGrip <= 0.0 || support < 0.05) return
        if (noseY * dir > 0.04 && noseY * dir > driveSlope * dir) driveSlope = noseY
        val uphill = max(stepContact, ((driveSlope * dir - 0.025) / 0.32).coerceIn(0.0, 1.0))
        gripScale = 1.0 + 1.25 * uphill
    }

    fun recoveryPush(dt: Double, throttle: Double, speed: Double, target: Double,
                     hullSupported: Boolean, braking: Boolean): Double {
        // Elevated guides can help on obstacles but are normally clear of flat ground.
        val expected = if (trackRoadWheels > 0) trackRoadWheels else drivenCount
        return recovery.step(dt, throttle, speed, target, supportedMotors, expected, hullSupported, braking)
    }

    fun applyTerrainAssist(
        hull: PhysicsRigidBody, axle: Vector3d, forward: Vector3d, velocity: Vec3d, arm: Double,
        output: GroundDriveOutput, dt: Double, hullSupported: Boolean, wakeAll: () -> Unit,
        ramp: RampClearance?, gravity: Double, wallFacing: Double = 0.0, wheelTreadMps: Double = 0.0,
    ) {
        val horizontal = hypot(forward.x, forward.z).coerceAtLeast(0.1)
        val x = forward.x / horizontal
        val z = forward.z / horizontal
        val omega = MovingPlatformCompat.relativeAngular(hull, scratch)
        val upright = forward.z * axle.x - forward.x * axle.z > 0.25
        val throttle = if (upright) output.effectiveThrottle else 0.0
        val supported = terrainSupport || hullSupported
        val pitchRate = -(omega.x * axle.x + omega.y * axle.y + omega.z * axle.z)
        val horizontalSpeed = velocity.x * x + velocity.z * z
        val push = recoveryPush(dt, throttle, horizontalSpeed, output.targetSpeedMps,
            MovingPlatformCompat.grounded(hull, hullSupported), output.brakeStrength > 0.0 || output.reversingBrake)
        if (push != 0.0) {
            if (!hull.isActive) wakeAll()
            val force = weightN * push
            hull.applyCentralForce(Vector3f((x * force).toFloat(), 0f, (z * force).toFloat()))
        }
        val effort = assist.step(
            dt, throttle, output.targetSpeedMps,
            stepContact, supported, forward.y, pitchRate,
            horizontalSpeed, velocity.y, ramp, unevenContact, output.steering, gravity,
        )
        // 被阶面/车体先碰到的墙挡住时，按引擎出力与实际轮速再补一份抬头力矩。
        val wallPitch = wallClimbAssist.step(
            dt, throttle, horizontalSpeed, forward.y, pitchRate,
            output.driveForceN, weightN, supported, wallFacing, wheelTreadMps, output.reversingBrake,
        )
        val recoveryLift = if (supported && upright && ramp != null) {
            ramp.recoveryLift(velocity.y, horizontalSpeed * forward.y / horizontal, gravity)
        } else 0.0
        val lift = maxOf(effort?.lift ?: 0.0, recoveryLift)
        if (effort == null && wallPitch == 0.0 && lift == 0.0) return
        if (!hull.isActive) wakeAll()
        if (effort != null || lift > 0.0) {
            val drivePush = effort?.push ?: 0.0
            val torque = arm * weightN * (effort?.pitch ?: 0.0)
            if (torque != 0.0) hull.applyTorque(Vector3f((axle.x * torque).toFloat(),
                (axle.y * torque).toFloat(), (axle.z * torque).toFloat()))
            hull.applyCentralForce(Vector3f((x * weightN * drivePush).toFloat(),
                (weightN * lift).toFloat(), (z * weightN * drivePush).toFloat()))
        }
        if (wallPitch != 0.0) {
            val torque = arm * weightN * wallPitch
            hull.applyTorque(Vector3f((axle.x * torque).toFloat(),
                (axle.y * torque).toFloat(), (axle.z * torque).toFloat()))
        }
    }

    fun driveN(i: Int, forceN: Double): Double = when {
        !motor[i] -> 0.0
        totalGrip > 0.0 -> min(forceN / totalGrip, gripScale) * grip[i]
        loadN <= 0.0 && drivenCount > 0 -> min(forceN, gripLimitN) / drivenCount
        else -> 0.0
    }

    fun brakeN(i: Int, forceN: Double): Double = if (loadN > 0.0) {
        min(forceN / loadN, friction.toDouble()) * loads[i]
    } else forceN / loads.size
}
