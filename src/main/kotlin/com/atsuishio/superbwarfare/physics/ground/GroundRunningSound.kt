package com.atsuishio.superbwarfare.physics.ground

import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity
import com.atsuishio.superbwarfare.init.ModSounds
import com.atsuishio.superbwarfare.physics.tracked.TrackedRenderState
import com.atsuishio.superbwarfare.sound.SoundHandle
import com.atsuishio.superbwarfare.sound.SpatialSound
import kotlinx.serialization.json.JsonObject
import net.minecraft.sounds.SoundEvent
import net.minecraft.tags.FluidTags
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.sqrt

/** Per tyre: require sustained, loaded sliding. A single landing impulse cannot start the loop. */
internal class TyreSkidGate {
    private var duration = 0.0
    private var distance = 0.0

    fun update(dt: Double, grounded: Boolean, loadRatio: Double, road: Double, tread: Double,
               lateral: Double, locked: Boolean, reversing: Boolean = false): Float {
        // Rolling direction changes can bias axle speed, but real sideways skids remain audible.
        val slide = if (reversing && !locked) abs(lateral) else hypot(road - tread, lateral)
        val minTravel = if (locked) 0.9 * dt else maxOf(1.6 * dt, abs(road) * 0.15)
        if (!grounded || !loadRatio.isFinite() || loadRatio < 0.45 || dt <= 0.0 ||
            !slide.isFinite() || slide < minTravel) {
            duration = 0.0
            distance = 0.0
            return 0f
        }
        duration += dt
        distance += slide
        if (duration < (if (locked) 0.045 else 0.10) || distance < 0.22) return 0f
        return ((slide / dt - 0.8) / 6.0).coerceIn(0.0, 1.0).toFloat()
    }
}

/** Positive contact speeds in m/s. Published by the solver, consumed once per server tick. */
internal class GroundContactMotion(
    val rolling: Double, val lateral: Double, val braking: Boolean, val wetRatio: Double = 0.0,
    val groundSlip: Float = 0f,
) {
    fun rollGain(speed: Double = rolling) = sqrt(((speed - 0.22) / 13.0).coerceIn(0.0, 1.0)).toFloat()
    // Braking, lateral slide and powered slip share one loop, never sum the gains.
    val skidGain get() = maxOf(
        if (braking) ((rolling - 0.8) / 8.0).coerceIn(0.0, 1.0) else 0.0,
        ((lateral - 1.25) / 4.5).coerceIn(0.0, 1.0),
        if (groundSlip.isFinite()) groundSlip.toDouble().coerceIn(0.0, 1.0) else 0.0,
    ).toFloat()

    fun swimGain(horizontalMps: Double, immersion: Double = wetRatio): Float {
        val speed = ((horizontalMps - 0.25) / 6.0).coerceIn(0.0, 1.0)
        return (sqrt(speed) * (immersion / 0.35).coerceIn(0.0, 1.0)).toFloat()
    }

    companion object { val REST = GroundContactMotion(0.0, 0.0, false) }
}

/** Mean absolute belt speed in m/s. Reject solver jitter before applying the audible floor. */
internal class BeltSoundGate {
    private var moving = false

    fun update(speed: Double): Boolean {
        moving = speed >= if (moving) 0.05 else 0.10
        return moving
    }
}

/** Independent of ignition: towing, neutral turns and coasting still move the running gear. */
internal class GroundRunningSound(tracked: Boolean, info: JsonObject) {
    private val beltGate = if (tracked) BeltSoundGate() else null
    private val roll = if (tracked) Layer(ModSounds.TRACK_VEHICLE_STEP.get(), GroundSound.TRACK_ROLL.resolve(info))
        else Layer(ModSounds.WHEEL_VEHICLE_STEP.get(), GroundSound.WHEEL_ROLL.resolve(info))
    private val skid = if (tracked) Layer(ModSounds.TRACK_VEHICLE_SKIP.get(), GroundSound.TRACK_BRAKE.resolve(info))
        else Layer(ModSounds.WHEEL_VEHICLE_SKIP.get(), GroundSound.WHEEL_BRAKE.resolve(info))
    private val swim = Layer(ModSounds.VEHICLE_SWIM.get(), GroundSound.SWIM.resolve(info))

    fun tick(vehicle: VehicleEntity, motion: GroundContactMotion, grounded: Boolean, horizontalMps: Double,
             amphibious: Boolean, tracks: TrackedRenderState?) {
        val road = if (grounded) motion else GroundContactMotion.REST
        val immersion = if (amphibious) motion.wetRatio else
            vehicle.getFluidHeight(FluidTags.WATER) / vehicle.bbHeight.coerceAtLeast(0.1f)
        val water = if (swim.enabled) motion.swimGain(horizontalMps, immersion) else 0f
        val slip = if (skid.enabled) road.skidGain else 0f
        val roadGain = 1f - 0.7f * water
        // The animated belts can counter-rotate or freewheel independently of hull motion.
        val speed = if (tracks != null) (abs(tracks.left.beltSpeed) + abs(tracks.right.beltSpeed)) * 0.5 else road.rolling
        val pitch = 0.72f + 0.63f * (speed / 20.0).coerceIn(0.0, 1.0).toFloat()
        val gain = road.rollGain(speed) * (1f - slip * 0.4f)
        if (beltGate != null) {
            // No belt snapshot means no evidence of track motion, even if the hull slides.
            val moving = beltGate.update(if (tracks != null) speed else 0.0)
            val level = if (moving) gain.coerceAtLeast(LOOP_START) else 0f
            roll.update(vehicle, level, pitch, if (!grounded || immersion > 0.0 || vehicle.isInWater) 0.5f else 1f)
        } else {
            roll.update(vehicle, roadGain * gain, pitch)
        }
        skid.update(vehicle, roadGain * slip, 0.87f + 0.27f * slip)
        swim.update(vehicle, water, 0.86f + 0.24f * water)
    }

    fun stop() {
        beltGate?.update(0.0)
        roll.stop()
        skid.stop()
        swim.stop()
    }

    private class Layer(val event: SoundEvent, val mix: GroundSound.Settings) {
        val enabled = mix.volume > 0f
        private var handle: SoundHandle? = null
        private var level = 0f

        fun update(vehicle: VehicleEntity, target: Float, pitch: Float, volumeScale: Float = 1f) {
            if (!enabled || (handle == null && target < LOOP_START)) return
            level += (target - level) * if (target > level) 0.65f else 0.47f
            if (level < 0.025f) return stop()
            val source = handle
            val volume = mix.volume * level * volumeScale
            if (source == null) {
                handle = SpatialSound.follow(vehicle, event).source(vehicle.soundSource).range(mix.range)
                    .volume(volume).pitch(pitch).fade(1, 2).loop().play()
            } else source.mix(volume, pitch)
        }

        fun stop() {
            handle?.stop()
            handle = null
            level = 0f
        }
    }

    private companion object { const val LOOP_START = 0.06f }
}
