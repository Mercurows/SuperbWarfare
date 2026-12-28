package com.atsuishio.superbwarfare.sound

import com.atsuishio.superbwarfare.network.message.receive.SpatialAudioMessage
import com.atsuishio.superbwarfare.serialization.kserializer.SerializedResourceLocation
import com.atsuishio.superbwarfare.serialization.kserializer.SerializedUUID
import com.atsuishio.superbwarfare.serialization.kserializer.SerializedVec3
import com.atsuishio.superbwarfare.tools.sendPacketTo
import kotlinx.serialization.Serializable
import net.minecraft.sounds.SoundEvent
import net.minecraft.sounds.SoundSource
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.player.Player
import net.minecraft.world.level.Level
import net.minecraft.world.phys.Vec3
import net.minecraftforge.event.TickEvent
import net.minecraftforge.event.level.LevelEvent
import net.minecraftforge.eventbus.api.SubscribeEvent
import net.minecraftforge.fml.common.Mod
import java.util.*
import java.util.concurrent.atomic.AtomicLong

@Serializable
internal data class AudioSettings(
    val sound: SerializedResourceLocation, val category: SoundSource, val seed: Long,
    val range: Float, val doppler: Float, val loop: Boolean, val gap: Int,
    val relative: Boolean, val delay: Int, val distanceDelay: Boolean,
    val fadeIn: Int, val fadeOut: Int, val entityId: Int, val entityUUID: SerializedUUID?,
) {
    // A positioned loop keeps its owner's UUID for passenger Doppler suppression.
    val followsEntityPosition get() = entityId != -1
}

// A new subscription always gets a fresh id, even when returning to the same source.
@Serializable
internal data class AudioFrame(
    val id: Long, val pos: SerializedVec3, val velocity: SerializedVec3, val volume: Float, val pitch: Float,
    val start: AudioSettings? = null, val stop: Boolean = false, val immediate: Boolean = false,
)

internal class Emitter(
    val settings: AudioSettings, val entity: Entity?, var position: Vec3,
    var volume: Float, var pitch: Float, var only: UUID?, var except: UUID?,
    val followTicks: Int, val slot: String?,
) {
    val listeners = mutableMapOf<Player, Long>()
    var previous = position
    var moving = false
    var dirty = false
    var stopped = false
    var age = 0L

    fun updateMix(volume: Float, pitch: Float = this.pitch) {
        require(volume.isFinite() && volume >= 0 && pitch.isFinite() && pitch > 0)
        if (this.volume == volume && this.pitch == pitch) return
        // 对持续循环音源引入听觉不可分辨的微小死区（<0.8% 音量与 <0.5% 音高），
        // 避免百车稳态行进时指数平滑尾数漂移导致 500 个声源每 Tick 100% 标脏广播网络包；
        // 起停跳变（静音边界）与每秒一次的 loop 周期同步帧仍精确同步。
        val muteCrossing = (this.volume <= 1.0e-3f) != (volume <= 1.0e-3f)
        if (settings.loop && !muteCrossing &&
            kotlin.math.abs(this.volume - volume) < 0.008f &&
            kotlin.math.abs(this.pitch - pitch) < 0.005f
        ) {
            return
        }
        this.volume = volume
        this.pitch = pitch
        dirty = true
    }
}

@Mod.EventBusSubscriber
internal object SpatialAudio {
    private class Scene {
        val sources = mutableListOf<Emitter>()
        val slots = mutableMapOf<Pair<Entity, String>, Emitter>()
        var tick = 0L
    }

    // An integrated server and its client tick concurrently. Never share a mutable scene map.
    private val server = mutableMapOf<Level, Scene>()
    private val client = mutableMapOf<Level, Scene>()
    private val ids = AtomicLong()
    private var localPlayer: () -> Player? = { null }
    private var sink: (SpatialAudioMessage) -> Unit = {}

    private var clientRange: (SoundEvent) -> Float = { it.getRange(1f) }

    fun loopRange(entity: Entity, sound: SoundEvent) =
        if (entity.level().isClientSide) clientRange(sound) else sound.getRange(1f)

    fun installClient(player: () -> Player?, receiver: (SpatialAudioMessage) -> Unit, range: (SoundEvent) -> Float) {
        clientRange = range
        localPlayer = player
        sink = receiver
    }

    fun receive(message: SpatialAudioMessage) = sink(message)
    private fun scenes(level: Level) = if (level.isClientSide) client else server
    fun slot(entity: Entity, name: String) = scenes(entity.level())[entity.level()]?.slots?.get(entity to name)

    fun add(level: Level, emitter: Emitter) {
        val scene = scenes(level).getOrPut(level) { Scene() }
        scene.sources.add(emitter)
        if (emitter.slot != null && emitter.entity != null) scene.slots[emitter.entity to emitter.slot] = emitter
    }

    @SubscribeEvent
    fun unload(event: LevelEvent.Unload) {
        val level = event.level as? Level ?: return
        scenes(level).remove(level)
    }

    @SubscribeEvent
    fun tick(event: TickEvent.LevelTickEvent) {
        if (event.phase != TickEvent.Phase.END) return
        val level = event.level
        val scene = scenes(level)[level] ?: return
        scene.tick++
        if (scene.sources.isEmpty()) return
        val players = if (level.isClientSide) setOfNotNull(localPlayer()?.takeIf { it.level() === level }) else level.players().toSet()
        val batches = mutableMapOf<Player, MutableList<AudioFrame>>()
        val iterator = scene.sources.iterator()
        while (iterator.hasNext()) {
            val e = iterator.next()
            val entity = e.entity
            if (entity != null) {
                if (entity.isRemoved || entity.level() !== level) e.stopped = true
                if (e.settings.followsEntityPosition) e.position = entity.position()
            }
            update(e, players, batches, level.isClientSide)
            e.age++
            // Let a one-shot finish naturally even after its control window has expired.
            val expired = !e.settings.loop && (e.listeners.isEmpty() || e.age > e.followTicks.toLong() + e.settings.delay +
                (if (e.settings.distanceDelay && !e.settings.relative) SpatialAcoustics.travelTicks(e.settings.range + 16.0) else 0L))
            if (e.stopped || expired) {
                iterator.remove()
                if (entity != null && e.slot != null) scene.slots.remove(entity to e.slot, e)
            }
        }
        for ((player, frames) in batches) {
            for (batch in frames.chunked(SpatialAudioMessage.MAX_BATCH)) {
                val message = SpatialAudioMessage(level.dimension().location(), scene.tick, batch)
                if (level.isClientSide) receive(message) else sendPacketTo(player, message)
            }
        }
    }

    private fun update(e: Emitter, players: Set<Player>, batches: MutableMap<Player, MutableList<AudioFrame>>, local: Boolean) {
        val s = e.settings
        val pos = if (s.relative) Vec3.ZERO else e.position
        val velocity = if (s.relative || e.age == 0L) Vec3.ZERO else pos.subtract(e.previous)
        e.previous = pos
        val moving = velocity.lengthSqr() > 1e-10
        val full = s.loop && e.age % 100 == 0L
        val updatePosition = moving && (e.age % 2 == 0L || (local && e.slot != null && !s.followsEntityPosition))
        val send = e.dirty || moving != e.moving || updatePosition || (s.loop && e.age % 20 == 0L)
        e.moving = moving
        e.dirty = false
        e.listeners.keys.removeIf { it.isRemoved || it !in players }
        for (player in players) {
            if (player.isRemoved) continue
            val id = e.listeners[player]
            val allowed = (e.only == null || player.uuid == e.only) && player.uuid != e.except
            val radius = s.range.toDouble() + if (id == null) 0 else 16
            if (e.stopped || !allowed || (!s.relative && player.distanceToSqr(pos) > radius * radius)) {
                if (id != null) {
                    e.listeners.remove(player)
                    batches.getOrPut(player) { mutableListOf() }.add(
                        AudioFrame(id, Vec3.ZERO, Vec3.ZERO, 0f, 1f, stop = true, immediate = !allowed))
                }
                continue
            }
            if (id == null && !s.loop && e.age > 0L) continue
            if (id != null && !send && !full) continue
            val subscription = id ?: ids.incrementAndGet().let { if (local) -it else it }.also { e.listeners[player] = it }
            batches.getOrPut(player) { mutableListOf() }.add(
                AudioFrame(subscription, pos, velocity, e.volume, e.pitch, if (id == null || full) s else null))
        }
    }
}
