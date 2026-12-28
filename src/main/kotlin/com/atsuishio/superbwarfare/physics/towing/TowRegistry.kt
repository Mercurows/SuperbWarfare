package com.atsuishio.superbwarfare.physics.towing

import cn.solarmoon.spark_core.event.PhysicsLevelTickEvent
import com.atsuishio.superbwarfare.config.server.VehicleConfig
import com.atsuishio.superbwarfare.entity.misc.CatapultShuttleEntity
import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity
import com.atsuishio.superbwarfare.network.message.receive.TowLinkMessage
import com.atsuishio.superbwarfare.physics.VehiclePhysics
import com.atsuishio.superbwarfare.physics.VehiclePhysicsUnits
import com.atsuishio.superbwarfare.physics.finite
import com.atsuishio.superbwarfare.tools.sendPacketTo
import com.jme3.bullet.PhysicsSpace
import net.minecraft.nbt.CompoundTag
import net.minecraft.nbt.ListTag
import net.minecraft.nbt.Tag
import net.minecraft.server.level.ServerLevel
import net.minecraft.server.level.ServerPlayer
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.entity.player.Player
import net.minecraft.world.level.saveddata.SavedData
import net.minecraft.world.phys.Vec3
import net.neoforged.neoforge.event.tick.LevelTickEvent
import net.neoforged.neoforge.event.entity.EntityJoinLevelEvent
import net.neoforged.neoforge.event.entity.EntityLeaveLevelEvent
import net.neoforged.neoforge.event.entity.player.PlayerEvent
import net.neoforged.neoforge.event.level.LevelEvent
import net.neoforged.bus.api.SubscribeEvent
import net.neoforged.fml.common.EventBusSubscriber
import net.neoforged.neoforge.network.PacketDistributor
import java.util.*
import java.util.concurrent.ConcurrentHashMap

/** 旧档只有两端 UUID，等双方加载后再补挂点 */
internal class TowRegistry : SavedData() {
    val physics = TowPhysicsWorld()
    private var space: PhysicsSpace? = null
    private class Link(val id: UUID, val from: UUID, val to: UUID,
                       var a: TowAnchor?, var b: TowAnchor?, var length: Double) {
        var binding: TowBinding? = null
        var snapshot: TowLinkMessage? = null
        var lastA: Vec3? = null
        var lastB: Vec3? = null
        var suspended = false

        fun suspend() {
            binding?.let {
                it.enabled = false
                it.hullB?.setTowed?.invoke(false)
            }
            binding = null
        }
    }

    private val byTarget = linkedMapOf<UUID, Link>()
    private val outgoing = hashMapOf<UUID, MutableSet<Link>>()
    private var changed = false

    fun incoming(uuid: UUID) = byTarget.containsKey(uuid)
    fun busy(uuid: UUID) = incoming(uuid) || outgoing.containsKey(uuid)

    private fun add(link: Link) {
        if (link.from == link.to || incoming(link.from) || busy(link.to)) return
        byTarget[link.to] = link
        outgoing.getOrPut(link.from) { linkedSetOf() }.add(link)
        setDirty()
    }

    fun connect(level: ServerLevel, from: VehicleEntity, to: Entity, a: TowAnchor, b: TowAnchor, length: Double) {
        require(from !== to && from.level() === level && to.level() === level)
        require(!incoming(from.uuid) && !busy(to.uuid) && length.isFinite() && length > 0)
        add(Link(UUID.randomUUID(), from.uuid, to.uuid, a, if (to is VehicleEntity) b else TowAnchor.CENTER, length))
        project(from)
        project(to)
        update(level, byTarget.getValue(to.uuid))
        publish()
    }

    private fun project(e: Entity) {
        val inbound = byTarget[e.uuid]
        // 旧档目标上的反向 UUID 要等牵引端加载后才能核对
        val source = inbound?.takeIf { it.a != null }?.from?.toString()
        if (e is VehicleEntity) {
            e.towingUUIDs = outgoing[e.uuid]?.mapTo(mutableListOf()) { it.to.toString() } ?: mutableListOf()
            if (source != null) e.towedByUUID = source
            e.ordinaryTow = source != null
        } else if (source != null) e.persistentData.putString("TowedByUUID", source)
        else if (inbound == null) e.persistentData.remove("TowedByUUID")
    }

    fun joined(e: Entity, fromDisk: Boolean) {
        if (e is VehicleEntity) {
            for (old in e.towingUUIDs) {
                val target = runCatching { UUID.fromString(old) }.getOrNull() ?: continue
                add(Link(UUID.randomUUID(), e.uuid, target, null, null, 0.0))
            }
        }
        if (e is VehicleEntity || incoming(e.uuid)) project(e)
        else if (fromDisk && e.persistentData.contains("TowedByUUID")) {
            val source = runCatching { UUID.fromString(e.persistentData.getString("TowedByUUID")) }.getOrNull()
            if (source == null || (e.level() as ServerLevel).getEntity(source) != null) project(e)
        }
    }

    private fun broadcast(level: ServerLevel, link: Link, message: TowLinkMessage) {
        for (id in listOf(link.from, link.to)) level.getEntity(id)?.let { endpoint ->
            PacketDistributor.sendToPlayersTrackingEntityAndSelf(endpoint, message)
        }
    }

    fun track(player: ServerPlayer, target: UUID) {
        byTarget[target]?.snapshot?.let { sendPacketTo(player, it) }
        outgoing[target]?.forEach { it.snapshot?.let { msg -> sendPacketTo(player, msg) } }
    }

    private fun pause(level: ServerLevel, link: Link) {
        if (link.binding != null) {
            link.suspend()
            changed = true
        }
        link.snapshot?.let { broadcast(level, link, it.copy(length = 0.0)) }
        link.snapshot = null
    }

    private fun unlink(level: ServerLevel, link: Link) {
        pause(level, link)
        byTarget.remove(link.to)
        outgoing[link.from]?.let {
            it.remove(link)
            if (it.isEmpty()) outgoing.remove(link.from)
        }
        level.getEntity(link.from)?.let(::project)
        level.getEntity(link.to)?.let {
            if (it is VehicleEntity && it.towedByUUID == link.from.toString()) it.towedByUUID = ""
            project(it)
        }
        setDirty()
    }

    fun clear(level: ServerLevel, uuid: UUID) {
        byTarget[uuid]?.let { unlink(level, it) }
        outgoing[uuid]?.toList()?.forEach { unlink(level, it) }
        publish()
    }

    fun left(level: ServerLevel, entity: Entity) {
        val reason = entity.removalReason
        if (reason?.shouldDestroy() == true || reason == Entity.RemovalReason.CHANGED_DIMENSION) {
            clear(level, entity.uuid)
            return
        }
        byTarget[entity.uuid]?.let { pause(level, it) }
        outgoing[entity.uuid]?.forEach { pause(level, it) }
        publish()
    }

    private fun publish() {
        if (!changed) return
        physics.rows = byTarget.values.mapNotNull { it.binding }
            .filter { it.hullA != null || it.hullB != null }.toTypedArray()
        val first = physics.rows.firstOrNull()
        val current = first?.hullA?.space ?: first?.hullB?.space
        if (space !== current) {
            space?.let { worlds.remove(it, physics) }
            space = current
            if (current != null) worlds[current] = physics
        }
        changed = false
    }

    private fun proxy(e: Entity, hull: TowHull?): TowProxy? {
        if (hull != null) return null
        val mass = when (e) {
            is VehicleEntity -> VehiclePhysicsUnits.massKg(e.mass).toDouble()
            is Player -> VehicleConfig.TOW_PLAYER_KG.get()
            is LivingEntity -> VehicleConfig.TOW_LIVING_KG.get()
            else -> VehicleConfig.TOW_ENTITY_KG.get()
        }
        return TowProxy(mass, if (e is VehicleEntity) 6.0 else 2.0)
    }

    private fun exchange(e: Entity, p: Vec3, proxy: TowProxy?) {
        if (proxy == null) return
        val change = proxy.exchange(p, e.deltaMovement)
        if (change.lengthSqr() < 1e-14 || !change.finite()) return
        e.deltaMovement = e.deltaMovement.add(change)
        e.hurtMarked = true
        e.fallDistance = 0f
    }

    /** 仅断链时返回 false，区块卸载保留连接 */
    private fun update(level: ServerLevel, link: Link): Boolean {
        val from = level.getEntity(link.from) as? VehicleEntity
        val to = level.getEntity(link.to)
        if (from == null || to == null || from.isRemoved || to.isRemoved) {
            pause(level, link)
            return true
        }
        if (to is Player && (to.isCreative || to.isSpectator)) return false
        val ha = VehiclePhysics.readyBody(from)?.towHull
        val hb = if (to is VehicleEntity) VehiclePhysics.readyBody(to)?.towHull else null
        if (ha == null && VehiclePhysics.supportsPhysics(from) ||
            to is VehicleEntity && hb == null && VehiclePhysics.supportsPhysics(to)) {
            pause(level, link)
            return true
        }
        if (link.a == null) {
            val previous = if (to is VehicleEntity) to.towedByUUID else to.persistentData.getString("TowedByUUID")
            if (previous.isNotBlank() && previous != from.stringUUID) return false
            if (to is CatapultShuttleEntity ||
                to.persistentData.contains(CatapultShuttleEntity.TOWED_BY_SHUTTLE_TAG_KEY)) return false
            val first = TowAnchor.migrate(from, to) ?: return true
            val second = if (to is VehicleEntity) TowAnchor.migrate(to, from) ?: return true else TowAnchor.CENTER
            val d = first.world(from).distanceTo(second.world(to))
            link.length = maxOf(d, TowAnchor.length(d))
            link.a = first
            link.b = second
            project(to)
            setDirty()
        }
        val a = requireNotNull(link.a)
        val b = requireNotNull(link.b)
        val pa = a.world(from)
        val pb = b.world(to)
        if (!pa.finite() || !pb.finite() || !from.deltaMovement.finite() || !to.deltaMovement.finite()) {
            pause(level, link)
            return true
        }
        val d = pa.distanceTo(pb)
        if ((link.lastA?.distanceToSqr(pa) ?: 0.0) > 256 || (link.lastB?.distanceToSqr(pb) ?: 0.0) > 256 ||
            link.lastA == null && d > link.length + 2.0) link.suspended = true
        link.lastA = pa
        link.lastB = pb
        if (link.suspended && d > link.length + 0.05) {
            pause(level, link)
            return true
        }
        link.suspended = false
        val limit = VehicleConfig.TOW_BREAK_DISTANCE.get()
        if (limit > 0 && d > limit) return false
        var binding = link.binding
        if (binding == null || binding.hullA !== ha || binding.hullB !== hb) {
            pause(level, link)
            binding = TowBinding(ha, hb, proxy(from, ha), proxy(to, hb), a.local, b.local, link.length)
            link.binding = binding
            hb?.setTowed?.invoke(true)
            changed = true
        }
        if (link.snapshot == null) {
            val msg = TowLinkMessage(level.dimension().location().toString(), link.id.toString(),
                from.stringUUID, to.stringUUID, from.id, to.id, link.length,
                a.local.x, a.local.y, a.local.z, b.local.x, b.local.y, b.local.z)
            link.snapshot = msg
            broadcast(level, link, msg)
        }
        exchange(from, pa, binding.proxyA)
        exchange(to, pb, binding.proxyB)
        if (ha == null && hb == null) {
            binding.prepare(null, level.gameTime, 0.05)
            binding.solve(0)
            binding.finish(0.05)
        }
        return true
    }

    private val expired = arrayListOf<Link>()
    fun tick(level: ServerLevel) {
        if (byTarget.isEmpty()) return
        for (link in byTarget.values) if (!update(level, link)) expired.add(link)
        for (link in expired) unlink(level, link)
        expired.clear()
        publish()
    }

    fun close() {
        for (link in byTarget.values) link.suspend()
        space?.let { worlds.remove(it, physics) }
        space = null
        physics.rows = emptyArray()
    }

    override fun save(tag: CompoundTag, registries: net.minecraft.core.HolderLookup.Provider): CompoundTag {
        tag.putInt("Version", 1)
        val list = ListTag()
        for (link in byTarget.values) list.add(CompoundTag().apply {
            putUUID("Id", link.id)
            putUUID("From", link.from)
            putUUID("To", link.to)
            putDouble("Length", link.length)
            link.a?.let { put("A", it.save()) }
            link.b?.let { put("B", if (it == TowAnchor.CENTER) CompoundTag() else it.save()) }
        })
        tag.put("Links", list)
        return tag
    }

    companion object {
        val worlds = ConcurrentHashMap<PhysicsSpace, TowPhysicsWorld>()

        fun get(level: ServerLevel): TowRegistry = level.dataStorage.computeIfAbsent(
            SavedData.Factory(::TowRegistry, { tag, _ -> load(tag) }, null), "superbwarfare_towing")

        private fun load(tag: CompoundTag) = TowRegistry().apply {
            val list = tag.getList("Links", Tag.TAG_COMPOUND.toInt())
            for (i in list.indices) {
                val t = list.getCompound(i)
                if (!t.hasUUID("Id") || !t.hasUUID("From") || !t.hasUUID("To")) continue
                val a = TowAnchor.read(t.getCompound("A"))
                val target = t.getCompound("B")
                val b = if (t.contains("B") && target.isEmpty) TowAnchor.CENTER else TowAnchor.read(target)
                val length = t.getDouble("Length")
                if ((a == null) != (b == null) || !length.isFinite() || a != null && length <= 0) continue
                add(Link(t.getUUID("Id"), t.getUUID("From"), t.getUUID("To"), a, b, length))
            }
        }
    }
}

@EventBusSubscriber
object TowEvents {
    // 车体挂接可能发生在 Bullet 遍历监听器期间，统一在 Spark 世界事件中施力
    @SubscribeEvent
    fun beforeSolve(event: PhysicsLevelTickEvent.Pre) {
        val physics = event.level
        val world = physics.world
        val towing = TowRegistry.worlds[world] ?: return
        towing.prePhysicsTick(world, 1f / physics.tps.coerceAtLeast(20))
    }

    @SubscribeEvent
    fun tick(event: LevelTickEvent.Post) {
        val level = event.level as? ServerLevel ?: return
        TowRegistry.get(level).tick(level)
    }

    @SubscribeEvent
    fun join(event: EntityJoinLevelEvent) {
        val level = event.level as? ServerLevel ?: return
        TowRegistry.get(level).joined(event.entity, event.loadedFromDisk())
    }

    @SubscribeEvent
    fun leave(event: EntityLeaveLevelEvent) {
        val level = event.level as? ServerLevel ?: return
        TowRegistry.get(level).left(level, event.entity)
    }

    @SubscribeEvent
    fun track(event: PlayerEvent.StartTracking) {
        val level = event.target.level() as? ServerLevel ?: return
        TowRegistry.get(level).track(event.entity as? ServerPlayer ?: return, event.target.uuid)
    }

    @SubscribeEvent
    fun unload(event: LevelEvent.Unload) {
        val level = event.level as? ServerLevel ?: return
        TowRegistry.get(level).close()
    }
}
