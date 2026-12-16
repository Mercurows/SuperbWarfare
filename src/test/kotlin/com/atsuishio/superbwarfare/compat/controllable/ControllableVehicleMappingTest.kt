package com.atsuishio.superbwarfare.compat.controllable

import com.atsuishio.superbwarfare.event.ManualAircraftControls
import com.atsuishio.superbwarfare.network.message.send.AircraftAxes
import com.atsuishio.superbwarfare.network.message.send.VehicleMovementMessage
import com.atsuishio.superbwarfare.network.decodeFrom
import com.atsuishio.superbwarfare.network.encodeTo
import io.netty.buffer.Unpooled
import net.minecraft.network.FriendlyByteBuf
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ControllableVehicleMappingTest {
    @Test
    fun originalKeyboardLayoutStillRoutesActiveControllerAxes() {
        assertTrue(ManualAircraftControls.useFlightAxes(false, true, true))
        assertFalse(ManualAircraftControls.useFlightAxes(false, true, false))
        assertFalse(ManualAircraftControls.useFlightAxes(false, false, true))
        assertTrue(ManualAircraftControls.useFlightAxes(true, false, false))
    }

    @Test
    fun standardSticksKeepFourIndependentAxesAndReleaseToNeutral() {
        fun sample(axis: Float, invert: Boolean = false, look: Boolean = false) =
            ManualAircraftControls.mix(0, 0.0, 0.0, 0.0, 0.0, axis, -axis, -axis, axis, invert, look)

        for (axis in listOf(-1f, -0.54f, 0f, 0.54f, 1f)) {
            val demand = sample(axis)
            val expected = ControllableCompatHolder.shapeFlightAxis(axis, ControllableCompatHolder.FLIGHT_AXIS_DEADZONE)
            assertEquals(expected, AircraftAxes.decode(demand.axes.yaw), 0.5 / 127)
            assertEquals(-expected, AircraftAxes.decode(demand.axes.pitch), 0.5 / 127)
            assertEquals(expected, AircraftAxes.decode(demand.axes.throttle), 0.5 / 127)
            assertEquals(kotlin.math.abs(expected), demand.axes.throttleTravel.toDouble(), 0.004)
            assertEquals(VehicleMovementMessage.analogRollBits(-expected), demand.keys.toInt() and 0xfe03)
            assertEquals(-demand.axes.pitch.toInt(), sample(axis, invert = true).axes.pitch.toInt())
            val free = sample(axis, look = true)
            assertEquals(0, free.keys.toInt() and 0xfe03)
            assertEquals(0, free.axes.pitch.toInt())
            assertEquals(demand.axes.yaw, free.axes.yaw)
            assertEquals(demand.axes.throttle, free.axes.throttle)
        }
        assertEquals(0, sample(0f).keys.toInt())
    }

    @Test
    fun keyboardAxesAndAfterburnerUseTheSameMovementFrame() {
        fun keys(buttons: Int, power: Double) = ManualAircraftControls.mix(buttons,
            roll = -1.0, pitch = -1.0, yaw = 1.0, throttle = power,
            leftX = 0f, leftY = 0f, rightX = 0f, rightY = 0f, invertPitch = false, cameraOnly = false)
        val boosted = keys(256, 0.0)
        assertEquals(127, boosted.axes.throttle.toInt())
        assertEquals(-127, boosted.axes.pitch.toInt())
        assertEquals(127, boosted.axes.yaw.toInt())
        assertEquals(1 or 4 or 256, boosted.keys.toInt() and 511)
        assertEquals(1 or 8, keys(256, -1.0).keys.toInt() and 511)
        assertEquals(1, keys(0, 0.0).keys.toInt() and 511)
    }

    @Test
    fun productionMovementCodecConsumesExactlyOneFrameIncludingOptionalFlightAxes() {
        val legacy = VehicleMovementMessage(19, 371, 123, 456)
        val messages = listOf(legacy, legacy.copy(aircraft = AircraftAxes(-127, 43, -27, true)), legacy)
        val buf = FriendlyByteBuf(Unpooled.buffer())
        try {
            messages.forEach { encodeTo(buf, it) }
            messages.forEach { assertEquals(it, decodeFrom<VehicleMovementMessage>(buf)) }
            assertEquals(0, buf.readableBytes())
        } finally {
            buf.release()
        }
    }

    @Test
    fun heldActionTogglesOnceAndQueuedEdgesSurviveARelease() {
        val pressed = (256 or 16).toShort()
        val released = 256.toShort()
        assertEquals(pressed, VehicleMovementMessage.toggleKeys(pressed, wasHeld = false, pending = false))
        assertEquals(released, VehicleMovementMessage.toggleKeys(pressed, wasHeld = true, pending = false))
        assertEquals(pressed, VehicleMovementMessage.toggleKeys(released, wasHeld = true, pending = true))
        assertEquals(released, VehicleMovementMessage.toggleKeys(pressed, wasHeld = false, pending = true))
    }

    @Test
    fun rollPacketPreservesPartialStickAndLegacyKeyboardTravel() {
        for (axis in listOf(-1.0, -0.5, -0.1, 0.1, 0.5, 1.0)) {
            val keys = (0x1fc or VehicleMovementMessage.analogRollBits(axis)).toShort()
            assertEquals(if (axis < 0.0) 1 else 2, keys.toInt() and 3)
            assertEquals(0x1fc, keys.toInt() and 0x1fc)
            assertEquals(kotlin.math.abs(axis), VehicleMovementMessage.rollMagnitude(keys), 0.5 / 127.0)
        }
        assertEquals(0, VehicleMovementMessage.analogRollBits(0.0))
        assertEquals(1.0, VehicleMovementMessage.rollMagnitude(1))
        assertEquals(1.0, VehicleMovementMessage.rollMagnitude(2))
    }


    @Test
    fun shapeFlightAxisAppliesDeadZoneSymmetryAndNonlinearCurve() {
        val dz = ControllableCompatHolder.FLIGHT_AXIS_DEADZONE

        // 死区内与非有限输入均应严格归零
        assertEquals(0.0, ControllableCompatHolder.shapeFlightAxis(0f, dz), 1e-9)
        assertEquals(0.0, ControllableCompatHolder.shapeFlightAxis(dz, dz), 1e-9)
        assertEquals(0.0, ControllableCompatHolder.shapeFlightAxis(-dz * 0.5f, dz), 1e-9)
        assertEquals(0.0, ControllableCompatHolder.shapeFlightAxis(Float.NaN, dz), 1e-9)
        assertEquals(0.0, ControllableCompatHolder.shapeFlightAxis(Float.POSITIVE_INFINITY, dz), 1e-9)
        assertEquals(0.0, ControllableCompatHolder.shapeFlightAxis(Float.NEGATIVE_INFINITY, dz), 1e-9)

        // 满杆（含越界输入）钳制至 ±1.0
        assertEquals(1.0, ControllableCompatHolder.shapeFlightAxis(1.0f, dz), 1e-9)
        assertEquals(-1.0, ControllableCompatHolder.shapeFlightAxis(-1.0f, dz), 1e-9)
        assertEquals(1.0, ControllableCompatHolder.shapeFlightAxis(1.8f, dz), 1e-9)
        assertEquals(-1.0, ControllableCompatHolder.shapeFlightAxis(-2.5f, dz), 1e-9)

        // 中段满足奇对称与非线性精细控制（曲线低于纯线性）
        val midPos = ControllableCompatHolder.shapeFlightAxis(0.54f, dz) // norm = 0.5
        val midNeg = ControllableCompatHolder.shapeFlightAxis(-0.54f, dz)
        assertEquals(0.35 * 0.5 + 0.65 * 0.25, midPos, 1e-6)
        assertEquals(-midPos, midNeg, 1e-9)
        assertTrue(midPos in 0.0..0.5, "中段曲线应比纯线性更细腻，便于精确瞄准与姿态微调")
    }

    @Test
    fun groundVehicleBitsUseLeftStickForDriveAndSteerAndIncludeFunctionButtons() {
        // 地面载具：左摇杆推前+右转，右摇杆打左不应影响转向位，功能键全按应置位
        val bits = ControllableCompatHolder.computeVehicleInputBits(
            /* leftStickX */ 0.8f,
            /* leftStickY */ -0.9f,
            /* rightStickX */ -1.0f,
            /* airFlightLayoutA */ false,
            /* tomFirstPersonLook */ false,
            /* cameraOnlyRightStick */ false,
            /* spaceDown */ true,
            /* brakeDown */ true,
            /* decoyDown */ true,
            /* boostDown */ true,
        )
        val expected = 0b000000010 or // 右转 (D)
            0b000000100 or            // 前进 (W)
            0b000010000 or            // 空格/手刹 (A)
            0b000100000 or            // Shift/刹车 (RS)
            0b001000000 or            // 热诱弹/烟幕 (X)
            0b100000000               // 冲刺/加力 (LS)
        assertEquals(expected, bits)

        // 地面载具：左转+倒车，阈值以内归零
        val reverseLeft = ControllableCompatHolder.computeVehicleInputBits(
            -0.6f, 0.7f, 0.9f,
            false, false, false,
            false, false, false, false,
        )
        assertEquals(0b000000001 or 0b000001000, reverseLeft)

        val insideThreshold = ControllableCompatHolder.computeVehicleInputBits(
            0.2f, -0.2f, 0.9f,
            false, false, false,
            false, false, false, false,
        )
        assertEquals(0, insideThreshold)
    }

    @Test
    fun airLayoutABitsMapRightStickXToRollAndKeepLeftStickXOutOfRoll() {
        // 布局 A 空中载具：左摇杆满右推（控偏航舵）不应触发右滚转位，右摇杆满左推应触发左滚转位
        val bits = ControllableCompatHolder.computeVehicleInputBits(
            /* leftStickX */ 1.0f,
            /* leftStickY */ -0.8f,
            /* rightStickX */ -0.85f,
            /* airFlightLayoutA */ true,
            /* tomFirstPersonLook */ false,
            /* cameraOnlyRightStick */ false,
            /* spaceDown */ true,
            /* brakeDown */ false,
            /* decoyDown */ false,
            /* boostDown */ true,
        )
        val expected = 0b000000001 or // 右摇杆左推 -> 左滚转 (A)
            0b000000100 or            // 左摇杆前推 -> 加油门/升总距 (W)
            0b000010000 or            // A 键 -> 悬停/起落架
            0b100000000               // LS -> 加力
        assertEquals(expected, bits)

        // 自由视角或吊舱模式下，右摇杆专用于转动镜头，不应再触发机身滚转位
        val freeCamBits = ControllableCompatHolder.computeVehicleInputBits(
            /* leftStickX */ -1.0f,
            /* leftStickY */ 0.75f,
            /* rightStickX */ 1.0f,
            /* airFlightLayoutA */ true,
            /* tomFirstPersonLook */ false,
            /* cameraOnlyRightStick */ true,
            /* spaceDown */ false,
            /* brakeDown */ true,
            /* decoyDown */ false,
            /* boostDown */ false,
        )
        assertEquals(0b000001000 or 0b000100000, freeCamBits)
    }

    @Test
    fun tom6FirstPersonLookSuppressesRollBitsAndKeepsThrottleAndMelonDrop() {
        val bits = ControllableCompatHolder.computeVehicleInputBits(
            /* leftStickX */ 1.0f,
            /* leftStickY */ -0.9f,
            /* rightStickX */ -1.0f,
            /* airFlightLayoutA */ false,
            /* tomFirstPersonLook */ true,
            /* cameraOnlyRightStick */ false,
            /* spaceDown */ true,
            /* brakeDown */ false,
            /* decoyDown */ false,
            /* boostDown */ false,
        )
        // 仅保留加油门 (W) 与投瓜 (Space)，左右滚转位均为 0
        assertEquals(0b000000100 or 0b000010000, bits)
    }

    @Test
    fun computeAirStickMouseSpeedScalesPerAircraftTypeAndHonorsInvertY() {
        // 死区内应完全静默
        val dead = ControllableCompatHolder.computeAirStickMouseSpeed(0.05f, -0.05f, false, false)
        assertEquals(0.0, dead[0], 1e-9)
        assertEquals(0.0, dead[1], 1e-9)

        // 固定翼满杆：左摇杆右推 -> +2.4 偏航，右摇杆前推（-1.0）未反转 -> -2.2 俯仰（抬头）
        val planeNormal = ControllableCompatHolder.computeAirStickMouseSpeed(1.0f, -1.0f, false, false)
        assertEquals(2.4, planeNormal[0], 1e-9)
        assertEquals(-2.2, planeNormal[1], 1e-9)

        // 固定翼开启俯仰反转：偏航不变，前推右摇杆变为 +2.2（低头），后拉变为 -2.2（抬头）
        val planeInverted = ControllableCompatHolder.computeAirStickMouseSpeed(1.0f, -1.0f, false, true)
        assertEquals(2.4, planeInverted[0], 1e-9)
        assertEquals(2.2, planeInverted[1], 1e-9)

        // 直升机满杆增益 1.7 / 1.7
        val heliNormal = ControllableCompatHolder.computeAirStickMouseSpeed(-1.0f, 1.0f, true, false)
        assertEquals(-1.7, heliNormal[0], 1e-9)
        assertEquals(1.7, heliNormal[1], 1e-9)

        val heliInverted = ControllableCompatHolder.computeAirStickMouseSpeed(-1.0f, 1.0f, true, true)
        assertEquals(-1.7, heliInverted[0], 1e-9)
        assertEquals(-1.7, heliInverted[1], 1e-9)
    }
}
