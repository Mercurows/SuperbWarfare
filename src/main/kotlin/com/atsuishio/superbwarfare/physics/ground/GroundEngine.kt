package com.atsuishio.superbwarfare.physics.ground

import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity
import com.atsuishio.superbwarfare.sound.SoundHandle
import com.atsuishio.superbwarfare.sound.SpatialSound
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull
import net.minecraft.resources.ResourceLocation
import net.minecraft.sounds.SoundEvent
import net.minecraft.sounds.SoundEvents
import kotlin.math.max
import kotlin.math.sqrt

/** Server-only, one instance per driven chassis. SpatialSound owns listener sync and Doppler. */
internal class GroundEngine {
    var running = false
        private set
    private val meter = GroundEnergyMeter()
    private var audio: GroundEngineAudio? = null

    fun tick(vehicle: VehicleEntity, tx: GroundTransmissionOutput?) {
        val storage = vehicle.hasEnergyStorage()
        if (!operable(vehicle) || (storage && vehicle.energy <= 0)) return stop()
        val info = vehicle.computed().engineInfo
        val load = if (running) tx?.engineLoad ?: 0.0 else 0.0
        val rpm = if (running) tx?.rpmAboveIdle ?: 0.0 else 0.0
        if (storage) {
            val full = info.number("EnergyCostRate", 64.0)
            val idle = info.number("IdleEnergyCostRate", full * 0.08).coerceAtMost(full)
            val ignition = if (running) 0.0 else info.number("EngineStartEnergy", full * 2.0)
            // A trickle charger must be able to accumulate enough energy to restart.
            if (!running && vehicle.energy <= ignition + idle) return
            val cost = meter.charge(full, idle, ignition, load, rpm)
            if (cost > 0) vehicle.consumeEnergy(cost)
            if (vehicle.energy <= 0) return stop()
        }
        if (!running) {
            running = true
            audio?.cancel()
            audio = null
            val sound = vehicle.computed().engineSound
            val volume = info.number("EngineSoundVolume", 1.0).toFloat()
            if (sound.location != SoundEvents.EMPTY.location && volume > 0f) {
                audio = GroundEngineAudio(vehicle, info, sound, volume)
            }
        }
        audio?.update(load.toFloat(), rpm.toFloat())
    }

    fun stop() {
        if (!running) return
        running = false
        audio?.shutdown()
    }

    companion object {
        private fun operable(vehicle: VehicleEntity) =
            !vehicle.isWreck && vehicle.health > 0f && !vehicle.mainEngineDamaged

        fun canRun(vehicle: VehicleEntity, driver: Boolean, energy: Boolean) =
            driver && energy && operable(vehicle) && (vehicle.level().isClientSide || vehicle.groundEngine?.running == true)
    }
}

/** FE per game tick. Carry fractional costs across stops instead of rounding each tick. */
internal class GroundEnergyMeter {
    private var fraction = 0.0

    fun charge(full: Double, idle: Double, ignition: Double, load: Double, rpm: Double): Int {
        // Retain a low-speed torque cost for converter slip, stalled climbs and neutral turns.
        val total = fraction + ignition + idle + (full - idle) * load * (0.6 + 0.4 * rpm)
        val whole = total.toInt()
        fraction = total % 1.0
        return whole
    }
}

private fun JsonObject.number(key: String, default: Double) =
    (get(key) as? JsonPrimitive)?.doubleOrNull?.takeIf { it.isFinite() && it >= 0.0 }?.coerceAtMost(Int.MAX_VALUE.toDouble()) ?: default

/** Transitions are one-shots. Only the two continuous layers are mixed while driving. */
private class GroundEngineAudio(
    private val vehicle: VehicleEntity, info: JsonObject, private val loadSound: SoundEvent, private val gain: Float,
) {
    private fun JsonObject.clip(key: String, suffix: String): SoundEvent {
        val id = (get(key) as? JsonPrimitive)?.content?.let { ResourceLocation.tryParse(it) }
        return SoundEvent.createVariableRangeEvent(id ?: ResourceLocation("superbwarfare", "yx_100_engine_$suffix"))
    }

    private val start = GroundSound.START.resolve(info)
    private val stop = GroundSound.STOP.resolve(info)
    private val idleMix = GroundSound.IDLE.resolve(info)
    private val driveMix = GroundSound.RUN.resolve(info)

    private fun source(sound: SoundEvent, mix: GroundSound.Settings) = SpatialSound.follow(vehicle, sound)
        .source(vehicle.soundSource).range(mix.range).fade(1, 4)

    private fun oneShot(sound: SoundEvent, mix: GroundSound.Settings) =
        if (mix.volume == 0f) null else source(sound, mix).volume(gain * mix.volume).play()

    private val idleSound = info.clip("EngineIdleSound", "idle")
    private val stopSound = info.clip("EngineStopSound", "stop")
    private val startTicks = info.number("EngineStartTicks", 38.0).toInt()
    private var transition = oneShot(info.clip("EngineStartSound", "start"), start)
    private var idle: SoundHandle? = null
    private var drive: SoundHandle? = null
    private var age = 0
    private var runningGain = 0f
    private var blend = 0f
    private var speed = 0f

    fun update(load: Float, rpm: Float) {
        // Overlap the last 0.4 s of cranking, but respond immediately to an early pull-away.
        age++
        val target = max(load, rpm * 0.55f)
        blend += (target - blend) * if (target > blend) 0.32f else 0.16f
        speed += (rpm - speed) * 0.35f
        runningGain = max(runningGain, max(((age - startTicks + 8) / 8f).coerceIn(0f, 1f), blend))
        if (runningGain <= 0f) return
        if (age <= startTicks) transition?.volume(gain * start.volume * (1f - runningGain))
        idle = layer(idle, idleSound, idleMix, runningGain * sqrt(1f - blend), 1f + 0.08f * speed)
        drive = layer(drive, loadSound, driveMix, runningGain * sqrt(blend), 0.79f + 0.40f * speed + 0.12f * blend)
    }

    private fun layer(handle: SoundHandle?, sound: SoundEvent, mix: GroundSound.Settings, level: Float, pitch: Float): SoundHandle? {
        if (mix.volume == 0f || level < 0.01f) {
            handle?.stop()
            return null
        }
        val volume = gain * mix.volume * level
        if (handle == null) return source(sound, mix).volume(volume).pitch(pitch).loop().play()
        handle.mix(volume, pitch)
        return handle
    }

    fun cancel() {
        transition?.stop()
        idle?.stop()
        drive?.stop()
    }

    fun shutdown() {
        cancel()
        if (!vehicle.isRemoved) transition = oneShot(stopSound, stop)
    }
}
