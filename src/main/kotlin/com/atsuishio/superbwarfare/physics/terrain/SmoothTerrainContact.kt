package com.atsuishio.superbwarfare.physics.terrain

import cn.solarmoon.spark_core.physics.body.*
import cn.solarmoon.spark_core.physics.level.PhysicsLevel
import cn.solarmoon.spark_core.physics.platform.MovingPlatforms
import cn.solarmoon.spark_core.physics.terrain.PhysicsChunkSection
import cn.solarmoon.spark_core.physics.terrain.climb.ClimbRange
import cn.solarmoon.spark_core.physics.terrain.climb.ClimbWall
import cn.solarmoon.spark_core.physics.terrain.climb.LocalHeightField
import cn.solarmoon.spark_core.physics.terrain.climb.TerrainSamples
import cn.solarmoon.spark_core.util.Subscription
import com.atsuishio.superbwarfare.compat.movingplatform.stepContact
import com.atsuishio.superbwarfare.init.ModTags
import com.atsuishio.superbwarfare.physics.terrain.SmoothTerrainContact.Companion.forHull
import com.atsuishio.superbwarfare.physics.terrain.SmoothTerrainContact.Companion.forWheel
import com.atsuishio.superbwarfare.physics.terrain.SmoothTerrainContactMath.MAX_EXTRAPOLATED_LIFT_M
import com.jme3.bullet.collision.PhysicsCollisionObject
import com.jme3.bullet.objects.PhysicsRigidBody
import com.jme3.math.Vector3f
import com.simsilica.mathd.Quatd
import com.simsilica.mathd.Vec3d
import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.world.level.EmptyBlockGetter
import kotlin.math.*

/**
 * 写回单条 Bullet 接触点所需的完整世界坐标与局部坐标结果。
 *
 * 与 SBW 载具逻辑完全解耦，便于轮式车轮、履带负重轮与起落架复用，后续也可整体下沉至 Spark-Core。
 */
data class ManifoldContactRewrite(
    /** Bullet 约定的 B 侧世界法线（永远从刚体 B 指向刚体 A）。 */
    val normalWorldOnB: Vector3f,
    /** Bullet 接触距离（负值表示侵入深度）。 */
    val distance: Float,
    /** 刚体侧接触点世界坐标。 */
    val positionWorldOnBody: Vector3f,
    /** 地形侧接触点世界坐标。 */
    val positionWorldOnTerrain: Vector3f,
    /** 刚体局部坐标下的接触点。 */
    val localPointOnBody: Vector3f,
    /** 地形局部坐标下的接触点。 */
    val localPointOnTerrain: Vector3f,
)

/**
 * 地形接触经过「局部高度场 + 抬升垫」双段爬坡辅助判定后的响应路径（对齐 Machine-Max）。
 */
enum class GroundContactResponse {
    /** 接触法线、作用点与深度已改写为平滑高度场表面（深度钳在低侵入阈值内）。 */
    HEIGHT_FIELD,
    /** 命中可爬台阶立面或底面，改写为竖直 +Y 固定低侵入「抬升垫」，借 Bullet ERP 速度约束平滑抬升。 */
    PAD,
    /** 高度场浅侵入交接期间保留真实承载面支撑，仅钳制过深侵入并去弹跳。 */
    SUPPORT,
    /** 车体等非攀爬辅助部件在可爬方块上尚未压到平滑高度场表面，跳过尖角阻挡，交由车轮越障。 */
    IGNORE,
    /** 命中超过步高的不可攀爬立面（`ClimbWall`），按水平法线阻挡。 */
    WALL,
    /** 保留 Bullet 原始接触（非可爬方块、顶棚、悬崖边或未侵入支撑面，绝不凭空丢弃承载点）。 */
    ORIGINAL,
}

/** 一次地形接触改写的纯计算输出。 */
data class GroundContactDecision(
    val response: GroundContactResponse,
    /** 从地形指向刚体的世界单位法线；null 表示不修改原法线。 */
    val normalTowardBody: Vector3f? = null,
    /** 改写后的接触点世界坐标（用于作用点）；null 表示沿用原接触点。 */
    val actionPointWorld: Vector3f? = null,
    /** 改写后的 Bullet `distance1`（负值表示侵入）；NaN 表示不修改原距离。 */
    val distance: Float = Float.NaN,
    /** 是否需要清零缓存冲量（法线大幅换向或改为抬升垫/立面/忽略时必须清零）。 */
    val clearImpulses: Boolean = false,
    /** 是否将合成恢复系数清零以消除爬坡弹跳。 */
    val zeroRestitution: Boolean = false,
    /** 是否将合成摩擦系数清零（仅 [GroundContactResponse.IGNORE] 使用）。 */
    val zeroFriction: Boolean = false,
    /** 本条接触是否视为有效着地支撑。 */
    val grounded: Boolean = false,
    /** Uncapped depth below the slope, independent of the solver's impulse limit. */
    val slopeDepthM: Float = 0f,
)

/**
 * 刚体在指定世界水平坐标 `(worldX, worldZ)` 处的连续地面支撑参考底高查询（世界 Y，米）。
 * 返回非有限值（如 `Float.NaN`）表示当前姿态停用 `GROUND` 放行（例如翻车倒扣），退回原始 Bullet 碰撞。
 */
fun interface SupportBottomQuery {
    fun referenceBottomY(body: PhysicsRigidBody, worldX: Float, worldZ: Float): Float
}

/**
 * 与 Bullet / Minecraft 生命周期解耦的接触改写与双段爬坡纯数学工具。
 *
 * 核心机理（对齐 Machine-Max `CollisionHandler`）：
 * 1. **高度场段（[GroundContactResponse.HEIGHT_FIELD]）**：在可爬方块上对轮球与 `LocalHeightField`
 *    求平滑法线与侵入深度，侵入深度严格钳制在 `liftPenetrationM`（低于 Bullet `splitImpulsePenetrationThreshold`），
 *    作用点取轮球沿法线支撑点 `center - normal * radius`，避免车轮自转 `ω × r` 贡献法向弹跳。
 * 2. **抬升垫段（[GroundContactResponse.PAD]）**：当轮子撞上可爬台阶的竖直立面（含硬/软材质交界处
 *    高度场返回 `-Infinity` 的台阶）或高度场浅侵入满足交接速度条件时，将法线改为竖直 `+Y`、侵入深度固定为
 *    `liftPenetrationM`（低于分离冲量阈值，使 Bullet 走 ERP 速度约束给出平稳可控的抬升速度
 *    `v_lift ≈ liftPenetration * ERP / dt`，而非触发 split-impulse 位置瞬移弹飞）；作用点从轮底向真实
 *    侧面接触点插值 `0.3`，既保留轻微阻滞手感又不让抬升冲量被车轮自转吃掉。
 * 3. **承载面保护（[GroundContactResponse.SUPPORT] / [GroundContactResponse.ORIGINAL]）**：
 *    绝不因高度场读到未侵入而否决朝上承载面（`rawNormal.y >= 0.7`），保住近接触间隙支撑，避免微抖动与沉降。
 */
object SmoothTerrainContactMath {
    private const val MIN_NORMAL_LEN_SQ = 1.0e-10f

    /** 承载面判据：地形指向刚体的法线 Y 分量达到该值（约 45°）时视为承载面。 */
    const val CLIMB_SUPPORT_NORMAL_Y: Float = 0.70f

    /** 轮面有效支撑法线阈值（用于统计接地状态）。 */
    const val WHEEL_GROUNDED_NORMAL_Y: Float = 0.25f

    /** 支撑接触允许的最大分离距离（米）。 */
    const val WHEEL_SUPPORT_MAX_DISTANCE: Float = 0.01f

    /** 轮面浅侵入时允许提前交接给抬升垫的最大高度场侵入深度（米）。 */
    const val WHEEL_HANDOFF_DEPTH_M: Float = 0.01f

    /** 抬升垫作用点从轮底向真实侧面接触点插值的比例（0=轮底，1=侧面接触点）。 */
    const val CLIMB_LIFT_CONTACT_BLEND: Float = 0.30f

    /** 默认最大抬升垫侵入深度（米），实际运行时还会按 `splitImpulseThreshold` 再钳一次。 */
    const val DEFAULT_CLIMB_LIFT_PENETRATION_M: Float = 0.049f

    /** 内部棱归轴判据：水平分量之和不小于该值且接触点落在等高方块接缝容差内。 */
    const val EDGE_DIAGONAL_MIN: Float = 0.02f
    const val EDGE_BOUNDARY_TOLERANCE_M: Float = 0.05f
    const val EDGE_EQUAL_TOP_TOLERANCE_M: Float = 1.0e-3f

    /** 只有朝上的地形接触能够承载刚体。 */
    fun isSupportingTerrainContact(normalTowardBody: Vector3f?): Boolean =
        normalTowardBody != null && normalTowardBody.y.isFinite() && normalTowardBody.y >= CLIMB_SUPPORT_NORMAL_Y

    /** 非静态区块地形（如 Create 运动学装置）的原始接触接地判据。 */
    fun isRawTerrainGrounded(normalTowardBody: Vector3f, distance: Float): Boolean =
        normalTowardBody.isFinite() &&
            normalTowardBody.y >= WHEEL_GROUNDED_NORMAL_Y &&
            distance.isFinite() &&
            distance <= WHEEL_SUPPORT_MAX_DISTANCE

    /**
     * Limit the incoming normal velocity on the first contact with a stair ramp.
     * Once the wheel is rising with the slope, use the full surface normal again.
     * Only applies to verified height-field contacts, never a blocking wall.
     */
    internal fun rampEntry(
        contact: GroundContactDecision, velocity: Vector3f, center: Vector3f, radius: Float,
        riseScale: Float = 1f,
    ): GroundContactDecision {
        // A pad already points straight up. Reduce its ERP lift once the wheel is rising.
        if (contact.response == GroundContactResponse.PAD && velocity.y > 0f) {
            val rise = (velocity.y / (1.5f * riseScale)).coerceAtMost(1f)
            return contact.copy(distance = contact.distance * (1f - .65f * rise))
        }
        if (contact.response != GroundContactResponse.HEIGHT_FIELD) return contact
        val n = contact.normalTowardBody ?: return contact
        val closing = -(n.x * velocity.x + n.z * velocity.z)
        if (n.y <= 0f || !closing.isFinite() || closing <= 0f || !velocity.y.isFinite()) return contact
        // Keep the soft first impact, then restore more uphill support as sinking progresses.
        val recovery = ((contact.slopeDepthM - 0.03f) / 0.17f).coerceIn(0f, 1f)
        // Taper the extra normal velocity instead of adding a full kick on every substep.
        val rising = maxOf(0f, velocity.y)
        val initial = (1.25f - .95f * (rising / 1.8f).coerceAtMost(1f)) * riseScale
        val allowed = (rising + initial + (3.1f - initial) * recovery) * n.y
        if (closing <= allowed) return contact
        val scale = allowed / closing
        val eased = Vector3f(n.x * scale, n.y, n.z * scale).normalize()
        val point = if (radius > 0f) center.subtract(eased.mult(radius)) else contact.actionPointWorld
        return contact.copy(normalTowardBody = eased, actionPointWorld = point, clearImpulses = true)
    }

    /**
     * 判断抬升垫提供的竖直抬升速度是否足以满足高度场表面的分离约束（对齐 MM `canLiftWheel`）。
     * 迎坡高速时保留高度场坡面法线把部分水平动量转为抬升；低速/浅侵入时交给抬升垫平滑托起。
     */
    fun canLiftWheel(
        field: LocalHeightField.ContactResult,
        rawNormalTowardBody: Vector3f,
        distance: Float,
        wheelCenterVelocity: Vector3f,
        wheelCenterY: Float,
        erpRate: Float,
        liftPenetrationM: Float,
    ): Boolean {
        if (!(distance < 0f) || !erpRate.isFinite() || erpRate <= 0f) return false
        val liftDepth = if (isSupportingTerrainContact(rawNormalTowardBody)) {
            min(-distance, liftPenetrationM)
        } else {
            liftPenetrationM
        }
        val n = field.normal
        if (n.x == 0f && n.z == 0f) {
            return liftDepth > field.penetration + Math.ulp(wheelCenterY)
        }
        return n.x * wheelCenterVelocity.x +
            n.z * wheelCenterVelocity.z +
            n.y * liftDepth * erpRate >= field.penetration * erpRate
    }

    /**
     * 执行地面模式地形接触判定（对齐 Machine-Max `GROUND` 模式）：
     * - 车轮（`radiusM > 0f`, `climbAssist = true`）：高墙阻挡 → 高度场 → 轮底插值抬升垫 → 承载面保护；
     * - 车体/一般零部件（`radiusM == 0f`, `climbAssist = false`）：可爬方块上压入平滑面时走 `HEIGHT_FIELD`、
     *   未压入平滑面时 `IGNORE`（避免保险杠/车体底角提前卡住可爬台阶）；跨硬软交界导致高度场无效的可爬台阶侧面
     *   按低侵入竖直 `PAD` 柔化滑越；超过步高的高墙不在 `inClimbableSet` 内，始终保持 `ORIGINAL` 实体阻挡。
     */
    fun evaluateGroundContact(
        wheelCenter: Vector3f,
        wheelVelocity: Vector3f,
        radiusM: Float,
        worldContactPoint: Vector3f,
        rawNormalTowardBody: Vector3f,
        distance: Float,
        inClimbableSet: Boolean,
        heightField: LocalHeightField,
        wall: ClimbWall?,
        erpRate: Float,
        liftPenetrationM: Float,
        climbAssist: Boolean = true,
    ): GroundContactDecision {
        if (!wheelCenter.isFinite() || !worldContactPoint.isFinite() || !rawNormalTowardBody.isFinite() ||
            !radiusM.isFinite() || radiusM < 0f || !liftPenetrationM.isFinite() || liftPenetrationM <= 0f
        ) {
            return GroundContactDecision(GroundContactResponse.ORIGINAL)
        }
        val isWheel = radiusM > 0f

        // 1. 超过步高的不可攀爬立面（ClimbWall，仅车轮球面启用）：拦截非承载面撞击，保持脚底平地支撑不受影响
        if (isWheel && wall != null && !isSupportingTerrainContact(rawNormalTowardBody)) {
            val wallNormal = wall.normal
            if (wallNormal.isFinite() && wall.penetration.isFinite()) {
                val pen = wall.penetration.coerceIn(0f, liftPenetrationM)
                val contactPoint = Vector3f(
                    wheelCenter.x - wallNormal.x * radiusM,
                    wheelCenter.y - wallNormal.y * radiusM,
                    wheelCenter.z - wallNormal.z * radiusM,
                )
                return GroundContactDecision(
                    response = GroundContactResponse.WALL,
                    normalTowardBody = Vector3f(wallNormal),
                    actionPointWorld = contactPoint,
                    distance = -pen,
                    clearImpulses = true,
                    zeroRestitution = true,
                    grounded = false,
                )
            }
            return GroundContactDecision(GroundContactResponse.ORIGINAL, grounded = false)
        }

        // 2. 非可爬方块（含超过步高的高墙、悬崖、顶棚）：完整保留 Bullet 原始接触
        if (!inClimbableSet) {
            val grounded = rawNormalTowardBody.y >= WHEEL_GROUNDED_NORMAL_Y &&
                distance.isFinite() && distance <= WHEEL_SUPPORT_MAX_DISTANCE
            return GroundContactDecision(GroundContactResponse.ORIGINAL, grounded = grounded)
        }

        // 3. 可爬方块：轮面以球心+半径求平滑面接触，非轮面以实际接触点+半径 0 求平滑面接触
        val queryCenter = if (isWheel) wheelCenter else worldContactPoint
        val field = heightField.solveContact(queryCenter, radiusM, worldContactPoint)
        return evaluateClimbableFieldResult(
            wheelCenter = wheelCenter,
            wheelVelocity = wheelVelocity,
            radiusM = radiusM,
            worldContactPoint = worldContactPoint,
            rawNormalTowardBody = rawNormalTowardBody,
            distance = distance,
            field = field,
            erpRate = erpRate,
            liftPenetrationM = liftPenetrationM,
            climbAssist = climbAssist,
        )
    }

    // Start supporting the hull and wheels slightly above steep smoothed stair faces.
    // Fade out on level ground and near vertical faces, which must not become ramps.
    internal fun slopeClearance(normalY: Float): Float =
        0.025f * ((0.99f - normalY) / 0.25f).coerceIn(0f, 1f) *
            ((normalY - 0.35f) / 0.25f).coerceIn(0f, 1f)

    internal fun evaluateClimbableFieldResult(
        wheelCenter: Vector3f,
        wheelVelocity: Vector3f,
        radiusM: Float,
        worldContactPoint: Vector3f,
        rawNormalTowardBody: Vector3f,
        distance: Float,
        field: LocalHeightField.ContactResult,
        erpRate: Float,
        liftPenetrationM: Float,
        climbAssist: Boolean = true,
    ): GroundContactDecision {
        val isWheel = radiusM > 0f
        val valid = field.penetration.isFinite() && field.normal.isFinite() && field.normal.y > 1.0e-4f
        val supportDepth = field.penetration + slopeClearance(field.normal.y)
        val inField = valid && supportDepth > 0f
        val handoff = inField && climbAssist && isWheel &&
            supportDepth < WHEEL_HANDOFF_DEPTH_M &&
            canLiftWheel(field, rawNormalTowardBody, distance, wheelVelocity, wheelCenter.y, erpRate, liftPenetrationM)

        if (inField && !handoff) {
            val normalChanged = field.normal.y < 0.999f ||
                rawNormalTowardBody.y < 0f ||
                abs(rawNormalTowardBody.x) + abs(rawNormalTowardBody.z) > 0.01f
            // Soften shallow ramp corrections only. Preserve flat contacts and full deep recovery.
            val shallow = (1f - field.penetration / .10f).coerceIn(0f, 1f)
            val slope = ((.99f - field.normal.y) / .25f).coerceIn(0f, 1f)
            val clampedDepth = min(supportDepth, liftPenetrationM) * (1f - .4f * shallow * slope)
            val supportPoint = if (isWheel) {
                Vector3f(
                    wheelCenter.x - field.normal.x * radiusM,
                    wheelCenter.y - field.normal.y * radiusM,
                    wheelCenter.z - field.normal.z * radiusM,
                )
            } else {
                Vector3f(field.contact)
            }
            return GroundContactDecision(
                response = GroundContactResponse.HEIGHT_FIELD,
                normalTowardBody = Vector3f(field.normal),
                actionPointWorld = supportPoint,
                distance = -clampedDepth,
                slopeDepthM = field.penetration.coerceAtLeast(0f),
                clearImpulses = normalChanged,
                zeroRestitution = true,
                grounded = field.normal.y >= WHEEL_GROUNDED_NORMAL_Y,
            )
        }

        // 4. 非攀爬辅助部件（车体 GROUND 模式）：真实方块棱角高于平滑面且尚未压到平滑面，直接跳过该接触
        if (!climbAssist && valid) {
            return GroundContactDecision(
                response = GroundContactResponse.IGNORE,
                distance = DISABLED_CONTACT_DISTANCE,
                clearImpulses = true,
                zeroRestitution = true,
                zeroFriction = true,
                grounded = false,
            )
        }

        // 5. 抬升垫（PAD）：侵入中的可爬方块非承载面改写为竖直 +Y 低侵入垫；
        // 轮面作用点从轮底向真实接触点插值 0.3，非轮面（车体）保持 Bullet 原始作用点。
        if (distance < 0f && !isSupportingTerrainContact(rawNormalTowardBody)) {
            val padPoint = if (isWheel) {
                val wheelBottomX = wheelCenter.x
                val wheelBottomY = wheelCenter.y - radiusM
                val wheelBottomZ = wheelCenter.z
                Vector3f(
                    wheelBottomX + (worldContactPoint.x - wheelBottomX) * CLIMB_LIFT_CONTACT_BLEND,
                    wheelBottomY + (worldContactPoint.y - wheelBottomY) * CLIMB_LIFT_CONTACT_BLEND,
                    wheelBottomZ + (worldContactPoint.z - wheelBottomZ) * CLIMB_LIFT_CONTACT_BLEND,
                )
            } else null
            return GroundContactDecision(
                response = GroundContactResponse.PAD,
                normalTowardBody = Vector3f(0f, 1f, 0f),
                actionPointWorld = padPoint,
                distance = -liftPenetrationM,
                clearImpulses = true,
                zeroRestitution = true,
                grounded = true,
            )
        }

        // 6. 承载面保护：保留真实支撑面（含近接触正距离点），仅钳制过深侵入避免越过 splitImpulse 阈值
        val clampDeep = distance < -liftPenetrationM
        val clearForHandoff = handoff && valid && field.normal.dot(rawNormalTowardBody) < 0.999f
        val grounded = rawNormalTowardBody.y >= WHEEL_GROUNDED_NORMAL_Y &&
            distance.isFinite() && distance <= WHEEL_SUPPORT_MAX_DISTANCE
        return GroundContactDecision(
            response = if (handoff) GroundContactResponse.SUPPORT else GroundContactResponse.ORIGINAL,
            distance = if (clampDeep) -liftPenetrationM else Float.NaN,
            clearImpulses = clampDeep || clearForHandoff,
            zeroRestitution = handoff,
            grounded = grounded,
        )
    }

    /**
     * 把「世界作用点、由地形指向刚体的法线、目标距离」转换为 Bullet 接触点写回参数。
     * Bullet `m_normalWorldOnB` 始终从 B 指向 A：刚体为 A（index == 0）时取 `+normal`，为 B 时取 `-normal`。
     */
    fun computeManifoldRewrite(
        bodyIsObjectA: Boolean,
        actionPointWorld: Vector3f,
        normalTowardBody: Vector3f,
        distance: Float,
        bodyLocation: Vec3d,
        bodyRotation: Quatd,
        terrainLocation: Vec3d,
        terrainRotation: Quatd,
    ): ManifoldContactRewrite? {
        if (!distance.isFinite()) return null
        if (!actionPointWorld.isFinite() || !normalTowardBody.isFinite()) return null
        if (!bodyLocation.isFinite() || !bodyRotation.isFinite() ||
            !terrainLocation.isFinite() || !terrainRotation.isFinite()
        ) return null

        val lenSq = normalTowardBody.lengthSquared()
        if (!lenSq.isFinite() || lenSq < MIN_NORMAL_LEN_SQ) return null
        val invLen = 1f / sqrt(lenSq)
        val nx = normalTowardBody.x * invLen
        val ny = normalTowardBody.y * invLen
        val nz = normalTowardBody.z * invLen

        val posWorld = Vector3f(actionPointWorld.x, actionPointWorld.y, actionPointWorld.z)
        val normalOnB = if (bodyIsObjectA) Vector3f(nx, ny, nz) else Vector3f(-nx, -ny, -nz)
        val localBody = worldToLocal(posWorld, bodyLocation, bodyRotation)
        val localTerrain = worldToLocal(posWorld, terrainLocation, terrainRotation)
        if (!localBody.isFinite() || !localTerrain.isFinite()) return null

        return ManifoldContactRewrite(
            normalWorldOnB = normalOnB,
            distance = distance,
            positionWorldOnBody = posWorld,
            positionWorldOnTerrain = Vector3f(posWorld),
            localPointOnBody = localBody,
            localPointOnTerrain = localTerrain,
        )
    }

    /** 将 [ManifoldContactRewrite] 原地写回 Bullet 接触流形点。 */
    fun applyManifoldRewrite(
        bodyPoint: ManifoldPoint,
        terrainPoint: ManifoldPoint,
        rewrite: ManifoldContactRewrite,
    ) {
        bodyPoint.setNormalWorldOnB(rewrite.normalWorldOnB)
        bodyPoint.setDistance(rewrite.distance)
        bodyPoint.setPositionWorld(rewrite.positionWorldOnBody)
        terrainPoint.setPositionWorld(rewrite.positionWorldOnTerrain)
        bodyPoint.setLocalPoint(rewrite.localPointOnBody)
        terrainPoint.setLocalPoint(rewrite.localPointOnTerrain)
    }

    /** 清除单条接触点缓存的法向与切向冲量（法线换向时避免旧冲量把刚体弹歪）。 */
    fun clearImpulses(point: ManifoldPoint) {
        point.setAppliedImpulse(0f)
        point.setAppliedImpulseLateral1(0f)
        point.setAppliedImpulseLateral2(0f)
    }

    /** 将世界坐标变换到以 `(bodyLocation, bodyRotation)` 为原点的刚体局部坐标系。 */
    internal fun worldToLocal(worldPos: Vector3f, bodyLocation: Vec3d, bodyRotation: Quatd): Vector3f {
        val dx = worldPos.x.toDouble() - bodyLocation.x
        val dy = worldPos.y.toDouble() - bodyLocation.y
        val dz = worldPos.z.toDouble() - bodyLocation.z
        val lenSq = bodyRotation.x * bodyRotation.x + bodyRotation.y * bodyRotation.y +
            bodyRotation.z * bodyRotation.z + bodyRotation.w * bodyRotation.w
        if (!lenSq.isFinite() || lenSq < 1.0e-12) {
            return Vector3f(dx.toFloat(), dy.toFloat(), dz.toFloat())
        }
        val invLen = 1.0 / sqrt(lenSq)
        val qx = -bodyRotation.x * invLen
        val qy = -bodyRotation.y * invLen
        val qz = -bodyRotation.z * invLen
        val qw = bodyRotation.w * invLen
        val tx = 2.0 * (qy * dz - qz * dy)
        val ty = 2.0 * (qz * dx - qx * dz)
        val tz = 2.0 * (qx * dy - qy * dx)
        return Vector3f(
            (dx + qw * tx + (qy * tz - qz * ty)).toFloat(),
            (dy + qw * ty + (qz * tx - qx * tz)).toFloat(),
            (dz + qw * tz + (qx * ty - qy * tx)).toFloat(),
        )
    }

    /** 禁用接触点时写入的极大分离距离（对齐 MM `ManifoldPoints.setDistance1(id, 5000f)`）。 */
    const val DISABLED_CONTACT_DISTANCE: Float = 5000f

    /** 前后悬伸允许沿车身俯仰支撑面外推的最大轴距比例（平地时外推量恒为 0）。 */
    const val DEFAULT_SUPPORT_EXTRAPOLATION: Double = 0.45

    /** 单侧悬伸外推允许附加的最大垂直抬高量（米），防止极端抬头角度外推失真。 */
    const val MAX_EXTRAPOLATED_LIFT_M: Float = 0.85f

    /**
     * 按前后轴轮底世界坐标与高度，计算任意世界水平点 `(queryWorldX, queryWorldZ)` 处的连续参考底高。
     *
     * - 轴间（`t ∈ [0, 1]`）线性插值，贴合当前车辆俯仰支撑面；
     * - 车头/车尾悬伸段仅在“朝该悬伸方向抬升”时允许按 [maxExtrapolationRatio] 线性外推（受 [MAX_EXTRAPOLATED_LIFT_M] 封顶），
     *   下坡端钳死在轴端底高，避免坡底谷地把参考面压到地下；
     * - 平地行驶时 `frontBottomY == rearBottomY`，外推项严格为 0，对平地 2 格实墙保持零退化实体阻挡。
     */
    fun interpolateTiltedSupportY(
        rearX: Double,
        rearZ: Double,
        rearBottomY: Float,
        frontX: Double,
        frontZ: Double,
        frontBottomY: Float,
        queryWorldX: Float,
        queryWorldZ: Float,
        maxExtrapolationRatio: Double = DEFAULT_SUPPORT_EXTRAPOLATION,
    ): Float {
        if (!rearBottomY.isFinite() || !frontBottomY.isFinite() ||
            !queryWorldX.isFinite() || !queryWorldZ.isFinite()
        ) return Float.NaN
        val ax = frontX - rearX
        val az = frontZ - rearZ
        val lenSq = ax * ax + az * az
        if (!lenSq.isFinite() || lenSq < 1.0e-4) {
            return min(rearBottomY, frontBottomY)
        }
        val rawT = ((queryWorldX.toDouble() - rearX) * ax + (queryWorldZ.toDouble() - rearZ) * az) / lenSq
        val slope = (frontBottomY - rearBottomY).toDouble()
        val ext = maxExtrapolationRatio.coerceAtLeast(0.0)
        val effectiveT = when {
            rawT > 1.0 -> if (slope > 0.0) rawT.coerceAtMost(1.0 + ext) else 1.0
            rawT < 0.0 -> if (slope < 0.0) rawT.coerceAtLeast(-ext) else 0.0
            else -> rawT
        }
        val base = rearBottomY + (slope * effectiveT).toFloat()
        val hi = maxOf(rearBottomY, frontBottomY) + MAX_EXTRAPOLATED_LIFT_M
        val lo = min(rearBottomY, frontBottomY)
        return base.coerceIn(lo, hi)
    }

    private fun Vector3f.isFinite(): Boolean = x.isFinite() && y.isFinite() && z.isFinite()
    private fun Quatd.isFinite(): Boolean = x.isFinite() && y.isFinite() && z.isFinite() && w.isFinite()
}

/**
 * 单个刚体独占的平滑地形接触处理器（支持 Machine-Max `GROUND` 模式的两种角色）：
 * - **车轮角色**（[forWheel]：`radiusM > 0`, `climbAssist = true`）：高度场 + 轮底插值抬升垫 + `ClimbWall`；
 * - **车体/一般零部件角色**（[forHull]：`radiusM == 0`, `climbAssist = false`）：在可爬方块上走平滑高度场，
 *   未压入平滑面的方块尖角直接忽略，防止保险杠/车体底角先于车轮撞停在可爬台阶上；超过步高的障碍仍保持实体阻挡。
 *
 * 线程与所有权约定：
 * - **逐刚体独占**：每个刚体持有一个独立实例，保证自身始终位于局部高度场中心；
 * - **物理线程独占**：内部 `LocalHeightField` 与 `climbableBlocks` 均为无锁可变结构，仅在 Spark 物理线程串行访问。
 */
class SmoothTerrainContact private constructor(
    val radiusM: Float,
    val stepHeightM: Float,
    val climbAssist: Boolean,
    private val horizontalHalfExtentM: Float,
    heightFieldRadius: Int,
    private val supportBottomQuery: SupportBottomQuery?,
) {
    /** 兼容入口：为车轮创建带双段爬坡辅助的处理器。 */
    constructor(
        radiusM: Float,
        stepHeightM: Float = DEFAULT_STEP_HEIGHT_M,
    ) : this(
        radiusM = radiusM,
        stepHeightM = stepHeightM,
        climbAssist = true,
        horizontalHalfExtentM = radiusM,
        heightFieldRadius = DEFAULT_HEIGHT_FIELD_RADIUS,
        supportBottomQuery = null,
    )

    init {
        require(radiusM.isFinite() && radiusM >= 0f) { "radiusM must be non-negative and finite" }
        require(stepHeightM.isFinite() && stepHeightM >= 0f) { "stepHeightM must be non-negative and finite" }
        require(horizontalHalfExtentM.isFinite() && horizontalHalfExtentM > 0f) { "horizontalHalfExtentM must be positive" }
    }

    private val heightField = LocalHeightField(heightFieldRadius.coerceIn(DEFAULT_HEIGHT_FIELD_RADIUS, MAX_HEIGHT_FIELD_RADIUS))
    /** 车轮模式预收集的可爬方块集合（供 `ClimbWall.find` 查邻列）。 */
    private val climbableBlocks = HashSet<BlockPos>(64)
    /** 车体懒判定模式复用的单列临时集合（物理线程独占，零分配）。 */
    private val scratchColumnBlocks = HashSet<BlockPos>(8)

    private var initialized = false
    private var lastCellX = Int.MIN_VALUE
    private var lastCellZ = Int.MIN_VALUE
    private var lastRebuildBaseY = Float.NaN
    private var stepsSinceRebuild = 0
    private var cachedBottomY = Float.NaN

    // 本物理步内累计的接触观测（物理线程独占写）
    internal var stairEntryScale = 0f
    private var stepGrounded = false
    internal var supportImpulseNs = 0.0
        private set
    // Flat support can coexist with a riser. Keep the latter separately for the drive.
    private val platformNormal = Vector3f()
    private val stepRiser = Vector3f()
    private val lastRiser = Vector3f()
    // Sum of horizontal face normals seen this step, including diagonal hull corners that the
    // strict riser filter drops. Used only as an "is pressing into a wall" signal for wall-climb assist.
    private val stepPushFace = Vector3f()
    private val lastPushFace = Vector3f()

    internal fun riserAgainst(x: Double, z: Double): Double {
        val horizontal = kotlin.math.hypot(x, z).coerceAtLeast(0.1)
        return -(lastRiser.x * x + lastRiser.z * z) / horizontal
    }

    internal fun pushFaceAgainst(x: Double, z: Double): Double {
        val horizontal = kotlin.math.hypot(x, z).coerceAtLeast(0.1)
        return (-(lastPushFace.x * x + lastPushFace.z * z) / horizontal).coerceIn(-1.0, 1.0)
    }

    // Read the raw face before filtering the manifold. A hull corner can be discarded
    // or a wheel contact turned into a vertical pad before the motor gets a chance to react.
    private fun observeTerrainFace(level: PhysicsLevel, point: ManifoldPoint, normal: Vector3f, distance: Float) {
        if (distance > 0.025f || !normal.x.isFinite() || !normal.y.isFinite() || !normal.z.isFinite()) return
        val horizontalSq = normal.x * normal.x + normal.z * normal.z
        if (horizontalSq < 0.02f) return
        // Do not kick the hull at a seam between two equal-height full blocks.
        val pos = point.getPositionWorld(Vector3f())
        val x = floor(pos.x - normal.x * 0.1f).toInt()
        val z = floor(pos.z - normal.z * 0.1f).toInt()
        val nearX = floor(pos.x + normal.x * 0.1f).toInt()
        val nearZ = floor(pos.z + normal.z * 0.1f).toInt()
        if (x != nearX || z != nearZ) {
            val y = floor(pos.y).toInt()
            val far = nearbyColumnTop(level, x, y, z)
            val near = nearbyColumnTop(level, nearX, y, nearZ)
            if (far.isFinite() && near.isFinite() && far <= near + 0.05f) return
        }
        if (normal.y > -0.1f) {
            stepPushFace.x += normal.x
            stepPushFace.z += normal.z
        }
        if (normal.y !in -0.1f..0.82f) return
        observeFace(normal, distance)
    }

    private fun observeFace(normal: Vector3f, distance: Float) {
        if (stepHeightM <= 0f || distance > 0.025f || normal.y !in -0.1f..0.82f) return
        val horizontalSq = normal.x * normal.x + normal.z * normal.z
        if (horizontalSq > maxOf(0.25f, stepRiser.lengthSquared())) stepRiser.set(normal.x, 0f, normal.z)
    }

    private var stepBestNormalY = -1f
    private val stepNormal = Vector3f(0f, 1f, 0f)

    @Volatile
    var grounded: Boolean = false
        private set

    @Volatile
    var lastGroundNormalX: Float = 0f
        private set

    @Volatile
    var lastGroundNormalY: Float = 1f
        private set

    @Volatile
    var lastGroundNormalZ: Float = 0f
        private set

    /** 诊断计数：累计高度场改写、抬升垫改写、忽略尖角与高墙阻挡次数。 */
    @Volatile
    var heightFieldContacts: Long = 0L
        private set

    @Volatile
    var liftPadContacts: Long = 0L
        private set

    @Volatile
    var ignoredContacts: Long = 0L
        private set

    @Volatile
    var wallContacts: Long = 0L
        private set

    val rewrittenContacts: Long get() = heightFieldContacts + liftPadContacts + ignoredContacts + wallContacts

    /** 将本处理器挂载到目标刚体的步前、接触创建前与持久接触刷新事件上。 */
    fun attach(
        physicsLevel: PhysicsLevel,
        body: PhysicsRigidBody,
        stepSecondsProvider: () -> Float,
    ): List<Subscription> = listOf(
        body.onPrePhysicsTick {
            onPreStep(physicsLevel, body)
        },
        body.onCollidePre { event ->
            handleCollidePre(physicsLevel, body, event)
        },
        body.onCollideProcessed { event ->
            handleCollideProcessed(physicsLevel, body, event, stepSecondsProvider())
        },
    )

    /** 物理步前：结算上一步接地状态；车轮刷新高度场与可爬方块集合，车体仅递增步计数并在真碰撞时懒计算。 */
    fun onPreStep(physicsLevel: PhysicsLevel, body: PhysicsRigidBody) {
        publishStepObservation()
        stepGrounded = false
        supportImpulseNs = 0.0
        stepRiser.set(0f, 0f, 0f)
        stepPushFace.set(0f, 0f, 0f)
        stepBestNormalY = -1f
        stepNormal.set(0f, 1f, 0f)

        // 车体等懒判定模式不每步预扫 100 列地形，平地无碰撞时保持零扫描开销。
        if (!climbAssist && supportBottomQuery != null) {
            stepsSinceRebuild++
            return
        }

        val loc = body.getPhysicsLocationDp(Vec3d())
        if (!loc.x.isFinite() || !loc.y.isFinite() || !loc.z.isFinite()) return
        val vel = body.getLinearVelocity(Vector3f())
        refreshWheelTerrainData(
            physicsLevel = physicsLevel,
            cx = loc.x.toFloat(),
            cy = loc.y.toFloat(),
            cz = loc.z.toFloat(),
            vx = if (vel.x.isFinite()) vel.x else 0f,
            vz = if (vel.z.isFinite()) vel.z else 0f,
            advanceCounter = true,
        )
    }

    /** 物理步后刷新接地遥测，供同帧状态回读立即读取。 */
    fun flushStepObservation() {
        publishStepObservation()
    }

    /**
     * 接触点加入流形前：拦截已逻辑移除的残留侵入方块；
     * 车体 `GROUND` 模式按命中的方块格心查连续支撑面，若属于可爬方块且尚未压入平滑面则提前跳过尖角接触。
     */
    fun handleCollidePre(
        physicsLevel: PhysicsLevel,
        body: PhysicsRigidBody,
        event: PhysicsBodyEvent.Collide.Pre,
    ): Boolean {
        if (!isTerrainObject(event.o2)) return true
        val terrain = event.o2.owner as? PhysicsChunkSection ?: return true
        if (event.canceled) return false
        val pos = event.o1Point.getPositionWorld(Vector3f())
        val blockPos = BlockPos.containing(pos.x.toDouble(), pos.y.toDouble(), pos.z.toDouble())
        if (event.o1Point.distance < 0f && terrain.isRemoved(blockPos)) return false
        observeTerrainFace(physicsLevel, event.o2Point, event.o2Point.getNormalWorld(Vector3f()), event.o1Point.distance)
        if (!climbAssist) {
            val samples = vehicleTerrainSamples(physicsLevel)
            val locDp = body.getPhysicsLocationDp(Vec3d())
            if (!locDp.x.isFinite() || !locDp.y.isFinite() || !locDp.z.isFinite()) return true
            val refBottomY = resolveLazyClimbableBottomY(body, samples, blockPos) ?: return true
            ensureHeightField(physicsLevel, samples, locDp.x.toFloat(), locDp.z.toFloat(), refBottomY)
            val result = heightField.solveContact(pos, radiusM, pos)
            if (result.penetration.isFinite() &&
                result.penetration + SmoothTerrainContactMath.slopeClearance(result.normal.y) <= 0f) {
                ignoredContacts++
                return false
            }
        }
        return true
    }

    /**
     * 每次接触刷新（求解前）执行内部棱归轴、高墙阻挡、局部高度场与固定低侵入抬升垫改写。
     */
    fun handleCollideProcessed(
        physicsLevel: PhysicsLevel,
        body: PhysicsRigidBody,
        event: PhysicsBodyEvent.Collide.Processed,
        stepSeconds: Float,
    ) {
        if (event.o1Point.distance >= SmoothTerrainContactMath.DISABLED_CONTACT_DISTANCE) return
        val surface = MovingPlatforms.surfaceOf(event.o2)
        if (surface != null) {
            val n = event.o2Point.getNormalWorld(platformNormal)
            val step = surface.stepContact(event, body, n, radiusM, stepHeightM,
                supportBottomQuery, effectiveLiftPenetration(physicsLevel))
            if (step != null) {
                observeFace(n, event.o1Point.distance)
                applyDecision(body, event.o2, event.o1Point, event.o2Point, event.o1Point.index == 0, n, step)
                return
            }
            if (n.y >= 0.5f && event.o1Point.distance <= SmoothTerrainContactMath.WHEEL_SUPPORT_MAX_DISTANCE) {
                recordGroundContact(n)
            }
            return
        }
        if (!isTerrainObject(event.o2)) return
        val locDp = body.getPhysicsLocationDp(Vec3d())
        if (!locDp.x.isFinite() || !locDp.y.isFinite() || !locDp.z.isFinite()) return
        val center = Vector3f(locDp.x.toFloat(), locDp.y.toFloat(), locDp.z.toFloat())
        val velocity = body.getLinearVelocity(Vector3f())
        if (climbAssist && !initialized) {
            refreshWheelTerrainData(
                physicsLevel, center.x, center.y, center.z,
                if (velocity.x.isFinite()) velocity.x else 0f,
                if (velocity.z.isFinite()) velocity.z else 0f,
                advanceCounter = false,
            )
        }

        val bodyPoint = event.o1Point
        val terrainPoint = event.o2Point
        val partIsA = bodyPoint.index == 0
        // terrainPoint.getNormalWorld 在两种 A/B 顺序下都指向刚体（地形 -> 刚体）
        val normal = terrainPoint.getNormalWorld(Vector3f())
        val worldContactPoint = bodyPoint.getPositionWorld(Vector3f())
        val distance = bodyPoint.distance

        val terrainSection = event.o2.owner as? PhysicsChunkSection
        if (terrainSection == null) {
            // 非静态区块地形（例如 Create 运动学装置）：保留 Bullet 原始接触流形，
            // 绝不用静态世界高度场/可爬方块改写或禁用移动平台接触；仅统计朝上接地支撑。
            if (SmoothTerrainContactMath.isRawTerrainGrounded(normal, distance)) {
                supportImpulseNs += bodyPoint.appliedImpulse.coerceAtLeast(0f)
                recordGroundContact(normal)
            }
            return
        }

        // 1. 等高平地内部棱归轴：消除方格接缝上的斜法线与高速自转轮的 ω×r 竖直弹跳
        if (resolveInternalEdge(physicsLevel, body, event.o2, bodyPoint, terrainPoint, normal, center, distance, partIsA)) {
            bodyPoint.setNormalWorldOnB(if (partIsA) Vector3f(0f, 1f, 0f) else Vector3f(0f, -1f, 0f))
        }

        // 2. 定位命中的地形方块，拦截已逻辑移除的残留方块
        val blockPos = resolveContactBlock(terrainSection, worldContactPoint, normal)
        if (blockPos != null) {
            val snapshot = terrainSection.getBlockSnapshot(blockPos)
            if (snapshot == null) {
                if (distance < 0f) disableContact(bodyPoint)
                return
            }
        }

        observeTerrainFace(physicsLevel, terrainPoint, normal, distance)
        val liftPen = effectiveLiftPenetration(physicsLevel)
        val samples = vehicleTerrainSamples(physicsLevel)
        val wall = if (radiusM > 0f && climbAssist && blockPos != null) {
            findBlockingWall(physicsLevel, samples, center, velocity, blockPos, stepSeconds, liftPen)
        } else null

        val inClimbable = if (blockPos == null) {
            false
        } else if (!climbAssist && supportBottomQuery != null) {
            val refBottomY = resolveLazyClimbableBottomY(body, samples, blockPos)
            if (refBottomY != null) {
                ensureHeightField(physicsLevel, samples, center.x, center.z, refBottomY)
                true
            } else {
                false
            }
        } else {
            climbableBlocks.contains(blockPos)
        }
        val erpRate = if (radiusM > 0f && climbAssist && stepSeconds.isFinite() && stepSeconds > 1.0e-5f) {
            physicsLevel.world.solverInfo.contactErp() / stepSeconds
        } else 0f

        val decision = SmoothTerrainContactMath.evaluateGroundContact(
            wheelCenter = center,
            wheelVelocity = velocity,
            radiusM = radiusM,
            worldContactPoint = worldContactPoint,
            rawNormalTowardBody = normal,
            distance = distance,
            inClimbableSet = inClimbable,
            heightField = heightField,
            wall = wall,
            erpRate = erpRate,
            liftPenetrationM = liftPen,
            climbAssist = climbAssist,
        )

        val response = if (stairEntryScale > 0f) {
            SmoothTerrainContactMath.rampEntry(decision, velocity, center, radiusM, stairEntryScale)
        } else decision
        applyDecision(body, event.o2, bodyPoint, terrainPoint, partIsA, normal, response)
    }

    private fun applyDecision(
        body: PhysicsRigidBody,
        terrain: PhysicsCollisionObject,
        bodyPoint: ManifoldPoint,
        terrainPoint: ManifoldPoint,
        partIsA: Boolean,
        currentNormal: Vector3f,
        decision: GroundContactDecision,
    ) {
        if (decision.clearImpulses) {
            SmoothTerrainContactMath.clearImpulses(bodyPoint)
        }
        if (decision.zeroRestitution) {
            bodyPoint.setCombinedRestitution(0f)
        }
        if (decision.response == GroundContactResponse.HEIGHT_FIELD) {
            decision.normalTowardBody?.let { observeFace(it, decision.distance) }
        }
        if (!climbAssist && decision.response == GroundContactResponse.HEIGHT_FIELD &&
            (decision.normalTowardBody?.y ?: 1f) < 0.995f
        ) {
            // Let the belly slide over a climbable crest without acting as a parking brake.
            bodyPoint.setCombinedFriction(0.08f)
        }
        if (decision.zeroFriction) {
            bodyPoint.setCombinedFriction(0f)
        }

        val targetNormal = decision.normalTowardBody
        val targetPoint = decision.actionPointWorld
        if (targetNormal != null && targetPoint != null && decision.distance.isFinite()) {
            val bodyLoc = body.getPhysicsLocationDp(Vec3d())
            val bodyRot = body.getPhysicsRotationDp(Quatd())
            val terrainLoc = terrain.getPhysicsLocationDp(Vec3d())
            val terrainRot = terrain.getPhysicsRotationDp(Quatd())
            val rewrite = SmoothTerrainContactMath.computeManifoldRewrite(
                bodyIsObjectA = partIsA,
                actionPointWorld = targetPoint,
                normalTowardBody = targetNormal,
                distance = decision.distance,
                bodyLocation = bodyLoc,
                bodyRotation = bodyRot,
                terrainLocation = terrainLoc,
                terrainRotation = terrainRot,
            )
            if (rewrite != null) {
                SmoothTerrainContactMath.applyManifoldRewrite(bodyPoint, terrainPoint, rewrite)
            }
        } else {
            if (targetNormal != null) {
                val nOnB = if (partIsA) Vector3f(targetNormal) else Vector3f(-targetNormal.x, -targetNormal.y, -targetNormal.z)
                bodyPoint.setNormalWorldOnB(nOnB)
            }
            if (decision.distance.isFinite()) {
                bodyPoint.setDistance(decision.distance)
            }
        }

        when (decision.response) {
            GroundContactResponse.HEIGHT_FIELD -> heightFieldContacts++
            GroundContactResponse.PAD -> liftPadContacts++
            GroundContactResponse.IGNORE -> ignoredContacts++
            GroundContactResponse.WALL -> wallContacts++
            GroundContactResponse.SUPPORT, GroundContactResponse.ORIGINAL -> Unit
        }
        if (decision.grounded) {
            supportImpulseNs += bodyPoint.appliedImpulse.coerceAtLeast(0f)
            recordGroundContact(targetNormal ?: currentNormal)
        }
    }

    /**
     * 平地等高接缝内部棱处置（对齐 MM `resolveInternalEdge`）：
     * 两侧柱顶等高时把斜法线归轴到 +Y；若为分离点（`distance >= 0`），同步把作用点挪到轮心正下方，
     * 消除自转轮 `ω × r` 的虚假竖直弹跳。
     */
    private fun resolveInternalEdge(
        physicsLevel: PhysicsLevel,
        body: PhysicsRigidBody,
        terrain: PhysicsCollisionObject,
        bodyPoint: ManifoldPoint,
        terrainPoint: ManifoldPoint,
        normal: Vector3f,
        wheelCenter: Vector3f,
        distance: Float,
        partIsA: Boolean,
    ): Boolean {
        if (normal.y < SmoothTerrainContactMath.CLIMB_SUPPORT_NORMAL_Y) return false
        val hx = abs(normal.x)
        val hz = abs(normal.z)
        if (hx + hz < SmoothTerrainContactMath.EDGE_DIAGONAL_MIN) return false

        val point = terrainPoint.getPositionWorld(Vector3f())
        val xDominant = hx >= hz
        val coord = if (xDominant) point.x else point.z
        val boundary = coord.roundToInt()
        if (abs(coord - boundary) > SmoothTerrainContactMath.EDGE_BOUNDARY_TOLERANCE_M) return false

        val refY = floor(point.y.toDouble()).toInt()
        val px = floor(point.x.toDouble()).toInt()
        val pz = floor(point.z.toDouble()).toInt()
        val lowerTop = nearbyColumnTop(physicsLevel, if (xDominant) boundary - 1 else px, refY, if (xDominant) pz else boundary - 1)
        val upperTop = nearbyColumnTop(physicsLevel, if (xDominant) boundary else px, refY, if (xDominant) pz else boundary)
        if (!lowerTop.isFinite() || !upperTop.isFinite()) return false
        if (abs(lowerTop - upperTop) >= SmoothTerrainContactMath.EDGE_EQUAL_TOP_TOLERANCE_M) return false

        if (radiusM > 0f && distance >= 0f) {
            val projected = Vector3f(wheelCenter.x, point.y, wheelCenter.z)
            val bodyLoc = body.getPhysicsLocationDp(Vec3d())
            val bodyRot = body.getPhysicsRotationDp(Quatd())
            val terrainLoc = terrain.getPhysicsLocationDp(Vec3d())
            val terrainRot = terrain.getPhysicsRotationDp(Quatd())
            val rewrite = SmoothTerrainContactMath.computeManifoldRewrite(
                bodyIsObjectA = partIsA,
                actionPointWorld = projected,
                normalTowardBody = Vector3f(0f, 1f, 0f),
                distance = distance,
                bodyLocation = bodyLoc,
                bodyRotation = bodyRot,
                terrainLocation = terrainLoc,
                terrainRotation = terrainRot,
            )
            if (rewrite != null) {
                SmoothTerrainContactMath.applyManifoldRewrite(bodyPoint, terrainPoint, rewrite)
            }
        }
        normal.set(0f, 1f, 0f)
        return true
    }

    private fun nearbyColumnTop(physicsLevel: PhysicsLevel, x: Int, refY: Int, z: Int): Float {
        var top = Float.NaN
        val manager = physicsLevel.terrainManager
        for (dy in 1 downTo -1) {
            val pos = BlockPos(x, refY + dy, z)
            val snapshot = manager.getBlockSnapshotAt(pos) ?: continue
            if (snapshot.state.`is`(ModTags.Blocks.VEHICLE_PASS_THROUGH)) continue
            val shape = snapshot.state.getCollisionShape(EmptyBlockGetter.INSTANCE, BlockPos.ZERO)
            if (shape.isEmpty) continue
            val worldTop = pos.y + shape.max(Direction.Axis.Y).toFloat()
            if (top.isNaN() || worldTop > top) top = worldTop
        }
        return top
    }

    private fun findBlockingWall(
        physicsLevel: PhysicsLevel,
        samples: TerrainSamples,
        center: Vector3f,
        velocity: Vector3f,
        contactBlock: BlockPos,
        stepSeconds: Float,
        maxPenetration: Float,
    ): ClimbWall? {
        if (climbableBlocks.isEmpty() || !stepSeconds.isFinite() || stepSeconds <= 0f) return null
        val bottomY = if (cachedBottomY.isFinite()) cachedBottomY else (center.y - radiusM)
        return ClimbWall.find(
            contactBlock,
            center,
            velocity,
            radiusM,
            bottomY,
            stepHeightM,
            stepSeconds,
            maxPenetration,
            climbableBlocks,
            samples,
        ) { pos, face, probeCenter ->
            climbWallFaceTouchesWheel(physicsLevel, pos, face, probeCenter)
        }
    }

    /** 检查候选立面方块的真实碰撞箱侧面是否覆盖轮心投影（对齐 MM `climbWallFaceTouchesWheel`）。 */
    private fun climbWallFaceTouchesWheel(
        physicsLevel: PhysicsLevel,
        pos: BlockPos,
        face: Direction,
        center: Vector3f,
    ): Boolean {
        val block = physicsLevel.terrainManager.getBlockSnapshotAt(pos) ?: return false
        if (block.state.`is`(ModTags.Blocks.VEHICLE_PASS_THROUGH)) return false
        if (!LocalHeightField.isHeightFieldSurface(block.state)) return false
        val localX = center.x - pos.x
        val localY = center.y - pos.y
        val localZ = center.z - pos.z
        for (box in block.state.getCollisionShape(EmptyBlockGetter.INSTANCE, BlockPos.ZERO).toAabbs()) {
            val touchesBoundary = when (face) {
                Direction.WEST -> box.minX <= 1.0e-4
                Direction.EAST -> box.maxX >= 1.0 - 1.0e-4
                Direction.NORTH -> box.minZ <= 1.0e-4
                Direction.SOUTH -> box.maxZ >= 1.0 - 1.0e-4
                else -> false
            }
            if (!touchesBoundary || localY < box.minY || localY > box.maxY) continue
            if (face.axis == Direction.Axis.X && localZ >= box.minZ && localZ <= box.maxZ) return true
            if (face.axis == Direction.Axis.Z && localX >= box.minX && localX <= box.maxX) return true
        }
        return false
    }

    /**
     * 车体懒判定：按 `blockPos` 格心 `(x + 0.5, z + 0.5)` 查询连续支撑面参考底高，
     * 仅对命中的单列运行 [ClimbRange.collect]。同一物理步内命中同一方块的所有接触点拿到的结论完全一致。
     * 返回该列通过检查时使用的参考底高；不可爬或当前姿态停用时返回 null。
     */
    private fun resolveLazyClimbableBottomY(
        body: PhysicsRigidBody,
        samples: TerrainSamples,
        blockPos: BlockPos,
    ): Float? {
        val query = supportBottomQuery ?: return if (climbableBlocks.contains(blockPos)) cachedBottomY else null
        val refBottomY = query.referenceBottomY(body, blockPos.x + 0.5f, blockPos.z + 0.5f)
        if (!refBottomY.isFinite()) return null
        scratchColumnBlocks.clear()
        ClimbRange(refBottomY, stepHeightM).collect(blockPos.x, blockPos.z, samples, scratchColumnBlocks)
        return if (scratchColumnBlocks.contains(blockPos)) refBottomY else null
    }

    private fun ensureHeightField(
        physicsLevel: PhysicsLevel,
        samples: TerrainSamples,
        cx: Float,
        cz: Float,
        baseY: Float,
    ) {
        val cellX = floor(cx.toDouble()).toInt()
        val cellZ = floor(cz.toDouble()).toInt()
        val verticalShift = !lastRebuildBaseY.isFinite() || abs(baseY - lastRebuildBaseY) >= VERTICAL_REBUILD_THRESHOLD_M
        if (!initialized || cellX != lastCellX || cellZ != lastCellZ || verticalShift || stepsSinceRebuild >= DEFAULT_REFRESH_INTERVAL_STEPS) {
            heightField.rebuild(samples, cellX, cellZ, baseY)
            lastCellX = cellX
            lastCellZ = cellZ
            lastRebuildBaseY = baseY
            stepsSinceRebuild = 0
            initialized = true
        }
    }

    private fun refreshWheelTerrainData(
        physicsLevel: PhysicsLevel,
        cx: Float,
        cy: Float,
        cz: Float,
        vx: Float,
        vz: Float,
        advanceCounter: Boolean,
    ) {
        val bottomY = cy - radiusM
        cachedBottomY = bottomY
        if (advanceCounter) stepsSinceRebuild++

        val samples = vehicleTerrainSamples(physicsLevel)
        ensureHeightField(physicsLevel, samples, cx, cz, bottomY)

        // 每步刷新轮周与前向速度扩展范围内的可爬方块集合（供 ClimbWall 查邻列）
        climbableBlocks.clear()
        val leadX = (vx * 0.1f).coerceIn(-2f, 2f)
        val leadZ = (vz * 0.1f).coerceIn(-2f, 2f)
        val span = horizontalHalfExtentM + 0.5f
        val minX = floor((minOf(cx, cx + leadX) - span).toDouble()).toInt()
        val maxX = ceil((maxOf(cx, cx + leadX) + span).toDouble()).toInt()
        val minZ = floor((minOf(cz, cz + leadZ) - span).toDouble()).toInt()
        val maxZ = ceil((maxOf(cz, cz + leadZ) + span).toDouble()).toInt()
        val range = ClimbRange(bottomY, stepHeightM)
        for (x in minX..maxX) {
            for (z in minZ..maxZ) {
                range.collect(x, z, samples, climbableBlocks)
            }
        }
    }

    /**
     * 确保抬升垫与高度场写入深度严格低于 Bullet `splitImpulsePenetrationThreshold`，
     * 迫使求解器走 ERP 速度约束平稳抬升，不触发 split-impulse 位置瞬移弹射。
     */
    private fun effectiveLiftPenetration(physicsLevel: PhysicsLevel): Float {
        val cap = SmoothTerrainContactMath.DEFAULT_CLIMB_LIFT_PENETRATION_M
        val info = physicsLevel.world.solverInfo
        if (info.isSplitImpulseEnabled) {
            val threshold = abs(info.splitImpulseThreshold())
            if (threshold.isFinite() && threshold > 0.005f) {
                return min(cap, (threshold - 0.001f).coerceAtLeast(0.005f))
            }
        }
        return cap
    }

    private fun resolveContactBlock(
        terrain: PhysicsChunkSection?,
        worldContactPoint: Vector3f,
        normalTowardBody: Vector3f,
    ): BlockPos? {
        if (terrain != null) {
            val origin = terrain.sectionPos.origin()
            for (depth in CONTACT_PROBE_DEPTHS) {
                val pos = terrain.getBlockPosFromContactPoint(worldContactPoint, normalTowardBody, depth)
                val rx = pos.x - origin.x
                val ry = pos.y - origin.y
                val rz = pos.z - origin.z
                if (rx in 0..15 && ry in 0..15 && rz in 0..15) return pos
            }
            return null
        }
        return BlockPos(
            floor((worldContactPoint.x - normalTowardBody.x * 0.05f).toDouble()).toInt(),
            floor((worldContactPoint.y - normalTowardBody.y * 0.05f).toDouble()).toInt(),
            floor((worldContactPoint.z - normalTowardBody.z * 0.05f).toDouble()).toInt(),
        )
    }

    private fun disableContact(bodyPoint: ManifoldPoint) {
        bodyPoint.setDistance(DISABLED_CONTACT_DISTANCE_M)
        SmoothTerrainContactMath.clearImpulses(bodyPoint)
    }

    private fun recordGroundContact(normalTowardBody: Vector3f) {
        if (!normalTowardBody.x.isFinite() || !normalTowardBody.y.isFinite() || !normalTowardBody.z.isFinite()) return
        stepGrounded = true
        if (normalTowardBody.y > stepBestNormalY) {
            stepBestNormalY = normalTowardBody.y
            val lenSq = normalTowardBody.lengthSquared()
            if (lenSq > 1.0e-8f) {
                val invLen = 1f / sqrt(lenSq)
                stepNormal.set(
                    normalTowardBody.x * invLen,
                    normalTowardBody.y * invLen,
                    normalTowardBody.z * invLen,
                )
            } else {
                stepNormal.set(0f, 1f, 0f)
            }
        }
    }

    private fun publishStepObservation() {
        lastRiser.set(stepRiser)
        lastPushFace.set(stepPushFace)
        grounded = stepGrounded
        if (stepGrounded) {
            lastGroundNormalX = stepNormal.x
            lastGroundNormalY = stepNormal.y
            lastGroundNormalZ = stepNormal.z
        }
    }

    companion object {
        const val DEFAULT_HEIGHT_FIELD_RADIUS: Int = 3
        private const val MAX_HEIGHT_FIELD_RADIUS: Int = 6
        const val DEFAULT_STEP_HEIGHT_M: Float = 2.05f
        const val DEFAULT_REFRESH_INTERVAL_STEPS: Int = 20
        private const val VERTICAL_REBUILD_THRESHOLD_M: Float = 0.75f
        private const val DISABLED_CONTACT_DISTANCE_M: Float = 5000f
        private val CONTACT_PROBE_DEPTHS = floatArrayOf(0f, -0.02f, -0.06f)

        /** 为独立车轮创建 `GROUND + climbAssist` 地形接触处理器。 */
        fun forWheel(
            radiusM: Float,
            stepHeightM: Float = DEFAULT_STEP_HEIGHT_M,
        ): SmoothTerrainContact = SmoothTerrainContact(radiusM, stepHeightM)

        /**
         * 为车体/底盘等一般刚体创建懒判定 `GROUND` 模式地形接触处理器：
         * 平地无接触时零地形扫描；发生地形接触时按方块格心查询 [supportBottomQuery] 连续参考底高，
         * 仅校验命中的单列并惰性刷新高度场，兼顾多级楼梯抬头爬坡与平地 2 格墙零穿模阻挡。
         */
        fun forHull(
            stepHeightM: Float = DEFAULT_STEP_HEIGHT_M,
            horizontalHalfExtentM: Float,
            supportBottomQuery: SupportBottomQuery,
        ): SmoothTerrainContact {
            val safeHalf = horizontalHalfExtentM.takeIf { it.isFinite() && it > 0.5f } ?: 2.0f
            val hfRadius = ceil(safeHalf.toDouble()).toInt().coerceIn(DEFAULT_HEIGHT_FIELD_RADIUS, MAX_HEIGHT_FIELD_RADIUS)
            return SmoothTerrainContact(
                radiusM = 0f,
                stepHeightM = stepHeightM,
                climbAssist = false,
                horizontalHalfExtentM = safeHalf,
                heightFieldRadius = hfRadius,
                supportBottomQuery = supportBottomQuery,
            )
        }

        private fun isTerrainObject(pco: PhysicsCollisionObject): Boolean =
            (pco.collisionGroup and CollisionGroups.TERRAIN) != 0
    }
}
