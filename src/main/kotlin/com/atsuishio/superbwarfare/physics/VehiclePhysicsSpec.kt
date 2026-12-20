package com.atsuishio.superbwarfare.physics

import com.atsuishio.superbwarfare.data.vehicle.subdata.WheelSide
import com.atsuishio.superbwarfare.data.vehicle.subdata.WheelRole
import net.minecraft.world.phys.Vec3
import org.joml.Quaternionf
import com.atsuishio.superbwarfare.physics.air.AirPhysicsSpec
import com.atsuishio.superbwarfare.physics.ground.ResolvedGroundTransmissionSpec
import com.atsuishio.superbwarfare.physics.ground.SuspensionPartConfig
import com.atsuishio.superbwarfare.physics.tracked.TrackedVehicleSpec
import com.atsuishio.superbwarfare.physics.turret.StaticTurretSpec
import com.atsuishio.superbwarfare.physics.water.AmphibiousWaterSpec
import com.atsuishio.superbwarfare.physics.water.ShipPhysicsSpec

/** Source indices precede filtering. Synthetic supports/fallbacks have no source OBB. */
data class CollisionPart(
    val half: Vec3,
    /** Position relative to the physics chassis reference and centre of mass. */
    val center: Vec3,
    val rotation: Quaternionf = Quaternionf(),
    val obbIndex: Int = -1,
    val cubeIndex: Int = 0,
    /** Fraction retained after trimming the bottom for gear/ski clearance. */
    val heightFraction: Double = 1.0,
) {
    /** Physics-thread only: debug draws the pose actually committed to the compound. */
    internal var appliedPose: CollisionPart? = null

    internal fun disabled(): CollisionPart = if (half == Vec3.ZERO) this else CollisionPart(Vec3.ZERO, center)
}

/**
 * One complete wheel group or track side in the chassis' local frame.
 * Coordinates are relative to the physics chassis origin and use the same axes
 * as the authored vehicle data: +X left, +Y up, +Z forward.
 */
data class SideSuspensionSpec(
    val side: WheelSide,
    /** Lateral centre of the continuous side support face. */
    val anchorX: Double,
    /** Bottom support plane in chassis-local coordinates. */
    val bottomY: Double,
    /** Centre of the longitudinal support footprint. */
    val centerZ: Double,
    /** Half width of the continuous bottom face. */
    val halfWidth: Double,
    /** Half length of the continuous bottom face. */
    val halfLength: Double,
) {
    val sign: Double get() = if (side == WheelSide.LEFT) 1.0 else -1.0
}

/** One normalized wheel or track station in the chassis-local frame. */
data class WheelStationSpec(
    val index: Int,
    val side: WheelSide,
    val role: WheelRole,
    val center: Vec3,
    val radius: Double,
    val halfWidth: Double,
    /** Longitudinal half extent used for side support probes. */
    val halfLength: Double = radius,
    val steerable: Boolean = false,
    val contactRadius: Double = radius,
    /** 可选悬挂部位名（骨骼名或轮位语义名），用于 `Physics.SuspensionParts` 精确匹配。 */
    val name: String? = null,
    /** 单轮是否锁定为硬性悬挂（为 true 时禁止调整阻尼/硬度）。 */
    val rigidSuspension: Boolean = false,
    /** 来自 `Wheels[*].Suspension` 的单轮内联悬挂调参。 */
    val suspensionOverride: SuspensionPartConfig? = null,
    val driven: Boolean? = null,
)

/** Immutable wheel projection sent to the render thread. */
data class WheelRenderState(
    val index: Int,
    val side: WheelSide,
    val suspensionTravel: Float = 0f,
    val steeringAngle: Float = 0f,
    /** Forward roll angle in radians about the physics chassis `+X` axle (positive when rolling forward). */
    val spin: Float = 0f,
    val grounded: Boolean = false,
    /**
     * True when this station physically steers. Model bones for non-steering
     * wheels must keep following the vehicle rudder instead of a fixed zero.
     */
    val steerable: Boolean = false,
) {
    fun finite(): Boolean = suspensionTravel.isFinite() && steeringAngle.isFinite() && spin.isFinite()
}

/**
 * One articulated sub-body (the turret or the gun barrel).
 *
 * [pivot] is the revolute anchor expressed in the parent body's local frame and
 * every part centre is expressed relative to that same pivot, so the whole
 * structure can be built without referencing a live Entity.
 */
data class ArticulationSpec(
    val pivot: Vec3,
    val parts: List<CollisionPart>,
    /** Free rotation axis: 0 = X (barrel pitch), 1 = Y (turret yaw), 2 = Z. */
    val axis: Int,
    val lowerLimit: Double,
    val upperLimit: Double,
    /** True when the joint turns without end stops (a turret whose authored yaw range spans the full circle). */
    val continuous: Boolean = false,
    /** Servo slew limit, rad/s. */
    val maxRateRadPerS: Double = Math.toRadians(40.0),
    /** Servo acceleration limit, rad/s^2. */
    val maxAccelRadPerS2: Double = Math.toRadians(180.0),
    /** Servo torque cap, N m. */
    val maxTorqueNm: Double = 350_000.0,
    /** Authored mount pitch tilt (rad, +X lowers muzzle, e.g. ZTZ-99A turret ring +3 deg). */
    val mountPitchRad: Double = 0.0,
    /** Authored mount roll tilt (rad, +Z tilts right). */
    val mountRollRad: Double = 0.0,
)

/**
 * Barrel recoil slide and recuperator on the pitch body.
 *
 * The slide is a prismatic joint along [axis] in the barrel's local frame (default rearward -Z),
 * limited to `[0, maxStrokeM]`. The recuperator is a spring [stiffnessNPerM] with asymmetric
 * damping: [recoilDampingNsPerM] while the barrel moves rearward, [returnDampingNsPerM] while it
 * returns. [recoilImpulseNs] is the recoil impulse of a gun whose `RecoilForce` is 1.0, so a gun's
 * impulse is `recoilImpulseNs * RecoilForce`. Masses of 0 mean "use the mass plan's split".
 */
data class BarrelRecoilSpec(
    val axis: Vec3 = Vec3(0.0, 0.0, -1.0),
    val maxStrokeM: Double = 0.55,
    val stiffnessNPerM: Double = 260_000.0,
    val recoilDampingNsPerM: Double = 52_000.0,
    val returnDampingNsPerM: Double = 82_000.0,
    /** Constant force toward battery, newtons. */
    val preloadN: Double = 12_000.0,
    val maxForceN: Double = 800_000.0,
    val recoilImpulseNs: Double = 38_000.0,
    val recoilBone: String = "barrel_action",
    val turretMassKg: Double? = null,
    val cradleMassKg: Double? = null,
    val recoilMassKg: Double? = null,
    /** 精简滑轨后坐力系数（未显式覆写 RecoilImpulseNs 时与武器弹道公式相乘）。 */
    val recoilFactor: Double = 1.0,
    /** 是否沿用显式覆写的 [recoilImpulseNs] 而不是通过武器弹道公式实时推导。 */
    val useExplicitImpulse: Boolean = false,
)

/**
 * Everything the Spark physics worker needs, captured on the game thread.
 *
 * Nothing in here references a Minecraft or Bullet object, so the worker can
 * consume it without touching the game thread's world.
 */
data class VehiclePhysicsSpec(
    val clientSide: Boolean,
    val half: Vec3,
    val localCenter: Vec3,
    val pivot: Double,
    val massKg: Float,
    val anchored: Boolean,
    val groundVehicle: Boolean,
    val trackedVehicle: Boolean,
    val flightVehicle: Boolean,
    val fixedWing: Boolean,
    val settings: VehiclePhysicsSettings,
    val collisionParts: List<CollisionPart>,
    val wheelStations: List<WheelStationSpec>,
    val suspensionSides: List<SideSuspensionSpec>,
    /** Constrained turret body, when the vehicle authors turret OBBs. */
    val turret: ArticulationSpec? = null,
    /** Constrained barrel body, when the vehicle authors barrel OBBs. */
    val barrel: ArticulationSpec? = null,
    val initial: RigidState,
    /**
     * Where the authored mass goes. Built on the game thread from the same
     * compiled mechanism the runtime assembles, so the hull cannot silently
     * carry a running-gear share that was also given to separate bodies.
     */
    val massPlan: VehicleMassPlan,
    val diagnosticName: String = "vehicle",
    val wheelChair: Boolean = false,
    val initialTurretYaw: Float = 0f,
    val initialBarrelPitch: Float = 0f,
    /** Barrel recoil slide; null keeps the barrel a single pitch body with no slide. */
    val barrelRecoil: BarrelRecoilSpec? = null,
    val trackAnimationLength: Float = 100f,
    /**
     * Compiled S2 running gear, present only for tracked vehicles whose
     * definition compiled cleanly. Null means the vehicle stays outside the
     * tracked path rather than silently falling back to wheeled suspension.
     */
    val trackedSpec: TrackedVehicleSpec? = null,
    /**
     * 空中载具（直升机、固定翼、超轻机、无人机与飞艇）6-DOF 气动/浮力与起落架多体规格；非空中载具为 null。
     */
    val airSpec: AirPhysicsSpec? = null,
    /**
     * 水面舰艇（快艇、玩具小艇）60 Hz 五点浮力与水动力多体规格；非船舰载具为 null。
     */
    val shipSpec: ShipPhysicsSpec? = null,
    /**
     * 两栖地面载具（`EngineInfo.Buoyancy > 0` 的履带与轮式车）60 Hz 浮水与水上行进规格；非两栖载具为 null。
     */
    val amphibiousSpec: AmphibiousWaterSpec? = null,
    /**
     * 固定炮台、防空塔与 63 式牵引火炮 60 Hz 多体物理规格；非炮台类载具为 null。
     */
    val staticTurretSpec: StaticTurretSpec? = null,
    /** 整车是否锁定为不可调整的硬性悬挂（如轮椅或 `Physics.RigidSuspension = true` 的地面载具）。 */
    val rigidSuspension: Boolean = false,
    /** 通用地面物理变速箱规格（轮式与履带共用）；非活动地面载具为 null。 */
    val transmissionSpec: ResolvedGroundTransmissionSpec? = null,
) {
    fun side(side: WheelSide): SideSuspensionSpec? = suspensionSides.firstOrNull { it.side == side }
}
