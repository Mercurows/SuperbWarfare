package com.atsuishio.superbwarfare.entity.vehicle.ai.targeting

import com.atsuishio.superbwarfare.api.targeting.CandidateMeasurements
import com.atsuishio.superbwarfare.data.vehicle.subdata.SeekInfo
import com.atsuishio.superbwarfare.entity.living.TargetEntity
import com.atsuishio.superbwarfare.entity.projectile.SmallCannonShellEntity
import com.atsuishio.superbwarfare.entity.vehicle.ai.TowerAI
import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity
import com.atsuishio.superbwarfare.entity.vehicle.utils.VehicleVecUtils.getSubmergedHeight
import com.atsuishio.superbwarfare.tools.EntityFindUtil
import com.atsuishio.superbwarfare.tools.SeekTool
import net.minecraft.server.level.ServerLevel
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.entity.OwnableEntity
import net.minecraft.world.entity.TraceableEntity
import net.minecraft.world.entity.player.Player
import net.minecraft.world.entity.projectile.Projectile
import net.minecraft.world.level.Level
import net.minecraft.world.phys.Vec3
import net.minecraftforge.event.level.LevelEvent
import net.minecraftforge.eventbus.api.SubscribeEvent
import net.minecraftforge.fml.common.Mod
import java.util.*
import kotlin.math.sqrt

object TargetAdmission {
    @JvmStatic
    fun admit(
        tower: VehicleEntity,
        target: Entity,
        origin: Vec3,
        seekInfo: SeekInfo,
        minTargetSize: Double,
        arc: TurretArc,
    ): Boolean {
        if (!passesIdentity(tower, target)) return false
        if (!passesRange(tower, target, seekInfo)) return false
        if (target.boundingBox.size < minTargetSize) return false
        if (target is Projectile && !isThreatProjectile(tower, target)) return false
        if (!arc.contains(origin.vectorTo(target.boundingBox.center))) return false
        if (getSubmergedHeight(target) > target.bbHeight) return false
        if (SmokeDecoyTracker.isInSmoke(target)) return false
        return true
    }

    @JvmStatic
    fun passesIdentity(tower: VehicleEntity, target: Entity): Boolean {
        if (target === tower) return false
        if (target.removalReason != null || target.isRemoved) return false
        if (!target.isAlive) return false
        if (target is TargetEntity) return false
        if (target is LivingEntity && target.health <= 0f) return false
        if (target is VehicleEntity && target.isWreck) return false
        if (target is Player && (target.isCreative || target.isSpectator)) return false
        if (SeekTool.IS_INVULNERABLE.test(target)) return false
        if (SeekTool.IN_BLACKLIST.test(target)) return false
        val owner = tower.automation?.owner
        if (owner != null) {
            if (target === owner) return false
            if (target is VehicleEntity && target.automation?.ownerUUID == owner.uuid) return false
            if (target is OwnableEntity && target.owner === owner) return false
            if (target is TraceableEntity && target.owner === owner) return false
        }
        for (passenger in tower.passengers) {
            if (passenger === target) return false
        }
        return true
    }

    @JvmStatic
    fun passesRange(tower: VehicleEntity, target: Entity, seekInfo: SeekInfo): Boolean {
        val distanceSqr = target.distanceToSqr(tower)
        if (distanceSqr <= seekInfo.minSeekRange * seekInfo.minSeekRange) return false
        return distanceSqr <= seekInfo.maxSeekRange * seekInfo.maxSeekRange
    }

    @JvmStatic
    fun isThreatProjectile(tower: VehicleEntity, projectile: Projectile): Boolean {
        if (projectile.onGround()) return false
        if (projectile.deltaMovement.lengthSqr() < MIN_PROJECTILE_SPEED_SQR) return false
        if (projectile.owner === tower.automation?.owner) return false
        if (projectile is SmallCannonShellEntity) return false
        val config = TowerAI.threatConfig
        if (projectile.bbWidth < PROJECTILE_MIN_SIZE && projectile.bbHeight < PROJECTILE_MIN_SIZE) {
            return false
        }
        if (!TowerAI.TeamResolver.isHostileProjectile(tower, projectile)) return false
        return TowerAI.TargetValidator.isOnCollisionCourse(tower, projectile, config.projectileInterceptDistance)
    }

    private const val MIN_PROJECTILE_SPEED_SQR = 1.0e-4

    private const val PROJECTILE_MIN_SIZE = 0.25f
}

class RankedCandidate(
    val entity: Entity,
    val priority: TargetingPriority,
    val primary: Double,
    val distanceSqr: Double,
    val distance: Double,
    val health: Double?,
    val healthPercent: Double?,
) {
    val hasMetric: Boolean
        get() = when {
            !this.priority.usesHealth -> true
            this.priority.usesPercent -> this.healthPercent != null
            else -> this.health != null
        }
}

class TargetSelection(
    val target: Entity,
    val ranked: RankedCandidate,
    val switched: Boolean,
)

object TargetSelector {
    @JvmStatic
    fun rank(tower: VehicleEntity, entity: Entity, priority: TargetingPriority, maxRange: Double): RankedCandidate {
        val distanceSqr = entity.distanceToSqr(tower)
        val distance = sqrt(distanceSqr)
        val health = CandidateMeasurements.readHealth(entity)
        val healthPercent = CandidateMeasurements.readHealthPercent(entity)
        val primary = when (priority) {
            TargetingPriority.NEAREST, TargetingPriority.FARTHEST -> distanceSqr
            TargetingPriority.LOWEST_HEALTH, TargetingPriority.HIGHEST_HEALTH -> health ?: Double.NaN
            TargetingPriority.LOWEST_HEALTH_PERCENT, TargetingPriority.HIGHEST_HEALTH_PERCENT ->
                healthPercent ?: Double.NaN

            TargetingPriority.LEGACY_THREAT -> TowerAI.TargetPrioritizer.evaluateThreat(tower, entity, maxRange)
        }
        return RankedCandidate(entity, priority, primary, distanceSqr, distance, health, healthPercent)
    }

    @JvmStatic
    fun selectBest(
        tower: VehicleEntity,
        priority: TargetingPriority,
        candidates: Iterable<Entity>,
        current: Entity?,
        maxRange: Double,
    ): TargetSelection? {
        val minThreat = TowerAI.threatConfig.minThreatScore
        var best: RankedCandidate? = null
        var currentRanked: RankedCandidate? = null
        for (entity in candidates) {
            val ranked = rank(tower, entity, priority, maxRange)
            if (priority == TargetingPriority.LEGACY_THREAT && ranked.primary < minThreat) continue
            if (entity === current) currentRanked = ranked
            val previous = best
            if (previous == null || isBetter(ranked, previous)) best = ranked
        }
        val candidate = best ?: return null
        if (current == null || current === candidate.entity) {
            return TargetSelection(candidate.entity, candidate, current !== candidate.entity)
        }
        val currentRank = currentRanked ?: return TargetSelection(candidate.entity, candidate, true)
        if (!shouldSwitch(tower, priority, currentRank, candidate)) {
            return TargetSelection(current, currentRank, false)
        }
        return TargetSelection(candidate.entity, candidate, true)
    }

    @JvmStatic
    fun isBetter(candidate: RankedCandidate, incumbent: RankedCandidate): Boolean {
        if (candidate.hasMetric != incumbent.hasMetric) return candidate.hasMetric
        if (!candidate.hasMetric) return tieBreak(candidate, incumbent)
        if (candidate.primary != incumbent.primary) {
            return if (candidate.priority.lowerIsBetter) candidate.primary < incumbent.primary
            else candidate.primary > incumbent.primary
        }
        return tieBreak(candidate, incumbent)
    }

    @JvmStatic
    fun shouldSwitch(
        tower: VehicleEntity,
        priority: TargetingPriority,
        current: RankedCandidate,
        candidate: RankedCandidate,
    ): Boolean {
        if (candidate.entity === current.entity) return false
        if (candidate.hasMetric != current.hasMetric) return candidate.hasMetric
        if (!candidate.hasMetric) return current.distance - candidate.distance >= SWITCH_MARGIN
        if (candidate.primary == current.primary) return false
        return when (priority) {
            TargetingPriority.NEAREST -> current.distance - candidate.distance >= SWITCH_MARGIN
            TargetingPriority.FARTHEST -> candidate.distance - current.distance >= SWITCH_MARGIN
            TargetingPriority.LOWEST_HEALTH -> current.primary - candidate.primary >= HEALTH_SWITCH_MARGIN
            TargetingPriority.HIGHEST_HEALTH -> candidate.primary - current.primary >= HEALTH_SWITCH_MARGIN
            TargetingPriority.LOWEST_HEALTH_PERCENT ->
                current.primary - candidate.primary >= HEALTH_SWITCH_MARGIN

            TargetingPriority.HIGHEST_HEALTH_PERCENT ->
                candidate.primary - current.primary >= HEALTH_SWITCH_MARGIN

            TargetingPriority.LEGACY_THREAT ->
                candidate.primary > current.primary + TowerAI.threatConfig.targetSwitchHysteresis
        }
    }

    private fun tieBreak(candidate: RankedCandidate, incumbent: RankedCandidate): Boolean {
        if (candidate.priority.usesHealth) {
            if (candidate.distance != incumbent.distance) return candidate.distance < incumbent.distance
        }
        return candidate.entity.stringUUID < incumbent.entity.stringUUID
    }

    private const val SWITCH_MARGIN = 1.0

    private const val HEALTH_SWITCH_MARGIN = 1.0
}

@Mod.EventBusSubscriber(bus = Mod.EventBusSubscriber.Bus.FORGE)
object EntitySnapshotCache {
    private class Snapshot(val tick: Int, val entities: List<Entity>)

    private val snapshots = WeakHashMap<ServerLevel, Snapshot>()

    @JvmStatic
    fun entities(level: ServerLevel, tick: Int): List<Entity> {
        val cached = this.snapshots[level]
        if (cached != null && cached.tick == tick) return cached.entities
        val getter = EntityFindUtil.getEntities(level) ?: return emptyList()
        val entities = ArrayList<Entity>()
        for (entity in getter.all) {
            entities.add(entity)
        }
        this.snapshots[level] = Snapshot(tick, entities)
        return entities
    }

    @JvmStatic
    fun clear(level: Level) {
        if (level is ServerLevel) this.snapshots.remove(level)
    }

    @JvmStatic
    fun isUsable(level: ServerLevel, entity: Entity): Boolean =
        entity.level() === level && !entity.isRemoved && entity.removalReason == null && entity.isAlive

    @SubscribeEvent
    fun onLevelUnload(event: LevelEvent.Unload) {
        (event.level as? Level)?.let { clear(it) }
    }
}
