package com.atsuishio.superbwarfare.entity.vehicle.turret

import com.atsuishio.superbwarfare.data.vehicle.subdata.TurretInfo
import com.atsuishio.superbwarfare.data.vehicle.subdata.WeaponStationInfo
import net.minecraft.util.Mth
import org.joml.Vector3d

/** 一个炮塔的运行时状态（所有炮塔同构）。 */
class VehicleTurretRuntime(val def: TurretInfo) {
    private val initialYaw: Float = def.defaultBarrelDirection?.y ?: def.defaultYaw
    private val initialPitch: Float = def.defaultBarrelDirection?.x ?: def.defaultPitch

    var yaw: Float = initialYaw
    var yawO: Float = initialYaw
    var pitch: Float = initialPitch
    var pitchO: Float = initialPitch

    /** 服务端同步来的目标角，客户端用于插值 */
    var syncedYaw: Float = initialYaw
    var syncedPitch: Float = initialPitch

    var maxHealth: Float = def.maxHealth
    var health: Float = def.maxHealth
    var damaged: Boolean = false

    // 第一人称/瞄准的直接鼠标控制状态
    var directYawInput: Float = 0f
    var directPitchInput: Float = 0f
    /** 上一 tick 是否有鼠标直接输入（用于识别释放瞬间，丢弃慢炮塔积压目标） */
    var directInputHeld: Boolean = false
    var directAimInitialized: Boolean = false
    var directAimDir: Vector3d = Vector3d(0.0, 0.0, 1.0)
    var directAimUp: Vector3d = Vector3d(0.0, 1.0, 0.0)
    /** 服务端：当前是否处于直接控制（由客户端 TurretAngleMessage 置位） */
    var directActive: Boolean = false

    val yawSpeed: Float get() = def.turnSpeed.y
    val pitchSpeed: Float get() = def.turnSpeed.x
    val minYaw: Float get() = def.yawRange.x
    val maxYaw: Float get() = def.yawRange.y
    // 状态 pitch 沿用旧 getTurretPitch(0) 约定：负 = 抬头，正 = 低头。
    // 数据 PitchRange 与旧 TurretPitchRange 一致（min/max 仰角），因此状态范围取反。
    val minPitch: Float get() = -def.pitchRange.y
    val maxPitch: Float get() = -def.pitchRange.x

    /** 渲染骨骼时使用数据约定（-pitch 的限位） */
    val renderMinPitch: Float get() = def.pitchRange.x
    val renderMaxPitch: Float get() = def.pitchRange.y

    fun clampAngles() {
        yaw = Mth.clamp(yaw, minYaw, maxYaw)
        pitch = Mth.clamp(pitch, minPitch, maxPitch)
    }

    fun markPrevious() {
        yawO = yaw
        pitchO = pitch
    }

    fun applySynced(partialTicks: Float) {
        yaw = yawO + Mth.wrapDegrees(syncedYaw - yawO)
        pitch = pitchO + Mth.wrapDegrees(syncedPitch - pitchO)
    }
}

class WeaponStationRuntime(val def: WeaponStationInfo) {
    var yaw: Float = def.defaultYaw
    var yawO: Float = def.defaultYaw
    var pitch: Float = def.defaultPitch
    var pitchO: Float = def.defaultPitch

    var syncedYaw: Float = def.defaultYaw
    var syncedPitch: Float = def.defaultPitch

    /** 预留：服务端独立自动瞄准目标 */
    var autoAimEnabled: Boolean = def.autoAim.enabled

    val yawSpeed: Float get() = def.turnSpeed.y
    val pitchSpeed: Float get() = def.turnSpeed.x
    val minYaw: Float get() = def.yawRange.x
    val maxYaw: Float get() = def.yawRange.y
    val minPitch: Float get() = -def.pitchRange.y
    val maxPitch: Float get() = -def.pitchRange.x

    fun markPrevious() {
        yawO = yaw
        pitchO = pitch
    }

    fun clampAngles() {
        yaw = Mth.clamp(yaw, minYaw, maxYaw)
        pitch = Mth.clamp(pitch, minPitch, maxPitch)
    }
}
