package com.atsuishio.superbwarfare.api.targeting

import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity
import com.atsuishio.superbwarfare.entity.vehicle.utils.VehicleVecUtils.getXRotFromVector
import com.atsuishio.superbwarfare.physics.VehiclePhysics
import com.atsuishio.superbwarfare.tools.SeekTool
import net.minecraft.core.BlockPos
import net.minecraft.server.level.ServerLevel
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.entity.player.Player
import net.minecraft.world.level.ClipContext
import net.minecraft.world.phys.shapes.CollisionContext
import net.minecraft.world.phys.HitResult
import net.minecraft.world.phys.Vec3
import org.jetbrains.annotations.ApiStatus
import kotlin.math.ceil
import kotlin.math.min

@ApiStatus.AvailableSince("0.8.10")
class CandidateMeasurements(
    val tower: VehicleEntity,
    val candidate: Entity,
    val level: ServerLevel,
    val origin: Vec3,
) {
    val targetCenter: Vec3 get() = this.candidate.boundingBox.center

    val owner: LivingEntity? get() = this.tower.automation?.owner

    val ownerPlayer: Player? get() = this.tower.automation?.owner as? Player

    val distanceSqr: Double = this.candidate.distanceToSqr(this.tower)

    val distance: Double get() = kotlin.math.sqrt(this.distanceSqr)

    private var heightResolved = false
    private var heightValue: Double? = null

    private var obstructedResolved = false
    private var obstructedValue: Boolean? = null

    private var pitchResolved = false
    private var pitchValue: Double? = null

    private var forwardAngleResolved = false
    private var forwardAngleValue: Double? = null

    private val healthValue: Double? by lazy { readHealth(this.candidate) }

    private val maxHealthValue: Double? by lazy { readMaxHealth(this.candidate) }

    fun heightAboveGround(): Double? {
        if (this.heightResolved) return this.heightValue
        this.heightResolved = true
        val box = this.candidate.boundingBox
        val start = Vec3((box.minX + box.maxX) * 0.5, box.minY, (box.minZ + box.maxZ) * 0.5)
        val bottom = this.level.minBuildHeight.toDouble()
        val end = Vec3(start.x, kotlin.math.max(bottom, start.y - MAX_HEIGHT_SCAN), start.z)
        if (end.y >= start.y) {
            this.heightValue = null
            return null
        }
        if (!this.level.isLoaded(BlockPos.containing(start)) || !this.level.isLoaded(BlockPos.containing(end))) {
            this.heightValue = null
            return null
        }
        val hit = this.level.clip(
            ClipContext(start, end, ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, CollisionContext.empty())
        )
        this.heightValue = if (hit.type == HitResult.Type.BLOCK) start.y - hit.location.y else null
        return this.heightValue
    }

    fun obstructed(): Boolean? {
        if (this.obstructedResolved) return this.obstructedValue
        this.obstructedResolved = true
        val target = this.targetCenter
        if (!rayLoaded(this.origin, target)) {
            this.obstructedValue = null
            return null
        }
        val hit = this.level.clip(
            ClipContext(this.origin, target, ClipContext.Block.COLLIDER, ClipContext.Fluid.ANY, this.tower)
        )
        this.obstructedValue = hit.type == HitResult.Type.BLOCK
        return this.obstructedValue
    }

    fun pitch(): Double? {
        if (this.pitchResolved) return this.pitchValue
        this.pitchResolved = true
        val direction = this.origin.vectorTo(this.targetCenter)
        this.pitchValue = if (direction.lengthSqr() < MIN_DIRECTION_SQR) null
        else getXRotFromVector(direction.normalize())
        return this.pitchValue
    }

    fun forwardAngle(): Double? {
        if (this.forwardAngleResolved) return this.forwardAngleValue
        this.forwardAngleResolved = true
        val forward = Vec3.directionFromRotation(0f, this.tower.yRot).multiply(1.0, 0.0, 1.0)
        this.forwardAngleValue = if (forward.lengthSqr() < MIN_DIRECTION_SQR) null
        else SeekTool.calculateAngle(this.origin, forward, this.candidate)
        return this.forwardAngleValue
    }

    fun speed(): Double? = finiteSpeed(VehiclePhysics.worldVelocityMps(this.candidate).length())

    fun horizontalSpeed(): Double? = finiteSpeed(VehiclePhysics.worldVelocityMps(this.candidate).horizontalDistance())

    fun verticalSpeed(): Double? = finiteSpeed(VehiclePhysics.worldVelocityMps(this.candidate).y)

    fun health(): Double? = this.healthValue

    fun healthPercent(): Double? {
        val health = this.healthValue ?: return null
        val maxHealth = this.maxHealthValue ?: return null
        if (maxHealth <= 0.0) return null
        return 100.0 * (health / maxHealth).coerceIn(0.0, 1.0)
    }

    fun mass(): Double? {
        val vehicle = this.candidate as? VehicleEntity ?: return null
        val mass = vehicle.mass.toDouble()
        return if (mass.isFinite() && mass > 0.0) mass else null
    }

    fun visible(): Boolean? {
        val viewer = this.ownerPlayer ?: return null
        return !this.candidate.isInvisibleTo(viewer)
    }

    private fun rayLoaded(from: Vec3, to: Vec3): Boolean {
        val delta = to.subtract(from)
        val length = delta.length()
        if (length < MIN_DIRECTION_SQR) return true
        val step = delta.scale(1.0 / length)
        val samples = ceil(length / CHUNK_SAMPLE_STEP).toInt()
        for (index in 0..samples) {
            val offset = min(length, index * CHUNK_SAMPLE_STEP)
            if (!this.level.isLoaded(BlockPos.containing(from.add(step.scale(offset))))) return false
        }
        return true
    }

    private fun finiteSpeed(value: Double): Double? = if (value.isFinite()) value else null

    companion object {
        const val MAX_HEIGHT_SCAN: Double = 256.0
        const val CHUNK_SAMPLE_STEP: Double = 8.0

        private const val MIN_DIRECTION_SQR: Double = 1.0e-8

        @JvmStatic
        fun readHealth(entity: Entity): Double? {
            val health = when (entity) {
                is LivingEntity -> entity.health.toDouble()
                is VehicleEntity -> entity.health.toDouble()
                else -> return null
            }
            return if (health.isFinite() && health >= 0.0) health else null
        }

        @JvmStatic
        fun readMaxHealth(entity: Entity): Double? {
            val maxHealth = when (entity) {
                is LivingEntity -> entity.maxHealth.toDouble()
                is VehicleEntity -> entity.getMaxHealth().toDouble()
                else -> return null
            }
            return if (maxHealth.isFinite() && maxHealth > 0.0) maxHealth else null
        }

        @JvmStatic
        fun readHealthPercent(entity: Entity): Double? {
            val health = readHealth(entity) ?: return null
            val maxHealth = readMaxHealth(entity) ?: return null
            return 100.0 * (health / maxHealth).coerceIn(0.0, 1.0)
        }
    }
}
