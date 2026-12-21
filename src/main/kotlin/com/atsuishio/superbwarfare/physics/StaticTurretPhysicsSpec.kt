package com.atsuishio.superbwarfare.physics

import org.joml.Quaterniond
import org.joml.Vector3d
import kotlin.math.abs

/**
 * 固定炮台的准入规则与材质配置。
 *
 * 这里刻意采用精确白名单，而非引擎类型/类别判断：其他所有固定炮台、火炮实体、
 * 残骸和附加模组载具仍走明确的拒绝路径，直到各自完成原生接入。
 */
internal object StaticTurretPhysicsPolicy {
    const val MK42_ID: String = "superbwarfare:mk_42"
    const val HULL_BONE: String = "obb_body"

    private val ADMITTED_IDS: Set<String> = setOf(MK42_ID)

    fun admits(registryId: String?): Boolean = registryId != null && registryId in ADMITTED_IDS

    fun profileFor(registryId: String?): StaticTurretPhysicsProfile? =
        if (registryId == MK42_ID) StaticTurretPhysicsProfile.MK42 else null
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
    }

    companion object {
        /**
         * 当前将 Mk42 视为单个 61.4 t 的根刚体。摩擦系数刻意高于通用移动载具的
         * 默认值：这是落地部署的固定炮台，其底座在真实冲量到来前应保持不动。
         * 这些初始值需经真实服务端校验，并非对旧 `StaticTurretSpec` 稳定器的
         * 移植或复用。
         */
        val MK42: StaticTurretPhysicsProfile = StaticTurretPhysicsProfile(
            vehicleId = StaticTurretPhysicsPolicy.MK42_ID,
            massKg = 61_400f,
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
