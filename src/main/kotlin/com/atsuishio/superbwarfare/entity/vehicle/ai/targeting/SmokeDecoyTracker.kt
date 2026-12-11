package com.atsuishio.superbwarfare.entity.vehicle.ai.targeting

import com.atsuishio.superbwarfare.entity.projectile.SmokeDecoyEntity
import net.minecraft.server.level.ServerLevel
import net.minecraft.world.entity.Entity
import net.minecraft.world.level.Level
import net.minecraftforge.event.entity.EntityJoinLevelEvent
import net.minecraftforge.event.entity.EntityLeaveLevelEvent
import net.minecraftforge.event.level.LevelEvent
import net.minecraftforge.eventbus.api.SubscribeEvent
import net.minecraftforge.fml.common.Mod
import java.util.*

@Mod.EventBusSubscriber(bus = Mod.EventBusSubscriber.Bus.FORGE)
object SmokeDecoyTracker {
    private val decoys = WeakHashMap<ServerLevel, MutableSet<SmokeDecoyEntity>>()

    @JvmStatic
    fun isInSmoke(target: Entity): Boolean {
        if (target is SmokeDecoyEntity) return false
        val level = target.level() as? ServerLevel ?: return false
        val tracked = this.decoys[level] ?: return false
        if (tracked.isEmpty()) return false
        val box = target.boundingBox.inflate(SMOKE_RADIUS)
        for (decoy in tracked) {
            if (decoy == target || decoy.isRemoved || decoy.removalReason != null) continue
            if (decoy.boundingBox.intersects(box)) return true
        }
        return false
    }

    @JvmStatic
    fun track(level: Level, entity: Entity) {
        if (level !is ServerLevel || entity !is SmokeDecoyEntity) return
        this.decoys.getOrPut(level) { LinkedHashSet() }.add(entity)
    }

    @JvmStatic
    fun untrack(level: Level, entity: Entity) {
        if (level !is ServerLevel || entity !is SmokeDecoyEntity) return
        val tracked = this.decoys[level] ?: return
        tracked.remove(entity)
        if (tracked.isEmpty()) this.decoys.remove(level)
    }

    @JvmStatic
    fun clear(level: Level) {
        if (level is ServerLevel) this.decoys.remove(level)
    }

    @JvmStatic
    fun trackedCount(level: ServerLevel): Int = this.decoys[level]?.size ?: 0

    @SubscribeEvent
    fun onEntityJoin(event: EntityJoinLevelEvent) {
        track(event.level, event.entity)
    }

    @SubscribeEvent
    fun onEntityLeave(event: EntityLeaveLevelEvent) {
        untrack(event.level, event.entity)
    }

    @SubscribeEvent
    fun onLevelUnload(event: LevelEvent.Unload) {
        (event.level as? Level)?.let { clear(it) }
    }

    private const val SMOKE_RADIUS = 8.0
}
