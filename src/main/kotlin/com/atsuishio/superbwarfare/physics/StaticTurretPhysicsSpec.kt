package com.atsuishio.superbwarfare.physics

import org.joml.Quaterniond
import org.joml.Vector3d
import kotlin.math.abs

/**
 * 固定炮台的准入规则与原生材质硬编码标定。
 *
 * 这里刻意采用精确白名单，而非引擎类型/类别判断：其他所有固定炮台、火炮实体、
 * 残骸和附加模组载具仍走明确的拒绝路径，直到各自完成原生接入。
 * 除整车质量读取载具数据、角速度/限位读取炮塔数据外，其余物理标定暂留在本文件；
 * 是否接入数据驱动及字段形态留待仓库所有者决定。
 */
internal object StaticTurretPhysicsPolicy {
    const val MK42_ID: String = "superbwarfare:mk_42"
    const val HULL_BONE: String = "obb_body"
    const val TURRET_BONE: String = "obb_turret"
    const val CRADLE_BONE: String = "obb_barrel"
    const val RECOIL_RENDER_BONE: String = "barrel"

    private val ADMITTED_IDS: Set<String> = setOf(MK42_ID)

    fun admits(registryId: String?): Boolean = registryId != null && registryId in ADMITTED_IDS

    fun profileFor(registryId: String?, authoredMassTonnes: Float): StaticTurretPhysicsProfile? {
        if (registryId != MK42_ID) return null
        if (!authoredMassTonnes.isFinite() || authoredMassTonnes <= 0f) return null
        return StaticTurretPhysicsProfile.mk42(VehiclePhysicsUnits.massKg(authoredMassTonnes))
    }
}

/**
 * 某型建模炮台的原生材质参数。距离单位为方块/米，质量单位为千克，角度单位为弧度，
 * 阻尼值为 Bullet 使用的无量纲线性/角阻尼系数。
 */
internal data class StaticTurretPhysicsProfile(
    val vehicleId: String,
    val massKg: Float,
    val friction: Float,
    val restitution: Float,
    val linearDamping: Float,
    val angularDamping: Float,
    val linearSleepingThreshold: Float,
    val angularSleepingThreshold: Float,
    val ccdMotionThreshold: Float,
    val ccdSweptSphereRadius: Float,
    /** 偏航、俯仰伺服的最大输出力矩（N·m）。 */
    val yawServoMaxTorqueNm: Float = 200_000f,
    val pitchServoMaxTorqueNm: Float = 350_000f,
    /** 炮塔与俯仰架占整车质量的比例；其余归车体。固定炮台的底座质量远大于可动部分。 */
    val turretMassFraction: Float = 0.08f,
    /** 耳轴（俯仰摇架）与独立后坐炮管各占整车质量的比例；其余归车体。 */
    val trunnionMassFraction: Float = 0.006f,
    val barrelMassFraction: Float = 0.014f,
    /** 炮管相对耳轴的向后最大行程、复进弹簧刚度与阻尼，暂为 Mk42 硬编码标定。 */
    val recoilMaxStrokeM: Float = 0.55f,
    val recoilStiffnessNPerM: Float = 360_000f,
    val recoilDampingNsPerM: Float = 38_000f,
) {
    init {
        require(vehicleId.isNotBlank())
        require(massKg.isFinite() && massKg > 0f)
        require(friction.isFinite() && friction >= 0f)
        require(restitution.isFinite() && restitution in 0f..1f)
        require(linearDamping.isFinite() && linearDamping in 0f..1f)
        require(angularDamping.isFinite() && angularDamping in 0f..1f)
        require(linearSleepingThreshold.isFinite() && linearSleepingThreshold >= 0f)
        require(angularSleepingThreshold.isFinite() && angularSleepingThreshold >= 0f)
        require(ccdMotionThreshold.isFinite() && ccdMotionThreshold >= 0f)
        require(ccdSweptSphereRadius.isFinite() && ccdSweptSphereRadius >= 0f)
        require(yawServoMaxTorqueNm.isFinite() && yawServoMaxTorqueNm > 0f)
        require(pitchServoMaxTorqueNm.isFinite() && pitchServoMaxTorqueNm > 0f)
        require(turretMassFraction.isFinite() && turretMassFraction > 0f)
        require(trunnionMassFraction.isFinite() && trunnionMassFraction > 0f)
        require(barrelMassFraction.isFinite() && barrelMassFraction > 0f)
        require(turretMassFraction + trunnionMassFraction + barrelMassFraction < 1f)
        require(recoilMaxStrokeM.isFinite() && recoilMaxStrokeM > 0f)
        require(recoilStiffnessNPerM.isFinite() && recoilStiffnessNPerM > 0f)
        require(recoilDampingNsPerM.isFinite() && recoilDampingNsPerM >= 0f)
    }

    companion object {
        /**
         * 除整车质量外，Mk42 的其余物理标定暂硬编码，待仓库所有者决定如何接入数据驱动。
         * 总质量由载具 JSON 的 `Mass` 换算后传入；车体 90%、偏航炮塔 8%，
         * 原合并的俯仰架/炮管 2% 再按旧组合约定拆为耳轴 0.6%、后坐炮管 1.4%；
         * 偏航/俯仰伺服上限初调为 200000/350000 N·m。弹簧阻尼与最大行程沿用
         * 同一套暂定标定，拆分后以实测重新核对。摩擦系数刻意高于通用移动载具，
         * 让落地部署的固定炮台在常规转动与冲量下保持稳定。这里的比例和力矩是原生
         * 实测得到的初始标定值，并非旧 `StaticTurretSpec` 稳定器的移植。
         */
        fun mk42(massKg: Float): StaticTurretPhysicsProfile? {
            if (!massKg.isFinite() || massKg <= 0f) return null
            return StaticTurretPhysicsProfile(
                vehicleId = StaticTurretPhysicsPolicy.MK42_ID,
                massKg = massKg,
                friction = 1.2f,
                restitution = 0.0f,
                linearDamping = 0.05f,
                angularDamping = 0.2f,
                linearSleepingThreshold = 0.05f,
                angularSleepingThreshold = 0.05f,
                ccdMotionThreshold = 0.2f,
                ccdSweptSphereRadius = 0.08f,
            )
        }
    }
}

/**
 * Mk42 原生炮塔装配的静态计划：车体、炮塔、耳轴、炮管四个刚体的质量/碰撞盒，
 * 偏航、俯仰、后坐滑台三个关节的枢轴/限位，以及原生旋转伺服参数。
 *
 * 四个刚体的质量按显式比例拆分，总和与 [StaticTurretPhysicsProfile.massKg] 守恒。
 * 坐标均为载具数据/OBB 坐标系中的绑定姿态位置。
 */
internal data class NativeTurretMountPlan(
    val hull: NativeHullPlan,
    val turret: NativeHullPlan,
    val trunnion: NativeHullPlan,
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
    val recoilBone: String = StaticTurretPhysicsPolicy.RECOIL_RENDER_BONE,
    val recoilMaxStrokeM: Float = 0.55f,
    val recoilStiffnessNPerM: Float = 360_000f,
    val recoilDampingNsPerM: Float = 38_000f,
) {
    val totalMassKg: Float get() = hull.massKg + turret.massKg + trunnion.massKg + barrel.massKg

    companion object {
        /**
         * 由四组绑定盒体与模型派生的枢轴创建计划。任何一个部件缺失、退化或参数非有限
         * 都返回 null，由调用方走既有的装配拒绝路径，而不是退回纯逻辑炮塔。
         */
        fun fromBindBoxes(
            hullBoxes: List<NativeHullBox>,
            turretBoxes: List<NativeHullBox>,
            trunnionBoxes: List<NativeHullBox>,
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
            turretMassFraction: Float = 0.08f,
            trunnionMassFraction: Float = 0.006f,
            barrelMassFraction: Float = 0.014f,
            recoilBone: String = StaticTurretPhysicsPolicy.RECOIL_RENDER_BONE,
            recoilMaxStrokeM: Float = 0.55f,
            recoilStiffnessNPerM: Float = 360_000f,
            recoilDampingNsPerM: Float = 38_000f,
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
            if (!(turretMassFraction > 0f) || !(trunnionMassFraction > 0f) || !(barrelMassFraction > 0f) ||
                !turretMassFraction.isFinite() || !trunnionMassFraction.isFinite() || !barrelMassFraction.isFinite() ||
                turretMassFraction + trunnionMassFraction + barrelMassFraction >= 1f
            ) return null
            if (recoilBone.isBlank() || !recoilMaxStrokeM.isFinite() || recoilMaxStrokeM <= 0f ||
                !recoilStiffnessNPerM.isFinite() || recoilStiffnessNPerM <= 0f ||
                !recoilDampingNsPerM.isFinite() || recoilDampingNsPerM < 0f
            ) return null
            if (pitchRangeDeg.first > pitchRangeDeg.second ||
                !pitchRangeDeg.first.isFinite() || !pitchRangeDeg.second.isFinite()
            ) return null

            // 先以质量 1 生成只保留可用盒体的布局，再按显式比例把总质量分给四个刚体。
            val hullShape = NativeHullPlan.fromBindBoxes(hullBoxes, 1f) ?: return null
            val turretShape = NativeHullPlan.fromBindBoxes(turretBoxes, 1f) ?: return null
            val trunnionShape = NativeHullPlan.fromBindBoxes(trunnionBoxes, 1f) ?: return null
            val barrelShape = NativeHullPlan.fromBindBoxes(barrelBoxes, 1f) ?: return null
            val turretMassKg = totalMassKg * turretMassFraction
            val trunnionMassKg = totalMassKg * trunnionMassFraction
            val barrelMassKg = totalMassKg * barrelMassFraction
            val hullMassKg = totalMassKg - turretMassKg - trunnionMassKg - barrelMassKg
            if (!(turretMassKg > 0f) || !(trunnionMassKg > 0f) || !(barrelMassKg > 0f) || !(hullMassKg > 0f)) return null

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

            return NativeTurretMountPlan(
                hull = hullShape.copy(massKg = hullMassKg),
                turret = turretShape.copy(massKg = turretMassKg),
                trunnion = trunnionShape.copy(massKg = trunnionMassKg),
                barrel = barrelShape.copy(massKg = barrelMassKg),
                yawPivot = yawPivot,
                pitchPivot = pitchPivot,
                yawLowerRad = yawLower,
                yawUpperRad = yawUpper,
                pitchLowerRad = Math.toRadians(pitchRangeDeg.first.toDouble()).toFloat(),
                pitchUpperRad = Math.toRadians(pitchRangeDeg.second.toDouble()).toFloat(),
                initialYawRad = Math.toRadians(initialYawDeg.toDouble()).toFloat(),
                initialPitchRad = Math.toRadians(initialPitchDeg.toDouble()).toFloat(),
                // 数据 TurnSpeed 的单位是度/游戏 tick。
                yawMaxRateRadPerS = Math.toRadians(yawTurnDegPerTick.toDouble() * 20.0).toFloat(),
                pitchMaxRateRadPerS = Math.toRadians(pitchTurnDegPerTick.toDouble() * 20.0).toFloat(),
                yawMaxTorqueNm = yawMaxTorqueNm,
                pitchMaxTorqueNm = pitchMaxTorqueNm,
                recoilBone = recoilBone,
                recoilMaxStrokeM = recoilMaxStrokeM,
                recoilStiffnessNPerM = recoilStiffnessNPerM,
                recoilDampingNsPerM = recoilDampingNsPerM,
            )
        }
    }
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
) {
    init {
        require(center.isFinite && halfExtents.isFinite && rotation.isFinite)
        require(rotation.lengthSquared() > 1.0e-12)
        require(halfExtents.x > 0.0 && halfExtents.y > 0.0 && halfExtents.z > 0.0)
    }
}

/**
 * 原生壳体复合形状的不可变局部布局。
 *
 * Bullet 将刚体的变换原点视为质心，因此原生原点保持在壳体各盒体的体积加权质心，
 * 而非 Minecraft 实体的脚点。子盒体以 [massCenter] 重新居中；发布/读取位姿时
 * 再应用固定的刚体↔根原点偏移。
 */
internal data class NativeHullPlan(
    val boxes: List<NativeHullBox>,
    val massCenter: Vector3d,
    val massKg: Float,
    /** 围绕 [massCenter] 的保守包围半径，用于地形预热。 */
    val boundingRadius: Double,
) {
    companion object {
        private const val MIN_EXTENT = 1.0e-3

        fun fromBindBoxes(boxes: List<NativeHullBox>, massKg: Float): NativeHullPlan? {
            if (boxes.isEmpty() || !massKg.isFinite() || massKg <= 0f) return null
            val usable = boxes.filter {
                it.halfExtents.x > MIN_EXTENT && it.halfExtents.y > MIN_EXTENT && it.halfExtents.z > MIN_EXTENT
            }
            if (usable.isEmpty()) return null

            var totalVolume = 0.0
            var cx = 0.0
            var cy = 0.0
            var cz = 0.0
            for (box in usable) {
                val h = box.halfExtents
                val volume = 8.0 * h.x * h.y * h.z
                totalVolume += volume
                cx += volume * box.center.x
                cy += volume * box.center.y
                cz += volume * box.center.z
            }
            if (!totalVolume.isFinite() || totalVolume <= 0.0) return null
            val center = Vector3d(cx / totalVolume, cy / totalVolume, cz / totalVolume)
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
                massKg = massKg,
                boundingRadius = radius,
            )
        }
    }
}
