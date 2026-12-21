package com.atsuishio.superbwarfare.physics

import com.atsuishio.superbwarfare.Mod
import com.atsuishio.superbwarfare.data.gun.GunData
import com.atsuishio.superbwarfare.data.gun.GunProp
import com.atsuishio.superbwarfare.entity.vehicle.TurretWreckEntity
import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity
import com.atsuishio.superbwarfare.network.message.receive.VehiclePhysicsStateMessage
import com.atsuishio.superbwarfare.physics.tracked.TrackedDriveCommand
import net.minecraft.network.chat.Component
import net.minecraft.util.Mth
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.player.Player
import net.minecraft.world.level.Level
import net.minecraft.world.phys.Vec3
import org.joml.Quaternionf
import java.util.concurrent.ConcurrentHashMap

/**
 * M0 entry point of the Spark Core 2.x vehicle physics migration.
 *
 * The old SBW multibody runtime has been removed from this source set. None of
 * the 43 built-in vehicles, addon-registered models, turret wrecks or wreckage
 * shells has a migrated native body yet, so this object deliberately reports
 * "not managed" and wakes no native engine. It must not silently fall back to
 * vanilla movement or to the removed 1.4.8 multibody implementation.
 *
 * MIGRATION-TODO(CORE-02): replace the unavailable attachment below with the
 * new native root-rigid-body owner when B1 lights its first real fixed turret.
 * MIGRATION-TODO(CORE-04/CORE-05/CORE-07): step hooks, impulses and snapshot
 * presentation resume only after a native body exists.
 */
object VehiclePhysics {
    /** Stable M0 reason used by logs, diagnostics and the migration ledger. */
    const val UNAVAILABLE_REASON: String =
        "MIGRATION-TODO(CORE-02): vehicle physics has not been migrated to Spark Core 2.0.0"

    private val reportedTypes = ConcurrentHashMap.newKeySet<String>()

    /**
     * Attaches or reuses the native body for [entity].
     *
     * M0 returns `null` for every vehicle-like entity: this is the single
     * explicit unsupported gate, not a degraded physics implementation. The
     * caller must remove/undo the entity instead of running old movement or
     * submitting it through the removed multibody path.
     */
    internal fun begin(entity: Entity): VehicleBody? {
        if (entity !is VehicleEntity && entity !is TurretWreckEntity) return null
        reportUnavailable(entity)
        return null
    }

    /**
     * Handles an entity that reached the world without passing the item spawn
     * check (for example `/summon` or a vehicle-loaded old save). M0 logs one
     * clear warning per entity type and removes the unsupported entity.
     */
    private fun reportUnavailable(entity: Entity) {
        val server = !entity.level().isClientSide
        if (server) {
            val id = entity.type.descriptionId
            if (reportedTypes.add(id)) {
                Mod.LOGGER.warn(
                    "[SBW physics M0] {} is unavailable: {}. The entity is discarded; legacy 1.4.8 physics and vanilla driving fallback are disabled.",
                    id,
                    UNAVAILABLE_REASON,
                )
            }
            entity.level().players().asSequence()
                .filter { it.distanceToSqr(entity) <= 64.0 * 64.0 }
                .forEach { player ->
                    player.displayClientMessage(
                        Component.translatable("message.superbwarfare.vehicle_physics_unavailable"),
                        true,
                    )
                }
        }
        if (!entity.isRemoved) entity.discard()
    }

    /** True while an entity may still reach a real native assembly. M0: never. */
    fun supportsPhysics(entity: Entity): Boolean = false

    /**
     * M0 build-level availability. False means no vehicle type has a migrated
     * native runtime yet; callers must refuse instead of using legacy motion.
     */
    fun isAvailable(): Boolean = false

    /** Action-bar feedback shared by early spawn gates. No-op on the client. */
    fun notifyUnavailable(player: Player?) {
        if (player == null || player.level().isClientSide) return
        player.displayClientMessage(
            Component.translatable("message.superbwarfare.vehicle_physics_unavailable"),
            true,
        )
    }

    /** True only while a migrated native body owns this entity. M0: never. */
    fun isManaged(entity: Entity): Boolean = false

    /** True only after a migrated native body is ready in its physics level. M0: never. */
    fun hasBody(entity: Entity): Boolean = false

    internal fun isCapturing(entity: Entity): Boolean = false

    fun isWriting(entity: Entity): Boolean = false

    /** No live contact/state source exists until a native body is attached. */
    fun currentVelocity(entity: Entity): Vec3? = null

    fun currentAngularVelocity(entity: Entity): Vec3? = null

    fun currentRotation(entity: Entity): Quaternionf? = null

    fun isGrounded(entity: Entity): Boolean = false

    fun hasGroundDrive(entity: VehicleEntity): Boolean = false

    internal fun handlesAirImpacts(entity: Entity): Boolean = false

    internal fun publishHullObbs(entity: VehicleEntity) = Unit

    /** No migrated turret/barrel/recoil chain exists in M0. */
    fun articulationState(entity: Entity, partialTick: Float = 1f): ArticulationRenderState? = null

    fun solvedArticulationState(entity: Entity, partialTick: Float = 1f): ArticulationRenderState? = null

    /** Physical recoil routing is unavailable until the native barrel chain exists in B2. */
    fun drivesRecoilSlide(gunData: GunData, vehicle: VehicleEntity? = null): Boolean = false

    fun hasPhysicalBarrelRecoil(entity: Entity): Boolean = false

    /** No native render timeline is published in M0; callers use their vanilla entity interpolation. */
    internal fun renderSnapshot(entity: Entity, partialTick: Float = 1f): VehicleSnapshot? = null

    fun renderState(entity: Entity): VehiclePhysicsRenderState = VehiclePhysicsRenderState()

    @JvmStatic
    fun interpolatedWorldPosition(entity: Entity, partialTick: Float): Vec3 {
        val t = partialTick.toDouble()
        return Vec3(
            Mth.lerp(t, entity.xo, entity.x),
            Mth.lerp(t, entity.yo, entity.y),
            Mth.lerp(t, entity.zo, entity.z),
        )
    }

    internal fun presentedTickStartRigid(entity: Entity): RigidState? = null

    internal fun managesAirRender(entity: Entity): Boolean = false

    internal fun enqueueInboundSnapshot(message: VehiclePhysicsStateMessage) = Unit

    internal fun drainInboundSnapshots() = Unit

    @JvmStatic
    fun shouldSuppressVanillaTeleport(entity: Entity, x: Double, y: Double, z: Double): Boolean = false

    internal fun advancePresentation(level: Level, allowStarvePenalty: Boolean = true) = Unit

    internal fun observeDraw(entity: Entity, snapshot: VehicleSnapshot) = Unit

    fun displayKmh(entity: Entity): Double = Double.NaN

    fun speedBlocksPerTick(entity: Entity): Double = Double.NaN

    fun localInput(
        vehicle: VehicleEntity,
        keys: Short,
        sampledNanos: Long = System.nanoTime(),
        aircraft: com.atsuishio.superbwarfare.network.message.send.AircraftAxes? = null,
    ): Long = 0L

    fun serverInput(
        vehicle: VehicleEntity,
        keys: Short,
        sequence: Long,
        player: Player,
        sampledNanos: Long = 0,
        receivedNanos: Long = 0,
        aircraft: com.atsuishio.superbwarfare.network.message.send.AircraftAxes? = null,
    ) = Unit

    fun serverMouseInput(vehicle: VehicleEntity, speedX: Double, speedY: Double, player: Player) = Unit

    fun syncAim(vehicle: VehicleEntity) = Unit

    fun turretRateLimitDegPerTick(vehicle: VehicleEntity): Pair<Float, Float>? = null

    /** No tracked runtime publishes commands in M0. */
    fun driveCommand(entity: Entity): TrackedDriveCommand? = null

    internal fun accept(
        entity: Entity,
        value: RigidState,
        render: VehiclePhysicsRenderState? = null,
        timing: VehicleInputTiming? = null,
        receivedNanos: Long = 0,
        worldEpoch: Long = 0L,
        bodyGeneration: Long = 0L,
        physicsUpdate: Long = 0L,
        simulationSeconds: Double = Double.NaN,
        snapshotSequence: Long = 0L,
    ) = Unit

    fun control(vehicle: VehicleEntity, action: () -> Unit) = Unit

    fun velocityChanged(entity: Entity, old: Vec3, value: Vec3): Boolean = false

    fun impulse(entity: Entity, impulse: Vec3, position: Vec3? = null) = Unit

    fun fireRecoil(
        entity: Entity,
        gunData: GunData,
        shootVec: Vec3,
        position: Vec3,
        projectileAmount: Int = gunData.get(GunProp.PROJECTILE_AMOUNT),
    ): Boolean = false

    fun angularImpulse(entity: Entity, deltaAngularVelocity: Vec3) = Unit

    fun explosion(entity: Entity, center: Vec3, strength: Double) = Unit

    fun applyExternalRecoil(
        entity: Entity,
        direction: Vec3,
        force: Double,
        muzzleWorldPos: Vec3? = null,
        strokeBarrelSlide: Boolean = false,
    ) = Unit

    /** M0 does not persist or restore native objects; the entity NBT path remains owned by VehicleEntity. */
    fun save(entity: Entity, tag: net.minecraft.nbt.CompoundTag) = Unit

    fun load(entity: Entity, tag: net.minecraft.nbt.CompoundTag) = Unit

    // MIGRATION-TODO(CORE-02/CORE-08): close ownership, level shutdown and reload cleanup return with native bodies.
    fun closeVehicles(level: Level): java.util.concurrent.CompletableFuture<Void> =
        java.util.concurrent.CompletableFuture.completedFuture(null)

    internal fun closeVehiclesNow(level: Level) = Unit

    fun diagnostic(entity: Entity): VehiclePhysicsDiagnostic? = null

    fun observeStability(entity: Entity, steps: Int) = Unit

    fun stabilityObservation(entity: Entity): VehicleStabilityObservation? = null
}
