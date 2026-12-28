package com.atsuishio.superbwarfare.client.sound

import com.atsuishio.superbwarfare.mixins.AudioChannelAccessor
import com.atsuishio.superbwarfare.network.message.receive.SpatialAudioMessage
import com.atsuishio.superbwarfare.sound.*
import com.atsuishio.superbwarfare.tools.mc
import net.minecraft.client.CameraType
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.client.resources.sounds.AbstractTickableSoundInstance
import net.minecraft.client.resources.sounds.SoundInstance
import net.minecraft.client.sounds.SoundManager
import net.minecraft.sounds.SoundEvent
import net.minecraft.sounds.SoundSource
import net.minecraft.util.RandomSource
import net.minecraft.world.phys.Vec3
import net.neoforged.api.distmarker.Dist
import net.neoforged.bus.api.SubscribeEvent
import net.neoforged.fml.common.EventBusSubscriber
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent
import net.neoforged.neoforge.client.event.ClientTickEvent
import net.neoforged.neoforge.client.event.sound.PlaySoundSourceEvent
import net.neoforged.neoforge.client.event.sound.PlayStreamingSourceEvent
import net.neoforged.neoforge.client.event.sound.SoundEvent.SoundSourceEvent
import net.neoforged.neoforge.event.level.LevelEvent
import org.lwjgl.openal.AL10

/** Logical subscriptions outlive individual sound channels, but never their client level. */
@EventBusSubscriber(Dist.CLIENT)
internal object SpatialAudioClient {
    private const val SOUND_SPEED = SpatialAcoustics.SPEED

    fun install() = SpatialAudio.installClient({ mc.player }, ::receive) { event ->
        val sound = mc.soundManager.getSoundEvent(event.location)?.getSound(RandomSource.create())
        sound?.attenuationDistance?.takeIf { it > 0 }?.toFloat() ?: event.getRange(1f)
    }

    // NeoForge fires both static and streaming source events on the audio thread.
    @SubscribeEvent
    fun onStaticSource(event: PlaySoundSourceEvent) = onSource(event)

    @SubscribeEvent
    fun onStreamingSource(event: PlayStreamingSourceEvent) = onSource(event)

    private fun onSource(event: SoundSourceEvent) {
        if (event.sound !is SpatialGain) return
        val id = (event.channel as AudioChannelAccessor).`superbwarfare$getSource`()
        AL10.alSourcef(id, AL10.AL_MAX_GAIN, SpatialAcoustics.MAX_GAIN)
    }

    private const val TELEPORT_SQR = 64.0 * 64.0
    private val voices = mutableMapOf<Long, Voice>()
    private var world: ClientLevel? = null
    private var clock = 0L
    private var lastListener: Vec3? = null
    private var cameraId: Int? = null
    private var cameraType: CameraType? = null

    private fun switchWorld(level: ClientLevel?) {
        if (world === level) return
        voices.values.forEach { it.release() }
        voices.clear()
        lastListener = null
        world = level
    }

    fun receive(message: SpatialAudioMessage) {
        if (!mc.isSameThread) {
            mc.execute { receive(message) }
            return
        }
        val level = mc.level ?: return
        if (level.dimension().location() != message.dimension) return
        switchWorld(level)
        for (frame in message.frames) {
            val voice = voices[frame.id]
            if (frame.immediate) {
                voices.remove(frame.id)?.release()
                continue
            }
            val target = voice ?: Voice(frame.start ?: continue, frame, message.tick).also { voices[frame.id] = it }
            target.enqueue(frame, message.tick)
        }
    }

    @SubscribeEvent
    fun onUnload(event: LevelEvent.Unload) {
        if (event.level === world) switchWorld(null)
    }

    @SubscribeEvent
    fun onLogout(event: ClientPlayerNetworkEvent.LoggingOut) = switchWorld(null)

    @SubscribeEvent
    fun onTick(event: ClientTickEvent.Post) {
        val level = mc.level
        switchWorld(level)
        if (level == null || mc.player == null || mc.isPaused) {
            lastListener = null
            return
        }
        clock++
        val camera = mc.gameRenderer.mainCamera
        val listener = if (camera.isInitialized) camera.position else mc.player!!.eyePosition
        val velocity = lastListener?.let { listener.subtract(it) }?.takeIf {
            cameraId == mc.cameraEntity?.id && cameraType == mc.options.cameraType && it.lengthSqr() < TELEPORT_SQR
        }
        lastListener = listener
        cameraId = mc.cameraEntity?.id
        cameraType = mc.options.cameraType
        val iterator = voices.values.iterator()
        while (iterator.hasNext()) {
            val voice = iterator.next()
            if (!voice.tick(level, listener, velocity)) {
                voice.release()
                iterator.remove()
            }
        }
    }

    private class Voice(val settings: AudioSettings, private var frame: AudioFrame, var timestamp: Long) {
        private var received = clock
        private var previous = frame.pos
        private var interval = 0L
        private var position: Vec3? = null
        private var lastEntityPos: Vec3? = null
        private var correction = Vec3.ZERO
        private var correctionTicks = 0
        private var factor = 1f
        private var channel: Channel? = null
        private val waves = PropagationQueue(settings)
        private var arrived = false
        private var readyAt = 0L
        private var startedAt = 0L
        private var stoppingAt: Long? = null

        fun enqueue(next: AudioFrame, tick: Long) = waves.push(next, tick, clock + 1)

        private fun accept(next: AudioFrame, tick: Long) {
            if (stoppingAt != null) return
            if (next.stop) {
                stoppingAt = clock
                return
            }
            if (!arrived) {
                arrived = true
                readyAt = clock + settings.delay
            }
            if (tick > timestamp) {
                previous = frame.pos
                interval = tick - timestamp
            }
            frame = next
            timestamp = tick
            received = clock
        }

        fun release() {
            channel?.close()
            channel = null
        }

        // Render a tick behind the latest sample, then predict at most one moving packet interval.
        private fun snapshot(age: Long): Vec3 {
            if (age == 0L && interval in 2L..3L && previous.distanceToSqr(frame.pos) < TELEPORT_SQR) {
                return previous.lerp(frame.pos, 1.0 - 1.0 / interval)
            }
            return frame.pos.add(frame.velocity.scale((age - 1).coerceIn(0L, 2L).toDouble()))
        }

        private fun locate(level: ClientLevel, age: Long, listener: Vec3, listenerVelocity: Vec3?): Double {
            if (settings.relative) {
                position = Vec3.ZERO
                return 0.0
            }
            val uuid = settings.entityUUID
            val entity = if (waves.active || !settings.followsEntityPosition || uuid == null) null else level.getEntity(settings.entityId)?.takeIf {
                !it.isRemoved && it.uuid == uuid
            }
            val raw = entity?.position() ?: snapshot(age)
            val last = position
            val previousEntityPos = lastEntityPos
            val switched = (previousEntityPos != null) != (entity != null)
            lastEntityPos = entity?.position()
            val reset = last == null || last.distanceToSqr(raw) >= TELEPORT_SQR
            if (reset) {
                correctionTicks = 0
            } else if (switched && last != null) {
                correction = last.subtract(raw)
                correctionTicks = 2
            }
            val pos = if (correctionTicks > 0) raw.add(correction.scale(correctionTicks-- / 3.0)) else raw
            position = pos
            val offset = pos.subtract(listener)
            val distance = offset.length()
            if (reset || switched || listenerVelocity == null || distance < 1.0 || settings.doppler <= 0f ||
                (uuid != null && mc.player?.rootVehicle?.uuid == uuid)) {
                factor = 1f
            } else {
                val direction = offset.scale(1.0 / distance)
                val velocity = when {
                    entity != null && previousEntityPos != null -> raw.subtract(previousEntityPos)
                    age <= 3 -> frame.velocity
                    else -> Vec3.ZERO
                }
                val limit = SOUND_SPEED * 0.8
                val a = listenerVelocity.dot(direction).coerceIn(-limit, limit)
                val b = velocity.dot(direction).coerceIn(-limit, limit)
                val ratio = ((SOUND_SPEED + a) / (SOUND_SPEED + b)).coerceIn(0.65, 1.65)
                val target = 1f + settings.doppler * (ratio.toFloat() - 1f)
                factor += (target - factor) * 0.35f
            }
            return distance
        }

        /** False ends the subscription. A one-shot's lifetime belongs to the sound engine. */
        fun tick(level: ClientLevel, listener: Vec3, listenerVelocity: Vec3?): Boolean {
            waves.drain(clock, listener, ::accept)
            if (!arrived) return true
            val age = clock - received
            if (settings.loop && waves.empty && age >= 60 && stoppingAt == null) {
                release()
                return age < 120
            }
            val distance = locate(level, age, listener, listenerVelocity)
            val stop = stoppingAt
            if (stop != null && (channel == null || clock - stop >= settings.fadeOut)) return false
            val muted = mc.options.getSoundSourceVolume(settings.category) <= 0f ||
                mc.options.getSoundSourceVolume(SoundSource.MASTER) <= 0f
            val manager = mc.soundManager
            val current = channel
            if (current != null && (muted || !manager.isActive(current))) {
                release()
                if (!settings.loop || stop != null) return false
                readyAt = clock + if (settings.gap > 0) settings.gap else 10
            }
            if (clock < readyAt) return true
            val gain = SpatialAcoustics.attenuation(distance, settings.range)
            if (channel == null) {
                if (muted) return settings.loop
                // Virtualize inaudible loops; a moving one-shot still needs its playback cursor.
                if (settings.loop && (frame.volume <= 0f || gain <= 0f)) return true
                startedAt = clock
            }
            val fadeIn = if (settings.fadeIn > 0) minOf(1f, (clock - startedAt + 1).toFloat() / settings.fadeIn) else 1f
            val fadeOut = if (stop != null) 1f - (clock - stop).toFloat() / settings.fadeOut else 1f
            val instance = channel ?: Channel(settings)
            instance.mix(position ?: return false, frame.volume, gain * fadeIn * fadeOut, frame.pitch * factor)
            if (channel == null) {
                manager.play(instance)
                if (!manager.isActive(instance)) {
                    instance.close()
                    readyAt = clock + 20
                    return settings.loop
                }
                channel = instance
            }
            return true
        }
    }

    // The manager owns delayed repeats so an explicit stop can also cancel the gap.
    private class Channel(settings: AudioSettings) : AbstractTickableSoundInstance(
        SoundEvent.createVariableRangeEvent(settings.sound), settings.category, RandomSource.create(settings.seed)
    ), SpatialGain {
        private var envelope = 1f
        private var volumeScale = 1f
        private var pitchScale = 1f

        init {
            attenuation = SoundInstance.Attenuation.NONE
            relative = settings.relative
            looping = settings.loop && settings.gap == 0
        }

        override fun resolve(manager: SoundManager) = super.resolve(manager).also {
            volumeScale = sound.volume.sample(random)
            pitchScale = sound.pitch.sample(random)
        }

        override fun getVolume() = SpatialAcoustics.normalizedGain(volume, volumeScale, envelope)
        override fun getPitch() = pitch * pitchScale
        override fun canStartSilent() = true
        override fun tick() = Unit // The client tick also drives subscriptions without a channel.

        fun mix(pos: Vec3, gain: Float, envelope: Float, frequency: Float) {
            this.envelope = envelope
            x = pos.x
            y = pos.y
            z = pos.z
            volume = gain
            pitch = frequency
        }

        fun close() {
            stop()
            mc.soundManager.stop(this)
        }
    }
}
