package com.atsuishio.superbwarfare.physics

import cn.solarmoon.spark_core.physics.PhysicsHost
import cn.solarmoon.spark_core.physics.level.PhysicsLevel
import cn.solarmoon.spark_core.util.Subscription
import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity
import com.atsuishio.superbwarfare.physics.NativeBodyBuilder.toJmeVector
import com.atsuishio.superbwarfare.physics.NativeBodyBuilder.toJoml
import com.jme3.bullet.RotationOrder
import com.jme3.bullet.joints.New6Dof
import com.jme3.bullet.joints.motors.MotorParam
import com.jme3.bullet.objects.PhysicsRigidBody
import com.jme3.math.Matrix3f
import com.simsilica.mathd.Quatd
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import net.minecraft.world.phys.Vec3
import org.joml.Matrix4d
import org.joml.Quaterniond
import org.joml.Quaternionf
import org.joml.Vector3d
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.sin
import kotlin.math.cos

@Serializable
data class ChassisBody(@SerialName("Id") val id: String, @SerialName("Bone") val bone: String)

@Serializable
data class ChassisAxis(
    @SerialName("Mode") val mode: String = "Locked",
    @SerialName("Range") val range: List<Float> = listOf(0f, 0f),
    @SerialName("RateDegPerSec") val rate: Float = 25f,
    @SerialName("TorqueNm") val torque: Float = 0f,
) {
    internal fun valid(yaw: Boolean) = range.size == 2 && range[0] in -89f..0f && range[1] in 0f..89f &&
        torque.isFinite() && torque >= 0f && when (mode) {
            "Locked" -> range.all { it == 0f }
            "Passive" -> range[0] < range[1]
            "Steering" -> yaw && rate.isFinite() && rate > 0f && torque > 0f && range[0] < range[1]
            else -> false
        }
}

@Serializable
data class ChassisJoint(
    @SerialName("Id") val id: String,
    @SerialName("Parent") val parent: String,
    @SerialName("Child") val child: String,
    @SerialName("Yaw") val yaw: ChassisAxis = ChassisAxis(),
    @SerialName("Pitch") val pitch: ChassisAxis = ChassisAxis(),
    @SerialName("Roll") val roll: ChassisAxis = ChassisAxis(),
    @SerialName("WheelSteeringRatio") val wheelSteeringRatio: Double = 0.0,
)

internal fun VehiclePhysicsSettings.orderedJoints(): List<ChassisJoint> {
    if (bodies.isEmpty() && joints.isEmpty()) return emptyList()
    val ids = bodies.map { it.id }.toSet()
    require("Hull" in ids && ids.size == bodies.size && bodies.none { it.id.isBlank() || it.bone.isBlank() })
    require(bodies.distinctBy { it.bone }.size == bodies.size)
    require(joints.size == ids.size - 1 && joints.distinctBy { it.id }.size == joints.size)
    require(joints.map { it.child }.toSet() == ids - "Hull")
    val remaining = joints.toMutableList()
    val known = mutableSetOf("Hull")
    return buildList {
        while (remaining.isNotEmpty()) {
            val joint = remaining.firstOrNull { it.parent in known }
            requireNotNull(joint) { "Disconnected or cyclic Physics.Joints: ${remaining.map { it.id }}" }
            require(joint.id.isNotBlank() && joint.yaw.valid(true) && joint.pitch.valid(false) && joint.roll.valid(false)) {
                "Invalid axes for Physics.Joints ${joint.id}"
            }
            require(joint.wheelSteeringRatio in 0.0..1.0 &&
                (joint.wheelSteeringRatio == 0.0 || joint.yaw.mode == "Steering")) {
                "WheelSteeringRatio requires a steering joint and a ratio between zero and one"
            }
            add(joint)
            known += joint.child
            remaining.remove(joint)
        }
    }
}

internal fun VehicleEntity.chassisOwner(bone: String?): String {
    val bodies = computed().physics.bodies
    if (bone == null || bodies.isEmpty()) return "Hull"
    val ancestor = boneRuntime.closestBoneAncestor(bone, bodies.map { it.bone })
    return bodies.firstOrNull { it.bone == ancestor }?.id ?: "Hull"
}

internal fun VehicleEntity.wheelChassisOwner(source: Int): String {
    val data = computed()
    if (data.physics.bodies.isEmpty()) return "Hull"
    val bone = if (data.wheels.isEmpty()) data.obb.getOrNull(source)?.bone
        else data.wheels.getOrNull(source)?.position?.string
    return chassisOwner(bone)
}

@Serializable
data class ChassisRotation(val x: Float, val y: Float, val z: Float, val w: Float) {
    fun finite() = x*x + y*y + z*z + w*w in .99f..1.01f
    // Bedrock model space maps (x, y, z) to (-x, y, -z) in physics.
    fun modelRotation() = Quaternionf(-x, y, -z, w).normalize()
    fun yaw() = kotlin.math.atan2(2f * (w * y + x * z), 1f - 2f * (x * x + y * y))
    fun quaternion() = Quaternionf(x, y, z, w).normalize()
    fun interpolate(other: ChassisRotation, t: Float) = from(quaternion().slerp(other.quaternion(), t))
    companion object {
        fun from(q: Quaternionf) = ChassisRotation(q.x, q.y, q.z, q.w)
    }
}

// All pivots are expressed in the common, unrotated model frame.
internal fun Matrix4d.around(pivot: Vector3d, q: ChassisRotation): Matrix4d =
    translate(pivot).rotate(q.quaternion()).translate(-pivot.x, -pivot.y, -pivot.z)

internal fun VehicleEntity.chassisTransform(base: Matrix4d, id: String, partial: Float): Matrix4d {
    if (id == "Hull") return base
    return chassisTransform(base, id, VehiclePhysics.renderState(this, partial).chassis)
}

internal fun VehicleEntity.chassisTransform(base: Matrix4d, id: String, rotations: Map<String, ChassisRotation>): Matrix4d {
    return computed().physics.chassisTransform(base, id, rotations, boneRuntime::bindPivotData)
}

internal fun VehiclePhysicsSettings.chassisTransform(
    base: Matrix4d, id: String, rotations: Map<String, ChassisRotation>, pivot: (String) -> Vec3?,
): Matrix4d {
    val settings = this
    if (settings.joints.isEmpty() || id == "Hull") return base
    val chain = mutableListOf<ChassisJoint>()
    var current = id
    while (current != "Hull" && chain.size < settings.joints.size) {
        val joint = settings.joints.find { it.child == current } ?: return base
        chain.add(joint)
        current = joint.parent
    }
    for (joint in chain.asReversed()) {
        val rotation = rotations[joint.child] ?: continue
        val bone = settings.bodies.first { it.id == joint.child }.bone
        val p = pivot(bone) ?: continue
        base.around(Vector3d(p.x, p.y, p.z), rotation)
    }
    return base
}

internal data class ChassisSection(val joint: ChassisJoint, val pivot: Vector3d, val hull: NativeHullPlan)

internal data class SectionFrame(val position: Vec3, val rotation: Quaternionf) {
    fun child(pivot: Vector3d, relative: ChassisRotation): SectionFrame {
        val rotated = Quaternionf(rotation).mul(relative.quaternion())
        val shift = Quaterniond(rotation).transform(Vector3d(pivot))
            .sub(Quaterniond(rotated).transform(Vector3d(pivot)))
        return SectionFrame(position.add(shift.x, shift.y, shift.z), rotated)
    }
}

internal fun ChassisJoint.connect(parent: PhysicsRigidBody, child: PhysicsRigidBody, pivot: Vector3d,
    parentCenter: Vector3d, childCenter: Vector3d): New6Dof {
    // Bullet decomposes the inverse frame. ZXY here yields child-local YXZ (steer, pitch, roll).
    val link = New6Dof(parent, child,
        toJmeVector(Vector3d(pivot).sub(parentCenter)),
        toJmeVector(Vector3d(pivot).sub(childCenter)), Matrix3f(), Matrix3f(), RotationOrder.ZXY)
    link.setCollisionBetweenLinkedBodies(false)
    for ((axis, spec) in listOf(pitch, yaw, roll).withIndex()) {
        link.set(MotorParam.LowerLimit, axis, 0f)
        link.set(MotorParam.UpperLimit, axis, 0f)
        // Bullet's motor coordinates have the opposite sign to child-local rotations.
        link.set(MotorParam.LowerLimit, axis + 3, -Math.toRadians(spec.range[1].toDouble()).toFloat())
        link.set(MotorParam.UpperLimit, axis + 3, -Math.toRadians(spec.range[0].toDouble()).toFloat())
        if (spec.mode == "Locked" || spec.torque == 0f) continue
        val motor = link.getRotationMotor(axis)
        val steering = spec.mode == "Steering"
        motor.setMotorEnabled(true)
        motor.setServoEnabled(steering)
        motor.set(MotorParam.MaxMotorForce, spec.torque)
        motor.set(MotorParam.TargetVelocity, if (steering) Math.toRadians(spec.rate.toDouble()).toFloat() else 0f)
        // Steering holds the measured angle on its first physics step, including after load.
    }
    return link
}

internal fun ChassisAxis.nativeTarget(input: Double): Float {
    val angle = input.coerceIn(-1.0, 1.0) * (if (input < 0) -range[0] else range[1])
    return -Math.toRadians(angle).toFloat()
}

/** Heading of local +Z on the world horizontal plane. Roll about +Z does not affect it. */
internal fun PhysicsRigidBody.chassisHeading(): Double {
    val forward = getPhysicsRotationDp(Quatd()).toJoml().transform(Vector3d(0.0, 0.0, 1.0))
    return atan2(forward.x, forward.z)
}

/** After release, keep the cab on its original course as the rolling rear axle catches up.
 * Recompute the relative servo target from the world heading, never from a timer. */
internal class ChassisSteering(private val axis: ChassisAxis, private val link: New6Dof) {
    private val rate = Math.toRadians(axis.rate.toDouble()).toFloat()
    private var hold: Float? = null

    private var course: Double? = null
    var wheelCorrection: Double? = null
        private set

    fun step(input: Double, speedMps: Double, authority: Double, measuredYaw: Float, cabHeading: Double) {
        val travel = ((abs(speedMps) - .10) / .90).coerceIn(0.0, 1.0)
        val command = input.coerceIn(-1.0, 1.0) * travel * authority.coerceIn(0.0, 1.0)
        val motor = link.getRotationMotor(1)
        if (speedMps > .10 && abs(input) < .001) {
            hold = null
            val heading = course ?: cabHeading
            val error = atan2(sin(heading - cabHeading), cos(heading - cabHeading))
            val desired = measuredYaw + error
            // Tyres now track the course instead of continuing to steer into the bend.
            val aligned = abs(desired) < .003 && abs(measuredYaw) < .003
            // Once straight, release the world heading so external forces can redirect the vehicle.
            course = if (aligned) null else heading
            wheelCorrection = if (aligned) 0.0 else (error * 1.5).coerceIn(-.25, .25)
            val target = if (aligned) 0f else (-desired).toFloat()
            motor.set(MotorParam.TargetVelocity, rate * travel.toFloat())
            motor.set(MotorParam.ServoTarget, target.coerceIn(axis.nativeTarget(1.0), axis.nativeTarget(-1.0)))
            return
        }
        course = null
        wheelCorrection = null
        if (abs(command) < .001) {
            if (hold != null) return
            val target = (-measuredYaw).coerceIn(axis.nativeTarget(1.0), axis.nativeTarget(-1.0))
            hold = target
            motor.set(MotorParam.TargetVelocity, rate)
            motor.set(MotorParam.ServoTarget, target)
        } else {
            hold = null
            motor.set(MotorParam.TargetVelocity, rate * abs(command).toFloat())
            motor.set(MotorParam.ServoTarget, axis.nativeTarget(kotlin.math.sign(command)))
        }
    }
}

internal class ChassisJointModule(
    private val sections: List<ChassisSection>,
    private val tuning: RigidBodyTuning,
    private val initial: Map<String, ChassisRotation>,
) : NativeAssemblyModule {
    private val bodies = mutableMapOf<String, PhysicsRigidBody>()
    private val frames = mutableMapOf<String, SectionFrame>()
    private val joints = mutableListOf<New6Dof>()
    private val steering = linkedMapOf<String, ChassisSteering>()
    override val extraBodyCount get() = sections.size
    override val extraJointCount get() = sections.size
    @Volatile var rotations = initial
        private set

    fun body(id: String) = bodies.getValue(id)
    fun frame(id: String) = frames.getValue(id)
    fun plan(id: String, root: NativeHullPlan) = if (id == "Hull") root else sections.first { it.joint.child == id }.hull

    override fun extraTerrainBoxes() = sections.flatMap { it.hull.boxes }
    override fun extraTerrainSpheres() = sections.map { section ->
        TerrainFootprintSphere(section.pivot, section.pivot.distance(section.hull.massCenter) + section.hull.boundingRadius)
    }

    override fun constructOnServerThread(tag: String, host: PhysicsHost, hull: PhysicsRigidBody,
        hullPlan: NativeHullPlan, initialRootPosition: Vec3, initialRootRotation: Quaternionf): ModuleParts {
        bodies["Hull"] = hull
        frames["Hull"] = SectionFrame(initialRootPosition, initialRootRotation)
        for ((joint, pivot, part) in sections) {
            val parent = body(joint.parent)
            val start = initial[joint.child]?.let { frame(joint.parent).child(pivot, it) } ?: frame(joint.parent)
            frames[joint.child] = start
            val child = NativeBodyBuilder.buildCompoundBoxBody("sbw_${tag}_body_${joint.child}", part, host,
                tuning, start.position, start.rotation)
            bodies[joint.child] = child
            val link = joint.connect(parent, child, pivot, plan(joint.parent, hullPlan).massCenter, part.massCenter)
            joints += link
            if (joint.yaw.mode == "Steering") {
                val controller = ChassisSteering(joint.yaw, link)
                steering[joint.child] = controller
                controller.step(0.0, 0.0, 0.0, rotations[joint.child]?.yaw() ?: 0f, 0.0)
            }
        }
        return ModuleParts(sections.map { body(it.joint.child) }, joints.toList())
    }

    /** The drivetrain needs actual articulation for differential speed, even with the keys released. */
    fun steer(input: Double, speedMps: Double, authority: Double): Double? {
        var lead: Double? = null
        for ((child, controller) in steering) {
            val yaw = rotations[child]?.yaw() ?: 0f
            controller.step(input, speedMps, authority, yaw, body(child).chassisHeading())
            if (lead == null) lead = yaw.toDouble()
        }
        return lead
    }

    fun wheelCorrection(id: String): Double? = steering[id]?.wheelCorrection

    override fun onAttachedOnPhysicsThread(physics: PhysicsLevel, hull: PhysicsRigidBody, hullPlan: NativeHullPlan,
        stepSecondsProvider: () -> Float, wakeAll: () -> Unit) = emptyList<Subscription>()

    override fun onPostPhysicsStep(hull: PhysicsRigidBody, hullPlan: NativeHullPlan, frame: Long, wakeAll: () -> Unit) {
        rotations = sections.associate { (joint) ->
            val q = body(joint.parent).getPhysicsRotationDp(Quatd()).toJoml().conjugate()
                .mul(body(joint.child).getPhysicsRotationDp(Quatd()).toJoml()).normalize()
            joint.child to ChassisRotation.from(Quaternionf(q))
        }
    }

    override fun describeAttachLog() = sections.joinToString { (joint, _, part) ->
        "joint[${joint.id}]=${joint.parent}->${joint.child} (${part.massKg} kg)"
    }

    override fun diagnosticStatusSuffix(): String {
        val sample = rotations
        return sections.joinToString("") { (joint) ->
            val angles = sample[joint.child]?.quaternion()?.getEulerAnglesYXZ(org.joml.Vector3f())
            if (angles == null) "" else {
                val degrees = 180f / Math.PI.toFloat()
                "[${joint.id} yaw=${angles.y * degrees} pitch=${angles.x * degrees} roll=${angles.z * degrees}]"
            }
        }
    }

    override fun onDetachedOnPhysicsThread() {
        steering.clear()
        joints.clear()
        bodies.clear()
        frames.clear()
    }
}
