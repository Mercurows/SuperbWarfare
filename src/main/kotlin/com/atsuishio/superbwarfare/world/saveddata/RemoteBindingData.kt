package com.atsuishio.superbwarfare.world.saveddata

import com.atsuishio.superbwarfare.entity.vehicle.base.RCEntity
import com.atsuishio.superbwarfare.network.message.receive.RemoteBindingSyncMessage
import com.atsuishio.superbwarfare.tools.sendPacket
import net.minecraft.core.HolderLookup
import net.minecraft.nbt.CompoundTag
import net.minecraft.nbt.ListTag
import net.minecraft.nbt.Tag
import net.minecraft.network.chat.Component
import net.minecraft.resources.ResourceLocation
import net.minecraft.server.MinecraftServer
import net.minecraft.server.level.ServerLevel
import net.minecraft.server.level.ServerPlayer
import net.minecraft.world.level.ChunkPos
import net.minecraft.world.level.saveddata.SavedData
import java.util.*

open class RemoteBindingData protected constructor() : SavedData() {
    data class VehicleLocation(val dimension: ResourceLocation, val chunk: ChunkPos)
    private data class Binding(val playerId: UUID, val monitorId: UUID?)

    private val bindingsByVehicle = mutableMapOf<UUID, Binding>()
    private val vehiclesByMonitor = mutableMapOf<UUID, UUID>()
    private val legacyVehiclesByPlayer = mutableMapOf<UUID, UUID>()
    private val vehicleLocations = mutableMapOf<UUID, VehicleLocation>()

    open fun getVehicle(playerId: UUID, monitorId: UUID): UUID? =
        vehiclesByMonitor[monitorId]?.takeIf { getOperator(it) == playerId }

    open fun getOperator(vehicleId: UUID): UUID? = bindingsByVehicle[vehicleId]?.playerId

    fun getVehicleLocation(vehicleId: UUID): VehicleLocation? = vehicleLocations[vehicleId]

    fun recordVehicleLocation(vehicle: RCEntity) {
        if (vehicle.uuid !in bindingsByVehicle || vehicle.isRemoved) return
        val level = vehicle.level() as? ServerLevel ?: return
        val location = VehicleLocation(level.dimension().location(), vehicle.chunkPosition())
        if (vehicleLocations.put(vehicle.uuid, location) != location) setDirty()
    }

    open fun bind(player: ServerPlayer, monitorId: UUID?, vehicleId: UUID): UUID? {
        val operator = getOperator(vehicleId)
        if (operator != null && operator != player.uuid) return null

        val previous = if (monitorId == null) legacyVehiclesByPlayer[player.uuid] else getVehicle(player.uuid, monitorId)
        if (monitorId != null && previous == vehicleId) return monitorId

        if (previous != null && previous != vehicleId) removeBinding(previous)
        removeBinding(vehicleId, keepLocation = true)
        val newMonitorId = UUID.randomUUID()
        addBinding(vehicleId, Binding(player.uuid, newMonitorId))
        setDirty()
        syncTo(player)
        return newMonitorId
    }

    fun claimLegacyBinding(player: ServerPlayer): UUID? {
        val vehicleId = legacyVehiclesByPlayer[player.uuid] ?: return null
        return bind(player, null, vehicleId)
    }

    open fun unbind(player: ServerPlayer, monitorId: UUID?): Boolean {
        val vehicleId = (if (monitorId == null) legacyVehiclesByPlayer[player.uuid] else getVehicle(player.uuid, monitorId))
            ?: return false
        removeBinding(vehicleId)
        setDirty()
        syncTo(player)
        return true
    }

    open fun removeVehicle(server: MinecraftServer, vehicleId: UUID) {
        val operator = removeBinding(vehicleId)?.playerId ?: return
        setDirty()
        server.playerList.getPlayer(operator)?.let { player ->
            syncTo(player)
            player.displayClientMessage(Component.translatable("tips.superbwarfare.monitor.link_lost"), true)
        }
    }

    open fun syncTo(player: ServerPlayer) {
        val monitorIds = bindingsByVehicle.values.asSequence()
            .filter { it.playerId == player.uuid }.mapNotNull { it.monitorId }.toSet()
        player.sendPacket(RemoteBindingSyncMessage(monitorIds))
    }

    private fun addBinding(vehicleId: UUID, binding: Binding) {
        bindingsByVehicle[vehicleId] = binding
        if (binding.monitorId == null) legacyVehiclesByPlayer[binding.playerId] = vehicleId
        else vehiclesByMonitor[binding.monitorId] = vehicleId
    }

    private fun removeBinding(vehicleId: UUID, keepLocation: Boolean = false): Binding? {
        val binding = bindingsByVehicle.remove(vehicleId) ?: return null
        if (binding.monitorId == null) legacyVehiclesByPlayer.remove(binding.playerId)
        else vehiclesByMonitor.remove(binding.monitorId)
        if (!keepLocation) vehicleLocations.remove(vehicleId)
        return binding
    }

    override fun save(tag: CompoundTag, p1: HolderLookup.Provider): CompoundTag {
        val bindings = ListTag()
        for ((vehicle, binding) in bindingsByVehicle) {
            bindings.add(CompoundTag().apply {
                putUUID("Player", binding.playerId)
                putUUID("Vehicle", vehicle)
                binding.monitorId?.let { putUUID("Monitor", it) }
                vehicleLocations[vehicle]?.let { location ->
                    putString("Dimension", location.dimension.toString())
                    putLong("Chunk", location.chunk.toLong())
                }
            })
        }
        tag.put("Bindings", bindings)
        return tag
    }

    companion object {
        private const val ID = "superbwarfare_remote_bindings"

        @JvmStatic
        fun get(server: MinecraftServer): RemoteBindingData =
            server.overworld().dataStorage.computeIfAbsent(
                Factory(::RemoteBindingData, { tag, _ -> load(tag) }, null),
                ID
            )

        private fun load(tag: CompoundTag): RemoteBindingData = RemoteBindingData().apply {
            val bindings = tag.getList("Bindings", Tag.TAG_COMPOUND.toInt())
            for (index in bindings.indices) {
                val binding = bindings.getCompound(index)
                if (!binding.hasUUID("Player") || !binding.hasUUID("Vehicle")) continue
                val player = binding.getUUID("Player")
                val vehicle = binding.getUUID("Vehicle")
                val monitor = if (binding.hasUUID("Monitor")) binding.getUUID("Monitor") else null
                if (vehicle in bindingsByVehicle ||
                    (if (monitor == null) player in legacyVehiclesByPlayer else monitor in vehiclesByMonitor)
                ) continue
                addBinding(vehicle, Binding(player, monitor))
                if (binding.contains("Dimension", Tag.TAG_STRING.toInt()) && binding.contains("Chunk", Tag.TAG_LONG.toInt())) {
                    ResourceLocation.tryParse(binding.getString("Dimension"))?.let { dimension ->
                        vehicleLocations[vehicle] = VehicleLocation(dimension, ChunkPos(binding.getLong("Chunk")))
                    }
                }
            }
        }
    }
}
