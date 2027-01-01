package com.atsuishio.superbwarfare.network.message.send

import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity
import com.atsuishio.superbwarfare.ksp.annotation.RegisterPacket
import com.atsuishio.superbwarfare.network.PayloadContext
import com.atsuishio.superbwarfare.network.ServerPacketPayload
import kotlinx.serialization.Serializable
import kotlin.math.abs
import kotlin.math.roundToInt

/** Signed body-axis demands. Positive pitch lowers the nose, positive yaw turns right.
 * Throttle is a rate demand (stick centred means no commanded power change). */
@Serializable
data class AircraftAxes(val pitch: Byte, val yaw: Byte, val throttle: Byte, val followLook: Boolean = false) {
    val throttleTravel: Float get() = abs(decode(throttle)).toFloat()

    companion object {
        fun pitchScale(helicopter: Boolean) = if (helicopter) 0.65 else 0.48
        fun yawScale(helicopter: Boolean) = if (helicopter) 0.65 else 0.45

        fun encode(axis: Double): Byte = if (axis.isFinite()) {
            (axis.coerceIn(-1.0, 1.0) * 127).roundToInt().toByte()
        } else 0

        fun decode(axis: Byte): Double = axis.toInt().coerceAtLeast(-127) / 127.0
    }
}

@Serializable
@RegisterPacket
data class VehicleMovementMessage(
    val keys: Short,
    val vehicleId: Int,
    val sequence: Long = 0,
    val sampledNanos: Long = 0,
    val aircraft: AircraftAxes? = null,
    val invertTrackedSteering: Boolean = true,
) : ServerPacketPayload() {
    companion object {
        // Bits 0/1 carry left/right as usual. Bits 9..15 carry optional stick magnitude;
        // zero leaves digital inputs at full travel for the original SBW layout.
        private const val ROLL_SHIFT = 9
        private const val ROLL_LEVELS = 127

        internal const val ACTION_KEY = 16

        /** A held gear/hover button contributes one edge. Two edges before the engine tick cancel. */
        internal fun toggleKeys(keys: Short, wasHeld: Boolean, pending: Boolean): Short {
            val down = (keys.toInt() and ACTION_KEY) != 0
            val other = keys.toInt() and ACTION_KEY.inv()
            return (if (pending xor (down && !wasHeld)) other or ACTION_KEY else other).toShort()
        }

        internal fun analogRollBits(axis: Double): Int {
            if (!axis.isFinite()) return 0
            val magnitude = (abs(axis).coerceAtMost(1.0) * ROLL_LEVELS).roundToInt()
            if (magnitude == 0) return 0
            val direction = if (axis < 0.0) 1 else 2
            return (magnitude shl ROLL_SHIFT) or direction
        }

        internal fun rollMagnitude(keys: Short): Double {
            val level = (keys.toInt() ushr ROLL_SHIFT) and ROLL_LEVELS
            return if (level == 0) 1.0 else level.toDouble() / ROLL_LEVELS
        }
    }

    @kotlinx.serialization.Transient var receivedNanos: Long = 0
    override fun PayloadContext.handler() {
        val player = sender()
        val entity = player.vehicle

        val vehicle = if (entity is VehicleEntity && entity.getFirstPassenger() === player) {
            entity
        } else return

        if (vehicleId != vehicle.id) return
        // M0: only a migrated native body may consume driver input. Do not feed
        // the removed legacy control path when physics is unavailable.
        if (!com.atsuishio.superbwarfare.physics.VehiclePhysics.supportsPhysics(vehicle)) return
        com.atsuishio.superbwarfare.physics.VehiclePhysics.serverInput(vehicle, keys, sequence, player,
            sampledNanos, receivedNanos, aircraft, invertTrackedSteering)
    }
}
