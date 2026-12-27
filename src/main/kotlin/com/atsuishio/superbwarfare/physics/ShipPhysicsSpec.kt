package com.atsuishio.superbwarfare.physics

import com.atsuishio.superbwarfare.data.vehicle.subdata.EngineInfo
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonPrimitive
import org.joml.Matrix3d
import org.joml.Vector3d
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * 内置水面船舰的原生 Spark 物理准入白名单与高层标定策略。
 */
internal object ShipPhysicsPolicy {
    const val TINY_SPEEDBOAT_ID: String = "superbwarfare:tiny_speedboat"
    const val SPEEDBOAT_ID: String = "superbwarfare:speedboat"

    private val ADMITTED_IDS: Set<String> = setOf(
        TINY_SPEEDBOAT_ID,
        SPEEDBOAT_ID,
    )

    const val DEFAULT_WATER_FRICTION: Float = 0.15f
    const val DEFAULT_LAND_FRICTION: Float = 0.75f
    const val DEFAULT_GRAVITY_MPS2: Double = 9.81

    /** 车载主炮塔（如船艏机枪）占整船质量的比例。 */
    const val MOUNTED_TURRET_MASS_FRACTION: Float = 0.04f
    const val MOUNTED_BARREL_MASS_FRACTION: Float = 0.02f

    fun admits(vehicleId: String?): Boolean = vehicleId != null && vehicleId in ADMITTED_IDS

    fun profileFor(vehicleId: String?, authoredMassTonnes: Float): ShipPhysicsProfile? {
        if (vehicleId == null || !admits(vehicleId)) return null
        val massKg = authoredMassTonnes * 1000f
        if (!massKg.isFinite() || massKg <= 0f) return null
        return ShipPhysicsProfile(
            vehicleId = vehicleId,
            massKg = massKg,
        )
    }

    /** 根据整船与炮塔质量缩放船载机枪/武器站伺服力矩上限（N·m）。 */
    fun resolveMountedTurretServoTorquesNm(
        totalMassKg: Float,
        turretMassKg: Float,
        barrelMassKg: Float,
    ): Pair<Float, Float> {
        val baseMass = totalMassKg.coerceAtLeast(25f)
        val yawTorque = (turretMassKg * 260f + baseMass * 0.8f).coerceIn(1_200f, 40_000f)
        val pitchTorque = (barrelMassKg * 420f + baseMass * 0.6f).coerceIn(1_000f, 30_000f)
        return yawTorque to pitchTorque
    }
}

/** 某型船舰的高层载具级物理规格。 */
internal data class ShipPhysicsProfile(
    val vehicleId: String,
    val massKg: Float,
    val waterFriction: Float = ShipPhysicsPolicy.DEFAULT_WATER_FRICTION,
    val landFriction: Float = ShipPhysicsPolicy.DEFAULT_LAND_FRICTION,
) {
    init {
        require(vehicleId.isNotBlank())
        require(massKg.isFinite() && massKg > 0f)
        require(waterFriction.isFinite() && waterFriction >= 0f)
        require(landFriction.isFinite() && landFriction >= 0f)
    }
}

/**
 * 船舰原生装配的完整力学计划（纯值不可变对象，脱离世界与实体引用）。
 *
 * 所有 [buoyancyPointsComLocal] 均位于 Bullet 船体刚体局部坐标系（以 [hull.massCenter] 为原点）。
 */
internal data class NativeShipPlan(
    val hull: NativeHullPlan,
    val totalMassKg: Float,
    val hullMassKg: Float,
    val gravityMps2: Double,
    /** 5 个船底龙骨浮力采样点（相对船体 COM）：中心 + 左艏 + 右艏 + 左艉 + 右艉。 */
    val buoyancyPointsComLocal: List<Vector3d>,
    /** 船体相对 COM 的外包半尺寸（m），用于倒扣托浮与惯量兜底。 */
    val hullHalfExtents: Vector3d,
    /** 静水平衡吃水深度（m）：5 点全部浸没至此深度时总静浮力精确等于整船重力。 */
    val designDraftM: Double,
    val maxForwardSpeedMps: Double,
    val maxBackwardSpeedMps: Double,
    val maxYawRateRadPerS: Double,
    val bodyPitchRate: Double,
    val bodyRollRate: Double,
    val energyCostRate: Double,
    val waterFriction: Float,
    val landFriction: Float,
) {
    companion object {
        const val BUOYANCY_POINT_COUNT: Int = 5

        /**
         * 基于船体 OBB、JSON `EngineInfo.Ship` 与质量拆分生成船舰物理计划。
         *
         * @param hullBoxes 船体局部（实体根系）OBB 盒体列表
         * @param centerOfMassOffset 载具 JSON `Physics.CenterOfMassOffset`
         * @param totalMassKg 整船总质量（kg）
         * @param mountedMassKg 挂载物理炮塔/炮管总质量（kg），从船体质量中扣除以保持整船质量守恒
         */
        fun build(
            hullBoxes: List<NativeHullBox>,
            centerOfMassOffset: Vector3d,
            totalMassKg: Float,
            mountedMassKg: Float,
            engineInfoJson: JsonObject,
            gravityMps2: Double = ShipPhysicsPolicy.DEFAULT_GRAVITY_MPS2,
            waterFriction: Float = ShipPhysicsPolicy.DEFAULT_WATER_FRICTION,
            landFriction: Float = ShipPhysicsPolicy.DEFAULT_LAND_FRICTION,
        ): NativeShipPlan? {
            fun num(key: String, default: Double): Double =
                engineInfoJson[key]?.jsonPrimitive?.doubleOrNull?.takeIf { it.isFinite() } ?: default

            val pitchRate = num("BodyPitchRate", num("BodyRollRate", 0.8))
            val rollRate = num("BodyRollRate", pitchRate)
            return build(
                hullBoxes = hullBoxes,
                centerOfMassOffset = centerOfMassOffset,
                totalMassKg = totalMassKg,
                mountedMassKg = mountedMassKg,
                maxForwardSpeedRate = num("MaxForwardSpeedRate", 1.4),
                maxBackwardSpeedRate = abs(num("MaxBackwardSpeedRate", 0.8)),
                steeringSpeed = num("SteeringSpeed", 0.15),
                bodyPitchRate = pitchRate,
                bodyRollRate = rollRate,
                energyCostRate = num("EnergyCostRate", 0.0).coerceAtLeast(0.0),
                gravityMps2 = gravityMps2,
                waterFriction = waterFriction,
                landFriction = landFriction,
            )
        }

        fun build(
            hullBoxes: List<NativeHullBox>,
            centerOfMassOffset: Vector3d,
            totalMassKg: Float,
            mountedMassKg: Float,
            engineInfo: EngineInfo.Ship,
            bodyRollRateOverride: Double? = null,
            gravityMps2: Double = ShipPhysicsPolicy.DEFAULT_GRAVITY_MPS2,
            waterFriction: Float = ShipPhysicsPolicy.DEFAULT_WATER_FRICTION,
            landFriction: Float = ShipPhysicsPolicy.DEFAULT_LAND_FRICTION,
        ): NativeShipPlan? = build(
            hullBoxes = hullBoxes,
            centerOfMassOffset = centerOfMassOffset,
            totalMassKg = totalMassKg,
            mountedMassKg = mountedMassKg,
            maxForwardSpeedRate = engineInfo.maxForwardSpeedRate.toDouble().takeIf { it.isFinite() } ?: 1.4,
            maxBackwardSpeedRate = abs(engineInfo.maxBackwardSpeedRate.toDouble()).takeIf { it.isFinite() && it > 0.0 } ?: 0.8,
            steeringSpeed = engineInfo.steeringSpeed.toDouble().takeIf { it.isFinite() } ?: 0.15,
            bodyPitchRate = engineInfo.bodyPitchRate.takeIf { it.isFinite() } ?: 0.8,
            bodyRollRate = bodyRollRateOverride?.takeIf { it.isFinite() } ?: engineInfo.bodyPitchRate.takeIf { it.isFinite() } ?: 0.8,
            energyCostRate = engineInfo.energyCostRate.takeIf { it.isFinite() && it >= 0.0 } ?: 0.0,
            gravityMps2 = gravityMps2,
            waterFriction = waterFriction,
            landFriction = landFriction,
        )

        fun build(
            hullBoxes: List<NativeHullBox>,
            centerOfMassOffset: Vector3d,
            totalMassKg: Float,
            mountedMassKg: Float,
            maxForwardSpeedRate: Double,
            maxBackwardSpeedRate: Double,
            steeringSpeed: Double,
            bodyPitchRate: Double,
            bodyRollRate: Double,
            energyCostRate: Double,
            gravityMps2: Double = ShipPhysicsPolicy.DEFAULT_GRAVITY_MPS2,
            waterFriction: Float = ShipPhysicsPolicy.DEFAULT_WATER_FRICTION,
            landFriction: Float = ShipPhysicsPolicy.DEFAULT_LAND_FRICTION,
        ): NativeShipPlan? {
            if (!totalMassKg.isFinite() || totalMassKg <= 0f) return null
            if (!mountedMassKg.isFinite() || mountedMassKg < 0f || mountedMassKg >= totalMassKg) return null
            if (!gravityMps2.isFinite() || gravityMps2 <= 0.0) return null

            val hullMassKg = totalMassKg - mountedMassKg
            if (hullMassKg <= 0f) return null

            val baseHull = NativeHullPlan.fromBindBoxes(hullBoxes, hullMassKg) ?: return null
            val shiftedMassCenter = Vector3d(baseHull.massCenter).add(centerOfMassOffset)
            if (!shiftedMassCenter.x.isFinite() || !shiftedMassCenter.y.isFinite() || !shiftedMassCenter.z.isFinite()) {
                return null
            }
            var radius = 0.0
            for (box in baseHull.boxes) {
                val reach = box.center.distance(shiftedMassCenter) + box.halfExtents.length()
                if (!reach.isFinite()) return null
                if (reach > radius) radius = reach
            }
            if (!radius.isFinite() || radius <= 0.0 || abs(radius) > 128.0) return null
            val hull = NativeHullPlan(
                boxes = baseHull.boxes,
                massCenter = shiftedMassCenter,
                massKg = hullMassKg,
                boundingRadius = radius,
            )

            // 按旋转后 OBB 精确 8 顶点计算相对船体 COM 的外包盒，避免斜置盒体或负偏移原点歪曲龙骨高度。
            var minX = Double.POSITIVE_INFINITY
            var maxX = Double.NEGATIVE_INFINITY
            var minY = Double.POSITIVE_INFINITY
            var maxY = Double.NEGATIVE_INFINITY
            var minZ = Double.POSITIVE_INFINITY
            var maxZ = Double.NEGATIVE_INFINITY
            val rotMat = Matrix3d()
            val corner = Vector3d()
            for (box in hull.boxes) {
                rotMat.set(box.rotation)
                val cx = box.center.x - hull.massCenter.x
                val cy = box.center.y - hull.massCenter.y
                val cz = box.center.z - hull.massCenter.z
                val hx = box.halfExtents.x
                val hy = box.halfExtents.y
                val hz = box.halfExtents.z
                for (sx in -1..1 step 2) {
                    for (sy in -1..1 step 2) {
                        for (sz in -1..1 step 2) {
                            corner.set(sx * hx, sy * hy, sz * hz).mul(rotMat)
                            val px = cx + corner.x
                            val py = cy + corner.y
                            val pz = cz + corner.z
                            if (px < minX) minX = px
                            if (px > maxX) maxX = px
                            if (py < minY) minY = py
                            if (py > maxY) maxY = py
                            if (pz < minZ) minZ = pz
                            if (pz > maxZ) maxZ = pz
                        }
                    }
                }
            }

            if (!minX.isFinite() || !maxX.isFinite() || !minY.isFinite() || !maxY.isFinite() ||
                !minZ.isFinite() || !maxZ.isFinite()
            ) {
                return null
            }

            val halfSpanX = max(0.35, 0.5 * (maxX - minX))
            val hullHeight = max(0.4, maxY - minY)
            val halfSpanZ = max(0.45, 0.5 * (maxZ - minZ))
            val centerX = 0.5 * (minX + maxX)
            val centerZ = 0.5 * (minZ + maxZ)

            // 5 点布置在船底吃水龙骨平面：中心 + 四隅，提供自然纵/横静稳性恢复力矩。
            val keelY = minY + min(0.06, hullHeight * 0.08)
            val bx = halfSpanX * 0.85
            val bzFront = centerZ + halfSpanZ * 0.75
            val bzRear = centerZ - halfSpanZ * 0.75
            val points = listOf(
                Vector3d(centerX, keelY, centerZ),
                Vector3d(centerX + bx, keelY, bzFront),
                Vector3d(centerX - bx, keelY, bzFront),
                Vector3d(centerX + bx, keelY, bzRear),
                Vector3d(centerX - bx, keelY, bzRear),
            )

            val designDraft = (hullHeight * 0.30).coerceIn(0.18, 0.75)
            val fwdRate = maxForwardSpeedRate.takeIf { it.isFinite() && it > 0.0 } ?: 1.4
            val backRate = abs(maxBackwardSpeedRate).takeIf { it.isFinite() && it > 0.0 } ?: 0.8
            val steerSpeed = steeringSpeed.takeIf { it.isFinite() && it > 0.0 } ?: 0.15
            val pitchRate = bodyPitchRate.takeIf { it.isFinite() } ?: 0.8
            val rollRate = bodyRollRate.takeIf { it.isFinite() } ?: pitchRate
            val energyCost = energyCostRate.takeIf { it.isFinite() && it >= 0.0 } ?: 0.0

            return NativeShipPlan(
                hull = hull,
                totalMassKg = totalMassKg,
                hullMassKg = hullMassKg,
                gravityMps2 = gravityMps2,
                buoyancyPointsComLocal = points,
                hullHalfExtents = Vector3d(
                    max(abs(minX), abs(maxX)).coerceAtLeast(0.35),
                    max(abs(minY), abs(maxY)).coerceAtLeast(0.25),
                    max(abs(minZ), abs(maxZ)).coerceAtLeast(0.45),
                ),
                designDraftM = designDraft,
                maxForwardSpeedMps = (14.5 * fwdRate.coerceIn(0.2, 3.0)).coerceIn(4.0, 38.0),
                maxBackwardSpeedMps = (9.0 * backRate.coerceIn(0.2, 3.0)).coerceIn(2.5, 22.0),
                maxYawRateRadPerS = Math.toRadians((58.0 * (steerSpeed / 0.15).coerceIn(0.3, 3.0)).coerceIn(20.0, 140.0)),
                bodyPitchRate = pitchRate.coerceIn(0.0, 2.5),
                bodyRollRate = rollRate.coerceIn(0.0, 2.5),
                energyCostRate = energyCost,
                waterFriction = waterFriction,
                landFriction = landFriction,
            )
        }
    }
}
