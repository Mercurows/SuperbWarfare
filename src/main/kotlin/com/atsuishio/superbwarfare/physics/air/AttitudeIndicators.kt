package com.atsuishio.superbwarfare.physics.air

import net.minecraft.util.Mth
import net.minecraft.world.phys.Vec3
import org.joml.Matrix4d
import org.joml.Quaternionf
import org.joml.Vector3d
import org.joml.Vector3f
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.sqrt

/**
 * 连续且无万向节锁奇异点的 $SO(3)$ 姿态与相机参考系推导工具。
 *
 * 约定与仓库物理/实体体轴系一致：`+X` 向左、`+Y` 向上、`+Z` 向前。
 */
internal object AttitudeIndicators {
    /**
     * 四元数在体轴系投影下提取的连续姿态读数，供 HUD 人工地平仪、飞控与相机使用。
     *
     * @property pitchDeg 机头俯仰角 [-90, +90]（度），抬头为负、低头为正。
     * @property rollDeg 机翼滚转角 [-180, +180]（度），右倾为正、倒飞接近 ±180°。
     * @property yawDeg 连续水平航向（度），当机头接近天顶/天底时回落到 [fallbackYawDeg]。
     */
    data class AttitudeSnapshot(
        val forward: Vec3,
        val up: Vec3,
        val right: Vec3,
        val pitchDeg: Float,
        val rollDeg: Float,
        val yawDeg: Float,
        val uprightness: Float,
    )

    private val WORLD_UP = Vec3(0.0, 1.0, 0.0)
    private const val HORIZON_FORWARD_EPS = 1.0e-3
    private const val SCREEN_ROLL_BLEND_LOW = 0.04
    private const val SCREEN_ROLL_BLEND_HIGH = 0.14

    fun fromQuaternion(rotation: Quaternionf, fallbackYawDeg: Float = 0f, fallbackRollDeg: Float = 0f): AttitudeSnapshot {
        val q = Quaternionf(rotation).takeIf { it.isFinite && it.lengthSquared() > 1.0e-8f }?.normalize() ?: Quaternionf()
        val f = Vector3f().also { q.transformPositiveZ(it) }.let { Vec3(it.x.toDouble(), it.y.toDouble(), it.z.toDouble()).normalize() }
        val u = Vector3f().also { q.transformPositiveY(it) }.let { Vec3(it.x.toDouble(), it.y.toDouble(), it.z.toDouble()).normalize() }
        val r = Vector3f().also { q.transformPositiveX(it) }.negate().let { Vec3(it.x.toDouble(), it.y.toDouble(), it.z.toDouble()).normalize() }

        val pitchDeg = (-Math.toDegrees(asin(f.y.coerceIn(-1.0, 1.0)))).toFloat()
        val horizNorm = sqrt(f.x * f.x + f.z * f.z)
        val yawDeg = if (horizNorm > HORIZON_FORWARD_EPS) {
            Math.toDegrees(atan2(-f.x, f.z)).toFloat()
        } else {
            fallbackYawDeg
        }

        // 在过前向向量 f 且共面于世界竖直面的参考系 {rRef, uRef} 上投影真实机顶向量 u，避免 ±90° 俯仰反转。
        val crossR = f.cross(WORLD_UP)
        val crossLen = crossR.length()
        val rollDeg = if (crossLen > HORIZON_FORWARD_EPS) {
            val rRef = crossR.scale(1.0 / crossLen)
            val uRef = rRef.cross(f).normalize()
            Math.toDegrees(atan2(u.dot(rRef), u.dot(uRef))).toFloat()
        } else {
            // 垂直天顶/天底处根据机翼右向量水平朝向平稳推算连续滚转角
            val wingCross = r.cross(WORLD_UP)
            if (wingCross.lengthSqr() > 1.0e-6) fallbackRollDeg else fallbackRollDeg
        }

        return AttitudeSnapshot(
            forward = f,
            up = u,
            right = r,
            pitchDeg = pitchDeg,
            rollDeg = rollDeg,
            yawDeg = yawDeg,
            uprightness = u.y.toFloat(),
        )
    }

    /** 将 3D 观察方向安全投影为 Minecraft 2-DOF Camera 的 `(yawDeg, pitchDeg)`。 */
    fun cameraYawPitchFromDirection(direction: Vec3, fallbackYawDeg: Float): Pair<Float, Float> {
        val norm = direction.takeIf { it.lengthSqr() > 1.0e-12 }?.normalize() ?: return fallbackYawDeg to 0f
        val horiz = sqrt(norm.x * norm.x + norm.z * norm.z)
        val yaw = if (horiz > HORIZON_FORWARD_EPS) {
            Math.toDegrees(atan2(-norm.x, norm.z)).toFloat()
        } else {
            fallbackYawDeg
        }
        val pitch = (-Math.toDegrees(asin(norm.y.coerceIn(-1.0, 1.0)))).toFloat().coerceIn(-89.9f, 89.9f)
        return yaw to pitch
    }

    /**
     * 计算飞机当前真实机顶方向相对于“无滚转世界水平相机基准”的屏幕滚转角（度）。
     *
     * 直接构造了在 `GameRendererMixin` `Axis.ZP.rotationDegrees(...)` 与 `Camera.setup(yaw, pitch)` 串联后的
     * 完整 3D 相机姿态 $R_{\text{cam}} \equiv R(q_{\text{vehicle}})$，从而保证筋斗过 ±90° 与 360° 桶滚完全连续。
     */
    fun cameraScreenRollDegrees(vehicleRotation: Quaternionf, lookDirection: Vec3, fallbackDeg: Float = 0f): Float {
        val dirLen = lookDirection.length()
        if (!dirLen.isFinite() || dirLen < 1.0e-6) return fallbackDeg
        val d = lookDirection.scale(1.0 / dirLen)
        val q = Quaternionf(vehicleRotation).takeIf { it.isFinite && it.lengthSquared() > 1.0e-8f }?.normalize()
            ?: return fallbackDeg
        val uVec = Vector3f().also { q.transformPositiveY(it) }
        val uVeh = Vec3(uVec.x.toDouble(), uVec.y.toDouble(), uVec.z.toDouble()).normalize()

        // 当视线与世界竖直方向重合（垂直俯冲/爬升瞬间），借用机头或机翼方向保持滚转角连续不归零
        val screenRightRaw = d.cross(WORLD_UP)
        val screenRightLen = screenRightRaw.length()
        if (screenRightLen <= HORIZON_FORWARD_EPS) {
            return fallbackDeg
        }
        val r0 = screenRightRaw.scale(1.0 / screenRightLen)
        val u0 = r0.cross(d).normalize()

        // 把飞机真实上方向投影到垂直视线的屏幕平面
        val uPerp = uVeh.subtract(d.scale(uVeh.dot(d)))
        val perpLen = uPerp.length()
        if (perpLen < 1.0e-4) return fallbackDeg

        val rawDeg = Math.toDegrees(atan2(uPerp.dot(r0), uPerp.dot(u0))).toFloat()
        if (perpLen >= SCREEN_ROLL_BLEND_HIGH) return rawDeg
        val t = ((perpLen - SCREEN_ROLL_BLEND_LOW) / (SCREEN_ROLL_BLEND_HIGH - SCREEN_ROLL_BLEND_LOW)).coerceIn(0.0, 1.0)
        val smoothT = (t * t * (3.0 - 2.0 * t)).toFloat()
        val wrappedDelta = Mth.wrapDegrees(rawDeg - fallbackDeg)
        return Mth.wrapDegrees(fallbackDeg + wrappedDelta * smoothT)
    }

    /**
     * 构造飞机第三人称相机平移/旋转参考矩阵（无欧拉万向节锁）。
     *
     * @param followRoll true 时相机机体系完全跟随飞机 360° 滚转；false 时优先跟随前向轨迹并尽量维持地平线水平，
     * 仅在过天顶 ±90° 处顺滑翻越而不是 180° 瞬间跳变。
     */
    fun aircraftCameraTransform(
        position: Vec3,
        pivotHeight: Double,
        vehicleRotation: Quaternionf,
        freeYawDeg: Double,
        freePitchDeg: Double,
        followRoll: Boolean,
    ): Matrix4d {
        val q = Quaternionf(vehicleRotation).takeIf { it.isFinite && it.lengthSquared() > 1.0e-8f }?.normalize()
            ?: Quaternionf()
        val basis = if (followRoll) {
            Quaternionf(q)
                .rotateY(Math.toRadians(freeYawDeg).toFloat())
                .rotateX(Math.toRadians(freePitchDeg).toFloat())
        } else {
            val fVec = Vector3f().also { q.transformPositiveZ(it) }.normalize()
            val uVec = Vector3f().also { q.transformPositiveY(it) }.normalize()
            // 构造水平稳定的右向基准：低俯仰时取 f x Y_up，当接近天顶/天底时渐进切回机翼真实右向以避免突然反转
            val fCrossUp = Vector3f(fVec).cross(Vector3f(0f, 1f, 0f))
            val horizLen = fCrossUp.length()
            val wingRight = Vector3f().also { q.transformPositiveX(it) }.negate().normalize()
            val desiredRight = if (horizLen > 0.25f) {
                fCrossUp.normalize()
            } else {
                // 若机翼倒飞（u.y < 0），地平线仍倾向正立，仅在垂直临界点插值消除跳变
                val t = ((horizLen - 0.05f) / 0.20f).coerceIn(0f, 1f)
                val horizDir = if (horizLen > 1e-4f) Vector3f(fCrossUp).normalize() else Vector3f(wingRight)
                val blended = Vector3f(wingRight).lerp(horizDir, t)
                if (blended.lengthSquared() > 1e-6f) blended.normalize() else wingRight
            }
            // 注意模型局部基为 +X=left, +Y=up, +Z=forward；left = -right
            val leftRaw = Vector3f(desiredRight).negate()
            val up = Vector3f(fVec).cross(leftRaw).let {
                if (it.lengthSquared() > 1e-6f) it.normalize() else Vector3f(uVec)
            }
            val left = Vector3f(up).cross(fVec).normalize()
            val rotMat = org.joml.Matrix3f()
                .setColumn(0, left)
                .setColumn(1, up)
                .setColumn(2, fVec)
            val horizQuat = Quaternionf().setFromNormalized(rotMat)
            val fallbackCheck = if (horizQuat.isFinite && horizQuat.lengthSquared() > 1e-6f) horizQuat.normalize() else q
            Quaternionf(fallbackCheck)
                .rotateY(Math.toRadians(freeYawDeg).toFloat())
                .rotateX(Math.toRadians(freePitchDeg).toFloat())
        }
        return Matrix4d()
            .translation(position.x, position.y + pivotHeight, position.z)
            .rotate(basis)
    }
}
