package com.atsuishio.superbwarfare.sound

import net.minecraft.core.Holder
import net.minecraft.sounds.SoundEvent
import net.minecraft.sounds.SoundSource
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.player.Player
import net.minecraft.world.level.Level
import net.minecraft.world.phys.Vec3
import java.lang.ref.WeakReference
import java.util.UUID

/** Game-thread API. A server level distributes the sound; a client level plays locally only. */
class SpatialSound private constructor(
    private val level: Level, private val pos: Vec3, private val event: SoundEvent, private val entity: Entity?,
) {
    private var category = SoundSource.AMBIENT
    private var volume = 1f
    private var pitch = 1f
    // Use the event's nominal radius, never the current gain (vanilla scales range above 1).
    private var range = event.getRange(1f)
    private var seed: Long? = null
    private var strength = if (entity == null) 0f else 1f
    private var loop = false
    private var gap = 0
    private var relative = false
    private var delay = 0
    private var distanceDelay = true
    private var fadeIn: Int? = null
    private var fadeOut: Int? = null
    private var followTicks = 100
    private var only: UUID? = null
    private var except: UUID? = null

    fun source(value: SoundSource) = apply { category = value }
    /** Linear source gain before distance attenuation. Never changes the subscription radius. */
    fun volume(value: Float) = apply { require(value.isFinite() && value >= 0); volume = value }
    fun pitch(value: Float) = apply { require(value.isFinite() && value > 0); pitch = value }
    fun range(blocks: Number) = apply { range = blocks.toFloat().also { require(it.isFinite() && it > 0) } }
    fun seed(value: Long) = apply { seed = value }
    fun doppler(value: Float) = apply { require(value in 0f..1f); strength = value }
    @JvmOverloads fun loop(gapTicks: Int = 0) = apply { require(gapTicks >= 0); loop = true; gap = gapTicks }
    fun relative() = apply { relative = true }
    fun delayTicks(ticks: Int) = apply { require(ticks >= 0); delay = ticks }
    @JvmOverloads fun distanceDelay(enabled: Boolean = true) = apply { distanceDelay = enabled }
    fun followTicks(ticks: Int) = apply { require(ticks > 0); followTicks = ticks }
    fun fade(inTicks: Int, outTicks: Int) = apply {
        require(inTicks >= 0 && outTicks >= 0)
        fadeIn = inTicks
        fadeOut = outTicks
    }
    fun only(player: Player) = apply { require(except == null); only = player.uuid }
    fun except(player: Player?) = apply { require(only == null); except = player?.uuid }

    fun play(): SoundHandle = start(null)

    private fun start(slot: String?, position: Vec3? = null): SoundHandle {
        require(!relative || level.isClientSide || only != null) { "Relative server audio requires only(player)" }
        val radius = range
        require(radius.isFinite() && radius > 0)
        val bound = entity.takeUnless { relative }
        val settings = AudioSettings(event.location, category, seed ?: level.random.nextLong(), radius.coerceAtMost(4096f),
            strength, loop, gap, relative, delay, distanceDelay, fadeIn ?: if (loop) 3 else 0,
            fadeOut ?: if (loop) 4 else 0, if (position == null) bound?.id ?: -1 else -1, bound?.uuid)
        val emitter = Emitter(settings, entity, position ?: entity?.position() ?: pos, volume, pitch, only, except, followTicks, slot)
        SpatialAudio.add(level, emitter)
        return SoundHandle(emitter)
    }

    companion object {
        @JvmStatic fun follow(entity: Entity, sound: SoundEvent) = SpatialSound(entity.level(), entity.position(), sound, entity)
        @JvmStatic fun follow(entity: Entity, sound: Holder<SoundEvent>) = follow(entity, sound.value())
        @JvmStatic fun at(level: Level, pos: Vec3, sound: SoundEvent) = SpatialSound(level, pos, sound, null)
        @JvmStatic fun at(level: Level, pos: Vec3, sound: Holder<SoundEvent>) = at(level, pos, sound.value())
        @JvmStatic fun at(level: Level, x: Double, y: Double, z: Double, sound: SoundEvent) = at(level, Vec3(x, y, z), sound)

        fun stopLoop(entity: Entity, slot: String) {
            SpatialAudio.slot(entity, slot)?.stopped = true
        }

        /** Supply [position] in world coordinates each tick to move the source independently of its owner. */
        @JvmStatic @JvmOverloads
        fun loopWhile(entity: Entity, slot: String, sound: SoundEvent, active: Boolean, range: Number? = null,
                      category: SoundSource = SoundSource.AMBIENT, volume: Float = 1f, pitch: Float = 1f,
                      position: Vec3? = null) {
            val current = SpatialAudio.slot(entity, slot)
            if (active && current != null && !current.stopped && current.settings.sound == sound.location &&
                current.settings.followsEntityPosition == (position == null) &&
                current.settings.category == category && (range == null || current.settings.range == range.toFloat().coerceAtMost(4096f))) {
                if (position != null) current.position = position
                current.updateMix(volume, pitch)
                return
            }
            current?.stopped = true
            if (active) follow(entity, sound).range(range ?: SpatialAudio.loopRange(entity, sound))
                .volume(volume).pitch(pitch).source(category).loop().start(slot, position)
        }
    }
}

class SoundHandle internal constructor(source: Emitter) {
    private val ref = WeakReference(source)
    fun stop() { ref.get()?.stopped = true }
    fun volume(value: Float) { ref.get()?.updateMix(value) }
    fun mix(volume: Float, pitch: Float) { ref.get()?.updateMix(volume, pitch) }
    fun moveTo(pos: Vec3) {
        require(pos.x.isFinite() && pos.y.isFinite() && pos.z.isFinite())
        ref.get()?.let { require(it.entity == null); it.position = pos }
    }
    @JvmOverloads fun audience(only: Player? = null, except: Player? = null) {
        require(only == null || except == null)
        ref.get()?.let {
            require(!it.settings.relative || only != null)
            it.only = only?.uuid
            it.except = except?.uuid
        }
    }
}
