package com.atsuishio.superbwarfare.physics

import com.atsuishio.superbwarfare.data.vehicle.subdata.WheelRole
import com.atsuishio.superbwarfare.data.vehicle.subdata.WheelSide
import com.atsuishio.superbwarfare.physics.ground.SuspensionPartConfig
import net.minecraft.world.phys.Vec3
import org.joml.Quaternionf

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
    val sourceIndex: Int = index,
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
