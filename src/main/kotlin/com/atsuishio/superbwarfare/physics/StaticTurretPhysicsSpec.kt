package com.atsuishio.superbwarfare.physics

import com.atsuishio.superbwarfare.api.physics.VehiclePhysicsModel
import com.atsuishio.superbwarfare.api.physics.VehiclePhysicsRegistry
import com.atsuishio.superbwarfare.tools.OBB
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import net.minecraft.world.phys.Vec3
import org.joml.Quaterniond
import org.joml.Quaternionf
import org.joml.Vector3d
import kotlin.math.abs

internal object StaticTurretPhysicsPolicy : NativePhysicsPolicy<StaticTurretPhysicsProfile>({ it.isStaticTurret }) {
    const val RECOIL_RENDER_BONE: String = "barrel"

    override fun build(
        id: String, massKg: Float, model: VehiclePhysicsModel, settings: VehiclePhysicsSettings,
    ) = StaticTurretPhysicsProfile(id, massKg, settings.staticTurret)

    fun hasPhysicalRecoilSlide(id: String) = admits(id) && VehiclePhysicsRegistry.settingsFor(id).staticTurret.recoil != null

    private const val BASE_YAW_TORQUE_PER_KG = 200_000f / 61_400f
    private const val BASE_PITCH_TORQUE_PER_KG = 350_000f / 61_400f
    /**
     * 按整车质量与可动件尺度换算偏航/俯仰伺服的最大力矩（N·m）。
     * Mk42 沿用已标定的 200,000 / 350,000 N·m；其余 50 kg～2,774 t 炮台按质量与力臂等比缩放，
     * 避免小质量迫击炮/陶氏因力矩过大炸飞，也避免巨型炮台因力矩不足无法抬管。
     */
    fun resolveServoTorquesNm(
        profile: StaticTurretPhysicsProfile,
        turretReachM: Double,
        barrelReachM: Double,
    ): Pair<Float, Float> {
        val baseYaw = maxOf(250f, profile.massKg * BASE_YAW_TORQUE_PER_KG)
        val basePitch = maxOf(400f, profile.massKg * BASE_PITCH_TORQUE_PER_KG)
        val turretScale = (turretReachM.coerceAtLeast(0.0) / 2.5).coerceAtLeast(1.0).toFloat()
        val barrelScale = (barrelReachM.coerceAtLeast(0.0) / 2.5).coerceAtLeast(1.0).toFloat()
        return (profile.settings.yawTorqueNm ?: maxOf(250f, baseYaw * turretScale)) to
            (profile.settings.pitchTorqueNm ?: maxOf(400f, basePitch * barrelScale))
    }
}

/**
 * 独立耳轴—炮管后坐滑台的静态参数配置；为 null 时表示三刚体两关节装配（无滑台）。
 */
@Serializable
data class StaticTurretRecoilConfig(
    @SerialName("Bone") val recoilBone: String = StaticTurretPhysicsPolicy.RECOIL_RENDER_BONE,
    @SerialName("MaxStrokeM") val maxStrokeM: Float = 0.55f,
    @SerialName("StiffnessNPerM") val stiffnessNPerM: Float = 360_000f,
    @SerialName("DampingNsPerM") val dampingNsPerM: Float = 38_000f,
) {
    init {
        require(recoilBone.isNotBlank())
        require(maxStrokeM.isFinite() && maxStrokeM > 0f)
        require(stiffnessNPerM.isFinite() && stiffnessNPerM > 0f)
        require(dampingNsPerM.isFinite() && dampingNsPerM >= 0f)
    }
}

/**
 * 某型固定炮台的高层载具级物理规格（仅保留因车型而异的属性）。
 * 阻尼、弹性、休眠阈值与 CCD 等求解器底层参数固定在 [VehicleBody] 内部，不作为车型配置暴露。
 */
internal data class StaticTurretPhysicsProfile(
    val vehicleId: String,
    val massKg: Float,
    val settings: StaticTurretSettings,
) {
    val friction get() = settings.friction
    val recoilConfig get() = settings.recoil
    val recoilMaxStrokeM: Float get() = recoilConfig?.maxStrokeM ?: 0f
    val recoilStiffnessNPerM: Float get() = recoilConfig?.stiffnessNPerM ?: 0f
    val recoilDampingNsPerM: Float get() = recoilConfig?.dampingNsPerM ?: 0f

    init {
        require(vehicleId.isNotBlank())
        require(massKg.isFinite() && massKg > 0f)
        require(friction.isFinite() && friction >= 0f)
    }

}

/** 独立耳轴与滑台计划；仅在四刚体后坐滑台装配中存在。 */
internal data class NativeRecoilSlidePlan(
    val trunnion: NativeHullPlan,
    val recoilBone: String,
    val maxStrokeM: Float,
    val stiffnessNPerM: Float,
    val dampingNsPerM: Float,
)

/**
 * 固定炮台原生装配的静态计划：车体、偏航炮塔、俯仰炮管（及可选独立耳轴），
 * 偏航、俯仰（及可选后坐滑台）关节的枢轴/限位，以及原生旋转伺服参数。
 *
 * Mass and local centers are resolved from the boxes belonging to each body.
 * 坐标均为载具数据/OBB 坐标系中的绑定姿态位置。
 */
internal data class NativeTurretMountPlan(
    val hull: NativeHullPlan,
    val turret: NativeHullPlan,
    val barrel: NativeHullPlan,
    val yawPivot: Vector3d,
    val pitchPivot: Vector3d,
    /** null 表示连续偏航，没有机械端限位。 */
    val yawLowerRad: Float?,
    val yawUpperRad: Float?,
    val pitchLowerRad: Float,
    val pitchUpperRad: Float,
    val initialYawRad: Float,
    val initialPitchRad: Float,
    val yawMaxRateRadPerS: Float,
    val pitchMaxRateRadPerS: Float,
    val yawMaxTorqueNm: Float,
    val pitchMaxTorqueNm: Float,
    val recoil: NativeRecoilSlidePlan? = null,
    /** 无人控制时是否保持伺服自锁；false 时关闭旋转电机，改由关节自带粘性阻尼约束自由摆动。 */
    val unmannedLock: Boolean = true,
    val rotationReaction: Boolean = false,
    /** 无人自由摆动时偏航关节的粘性阻尼系数（N·m·s/rad）。 */
    val freeYawDampingNmsPerRad: Float = 0f,
    /** 无人自由摆动时俯仰关节的粘性阻尼系数（N·m·s/rad）。 */
    val freePitchDampingNmsPerRad: Float = 0f,
) {
    val trunnion: NativeHullPlan? get() = recoil?.trunnion
    val pitchBody: NativeHullPlan get() = recoil?.trunnion ?: barrel
    val hasRecoilSlide: Boolean get() = recoil != null
    val bodyCount: Int get() = if (recoil != null) 4 else 3
    val jointCount: Int get() = if (recoil != null) 3 else 2
    val recoilBone: String get() = recoil?.recoilBone ?: ""
    val recoilMaxStrokeM: Float get() = recoil?.maxStrokeM ?: 0f
    val recoilStiffnessNPerM: Float get() = recoil?.stiffnessNPerM ?: 0f
    val recoilDampingNsPerM: Float get() = recoil?.dampingNsPerM ?: 0f
    val totalMassKg: Float
        get() = hull.massKg + turret.massKg + (recoil?.trunnion?.massKg ?: 0f) + barrel.massKg
    val allBoxes: List<NativeHullBox>
        get() = buildList {
            addAll(hull.boxes)
            addAll(turret.boxes)
            recoil?.trunnion?.boxes?.let(::addAll)
            addAll(barrel.boxes)
        }

    companion object {
        /**
         * 由三组（无滑台）或四组（带独立耳轴滑台）绑定盒体与模型派生的枢轴创建计划。
         * 任何一个必需部件缺失、退化或参数非有限都返回 null，由调用方走既有拒绝路径。
         */
        fun fromBindBoxes(
            hullBoxes: List<NativeHullBox>,
            turretBoxes: List<NativeHullBox>,
            trunnionBoxes: List<NativeHullBox>? = null,
            barrelBoxes: List<NativeHullBox>,
            totalMassKg: Float,
            yawPivot: Vector3d,
            pitchPivot: Vector3d,
            yawRangeDeg: Pair<Float, Float>?,
            pitchRangeDeg: Pair<Float, Float>,
            initialYawDeg: Float,
            initialPitchDeg: Float,
            yawTurnDegPerTick: Float,
            pitchTurnDegPerTick: Float,
            yawMaxTorqueNm: Float,
            pitchMaxTorqueNm: Float,
            centerOffset: Vector3d = Vector3d(),
            recoilBone: String = StaticTurretPhysicsPolicy.RECOIL_RENDER_BONE,
            recoilMaxStrokeM: Float = 0.55f,
            recoilStiffnessNPerM: Float = 360_000f,
            recoilDampingNsPerM: Float = 38_000f,
            unmannedLock: Boolean = true,
            rotationReaction: Boolean = false,
        ): NativeTurretMountPlan? {
            if (!totalMassKg.isFinite() || totalMassKg <= 0f) return null
            if (!yawPivot.isFinite || !pitchPivot.isFinite) return null
            if (!initialYawDeg.isFinite() || !initialPitchDeg.isFinite()) return null
            if (yawTurnDegPerTick <= 0f || pitchTurnDegPerTick <= 0f ||
                !yawTurnDegPerTick.isFinite() || !pitchTurnDegPerTick.isFinite()
            ) return null
            if (yawMaxTorqueNm <= 0f || pitchMaxTorqueNm <= 0f ||
                !yawMaxTorqueNm.isFinite() || !pitchMaxTorqueNm.isFinite()
            ) return null
            val hasSlide = trunnionBoxes != null
            if (hasSlide) {
                if (recoilBone.isBlank() || !recoilMaxStrokeM.isFinite() || recoilMaxStrokeM <= 0f ||
                    !recoilStiffnessNPerM.isFinite() || recoilStiffnessNPerM <= 0f ||
                    !recoilDampingNsPerM.isFinite() || recoilDampingNsPerM < 0f
                ) return null
            }
            if (pitchRangeDeg.first > pitchRangeDeg.second ||
                !pitchRangeDeg.first.isFinite() || !pitchRangeDeg.second.isFinite()
            ) return null

            val hullShape = NativeHullPlan.fromBindBoxes(hullBoxes, centerOffset) ?: return null
            val turretShape = NativeHullPlan.fromBindBoxes(turretBoxes) ?: return null
            val trunnionShape = if (hasSlide) NativeHullPlan.fromBindBoxes(trunnionBoxes!!) ?: return null else null
            val barrelShape = NativeHullPlan.fromBindBoxes(barrelBoxes) ?: return null
            if (!massMatches(totalMassKg, hullShape.massKg + turretShape.massKg +
                    barrelShape.massKg + (trunnionShape?.massKg ?: 0f))) return null

            val yawLower: Float?
            val yawUpper: Float?
            if (yawRangeDeg == null) {
                yawLower = null
                yawUpper = null
            } else {
                val lo = yawRangeDeg.first
                val hi = yawRangeDeg.second
                if (!lo.isFinite() || !hi.isFinite() || lo > hi) return null
                yawLower = Math.toRadians(lo.toDouble()).toFloat()
                yawUpper = Math.toRadians(hi.toDouble()).toFloat()
            }
            val pitchLower = Math.toRadians(pitchRangeDeg.first.toDouble()).toFloat()
            val pitchUpper = Math.toRadians(pitchRangeDeg.second.toDouble()).toFloat()
            val clampedInitialPitch = Math.toRadians(initialPitchDeg.toDouble()).toFloat()
                .coerceIn(pitchLower, pitchUpper)
            val rawInitialYaw = Math.toRadians(initialYawDeg.toDouble()).toFloat()
            val clampedInitialYaw = if (yawLower != null && yawUpper != null) {
                rawInitialYaw.coerceIn(yawLower, yawUpper)
            } else {
                rawInitialYaw
            }

            val recoilPlan = if (trunnionShape != null) {
                NativeRecoilSlidePlan(
                    trunnion = trunnionShape,
                    recoilBone = recoilBone,
                    maxStrokeM = recoilMaxStrokeM,
                    stiffnessNPerM = recoilStiffnessNPerM,
                    dampingNsPerM = recoilDampingNsPerM,
                )
            } else null

            val resolvedTurret = turretShape
            val resolvedBarrel = barrelShape
            val (freeYawDamping, freePitchDamping) = if (unmannedLock) {
                0f to 0f
            } else {
                computeFreeJointDampingNmsPerRad(resolvedTurret, resolvedBarrel, yawPivot, pitchPivot)
            }

            return NativeTurretMountPlan(
                hull = hullShape,
                turret = resolvedTurret,
                barrel = resolvedBarrel,
                yawPivot = yawPivot,
                pitchPivot = pitchPivot,
                yawLowerRad = yawLower,
                yawUpperRad = yawUpper,
                pitchLowerRad = pitchLower,
                pitchUpperRad = pitchUpper,
                initialYawRad = clampedInitialYaw,
                initialPitchRad = clampedInitialPitch,
                // 数据 TurnSpeed 的单位是度/游戏 tick。
                yawMaxRateRadPerS = Math.toRadians(yawTurnDegPerTick.toDouble() * 20.0).toFloat(),
                pitchMaxRateRadPerS = Math.toRadians(pitchTurnDegPerTick.toDouble() * 20.0).toFloat(),
                yawMaxTorqueNm = yawMaxTorqueNm,
                pitchMaxTorqueNm = pitchMaxTorqueNm,
                recoil = recoilPlan,
                unmannedLock = unmannedLock,
                rotationReaction = rotationReaction,
                freeYawDampingNmsPerRad = freeYawDamping,
                freePitchDampingNmsPerRad = freePitchDamping,
            )
        }

        /**
         * 由已经确定质量与质心的车体、偏航炮塔、俯仰炮管（及可选耳轴滑台）直接拼装炮塔挂载计划，
         * 供轮式/履带等带行走机构的复合载具复用，使车体质心与总质量严格闭环。
         */
        fun fromResolvedParts(
            hull: NativeHullPlan,
            turret: NativeHullPlan,
            barrel: NativeHullPlan,
            yawPivot: Vector3d,
            pitchPivot: Vector3d,
            yawRangeDeg: Pair<Float, Float>?,
            pitchRangeDeg: Pair<Float, Float>,
            initialYawDeg: Float,
            initialPitchDeg: Float,
            yawTurnDegPerTick: Float,
            pitchTurnDegPerTick: Float,
            yawMaxTorqueNm: Float,
            pitchMaxTorqueNm: Float,
            recoil: NativeRecoilSlidePlan? = null,
            unmannedLock: Boolean = true,
            rotationReaction: Boolean = false,
        ): NativeTurretMountPlan? {
            if (!yawPivot.isFinite || !pitchPivot.isFinite) return null
            if (!initialYawDeg.isFinite() || !initialPitchDeg.isFinite()) return null
            if (yawTurnDegPerTick <= 0f || pitchTurnDegPerTick <= 0f ||
                !yawTurnDegPerTick.isFinite() || !pitchTurnDegPerTick.isFinite()
            ) return null
            if (yawMaxTorqueNm <= 0f || pitchMaxTorqueNm <= 0f ||
                !yawMaxTorqueNm.isFinite() || !pitchMaxTorqueNm.isFinite()
            ) return null
            if (pitchRangeDeg.first > pitchRangeDeg.second ||
                !pitchRangeDeg.first.isFinite() || !pitchRangeDeg.second.isFinite()
            ) return null

            val yawLower: Float?
            val yawUpper: Float?
            if (yawRangeDeg == null) {
                yawLower = null
                yawUpper = null
            } else {
                val lo = yawRangeDeg.first
                val hi = yawRangeDeg.second
                if (!lo.isFinite() || !hi.isFinite() || lo > hi) return null
                yawLower = Math.toRadians(lo.toDouble()).toFloat()
                yawUpper = Math.toRadians(hi.toDouble()).toFloat()
            }
            val pitchLower = Math.toRadians(pitchRangeDeg.first.toDouble()).toFloat()
            val pitchUpper = Math.toRadians(pitchRangeDeg.second.toDouble()).toFloat()
            val clampedInitialPitch = Math.toRadians(initialPitchDeg.toDouble()).toFloat()
                .coerceIn(pitchLower, pitchUpper)
            val rawInitialYaw = Math.toRadians(initialYawDeg.toDouble()).toFloat()
            val clampedInitialYaw = if (yawLower != null && yawUpper != null) {
                rawInitialYaw.coerceIn(yawLower, yawUpper)
            } else {
                rawInitialYaw
            }

            val resolvedBarrel = barrel
            val (freeYawDamping, freePitchDamping) = if (unmannedLock) {
                0f to 0f
            } else {
                computeFreeJointDampingNmsPerRad(turret, resolvedBarrel, yawPivot, pitchPivot)
            }

            return NativeTurretMountPlan(
                hull = hull,
                turret = turret,
                barrel = resolvedBarrel,
                yawPivot = yawPivot,
                pitchPivot = pitchPivot,
                yawLowerRad = yawLower,
                yawUpperRad = yawUpper,
                pitchLowerRad = pitchLower,
                pitchUpperRad = pitchUpper,
                initialYawRad = clampedInitialYaw,
                initialPitchRad = clampedInitialPitch,
                yawMaxRateRadPerS = Math.toRadians(yawTurnDegPerTick.toDouble() * 20.0).toFloat(),
                pitchMaxRateRadPerS = Math.toRadians(pitchTurnDegPerTick.toDouble() * 20.0).toFloat(),
                yawMaxTorqueNm = yawMaxTorqueNm,
                pitchMaxTorqueNm = pitchMaxTorqueNm,
                recoil = recoil,
                unmannedLock = unmannedLock,
                rotationReaction = rotationReaction,
                freeYawDampingNmsPerRad = freeYawDamping,
                freePitchDampingNmsPerRad = freePitchDamping,
            )
        }

        private const val FREE_YAW_DECAY_PER_S = 0.40
        private const val FREE_PITCH_DECAY_PER_S = 0.65
        private const val MIN_FREE_JOINT_DAMPING = 0.2f

        /**
         * 按偏航/俯仰部件围绕枢轴的等效转动惯量自动标定无人自由态的关节粘性阻尼系数（N·m·s/rad）。
         */
        internal fun computeFreeJointDampingNmsPerRad(
            turret: NativeHullPlan,
            barrel: NativeHullPlan,
            yawPivot: Vector3d,
            pitchPivot: Vector3d,
        ): Pair<Float, Float> {
            val yawInertia = turret.massBoxes.inertiaAt(yawPivot).m11() +
                barrel.massBoxes.inertiaAt(yawPivot).m11()
            val pitchInertia = barrel.massBoxes.inertiaAt(pitchPivot).m00()
            val yawDamping = (yawInertia * FREE_YAW_DECAY_PER_S).toFloat().coerceAtLeast(MIN_FREE_JOINT_DAMPING)
            val pitchDamping = (pitchInertia * FREE_PITCH_DECAY_PER_S).toFloat().coerceAtLeast(MIN_FREE_JOINT_DAMPING)
            return yawDamping to pitchDamping
        }
    }
}

/** 载具局部坐标系下各刚体在初始关节角（含非零初始俯仰/偏航）时的质心位置与局部旋转。 */
internal data class InitialPartPose(
    val centerLocal: Vector3d,
    val rotationLocal: Quaterniond,
)

internal data class InitialTurretMountPoses(
    val hull: InitialPartPose,
    val turret: InitialPartPose,
    val trunnion: InitialPartPose?,
    val barrel: InitialPartPose,
)

/**
 * 将绑定姿态下的炮塔、耳轴和炮管绕各自关节枢轴旋转到初始偏航/俯仰角，
 * 确保迫击炮（默认仰角 -70°）等非零初角炮台在首步就落在关节限位内，不产生初始限位弹跳。
 *
 * 若为炮塔叠炮塔/遥控武器站，传入父炮塔的绑定质心 [parentBindCenter] 与初始位姿 [parentInitialPose]，
 * 子炮塔所有部件会先相对父炮塔转动，再叠加到父炮塔的初始旋转和位置上。
 */
internal fun computeInitialTurretMountPoses(
    mount: NativeTurretMountPlan,
    parentBindCenter: Vector3d? = null,
    parentInitialPose: InitialPartPose? = null,
): InitialTurretMountPoses {
    val qYaw = Quaterniond().rotateY(mount.initialYawRad.toDouble())
    val qPitch = Quaterniond().rotateX(mount.initialPitchRad.toDouble())
    val qBarrel = Quaterniond(qYaw).mul(qPitch).normalize()

    val turretOffset = Vector3d(mount.turret.massCenter).sub(mount.yawPivot)
    val turretCenter = Vector3d(mount.yawPivot).add(qYaw.transform(turretOffset))

    val pitchPivotOffset = Vector3d(mount.pitchPivot).sub(mount.yawPivot)
    val pitchPivotAfterYaw = Vector3d(mount.yawPivot).add(qYaw.transform(pitchPivotOffset))

    val trunnionPose = mount.recoil?.trunnion?.let { trunnion ->
        val offset = Vector3d(trunnion.massCenter).sub(mount.pitchPivot)
        InitialPartPose(
            centerLocal = Vector3d(pitchPivotAfterYaw).add(qBarrel.transform(offset)),
            rotationLocal = Quaterniond(qBarrel),
        )
    }

    val barrelOffset = Vector3d(mount.barrel.massCenter).sub(mount.pitchPivot)
    val barrelCenter = Vector3d(pitchPivotAfterYaw).add(qBarrel.transform(barrelOffset))

    fun composeWithParent(pose: InitialPartPose): InitialPartPose {
        if (parentBindCenter == null || parentInitialPose == null) return pose
        val rel = Vector3d(pose.centerLocal).sub(parentBindCenter)
        val composedCenter = Vector3d(parentInitialPose.centerLocal).add(parentInitialPose.rotationLocal.transform(rel))
        val composedRot = Quaterniond(parentInitialPose.rotationLocal).mul(pose.rotationLocal).normalize()
        return InitialPartPose(composedCenter, composedRot)
    }

    return InitialTurretMountPoses(
        hull = InitialPartPose(Vector3d(mount.hull.massCenter), Quaterniond()),
        turret = composeWithParent(InitialPartPose(turretCenter, qYaw)),
        trunnion = trunnionPose?.let(::composeWithParent),
        barrel = composeWithParent(InitialPartPose(barrelCenter, qBarrel)),
    )
}

/**
 * Mk42 的 `obb_barrel` 绑定盒同时涵盖俯仰摇架和管身：把纵向尺寸较短的耳轴段留给
 * 俯仰刚体，其余较长的管身盒全部归后坐炮管。资产仍只有该骨骼与两个盒，不要求修改模型。
 * 输入不足两个盒时返回 null，由装配直接拒绝。
 */
internal fun splitBarrelAssemblyBoxes(
    boxes: List<NativeHullBox>,
): Pair<List<NativeHullBox>, List<NativeHullBox>>? {
    if (boxes.size < 2) return null
    var trunnionIndex = 0
    for (i in 1 until boxes.size) {
        if (boxes[i].halfExtents.z < boxes[trunnionIndex].halfExtents.z) trunnionIndex = i
    }
    val trunnion = boxes[trunnionIndex]
    val barrel = boxes.filterIndexed { index, _ -> index != trunnionIndex }
    if (barrel.isEmpty()) return null
    return listOf(trunnion) to barrel
}

/**
 * 载具根/OBB 坐标系中一个已建模的碰撞盒，已换算为方块单位。它是纯数据，
 * 因此无需启动 Minecraft 或加载原生 Bullet 也能测试复合形状布局。
 */
internal data class NativeHullBox(
    val center: Vector3d,
    val halfExtents: Vector3d,
    val rotation: Quaterniond,
    val massKg: Double = 0.0,
    /** Include the bind pose in mass properties, but let AnimatedHull supply the live collider. */
    val animated: Boolean = false,
) {
    init {
        require(center.isFinite && halfExtents.isFinite && rotation.isFinite)
        require(rotation.lengthSquared() > 1.0e-12)
        require(halfExtents.x > 0.0 && halfExtents.y > 0.0 && halfExtents.z > 0.0)
    }
}

/**
 * 原生壳体复合形状的不可变局部布局。
 * Bullet uses the mass-weighted local center plus the authored hull offset.
 * Child shapes and root transforms compensate for this displacement.
 */
internal data class NativeHullPlan(
    val boxes: List<NativeHullBox>,
    val massCenter: Vector3d,
    val massKg: Float,
    /** 围绕 [massCenter] 的保守包围半径，用于地形预热。 */
    val boundingRadius: Double,
    val massBoxes: List<NativeHullBox> = boxes,
) {
    fun clipHull(pose: NativeRootSample, start: Vec3, end: Vec3): Vec3? {
        val inverse = Quaternionf(pose.rotation).conjugate()
        val from = OBB.vec3ToVector3d(inverse.rotate(start.subtract(pose.position)))
        val to = OBB.vec3ToVector3d(inverse.rotate(end.subtract(pose.position)))
        var nearest: Vector3d? = null
        var distance = Double.POSITIVE_INFINITY
        for (box in boxes) {
            val obb = OBB(box.center, box.halfExtents, box.rotation, OBB.Part.EMPTY)
            val hit = obb.clip(from, to).orElse(null) ?: continue
            val d = from.distanceSquared(hit)
            if (d < distance) {
                nearest = hit
                distance = d
            }
        }
        return nearest?.let { pose.position.add(pose.rotation.rotate(OBB.vector3dToVec3(it))) }
    }

    companion object {
        private const val MIN_EXTENT = 1.0e-3

        fun fromBindBoxes(boxes: List<NativeHullBox>, offset: Vector3d = Vector3d()): NativeHullPlan? {
            if (boxes.isEmpty() || !offset.isFinite) return null
            val usable = boxes.filter {
                it.halfExtents.x > MIN_EXTENT && it.halfExtents.y > MIN_EXTENT && it.halfExtents.z > MIN_EXTENT
            }
            if (usable.isEmpty()) return null

            if (usable.size != boxes.size || usable.any { !it.massKg.isFinite() || it.massKg < 0.0 }) return null
            val massKg = usable.sumOf { it.massKg }
            if (!massKg.toFloat().isFinite() || massKg.toFloat() <= 0f) return null
            val center = Vector3d()
            for (box in usable) center.fma(box.massKg, box.center)
            center.div(massKg).add(offset)
            if (!center.isFinite) return null

            var radius = 0.0
            for (box in usable) {
                val reach = box.center.distance(center) + box.halfExtents.length()
                if (!reach.isFinite()) return null
                if (reach > radius) radius = reach
            }
            if (!radius.isFinite() || radius <= 0.0 || abs(radius) > 128.0) return null
            return NativeHullPlan(
                boxes = usable,
                massCenter = center,
                massKg = massKg.toFloat(),
                boundingRadius = radius,
            )
        }
    }
}
