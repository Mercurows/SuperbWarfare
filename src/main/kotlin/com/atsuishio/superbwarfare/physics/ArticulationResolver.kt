package com.atsuishio.superbwarfare.physics

import com.atsuishio.superbwarfare.data.vehicle.subdata.OBBInfo
import com.atsuishio.superbwarfare.entity.vehicle.model.VehicleSkeleton
import com.atsuishio.superbwarfare.entity.vehicle.turret.TurretFireControl
import com.atsuishio.superbwarfare.physics.tracked.CompiledTurretMechanism
import com.atsuishio.superbwarfare.physics.tracked.TrackedVehicleSpec
import com.atsuishio.superbwarfare.tools.OBB
import net.minecraft.world.phys.Vec2
import net.minecraft.world.phys.Vec3
import org.joml.Quaternionf
import org.joml.Vector3d

/** The authored vehicle values the gun mount geometry is resolved from. */
internal data class ArticulationSource(
    /** Turret ring in the vehicle data frame, metres; null for a vehicle without a turret. */
    val turretPos: Vec3?,
    /** Barrel trunnion relative to [turretPos], metres. */
    val barrelPos: Vec3,
    /** All vehicle boxes; only those with a `Turret` or `Barrel` transform / bone are used. */
    val obb: List<OBBInfo>,
    /** Authored `TurretYawRange`, degrees. */
    val yawRangeDeg: Vec2,
    /** Authored `BarrelPitchRange` as `[depression, elevation]` limits, degrees. */
    val pitchRangeDeg: Vec2,
    /** Authored `TurnSpeed` `[pitch, yaw]`, degrees per game tick; null keeps the servo defaults. */
    val traverseDegPerTick: Vec2? = null,
    /** Authored initial yaw (`DefaultBarrelDirection.y`, degrees) added to finite yaw stops. */
    val initialYawDeg: Float = 0f,
    /** Optional seat-level yaw clamp `[minYaw, maxYaw]` intersected with finite turret stops. */
    val seatYawRangeDeg: Vec2? = null,
    /** Main turret id in `Turrets` list (default `"main"`). */
    val mainTurretId: String = "main",
    /** Optional yaw bone name for skeleton-driven OBB classification. */
    val yawBone: String? = null,
    /** Optional pitch bone name for skeleton-driven OBB classification. */
    val pitchBone: String? = null,
    /** Optional bind-pose cube provider for skeleton-driven OBBs (`OBBInfo.bone`). */
    val boneCubes: (String) -> List<VehicleSkeleton.BindCube>? = { null },
    /** Optional bone ancestry query: `(bone, ancestor) -> Boolean`. */
    val isUnderBone: (String, String) -> Boolean = { _, _ -> false },
    /** Optional turret ring bind pitch tilt (degrees, +X lowers muzzle). */
    val mountPitchDeg: Float = 0f,
    /** Optional turret ring bind roll tilt (degrees, +Z tilts right). */
    val mountRollDeg: Float = 0f,
)

/**
 * Turns authored turret data into the joint specs physics assembles. It needs no entity
 * and no Minecraft registry, so the production values can be resolved in unit tests.
 */
internal object ArticulationResolver {
    /** An authored yaw range at least this wide (degrees) is a free-spinning turret with no end stops. */
    private const val CONTINUOUS_YAW_DEGREES = 359.5f

    /**
     * Build the articulated turret/barrel specs. Some vehicles author the whole
     * rotating assembly under "Barrel" without a separate "Turret" entry; in
     * that case the barrel parts are carried by the turret body so the assembly
     * still yaws, and the (turret-relative) barrel pivot is folded into the
     * part centres.
     */
    fun resolve(
        source: ArticulationSource,
        chassisCenter: Vec3,
        mechanism: CompiledTurretMechanism? = null,
    ): Pair<ArticulationSpec?, ArticulationSpec?> {
        val turretPos = source.turretPos ?: return null to null
        // 骨骼绑定盒位于车体坐标中，已经含有炮座安装倾角；物理炮塔连杆会再次施加安装倾角。
        // 因此骨骼盒必须先转回关节局部坐标，确保安装角只生效一次。
        val inverseMount = Quaternionf()
        if (source.mountPitchDeg.isFinite() && source.mountPitchDeg != 0f) {
            inverseMount.rotateX(Math.toRadians(source.mountPitchDeg.toDouble()).toFloat())
        }
        if (source.mountRollDeg.isFinite() && source.mountRollDeg != 0f) {
            inverseMount.rotateZ(Math.toRadians(source.mountRollDeg.toDouble()).toFloat())
        }
        inverseMount.conjugate()
        val turretParts = parts(
            source,
            isBarrel = false,
            pivotInVehicle = turretPos,
            turretPos = turretPos,
            inverseMount = inverseMount,
        )
        val barrelParts = parts(
            source,
            isBarrel = true,
            pivotInVehicle = turretPos.add(source.barrelPos),
            turretPos = turretPos,
            inverseMount = inverseMount,
        )
        val rawYaw = source.yawRangeDeg
        val initYaw = if (source.initialYawDeg.isFinite()) source.initialYawDeg else 0f
        fun shiftFinite(limit: Float): Float =
            if (limit <= -Float.MAX_VALUE / 2f || limit >= Float.MAX_VALUE / 2f) limit else limit + initYaw
        var yawMin = shiftFinite(rawYaw.x)
        var yawMax = shiftFinite(rawYaw.y)
        source.seatYawRangeDeg?.let { seatYaw ->
            if (seatYaw.x.isFinite() && seatYaw.y.isFinite() &&
                seatYaw.x > -Float.MAX_VALUE / 2f && seatYaw.y < Float.MAX_VALUE / 2f &&
                seatYaw.x < seatYaw.y
            ) {
                val seatMin = shiftFinite(seatYaw.x)
                val seatMax = shiftFinite(seatYaw.y)
                val lo = maxOf(yawMin, seatMin)
                val hi = minOf(yawMax, seatMax)
                if (lo <= hi) {
                    yawMin = lo
                    yawMax = hi
                }
            }
        }
        val pitch = source.pitchRangeDeg
        val continuousYaw = TurretFireControl.isContinuousYaw(yawMin, yawMax)
        // Servo limits come from the authored tracked `Turret` block; the defaults of ArticulationSpec
        // apply to every other vehicle.
        fun turretServo(carried: List<CollisionPart>): ArticulationSpec {
            val base = ArticulationSpec(
                turretPos.subtract(chassisCenter), carried, axis = 1,
                lowerLimit = Math.toRadians(yawMin.toDouble()),
                upperLimit = Math.toRadians(yawMax.toDouble()),
                continuous = continuousYaw,
                mountPitchRad = if (source.mountPitchDeg.isFinite()) Math.toRadians(source.mountPitchDeg.toDouble()) else 0.0,
                mountRollRad = if (source.mountRollDeg.isFinite()) Math.toRadians(source.mountRollDeg.toDouble()) else 0.0,
            )
            if (mechanism == null) return base.withTraverse(source.traverseDegPerTick?.y)
            return base.copy(
                maxRateRadPerS = mechanism.turretMaxRateRadPerS,
                maxAccelRadPerS2 = mechanism.turretMaxAccelRadPerS2,
                maxTorqueNm = mechanism.turretMaxTorqueNm,
            )
        }

        fun barrelServo(): ArticulationSpec {
            val base = ArticulationSpec(
                source.barrelPos, barrelParts, axis = 0,
                // turretXRot is positive when the muzzle drops, so the authored pitch range
                // [turretMinPitch (depression), turretMaxPitch (elevation)] maps to
                // turretXRot in [-turretMaxPitch, -turretMinPitch] (see MortarEntity, GeoVehicleRenderer).
                lowerLimit = Math.toRadians(-pitch.y.toDouble()),
                upperLimit = Math.toRadians(-pitch.x.toDouble()),
            )
            if (mechanism == null) return base.withTraverse(source.traverseDegPerTick?.x)
            return base.copy(
                maxRateRadPerS = mechanism.barrelMaxRateRadPerS,
                maxAccelRadPerS2 = mechanism.barrelMaxAccelRadPerS2,
                maxTorqueNm = mechanism.barrelMaxTorqueNm,
            )
        }

        return when {
            turretParts.isNotEmpty() ->
                turretServo(turretParts) to if (barrelParts.isNotEmpty()) barrelServo() else null
            barrelParts.isNotEmpty() ->
                // 仅有 Barrel OBB（如 fh_77bw / sodayo_pick_up_rocket / type_63）时，保留紧凑内置转台承担 yaw，
                // 并完整保留独立俯仰关节与真实 barrelParts 碰撞箱，确保炮管俯仰时碰撞箱紧贴模型抬仰。
                turretServo(listOf(CollisionPart(VIRTUAL_TURRET_HALF_EXTENTS, Vec3.ZERO))) to barrelServo()
            else -> null to null
        }
    }

    /** 仅含 Barrel OBB 的载具在 yaw 轴心处的紧凑内置转台占位盒（完全收在耳轴内不外凸）。 */
    private val VIRTUAL_TURRET_HALF_EXTENTS = Vec3(0.15, 0.10, 0.15)

    /** Servo limits that reach the authored [degPerTick] within [TRAVERSE_SPIN_UP_S]. */
    private fun ArticulationSpec.withTraverse(degPerTick: Float?): ArticulationSpec {
        if (degPerTick == null || !(degPerTick > 0f)) return this
        val rate = Math.toRadians(degPerTick.toDouble() * VehiclePhysicsUnits.TICKS_PER_SECOND)
        return copy(maxRateRadPerS = rate, maxAccelRadPerS2 = rate / TRAVERSE_SPIN_UP_S)
    }

    private const val TRAVERSE_SPIN_UP_S = 0.035

    /** Authored recoil slide of a tracked vehicle, in the runtime-facing form; null without a `BarrelRecoil` block. */
    fun barrelRecoil(tracked: TrackedVehicleSpec?): BarrelRecoilSpec? {
        val recoil = tracked?.barrelRecoil ?: return null
        return BarrelRecoilSpec(
            maxStrokeM = recoil.maxStrokeM,
            stiffnessNPerM = recoil.stiffnessNPerM,
            recoilDampingNsPerM = recoil.recoilDampingNsPerM,
            returnDampingNsPerM = recoil.returnDampingNsPerM,
            preloadN = recoil.preloadN,
            maxForceN = recoil.maxForceN,
            recoilImpulseNs = recoil.recoilImpulseNs,
            recoilBone = recoil.recoilBone,
            turretMassKg = tracked.turretMechanism?.turretMassKg?.takeIf { it > 0.0 },
            cradleMassKg = tracked.turretMechanism?.cradleMassKg?.takeIf { it > 0.0 },
            recoilMassKg = recoil.recoilMassKg.takeIf { it > 0.0 },
            recoilFactor = recoil.recoilFactor,
            useExplicitImpulse = recoil.useExplicitImpulse,
        )
    }

    private fun parts(
        source: ArticulationSource,
        isBarrel: Boolean,
        pivotInVehicle: Vec3,
        turretPos: Vec3,
        inverseMount: Quaternionf,
    ): List<CollisionPart> {
        val out = ArrayList<CollisionPart>()
        val mainId = source.mainTurretId.ifBlank { "main" }
        val expectedTransform = if (isBarrel) "Barrel" else "Turret"
        val scopedTransform = "$expectedTransform:$mainId"

        for (info in source.obb) {
            if (info.part == OBB.Part.INTERACTIVE) continue
            val bone = info.bone
            if (bone != null) {
                val belongsToMainTurret = info.turretId.equals(mainId, ignoreCase = true) ||
                    (info.turretId.isNullOrBlank() && info.part == OBB.Part.TURRET) ||
                    (source.yawBone != null && source.isUnderBone(bone, source.yawBone))
                if (!belongsToMainTurret) continue
                val boneIsBarrel = bone.contains("barrel", ignoreCase = true) ||
                    (source.pitchBone != null && source.isUnderBone(bone, source.pitchBone))
                if (boneIsBarrel != isBarrel) continue
                val cubes = source.boneCubes(bone) ?: continue
                for (cube in cubes) {
                    val h = cube.halfExtents
                    val c = cube.center
                    if (!h.isFinite || !c.isFinite || h.x <= .001 || h.y <= .001 || h.z <= .001) continue
                    val localCenter = Vector3d(c.x, c.y, c.z)
                        .sub(turretPos.x, turretPos.y, turretPos.z)
                    inverseMount.transform(localCenter)
                    if (isBarrel) localCenter.sub(source.barrelPos.x, source.barrelPos.y, source.barrelPos.z)
                    val bindRotation = Quaternionf(
                        cube.rotation.x.toFloat(),
                        cube.rotation.y.toFloat(),
                        cube.rotation.z.toFloat(),
                        cube.rotation.w.toFloat(),
                    ).takeIf { it.isFinite && it.lengthSquared() > 1e-6f }?.normalize() ?: Quaternionf()
                    val localRotation = Quaternionf(inverseMount).mul(bindRotation).normalize()
                    out += CollisionPart(
                        half = Vec3(h.x, h.y, h.z),
                        center = Vec3(localCenter.x, localCenter.y, localCenter.z),
                        rotation = localRotation,
                    )
                }
                continue
            }

            val tr = info.transform
            if (tr == null || tr.equals("Default", ignoreCase = true)) {
                // 兼容如 mi_28 机头炮塔：声明了 Part=Turret & Turret=main 但未指定 Transform（默认 Default，坐标在车体局部系）
                if (!isBarrel && info.part == OBB.Part.TURRET &&
                    (info.turretId.equals(mainId, ignoreCase = true) || info.turretId.isNullOrBlank())
                ) {
                    val half = info.size
                    if (half.x.isFinite() && half.y.isFinite() && half.z.isFinite() &&
                        half.x > .001 && half.y > .001 && half.z > .001
                    ) {
                        out += CollisionPart(
                            half = half,
                            center = info.position.subtract(pivotInVehicle),
                            rotation = Quaternionf()
                                .rotateY(Math.toRadians(info.customRotate.y.toDouble()).toFloat())
                                .rotateX(Math.toRadians(info.customRotate.x.toDouble()).toFloat())
                                .rotateZ(Math.toRadians(info.customRotate.z.toDouble()).toFloat()),
                        )
                    }
                }
                continue
            }
            val matches = tr.equals(expectedTransform, ignoreCase = true) ||
                tr.equals(scopedTransform, ignoreCase = true)
            if (!matches) continue
            val half = info.size
            if (!half.x.isFinite() || !half.y.isFinite() || !half.z.isFinite() ||
                half.x <= .001 || half.y <= .001 || half.z <= .001
            ) continue
            out += CollisionPart(
                half = half,
                center = info.position,
                rotation = Quaternionf()
                    .rotateY(Math.toRadians(info.customRotate.y.toDouble()).toFloat())
                    .rotateX(Math.toRadians(info.customRotate.x.toDouble()).toFloat())
                    .rotateZ(Math.toRadians(info.customRotate.z.toDouble()).toFloat()),
            )
        }
        return out
    }
}
