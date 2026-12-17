package com.atsuishio.superbwarfare.compat.controllable

import net.minecraftforge.fml.ModList
import kotlin.math.abs
import kotlin.math.withSign

// 将可选依赖的类型引用留在 Inner 中，未安装 Controllable 时不加载它。
object ControllableCompatHolder {
    const val MOD_ID = "controllable"
    const val STICK_THRESHOLD = 0.35f
    const val FLIGHT_AXIS_DEADZONE = 0.08f
    const val TRIGGER_THRESHOLD = 0.5f

    @JvmStatic
    fun isLoaded() = ModList.get().isLoaded(MOD_ID)

    @JvmStatic
    fun registerClientBindings() {
        if (isLoaded()) ControllableCompatHolderInner.registerClientBindings()
    }

    @JvmStatic
    fun isControllerInUse() = isLoaded() && ControllableCompatHolderInner.isControllerInUse()

    @JvmStatic
    fun leftStickX() = if (isLoaded()) ControllableCompatHolderInner.leftStickX() else 0f

    @JvmStatic
    fun leftStickY() = if (isLoaded()) ControllableCompatHolderInner.leftStickY() else 0f

    @JvmStatic
    fun rightStickX() = if (isLoaded()) ControllableCompatHolderInner.rightStickX() else 0f

    @JvmStatic
    fun rightStickY() = if (isLoaded()) ControllableCompatHolderInner.rightStickY() else 0f

    @JvmStatic
    fun rightTrigger() = if (isLoaded()) ControllableCompatHolderInner.rightTrigger() else 0f

    @JvmStatic
    fun leftTrigger() = if (isLoaded()) ControllableCompatHolderInner.leftTrigger() else 0f

    @JvmStatic
    fun bulletTerrainDown() = isLoaded() && ControllableCompatHolderInner.bulletTerrainDown()

    @JvmStatic
    fun vehicleSpaceDown() = isLoaded() && ControllableCompatHolderInner.vehicleSpaceDown()

    @JvmStatic
    fun vehicleBrakeDown() = isLoaded() && ControllableCompatHolderInner.vehicleBrakeDown()

    @JvmStatic
    fun vehicleBoostDown() = isLoaded() && ControllableCompatHolderInner.vehicleBoostDown()

    @JvmStatic
    fun vehicleDismountDown() = isLoaded() && ControllableCompatHolderInner.vehicleDismountDown()

    @JvmStatic
    fun vehicleDecoyDown() = isLoaded() && ControllableCompatHolderInner.vehicleDecoyDown()

    @JvmStatic
    fun vehicleFreeCameraDown() = isLoaded() && ControllableCompatHolderInner.vehicleFreeCameraDown()

    @JvmStatic
    fun flightFreelookDown() = isLoaded() && ControllableCompatHolderInner.flightFreelookDown()

    @JvmStatic
    fun flightBrakeDown() = isLoaded() && ControllableCompatHolderInner.flightBrakeDown()

    @JvmStatic
    fun flightDecoyDown() = isLoaded() && ControllableCompatHolderInner.flightDecoyDown()

    @JvmStatic
    fun vehiclePrevWeaponDown() = isLoaded() && ControllableCompatHolderInner.vehiclePrevWeaponDown()

    @JvmStatic
    fun vehicleNextWeaponDown() = isLoaded() && ControllableCompatHolderInner.vehicleNextWeaponDown()

    @JvmStatic
    fun vehicleThermalDown() = isLoaded() && ControllableCompatHolderInner.vehicleThermalDown()

    @JvmStatic
    fun shapeFlightAxis(raw: Float, deadZone: Float): Double {
        if (!raw.isFinite()) return 0.0
        val clamped = raw.toDouble().coerceIn(-1.0, 1.0)
        val dz = deadZone.toDouble().coerceIn(0.0, 0.95)
        val magnitude = abs(clamped)
        if (magnitude <= dz) return 0.0
        val norm = (magnitude - dz) / (1.0 - dz)
        return (0.35 * norm + 0.65 * norm * norm).withSign(clamped)
    }

    @JvmStatic
    fun computeVehicleInputBits(
        leftStickX: Float,
        leftStickY: Float,
        rightStickX: Float,
        airFlightLayoutA: Boolean,
        tomFirstPersonLook: Boolean,
        cameraOnlyRightStick: Boolean,
        spaceDown: Boolean,
        brakeDown: Boolean,
        decoyDown: Boolean,
        boostDown: Boolean
    ): Int {
        val lateral = when {
            tomFirstPersonLook -> 0f
            !airFlightLayoutA -> leftStickX
            cameraOnlyRightStick -> 0f
            else -> rightStickX
        }
        var bits = 0
        if (lateral <= -STICK_THRESHOLD) bits = bits or 0b000000001
        if (lateral >= STICK_THRESHOLD) bits = bits or 0b000000010
        if (leftStickY <= -STICK_THRESHOLD) bits = bits or 0b000000100
        if (leftStickY >= STICK_THRESHOLD) bits = bits or 0b000001000
        if (spaceDown) bits = bits or 0b000010000
        if (brakeDown) bits = bits or 0b000100000
        if (decoyDown) bits = bits or 0b001000000
        if (boostDown) bits = bits or 0b100000000
        return bits
    }

    @JvmStatic
    fun computeAirStickMouseSpeed(
        leftStickX: Float,
        rightStickY: Float,
        isHelicopter: Boolean,
        invertY: Boolean
    ): DoubleArray {
        val yawGain = if (isHelicopter) 1.7 else 2.4
        val pitchGain = if (isHelicopter) 1.7 else 2.2
        val yaw = shapeFlightAxis(leftStickX, FLIGHT_AXIS_DEADZONE) * yawGain
        val pitch = shapeFlightAxis(rightStickY, FLIGHT_AXIS_DEADZONE) * pitchGain
        return doubleArrayOf(yaw, if (invertY) -pitch else pitch)
    }

    /**
     * 与 Controllable 原生相机旋转公式一致的每 tick 角度增量（度）：
     * `target = speed * stick * 0.33 * (invert ? -1 : 1)`。
     * 抽取为纯函数，便于跨第一人称炮塔直控、自由视角与外部单元测试复用。
     */
    @JvmStatic
    fun computeControllerLookDelta(
        stickX: Float,
        stickY: Float,
        yawSpeed: Float,
        pitchSpeed: Float,
        invertYaw: Boolean,
        invertPitch: Boolean,
    ): DoubleArray {
        val sx = if (stickX.isFinite()) stickX.toDouble().coerceIn(-1.0, 1.0) else 0.0
        val sy = if (stickY.isFinite()) stickY.toDouble().coerceIn(-1.0, 1.0) else 0.0
        val ys = if (yawSpeed.isFinite()) yawSpeed.toDouble() else 0.0
        val ps = if (pitchSpeed.isFinite()) pitchSpeed.toDouble() else 0.0
        val yawDeg = ys * sx * 0.33 * (if (invertYaw) -1.0 else 1.0)
        val pitchDeg = ps * sy * 0.33 * (if (invertPitch) -1.0 else 1.0)
        return doubleArrayOf(yawDeg, pitchDeg)
    }
}
