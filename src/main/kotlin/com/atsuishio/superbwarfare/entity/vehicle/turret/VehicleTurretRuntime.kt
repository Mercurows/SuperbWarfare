package com.atsuishio.superbwarfare.entity.vehicle.turret

import com.atsuishio.superbwarfare.data.vehicle.subdata.TurretInfo
import com.atsuishio.superbwarfare.data.vehicle.subdata.partRecovery
import com.atsuishio.superbwarfare.data.vehicle.subdata.partRepairing
import net.minecraft.util.Mth
import net.minecraft.world.phys.Vec3
import org.joml.Matrix4d
import org.joml.Quaterniond

/** 一个炮塔的运行时状态（所有炮塔同构）。 */
class VehicleTurretRuntime(
    val def: TurretInfo,
    private val geometryResolver: (TurretInfo) -> TurretGeometry,
) {
    private fun geometry(): TurretGeometry = geometryResolver(def)

    /** 炮塔 yaw 枢轴：取模型 `YawBone` 的绑定 pivot。 */
    val pivot: Vec3 get() = geometry().pivot

    /** 炮管安装点：取 `PitchBone` 与 `YawBone` 的 pivot 差值。 */
    val barrelPos: Vec3? get() = geometry().barrelPos

    /** 炮塔安装俯仰：取 `YawBone` 的绑定旋转。 */
    val mountPitch: Float get() = geometry().mountPitch

    /** 炮塔安装横滚：取 `YawBone` 的绑定旋转。 */
    val mountRoll: Float get() = geometry().mountRoll

    val initialYaw: Float = def.defaultBarrelDirection?.y ?: 0f
    /** 运行时初始炮管俯仰（负 = 抬头），来自 `DefaultBarrelDirection.x`。 */
    val initialPitch: Float = def.defaultBarrelDirection?.x ?: 0f

    /** 炮塔 yaw 限位以 [initialYaw] 为基准：数据范围相对初始朝向，而不是父级正前方。 */
    private fun offsetYawLimit(limit: Float): Float {
        if (limit <= -Float.MAX_VALUE / 2f || limit >= Float.MAX_VALUE / 2f) return limit
        return (if (initialYaw.isFinite()) initialYaw else 0f) + limit
    }

    var yaw: Float = initialYaw
    var yawO: Float = initialYaw
    var pitch: Float = initialPitch
    var pitchO: Float = initialPitch

    /** 服务端同步来的目标角，客户端用于插值 */
    var syncedYaw: Float = initialYaw
    var syncedPitch: Float = initialPitch

    /** 原生滑台实测的炮管后坐行程（米，正向后）与速度；仅主炮塔由物理适配器写入。 */
    var barrelRecoilM: Float = 0f
    var barrelRecoilPrevM: Float = 0f
    var barrelRecoilVelMps: Float = 0f
    var barrelRecoilPrevVelMps: Float = 0f

    var maxHealth: Float = def.maxHealth
    var health: Float = def.maxHealth
    var damaged: Boolean = false

    /** 击毁后转速随维修进度逐渐恢复。 */
    fun updateDamageState(previous: Boolean = damaged) {
        damaged = partRepairing(health, maxHealth, previous)
    }

    /** 该炮塔独立的起火状态/倒计时。 */
    var burned: Boolean = false
    var burnTimer: Int = 0

    // 第一人称/瞄准的直接鼠标控制状态
    var directYawInput: Float = 0f
    var directPitchInput: Float = 0f
    var directAimInitialized: Boolean = false
    internal val directYawAxis = DirectAimMath.MouseAxis()
    internal val directPitchAxis = DirectAimMath.MouseAxis()
    internal var directPartialTick = 0f
    internal var directTracking = false
    internal var directSoundYaw = initialYaw
    internal var directSoundPitch = initialPitch
    /** 完整世界瞄准姿态；极点处仍保留 right/up，不能仅从方向反解。 */
    internal val directAimRotation: Quaterniond = Quaterniond()
    /** 瞄准目标有独立的连续关节分支，不可用滞后的实际电机角度替代。 */
    internal var directTargetAngles = DirectAimMath.Angles(initialYaw, initialPitch)
    internal fun resetDirectAim() {
        directAimInitialized = false
        directPreviousRotation = null
        directPartialTick = 0f
        directTracking = false
        directYawAxis.reset()
        directPitchAxis.reset()
        directYawInput = 0f
        directPitchInput = 0f
        servoTargetActive = false
        worldAimDir = null
    }

    /** 服务端：当前是否处于直接控制（由客户端 TurretAngleMessage 置位） */
    var directActive: Boolean = false

    /**
     * 下发给 60 Hz 物理多体伺服的真实最终目标角（度，不做 20 Hz 阶梯切片以彻底消除惯性过冲）。
     * 当 [servoTargetActive] 为 false（无操作员或由外部脚本/AI 直接写入 [yaw]/[pitch]）时，
     * 物理伺服退回追踪 [yaw]/[pitch]。
     */
    var servoTargetYaw: Float = initialYaw
    var servoTargetPitch: Float = initialPitch
    var servoTargetActive: Boolean = false

    /** 操作员当前世界空间瞄准单位向量（1P 来自持久化目标方向，3P 来自玩家视线），供 60 Hz 物理稳像实时逆解。 */
    var worldAimDir: Vec3? = null

    /** 上一采样时的安装架姿态，供无稳像和垂直稳像模式使用。 */
    internal var directPreviousRotation: Matrix4d? = null

    val traverseScale: Float get() = (0.05 + 0.95 * partRecovery(health, maxHealth, damaged)).toFloat()
    val yawSpeed: Float get() = def.turnSpeed.y * traverseScale
    val pitchSpeed: Float get() = def.turnSpeed.x * traverseScale
    val minYaw: Float get() = offsetYawLimit(def.turretYawRange.x)
    val maxYaw: Float get() = offsetYawLimit(def.turretYawRange.y)
    // 状态 pitch 沿用旧 getTurretPitch(0) 约定：负 = 抬头，正 = 低头。
    // 数据 BarrelPitchRange 与旧 TurretPitchRange 一致（min/max 仰角），因此状态范围取反。
    val minPitch: Float get() = -def.barrelPitchRange.y
    val maxPitch: Float get() = -def.barrelPitchRange.x

    /** 渲染骨骼时使用数据约定（-pitch 的限位） */
    val renderMinPitch: Float get() = def.barrelPitchRange.x
    val renderMaxPitch: Float get() = def.barrelPitchRange.y

    fun clampAngles() {
        if (!yaw.isFinite()) yaw = initialYaw
        if (!pitch.isFinite()) pitch = initialPitch
        yaw = Mth.clamp(yaw, minYaw, maxYaw)
        pitch = Mth.clamp(pitch, minPitch, maxPitch)
    }

    fun markPrevious() {
        yawO = yaw
        pitchO = pitch
        barrelRecoilPrevM = barrelRecoilM
        barrelRecoilPrevVelMps = barrelRecoilVelMps
    }

    fun applySynced(partialTicks: Float) {
        if (!syncedYaw.isFinite() || !syncedPitch.isFinite()) return
        yaw = yawO + Mth.wrapDegrees(syncedYaw - yawO)
        pitch = pitchO + Mth.wrapDegrees(syncedPitch - pitchO)
    }
}
