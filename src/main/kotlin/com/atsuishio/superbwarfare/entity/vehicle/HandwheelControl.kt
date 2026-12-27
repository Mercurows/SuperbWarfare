package com.atsuishio.superbwarfare.entity.vehicle

import com.atsuishio.superbwarfare.entity.vehicle.turret.VehicleTurretRuntime
import net.minecraft.nbt.CompoundTag
import net.minecraft.nbt.Tag

internal fun VehicleTurretRuntime.holdHandwheelAngles(targetYaw: Float, targetPitch: Float) {
    servoTargetYaw = targetYaw
    servoTargetPitch = targetPitch
    worldAimDir = null
    servoTargetActive = true
}

internal fun VehicleTurretRuntime.restoreHandwheelAngles(tag: CompoundTag) {
    // Older saves can contain a zero measured pose alongside valid handwheel settings.
    fun angle(key: String, fallback: Float): Float {
        if (!tag.contains(key, Tag.TAG_ANY_NUMERIC.toInt())) return fallback
        return tag.getFloat(key).takeIf { it.isFinite() } ?: fallback
    }
    yaw = angle("Yaw", yaw)
    pitch = angle("Pitch", pitch)
    clampAngles()
    markPrevious()
    syncedYaw = yaw
    syncedPitch = pitch
    holdHandwheelAngles(yaw, pitch)
}

/** One server-authoritative handwheel gesture. No motion is generated between input samples. */
internal class HandwheelControl {
    private var operator = -1
    private var lastTick = Long.MIN_VALUE
    private var reverse = false
    private var held = 0
    var pitch = false
        private set

    fun ownedBy(id: Int) = operator == id
    fun expired(tick: Long) = operator != -1 && tick - lastTick > 3

    /** A short click must finish its precision step even if released before the next physics solve. */
    fun stop(): Boolean {
        val moving = held >= 4
        operator = -1
        held = 0
        return moving
    }

    fun step(id: Int, pitch: Boolean, reverse: Boolean, tick: Long): Float {
        if (lastTick == tick) return 0f
        val continuing = ownedBy(id) && this.pitch == pitch && this.reverse == reverse && !expired(tick)
        held = if (continuing) (held + 1).coerceAtMost(30) else 0
        operator = id
        this.pitch = pitch
        this.reverse = reverse
        lastTick = tick
        val t = ((held - 4) / 26f).coerceIn(0f, 1f)
        val degrees = when {
            held == 0 -> .1f
            held < 4 -> 0f
            else -> .025f + .625f * t * t * (3f - 2f * t)
        }
        return if (pitch != reverse) -degrees else degrees
    }
}
