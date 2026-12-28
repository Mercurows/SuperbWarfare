package com.atsuishio.superbwarfare.physics.air

import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity
import com.atsuishio.superbwarfare.init.ModSounds
import com.atsuishio.superbwarfare.physics.VehiclePhysics
import com.atsuishio.superbwarfare.sound.SoundHandle
import com.atsuishio.superbwarfare.sound.SpatialSound
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import net.minecraft.resources.ResourceLocation
import net.minecraft.sounds.SoundEvent
import net.minecraft.sounds.SoundEvents

/** EngineInfo 下按机种和声层覆盖 Range（方块）和 Volume（线性增益，0 静音）。 */
internal class AirEngineAudio(info: JsonObject, kind: AirCraftKind) {
    private val master = info.airNumber("EngineSoundVolume", 1.0).toFloat()
    private val drone = kind == AirCraftKind.DRONE || kind == AirCraftKind.FPV_DRONE
    private val settings = info[when {
        drone -> "DroneSounds"
        kind == AirCraftKind.HELICOPTER -> "HelicopterSounds"
        else -> "AircraftSounds"
    }] as? JsonObject
    private val range = if (drone) 48 else 256
    private val start = Layer("EngineStart", if (drone) 48 else 96, 0.65f)
    private val idle = Layer("EngineIdle", range, 0.68f)
    private val run = Layer("EngineRun", range, 1.0f)
    private val coast = Layer("EngineStop", range, 0.26f)
    // 坠机声与引擎开关和引擎总音量无关。
    private val crash = if (kind == AirCraftKind.HELICOPTER) Layer("HeliCrash", 256, 1f, groupGain = 0.6f) else null
    private val startSound = (info["EngineStartSound"] as? JsonPrimitive)?.content
        ?.let { ResourceLocation.tryParse(it) }?.let { SoundEvent.createVariableRangeEvent(it) }
    private val duration = info.airNumber("EngineStartTicks", 100.0).toInt()
    private var age = 0
    private var powered = false

    /** 读档时直接接续运转音，避免触发点火音。 */
    fun resume() {
        powered = true
        age = duration
    }

    fun tick(v: VehicleEntity, running: Boolean, rpm: Float, load: Float) {
        if (v.isRemoved) return stop()
        if (running != powered) {
            powered = running
            age = 0
            start.stop()
            if (running && startSound != null && duration > 0) start.play(v, startSound, 1f, 1f, false)
        }
        var cranking = 0f
        if (start.active && age < duration) {
            age++
            cranking = ((duration - age) / 16f).coerceIn(0f, 1f)
            if (age == duration) start.stop() else start.mix(cranking, 1f)
        }
        val engine = v.computed().engineSound
        val pitch = 0.48f + 0.5f * rpm + 0.07f * load
        val blend = ((load - 0.1f) / 0.55f).coerceIn(0f, 1f)
        val level = if (running) rpm * (1f - 0.4f * cranking) else 0f
        idle.loop(v, engine, level * (1f - blend), pitch * 0.93f)
        run.loop(v, engine, level * blend, pitch)
        coast.loop(v, engine, if (running) 0f else rpm * rpm, pitch)

        if (crash == null) return
        // Only the descent beyond 0.3 blocks/tick contributes to the falling sound.
        val fall = if (!v.onGround() && v.health < v.getMaxHealth() * 0.1f)
            (-VehiclePhysics.worldMotion(v).y - 0.3).coerceAtLeast(0.0).toFloat() else 0f
        if (fall > 0f) {
            val level = (fall * 0.25f).coerceAtMost(5f)
            val fallPitch = 0.85f + (fall * 0.5f).coerceAtMost(0.5f)
            crash.loop(v, ModSounds.HELI_CRASH.get(), level, fallPitch)
        } else crash.stop()
    }

    fun stop() {
        powered = false
        start.stop()
        idle.stop()
        run.stop()
        coast.stop()
        crash?.stop()
    }

    private inner class Layer(key: String, radius: Int, volume: Float, groupGain: Float = master) {
        private val config = settings?.get(key) as? JsonObject
        private val range = config?.airNumber("Range", radius.toDouble())?.takeIf { it.toFloat() > 0f } ?: radius.toDouble()
        private val gain = groupGain * (config?.airNumber("Volume", volume.toDouble())?.toFloat() ?: volume)
        private var handle: SoundHandle? = null
        val active get() = handle != null

        fun play(v: VehicleEntity, sound: SoundEvent, level: Float, pitch: Float, loop: Boolean) {
            if (gain == 0f || sound.location == SoundEvents.EMPTY.location) return
            val source = SpatialSound.follow(v, sound).source(v.soundSource).range(range)
                .volume(gain * level).pitch(pitch).fade(2, 5)
            if (loop) source.loop()
            handle = source.play()
        }

        fun loop(v: VehicleEntity, sound: SoundEvent, level: Float, pitch: Float) {
            if (level < 0.01f) stop()
            else if (!active) play(v, sound, level, pitch, true)
            else mix(level, pitch)
        }

        fun mix(level: Float, pitch: Float) { handle?.mix(gain * level, pitch) }
        fun stop() {
            handle?.stop()
            handle = null
        }
    }
}
