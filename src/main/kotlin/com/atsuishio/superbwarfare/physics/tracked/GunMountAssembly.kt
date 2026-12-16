package com.atsuishio.superbwarfare.physics.tracked

import cn.solarmoon.spark_core.physics.articulation.MultiBodyDefinition
import cn.solarmoon.spark_core.physics.articulation.Rotation3d
import cn.solarmoon.spark_core.physics.articulation.Vector3d
import com.atsuishio.superbwarfare.entity.vehicle.turret.TurretFireControl
import com.atsuishio.superbwarfare.physics.ArticulationSpec
import com.atsuishio.superbwarfare.physics.BarrelRecoilSpec
import com.atsuishio.superbwarfare.physics.CollisionPart
import com.atsuishio.superbwarfare.physics.VehicleMassPlan
import com.atsuishio.superbwarfare.physics.compoundBoxShape
import com.jme3.bullet.collision.shapes.BoxCollisionShape
import com.jme3.bullet.collision.shapes.CollisionShape
import com.jme3.bullet.objects.PhysicsRigidBody
import net.minecraft.world.phys.Vec3
import org.joml.Quaternionf
import kotlin.math.hypot
import kotlin.math.sqrt

/** Mass and principal inertia of [shape] about its own centre, as the multibody link material. */
internal fun linkMaterial(shape: CollisionShape, massKg: Float): MultiBodyDefinition.Material {
    val inverse = PhysicsRigidBody(shape, massKg).getInverseInertiaLocal(null)
    return MultiBodyDefinition.Material(
        massKg.toDouble(),
        Vector3d(1.0 / inverse.x, 1.0 / inverse.y, 1.0 / inverse.z),
    )
}

/**
 * Builds the gun mount of a multibody vehicle: its links, and the controller that servos them.
 *
 * With a [recoil] slide the chain is `parent -> turret (yaw) -> cradle (pitch, compact trunnion
 * box) -> sliding barrel`; without one the barrel is a single pitch link. Every link keeps its
 * centre of mass on its joint axis (zero pivot-to-COM offset, as a balanced gun), and the servo
 * inertias are computed from exactly those link properties. Masses come only from [plan].
 *
 * This is the single construction path shared by the production runtime and native tests.
 */
internal class GunMountAssembly(
    private val turret: ArticulationSpec,
    private val barrel: ArticulationSpec?,
    private val recoil: BarrelRecoilSpec?,
    private val mechanism: CompiledTurretMechanism?,
    private val plan: VehicleMassPlan,
) {
    /** One built link; [parts] are the collision boxes in the link frame. */
    class Part(
        val name: String,
        val link: Int,
        val shape: CollisionShape,
        val parts: List<CollisionPart>,
        val massKg: Double,
        val inertia: Vector3d,
    )

    private var turretPart: Part? = null
    private var pitchPart: Part? = null
    private var recoilPart: Part? = null
    private var turretComOffset: Vec3 = Vec3.ZERO

    /**
     * Mass (kg) carved out of [VehicleMassPlan.chassisMassKg] into a 0-DOF fixed hull rear
     * counterweight link so the combined sprung assembly (hull + balanced turret + gun) keeps its
     * horizontal centre of mass at the authored chassis origin for every turret azimuth.
     */
    var hullBalanceMassKg: Double = 0.0
        private set

    /** Built links in tree order; empty before [appendLinks]. */
    val parts: List<Part> get() = listOfNotNull(turretPart, pitchPart, recoilPart)

    val turretLink: Int get() = turretPart?.link ?: -1
    val pitchLink: Int get() = pitchPart?.link ?: -1
    val recoilLink: Int get() = recoilPart?.link ?: -1
    val mountPitchRad: Double get() = turret.mountPitchRad
    val mountRollRad: Double get() = turret.mountRollRad

    /** Appends the mount's links to [links] under [parent]; call once. */
    fun appendLinks(
        links: MutableList<MultiBodyDefinition.Link>,
        parent: Int,
        turretShape: CollisionShape,
        barrelShape: CollisionShape?,
    ) {
        check(turretPart == null) { "Gun mount links were already appended" }
        fun append(
            name: String,
            shape: CollisionShape,
            parts: List<CollisionPart>,
            massKg: Float,
            parentLink: Int,
            joint: MultiBodyDefinition.Joint,
            axis: Vector3d,
            pivot: Vector3d,
            pivotToCom: Vector3d = Vector3d.ZERO,
            parentToChild: Rotation3d = Rotation3d.IDENTITY,
        ): Part {
            val index = links.size
            val material = linkMaterial(shape, massKg)
            links.add(
                MultiBodyDefinition.Link(
                    material, joint, parentLink, parentToChild, axis, pivot, pivotToCom, true,
                ),
            )
            return Part(name, index, shape, parts, massKg.toDouble(), material.inertia())
        }

        // Balance the rotating turret + gun assembly about the turret ring axis so turning the
        // turret to any azimuth (0 / 90 / 180 deg) never introduces an artificial lateral/fore-aft
        // CG shift onto the suspension (on 99A: -3500 * 1.35 / 10500 = -0.45 m, inside the bustle).
        val gunMassKg = if (plan.barrelMassKg > 0f && barrel != null) plan.barrelMassKg.toDouble() else 0.0
        val trunnion = barrel?.pivot ?: Vec3.ZERO
        val rawOffset = if (gunMassKg > 0.0 && plan.turretMassKg > 0f) {
            Vec3(-gunMassKg * trunnion.x / plan.turretMassKg, 0.0, -gunMassKg * trunnion.z / plan.turretMassKg)
        } else {
            Vec3.ZERO
        }
        val offsetNorm = hypot(rawOffset.x, rawOffset.z)
        turretComOffset = if (offsetNorm > MAX_TURRET_COM_OFFSET_M) {
            rawOffset.scale(MAX_TURRET_COM_OFFSET_M / offsetNorm)
        } else {
            rawOffset
        }

        val shiftedTurretParts = if (turretComOffset == Vec3.ZERO) {
            turret.parts
        } else {
            turret.parts.map { it.copy(center = it.center.subtract(turretComOffset)) }
        }
        val actualTurretShape = if (turretComOffset == Vec3.ZERO) {
            turretShape
        } else {
            compoundBoxShape(shiftedTurretParts) ?: turretShape
        }

        // Bullet Featherstone `m_zeroRotParentToThis` 将父系向量旋转至子系（q_child_to_world = q_parent_to_world * zeroRot^{-1}），
        // 因此要让炮塔座圈在父车体系内具有 R_x(mountPitch) * R_z(mountRoll) 安装倾角，必须传入其共轭四元数。
        val turretParentToChild = if (turret.mountPitchRad != 0.0 || turret.mountRollRad != 0.0) {
            val q = org.joml.Quaterniond()
                .rotateX(turret.mountPitchRad)
                .rotateZ(turret.mountRollRad)
                .conjugate()
                .normalize()
            Rotation3d(q.x, q.y, q.z, q.w)
        } else {
            Rotation3d.IDENTITY
        }

        val yaw = append(
            "sbw_turret",
            actualTurretShape,
            shiftedTurretParts,
            plan.turretMassKg,
            parent,
            MultiBodyDefinition.Joint.REVOLUTE,
            jointAxis(turret.axis),
            turret.pivot.toArticulation(),
            turretComOffset.toArticulation(),
            parentToChild = turretParentToChild,
        )
        turretPart = yaw

        if (plan.barrelMassKg > 0f) {
            val barrelSpec = checkNotNull(barrel)
            val shape = checkNotNull(barrelShape)
            val cradlePivotFromTurretCom = barrelSpec.pivot.subtract(turretComOffset).toArticulation()
            if (recoil == null || plan.barrelRecoilMassKg <= 0f) {
                pitchPart = append(
                    "sbw_barrel",
                    shape,
                    barrelSpec.parts,
                    plan.barrelMassKg,
                    yaw.link,
                    MultiBodyDefinition.Joint.REVOLUTE,
                    jointAxis(barrelSpec.axis),
                    cradlePivotFromTurretCom,
                )
            } else {
                val trunnionShape = BoxCollisionShape(
                    TRUNNION_HALF_EXTENTS.x.toFloat(),
                    TRUNNION_HALF_EXTENTS.y.toFloat(),
                    TRUNNION_HALF_EXTENTS.z.toFloat(),
                ).apply { margin = TRUNNION_MARGIN }
                val cradle = append(
                    "sbw_barrel_cradle",
                    trunnionShape,
                    listOf(CollisionPart(TRUNNION_HALF_EXTENTS, Vec3.ZERO, Quaternionf())),
                    plan.barrelCradleMassKg,
                    yaw.link,
                    MultiBodyDefinition.Joint.REVOLUTE,
                    jointAxis(barrelSpec.axis),
                    cradlePivotFromTurretCom,
                )
                pitchPart = cradle
                recoilPart = append(
                    "sbw_barrel_recoil",
                    shape,
                    barrelSpec.parts,
                    plan.barrelRecoilMassKg,
                    cradle.link,
                    MultiBodyDefinition.Joint.PRISMATIC,
                    recoil.axis.toArticulation(),
                    Vector3d.ZERO,
                )
            }
        }

        // Counterbalance the remaining horizontal static moment of the turret ring relative to the
        // hull origin using a 0-DOF fixed powerpack mass carved from chassisMassKg (no collider,
        // no extra DOFs, total vehicle mass unchanged).
        val turretWorldCom = turret.pivot.add(turretComOffset)
        val gunWorldCom = turret.pivot.add(trunnion)
        val momentX = plan.turretMassKg.toDouble() * turretWorldCom.x + gunMassKg * gunWorldCom.x
        val momentZ = plan.turretMassKg.toDouble() * turretWorldCom.z + gunMassKg * gunWorldCom.z
        val momentMag = hypot(momentX, momentZ)
        if (momentMag > 1.0 && plan.chassisMassKg > 100f) {
            val balanceMass = (momentMag / BALANCE_ARM_M).coerceIn(
                plan.chassisMassKg * MIN_BALANCE_FRACTION,
                plan.chassisMassKg * MAX_BALANCE_FRACTION,
            )
            val balancePos = Vec3(-momentX / balanceMass, 0.0, -momentZ / balanceMass)
            val balanceProp = TrackedMassProperties.box("sbw_hull_balance", balanceMass, BALANCE_HALF_EXTENTS)
            links.add(
                MultiBodyDefinition.Link(
                    MultiBodyDefinition.Material(balanceProp.massKg, balanceProp.inertiaKgM2.toArticulation()),
                    MultiBodyDefinition.Joint.FIXED,
                    parent,
                    Rotation3d.IDENTITY,
                    Vector3d(0.0, 1.0, 0.0),
                    balancePos.toArticulation(),
                    Vector3d.ZERO,
                    true,
                ),
            )
            hullBalanceMassKg = balanceMass
        }
    }

    /** Controller for the appended links, starting at the given joint angles. */
    fun createController(initialYawRad: Double, initialPitchRad: Double): TurretArticulationController {
        val yawPart = checkNotNull(turretPart) { "appendLinks must run first" }
        val bandwidthHz = mechanism?.servoBandwidthHz ?: DEFAULT_SERVO_BANDWIDTH_HZ
        val dampingRatio = mechanism?.servoDampingRatio ?: DEFAULT_SERVO_DAMPING_RATIO
        fun joint(link: Int, spec: ArticulationSpec, inertia: Double): ServoJoint {
            val effectiveTorque = if (mechanism != null) {
                spec.maxTorqueNm
            } else {
                TurretFireControl.autoScaleMaxTorqueNm(inertia, spec.maxAccelRadPerS2, spec.maxTorqueNm)
            }
            return ServoJoint(
                link = link,
                limits = ServoLimits(
                    spec.lowerLimit, spec.upperLimit, spec.continuous,
                    spec.maxRateRadPerS, spec.maxAccelRadPerS2,
                ),
                gains = ServoGains.of(inertia, bandwidthHz, dampingRatio),
                maxTorqueNm = effectiveTorque,
            )
        }

        val gunMassKg = (pitchPart?.massKg ?: 0.0) + (recoilPart?.massKg ?: 0.0)
        val gunInertiaY = (pitchPart?.inertia?.y() ?: 0.0) + (recoilPart?.inertia?.y() ?: 0.0)
        val trunnion = barrel?.pivot ?: Vec3.ZERO
        val turretRingInertiaY = yawPart.inertia.y() +
            yawPart.massKg * (turretComOffset.x * turretComOffset.x + turretComOffset.z * turretComOffset.z)
        val yaw = joint(
            yawPart.link, turret,
            ServoGains.yawInertia(
                turretRingInertiaY, gunInertiaY, gunMassKg,
                sqrt(trunnion.x * trunnion.x + trunnion.z * trunnion.z),
            ),
        )
        val pitch = pitchPart?.let {
            joint(
                it.link, checkNotNull(barrel),
                ServoGains.pitchInertia(it.inertia.x(), recoilPart?.inertia?.x() ?: 0.0),
            )
        }
        val slide = recoilPart?.let {
            val spec = checkNotNull(recoil)
            RecoilSlide(
                link = it.link,
                massKg = it.massKg,
                maxStrokeM = spec.maxStrokeM,
                stiffnessNPerM = spec.stiffnessNPerM,
                recoilDampingNsPerM = spec.recoilDampingNsPerM,
                returnDampingNsPerM = spec.returnDampingNsPerM,
                preloadN = spec.preloadN,
                maxForceN = spec.maxForceN,
            )
        }
        val maxJointAccel = maxOf(yaw.limits.maxAccelRadPerS2, pitch?.limits?.maxAccelRadPerS2 ?: 0.0)
        val slipHoldBandRad = TurretFireControl.adaptiveSlipHoldBandRad(
            baseBandRad = mechanism?.slipHoldBandRad ?: DEFAULT_SLIP_HOLD_BAND_RAD,
            maxAccelRadPerS2 = maxJointAccel,
            bandwidthHz = bandwidthHz,
        )
        return TurretArticulationController(
            yaw, pitch, slide,
            slipHoldBandRad,
            initialYawRad, initialPitchRad,
        )
    }

    private fun jointAxis(axis: Int): Vector3d = when (axis) {
        0 -> Vector3d(1.0, 0.0, 0.0)
        1 -> Vector3d(0.0, 1.0, 0.0)
        2 -> Vector3d(0.0, 0.0, 1.0)
        else -> error("Invalid articulation axis $axis")
    }

    internal companion object {
        /** Compact cradle box around the trunnion, metres; stays inside the 99A turret shell. */
        val TRUNNION_HALF_EXTENTS = Vec3(0.35, 0.25, 0.35)
        const val TRUNNION_MARGIN = 0.001f
        /** Upper bound on bustle COM counterbalance offset from the turret ring, metres. */
        const val MAX_TURRET_COM_OFFSET_M = 1.5
        /** Target lever arm (metres) for the fixed rear powerpack balance mass inside the engine deck. */
        const val BALANCE_ARM_M = 2.4
        const val MIN_BALANCE_FRACTION = 0.05
        const val MAX_BALANCE_FRACTION = 0.35
        val BALANCE_HALF_EXTENTS = Vec3(1.2, 0.5, 0.75)
        const val DEFAULT_SERVO_BANDWIDTH_HZ = 7.5
        const val DEFAULT_SERVO_DAMPING_RATIO = 1.05
        val DEFAULT_SLIP_HOLD_BAND_RAD = Math.toRadians(2.0)
        /** Low surface friction for turret and barrel colliders so colliding vehicles glance past instead of sticking. */
        const val GUN_COLLIDER_FRICTION = 0.08f
        const val GUN_COLLIDER_RESTITUTION = 0.05f
    }
}
