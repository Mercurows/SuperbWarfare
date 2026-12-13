package com.atsuishio.superbwarfare.entity.vehicle.ai

import com.atsuishio.superbwarfare.api.targeting.CandidateMeasurements
import com.atsuishio.superbwarfare.api.targeting.TargetConditionContext
import com.atsuishio.superbwarfare.data.vehicle.subdata.SeekInfo
import com.atsuishio.superbwarfare.entity.vehicle.ai.targeting.EntitySnapshotCache
import com.atsuishio.superbwarfare.entity.vehicle.ai.targeting.SmokeDecoyTracker
import com.atsuishio.superbwarfare.entity.vehicle.ai.targeting.TargetAdmission
import com.atsuishio.superbwarfare.entity.vehicle.ai.targeting.TargetSelector
import com.atsuishio.superbwarfare.entity.vehicle.ai.targeting.TurretArc
import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity
import com.atsuishio.superbwarfare.entity.vehicle.utils.VehicleVecUtils.getSubmergedHeight
import com.atsuishio.superbwarfare.tools.EntityFindUtil
import com.atsuishio.superbwarfare.tools.SeekTool
import com.atsuishio.superbwarfare.world.saveddata.TDMSavedData
import net.minecraft.server.level.ServerLevel
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.entity.TraceableEntity
import net.minecraft.world.entity.monster.Enemy
import net.minecraft.world.entity.player.Player
import net.minecraft.world.entity.projectile.Projectile
import net.minecraft.world.level.ClipContext
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.HitResult
import net.minecraft.world.phys.Vec3
import com.atsuishio.superbwarfare.entity.vehicle.utils.VehicleVecUtils.getXRotFromVector
import kotlin.math.max

class TowerAI(private val tower: VehicleEntity, private val turretId: String) {
    data class ThreatConfig(
        val distanceWeight: Double = 3.0,
        val typeWeight: Double = 1.0,
        val healthWeight: Double = 0.5,
        val projectileThreatBonus: Double = 50.0,
        val projectileSpeedMultiplier: Double = 5.0,
        val recentAttackerBonus: Double = 30.0,
        val projectileInterceptDistance: Double = 3.0,
        val targetSwitchHysteresis: Double = 15.0,
        val minThreatScore: Double = 0.0,
    )

    object TeamResolver {
        @JvmStatic
        fun isHostile(tower: VehicleEntity, target: Entity): Boolean {
            if (target is Projectile) return false

            val owner = tower.automation?.owner ?: return false

            if (target.team == null && target !is Enemy) return false

            if (target is Enemy && target is LivingEntity && target.health > 0) return true

            if (TDMSavedData.enabledTDM(target)) return true

            for (passenger in target.passengers) {
                if (TDMSavedData.enabledTDM(passenger)) return true
            }

            if (SeekTool.IS_FRIENDLY.test(owner, target)) return false
            if (SeekTool.IS_FRIENDLY.test(tower, target)) return false

            return !target.isAlliedTo(owner)
        }

        @JvmStatic
        fun isHostileProjectile(tower: VehicleEntity, projectile: Projectile): Boolean {
            val owner = tower.automation?.owner ?: return false

            val projectileOwner = (projectile as? TraceableEntity)?.owner ?: return false

            if (projectileOwner === owner) return false

            if (projectileOwner.team != null && TDMSavedData.enabledTDM(projectileOwner)) return true

            return !projectileOwner.isAlliedTo(owner)
        }

        @JvmStatic
        fun isFriendly(tower: VehicleEntity, target: Entity): Boolean {
            val owner = tower.automation?.owner ?: return false

            if (TDMSavedData.enabledTDM(target)) return false

            return SeekTool.IS_FRIENDLY.test(owner, target) || SeekTool.IS_FRIENDLY.test(tower, target)
        }
    }

    object TargetValidator {
        @JvmStatic
        fun isValidTarget(
            tower: VehicleEntity,
            target: Entity,
            pos: Vec3,
            minAngle: Double,
            maxAngle: Double,
            minRange: Double,
            maxRange: Double,
        ): Boolean {
            if (target === tower) return false
            if (!TargetAdmission.passesIdentity(tower, target)) return false

            val distSqr = target.distanceToSqr(tower)
            if (distSqr <= minRange * minRange) return false
            if (distSqr > maxRange * maxRange) return false

            if (!TowerAI.canAim(pos, target, minAngle, maxAngle)) return false
            if (getSubmergedHeight(target) > target.bbHeight) return false
            if (SmokeDecoyTracker.isInSmoke(target)) return false

            if (target is Projectile) {
                return isValidProjectileTarget(tower, target, pos)
            }

            if (!checkLineOfSight(tower, target, pos)) return false

            return TeamResolver.isHostile(tower, target)
        }

        @JvmStatic
        fun isValidProjectileTarget(tower: VehicleEntity, projectile: Projectile, pos: Vec3): Boolean {
            if (projectile.onGround()) return false
            if (projectile.deltaMovement.lengthSqr() < 0.0001) return false
            if (projectile.owner === tower.automation?.owner) return false

            if (projectile is com.atsuishio.superbwarfare.entity.projectile.SmallCannonShellEntity) return false

            val towerConfig = TowerAI.threatConfig
            if (projectile.bbWidth < 0.25 && projectile.bbHeight < 0.25) return false

            if (!TeamResolver.isHostileProjectile(tower, projectile)) return false
            if (!checkLineOfSight(tower, projectile, pos)) return false

            return isOnCollisionCourse(tower, projectile, towerConfig.projectileInterceptDistance)
        }

        @JvmStatic
        fun isOnCollisionCourse(tower: VehicleEntity, projectile: Projectile, threshold: Double): Boolean {
            val projPos = projectile.position()
            val velocity = projectile.deltaMovement
            val speed = velocity.length()

            if (speed < 0.01) return false

            val direction = velocity.normalize()
            val towerCenter = tower.boundingBox.center

            val toTower = towerCenter.subtract(projPos)

            val dotProduct = toTower.normalize().dot(direction)
            if (dotProduct < -0.3) return false

            val closestDist = rayToAABBDistance(projPos, direction, tower.boundingBox.inflate(threshold))

            return closestDist <= threshold
        }

        private fun rayToAABBDistance(rayOrigin: Vec3, rayDir: Vec3, aabb: AABB): Double {
            val center = aabb.center
            val toCenter = center.subtract(rayOrigin)

            val t = toCenter.dot(rayDir)
            val closestOnRay = if (t <= 0) {
                rayOrigin
            } else {
                rayOrigin.add(rayDir.scale(t))
            }

            val clamped = Vec3(
                closestOnRay.x.coerceIn(aabb.minX, aabb.maxX),
                closestOnRay.y.coerceIn(aabb.minY, aabb.maxY),
                closestOnRay.z.coerceIn(aabb.minZ, aabb.maxZ),
            )

            return clamped.distanceTo(closestOnRay)
        }

        @JvmStatic
        fun checkLineOfSight(tower: VehicleEntity, target: Entity, pos: Vec3): Boolean {
            return tower.level().clip(
                ClipContext(
                    pos, target.boundingBox.center,
                    ClipContext.Block.COLLIDER, ClipContext.Fluid.ANY, tower
                )
            ).type != HitResult.Type.BLOCK
        }
    }

    object TargetPrioritizer {
        @JvmStatic
        fun evaluateThreat(tower: VehicleEntity, target: Entity, maxRange: Double = MAX_FALLBACK_RANGE): Double {
            val config = TowerAI.threatConfig

            val distance = target.distanceTo(tower)

            val distanceScore = max(0.0, 1.0 - distance / maxRange) * 100.0 * config.distanceWeight
            val typeScore = getEntityTypeScore(target) * config.typeWeight
            val healthScore = if (target is LivingEntity) {
                val healthPercent = target.health / target.maxHealth
                (1.0 - healthPercent) * 100.0 * config.healthWeight
            } else {
                0.0
            }

            var projectileBonus = 0.0
            if (target is Projectile) {
                if (TargetValidator.isOnCollisionCourse(tower, target, config.projectileInterceptDistance)) {
                    projectileBonus += config.projectileThreatBonus
                }
                projectileBonus += target.deltaMovement.length() * config.projectileSpeedMultiplier
            }

            var attackerBonus = 0.0
            val lastAttacker = EntityFindUtil.findEntity(tower.level(), tower.lastAttackerUUID)
            if (lastAttacker != null && target == lastAttacker) {
                attackerBonus = config.recentAttackerBonus
            }

            return distanceScore + typeScore + healthScore + projectileBonus + attackerBonus
        }

        private fun getEntityTypeScore(target: Entity): Double = when (target) {
            is Player -> 100.0
            is VehicleEntity -> 75.0
            is Enemy -> 50.0
            is Projectile -> 30.0
            is LivingEntity -> 25.0
            else -> 10.0
        }

        @JvmStatic
        fun selectBestTarget(tower: VehicleEntity, candidates: List<Entity>): Entity? {
            val config = TowerAI.threatConfig

            return candidates
                .map { target -> target to evaluateThreat(tower, target) }
                .filter { (_, score) -> score >= config.minThreatScore }
                .maxByOrNull { (_, score) -> score }
                ?.first
        }

        @JvmStatic
        fun shouldSwitchTarget(
            tower: VehicleEntity,
            currentTarget: Entity?,
            newTarget: Entity?,
        ): Boolean {
            if (newTarget == null) return false
            if (currentTarget == null) return true
            if (currentTarget == newTarget) return false

            val config = TowerAI.threatConfig

            val currentScore = evaluateThreat(tower, currentTarget)
            val newScore = evaluateThreat(tower, newTarget)

            return newScore > currentScore + config.targetSwitchHysteresis
        }
    }

    inner class TargetTracker {
        var currentTargetUUID: String = ""
            private set
        var changeTargetTimer: Int = 0

        private val phaseSeed: Int = tower.stringUUID.hashCode()

        private var resortRequested = false

        private var lastSeekCheck = Int.MIN_VALUE

        fun currentTarget(): Entity? {
            val uuid = currentTargetUUID
            if (uuid.isEmpty()) return null
            return EntityFindUtil.findEntity(tower.level(), uuid)
        }

        fun requestResort() {
            this.resortRequested = true
        }

        fun hasPendingResort(): Boolean = this.resortRequested

        fun clearResort() {
            this.resortRequested = false
        }

        fun clearTarget() {
            currentTargetUUID = ""
            changeTargetTimer = 0
        }

        fun validateCurrentTarget(origin: Vec3, seekInfo: SeekInfo, minTargetSize: Double): Boolean {
            val target = currentTarget() ?: run {
                if (currentTargetUUID.isNotEmpty()) clearTarget()
                return false
            }
            if (!isStillValid(target, origin, seekInfo, minTargetSize)) {
                clearTarget()
                return false
            }
            return true
        }

        fun isStillValid(target: Entity, origin: Vec3, seekInfo: SeekInfo, minTargetSize: Double): Boolean {
            val level = tower.level() as? ServerLevel ?: return false
            val compiled = tower.automation?.targetingFor(turretId) ?: return false
            val arc = TurretArc.capture(tower, turretId) ?: return false
            if (!TargetAdmission.admit(tower, target, origin, seekInfo, minTargetSize, arc)) return false
            if (!compiled.matchesLists(target)) return false
            val measurements = CandidateMeasurements(tower, target, level, origin)
            val context = TargetConditionContext(tower, target, level, measurements)
            return compiled.matchesRules(context)
        }

        fun acquireTarget(
            origin: Vec3,
            seekInfo: SeekInfo,
            minTargetSize: Double,
            seekIterative: Int,
            forced: Boolean = false,
        ) {
            val level = tower.level() as? ServerLevel ?: return
            val compiled = tower.automation?.targetingFor(turretId) ?: return
            if (!forced && !isSeekTick(seekIterative)) return
            this.lastSeekCheck = tower.tickCount

            val snapshot = EntitySnapshotCache.entities(level, tower.tickCount)
            if (snapshot.isEmpty()) return

            val minRangeSqr = seekInfo.minSeekRange * seekInfo.minSeekRange
            val maxRangeSqr = seekInfo.maxSeekRange * seekInfo.maxSeekRange
            val arc = TurretArc.capture(tower, turretId) ?: return
            val accepted = ArrayList<Entity>(ACCEPTED_INITIAL_CAPACITY)

            for (entity in snapshot) {
                if (entity === tower) continue
                if (!EntitySnapshotCache.isUsable(level, entity)) continue
                val distanceSqr = entity.distanceToSqr(tower)
                if (distanceSqr <= minRangeSqr || distanceSqr > maxRangeSqr) continue
                if (!compiled.matchesLists(entity)) continue
                if (!TargetAdmission.admit(tower, entity, origin, seekInfo, minTargetSize, arc)) continue
                val measurements = CandidateMeasurements(tower, entity, level, origin)
                val context = TargetConditionContext(tower, entity, level, measurements)
                if (!compiled.matchesRules(context)) continue
                accepted.add(entity)
            }

            this.resortRequested = false
            if (accepted.isEmpty()) return

            val current = currentTarget()
            val selection = TargetSelector.selectBest(tower, compiled.priority, accepted, current, seekInfo.maxSeekRange) ?: return
            if (!selection.switched) return

            this.currentTargetUUID = selection.target.stringUUID
            this.changeTargetTimer = 0
            tower.consumeEnergy(seekInfo.seekEnergyCost)
        }

        fun trySetRadarTarget(
            target: Entity,
            origin: Vec3,
            seekInfo: SeekInfo,
            minTargetSize: Double,
        ): Boolean {
            if (!isStillValid(target, origin, seekInfo, minTargetSize)) return false
            this.currentTargetUUID = target.stringUUID
            this.changeTargetTimer = 0
            this.resortRequested = true
            return true
        }

        fun refreshTarget(origin: Vec3, seekInfo: SeekInfo, minTargetSize: Double) {
            this.resortRequested = true
            if (currentTargetUUID.isEmpty()) return
            validateCurrentTarget(origin, seekInfo, minTargetSize)
        }

        fun isSeekTick(seekIterative: Int): Boolean {
            val period = max(1, seekIterative)
            val phase = Math.floorMod(this.phaseSeed, period)
            return Math.floorMod(tower.tickCount + phase, period) == 0
        }

        fun ticksSinceLastSeekCheck(): Int = tower.tickCount - this.lastSeekCheck
    }

    val tracker: TargetTracker = TargetTracker()

    companion object {
        internal val threatConfig = ThreatConfig()

        @JvmStatic
        fun canAim(pos: Vec3, target: Entity, minAngle: Double, maxAngle: Double): Boolean {
            val targetPos = target.boundingBox.center
            val toVec = pos.vectorTo(targetPos).normalize()
            val targetAngle = getXRotFromVector(toVec)
            return minAngle < targetAngle && targetAngle < maxAngle
        }

        private const val ACCEPTED_INITIAL_CAPACITY = 16

        private const val MAX_FALLBACK_RANGE = 64.0
    }
}
