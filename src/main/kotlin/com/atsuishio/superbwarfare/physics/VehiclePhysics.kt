package com.atsuishio.superbwarfare.physics

import cn.solarmoon.spark_core.physics.SparkPhysics
import cn.solarmoon.spark_core.physics.VehicleControlMode
import com.atsuishio.superbwarfare.Mod
import com.atsuishio.superbwarfare.physics.ground.GroundEngine
import com.atsuishio.superbwarfare.physics.ground.GroundContactMotion
import com.atsuishio.superbwarfare.physics.ground.GroundRunningSound
import com.atsuishio.superbwarfare.api.event.VehiclePhysicsEvent
import com.atsuishio.superbwarfare.api.physics.VehiclePhysicsModel
import com.atsuishio.superbwarfare.api.physics.VehiclePhysicsRegistry
import com.atsuishio.superbwarfare.data.vehicle.DefaultVehicleData
import com.atsuishio.superbwarfare.data.vehicle.VehicleData
import com.atsuishio.superbwarfare.data.vehicle.subdata.EngineType
import com.atsuishio.superbwarfare.data.vehicle.subdata.OBBInfo
import com.atsuishio.superbwarfare.data.vehicle.subdata.WheelSide
import com.atsuishio.superbwarfare.entity.vehicle.TurretWreckEntity
import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity
import com.atsuishio.superbwarfare.entity.vehicle.utils.VehicleEngineUtils
import com.atsuishio.superbwarfare.init.ModDamageTypes
import com.atsuishio.superbwarfare.network.message.send.AircraftAxes
import com.atsuishio.superbwarfare.network.message.receive.VehiclePhysicsStateMessage
import com.atsuishio.superbwarfare.entity.vehicle.utils.VehicleDeckCarry
import com.atsuishio.superbwarfare.physics.tracked.CompiledTurretMechanism
import com.atsuishio.superbwarfare.physics.tracked.TrackedDriveCommand
import com.atsuishio.superbwarfare.physics.tracked.TrackedVehicleDefinitions
import com.atsuishio.superbwarfare.physics.tracked.TrackedVehicleSpec
import com.atsuishio.superbwarfare.physics.tracked.TreeImpulseEvent
import com.atsuishio.superbwarfare.data.gun.GunData
import com.atsuishio.superbwarfare.data.gun.GunProp
import com.atsuishio.superbwarfare.tools.OBB
import com.atsuishio.superbwarfare.tools.sendPacketToTrackingEntity
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonPrimitive
import net.minecraft.core.particles.ParticleTypes
import net.minecraft.nbt.CompoundTag
import net.minecraft.server.level.ServerLevel
import net.minecraft.util.Mth
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.entity.player.Player
import net.minecraft.world.phys.Vec3
import cn.solarmoon.spark_core.physics.level.PhysicsLevel
import cn.solarmoon.spark_core.util.PPhase
import cn.solarmoon.spark_core.util.Subscription
import net.minecraftforge.common.MinecraftForge
import net.minecraftforge.event.TickEvent
import net.minecraftforge.event.entity.EntityJoinLevelEvent
import net.minecraftforge.event.entity.EntityLeaveLevelEvent
import net.minecraftforge.event.level.LevelEvent
import net.minecraftforge.eventbus.api.SubscribeEvent
import net.minecraftforge.eventbus.api.EventPriority
import org.joml.Quaternionf
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.*
import com.atsuishio.superbwarfare.data.vehicle.subdata.StabilizerType
import com.atsuishio.superbwarfare.data.vehicle.subdata.TurretInfo
import com.atsuishio.superbwarfare.entity.vehicle.model.VehicleSkeleton
import com.atsuishio.superbwarfare.entity.vehicle.turret.TurretFireControl
import com.atsuishio.superbwarfare.entity.vehicle.utils.VehicleVecUtils
import com.atsuishio.superbwarfare.physics.air.AirControlInput
import com.atsuishio.superbwarfare.physics.air.AirCraftKind
import com.atsuishio.superbwarfare.physics.air.AirImpactClassifier
import com.atsuishio.superbwarfare.physics.air.AirImpactSeverity
import com.atsuishio.superbwarfare.physics.air.AirPhysicsSpec
import com.atsuishio.superbwarfare.physics.air.AirVehicleSpecResolver
import com.atsuishio.superbwarfare.physics.air.HelicopterEngine
import com.atsuishio.superbwarfare.physics.ground.GroundSuspensionResolver
import com.atsuishio.superbwarfare.physics.ground.GroundTransmissionResolver
import com.atsuishio.superbwarfare.physics.turret.StaticTurretSpecResolver
import com.atsuishio.superbwarfare.physics.water.AmphibiousWaterInput
import com.atsuishio.superbwarfare.physics.water.AmphibiousWaterSpecResolver
import com.atsuishio.superbwarfare.physics.water.ShipControlInput
import com.atsuishio.superbwarfare.physics.water.ShipPhysicsSpecResolver
import com.atsuishio.superbwarfare.physics.water.WaterSurfaceSampler
import java.util.Collections
import java.util.IdentityHashMap
import java.util.UUID
import java.util.concurrent.CompletableFuture
import net.minecraft.world.level.ClipContext
import net.minecraft.world.level.Level
import net.minecraft.world.phys.HitResult
import net.minecraft.world.phys.Vec2

@net.minecraftforge.fml.common.Mod.EventBusSubscriber(modid = Mod.MODID)
object VehiclePhysics {
    /**
     * Identity-keyed table for the global physics state.
     *
     * In a single-player session the client level and the integrated server
     * level coexist in this JVM, and `Entity.equals`/`hashCode` only compare
     * the network id, so plain Entity keys would alias the two logical sides:
     * the client proxy and the authoritative server body could reuse, corrupt
     * or clear each other's state for the same vehicle. Every table is
     * therefore keyed by entity identity, which also isolates the two levels
     * (an entity instance belongs to exactly one level).
     */
    internal class IdentityTable<V> {
        private val backing = ConcurrentHashMap<EntityKey, V>()
        val keys: List<Entity> get() = backing.keys.map { it.entity }
        fun containsKey(entity: Entity): Boolean = backing.containsKey(EntityKey(entity))
        operator fun get(entity: Entity): V? = backing[EntityKey(entity)]
        operator fun set(entity: Entity, value: V) { backing[EntityKey(entity)] = value }
        fun put(entity: Entity, value: V): V? = backing.put(EntityKey(entity), value)
        fun remove(entity: Entity): V? = backing.remove(EntityKey(entity))
        fun computeIfAbsent(entity: Entity, factory: () -> V): V =
            backing.computeIfAbsent(EntityKey(entity)) { factory() }
    }

    private class EntityKey(val entity: Entity) {
        private val hash = System.identityHashCode(entity)
        override fun hashCode() = hash
        override fun equals(other: Any?): Boolean =
            this === other || (other is EntityKey && other.entity === entity)
    }

    internal val bodies = IdentityTable<VehicleBody>()
    private val saved = IdentityTable<RigidState>()
    /**
     * Pose parked when an entity leaves because its chunk unloaded.
     *
     * Chunk storage can call [save] after [EntityLeaveLevelEvent] has already
     * dropped the live body. Keyed by UUID so the leaving instance can be
     * collected; [begin] drops a leftover so a later incarnation does not
     * reuse it.
     */
    private val chunkUnloadState = ConcurrentHashMap<UUID, ChunkUnloadSnapshot>()
    /** One shutdown participant per physics level. It runs before native teardown. */
    private val shutdownParticipants = ConcurrentHashMap<PhysicsLevel, Subscription>()
    private val pendingSnapshots = IdentityTable<VehicleSnapshot>()
    private val inboundSnapshots = java.util.concurrent.ConcurrentLinkedQueue<VehiclePhysicsStateMessage>()
    private val inputSequences = IdentityTable<Long>()
    private val controllerOwners = IdentityTable<Int>()
    private val inputTimings = IdentityTable<VehicleInputTiming>()
    private val progressReports = Collections.synchronizedMap(IdentityHashMap<PhysicsLevel, Long>())
    private val localControl = IdentityTable<Int>()
    private val appliedPositions = IdentityTable<Vec3>()
    private val appliedRotations = IdentityTable<Quaternionf>()
    private val appliedEuler = IdentityTable<VehiclePoseGuard.EulerPose>()
    private val airFluidDitchTick = IdentityTable<Int>()
    private data class AimCommandTracker(
        var lastYawDeg: Float,
        var lastPitchDeg: Float,
        var externalTargetActive: Boolean = false,
    )
    private val aimTrackers = IdentityTable<AimCommandTracker>()
    // Identity sets: the two logical sides must never see each other's write
    // guards for an entity with the same numeric id.
    private val capturing: MutableSet<Entity> =
        Collections.synchronizedSet(Collections.newSetFromMap(IdentityHashMap()))
    private val writing: MutableSet<Entity> =
        Collections.synchronizedSet(Collections.newSetFromMap(IdentityHashMap()))
    /** Bodies whose native teardown failed or is still running after the entity left. */
    private val closing: MutableSet<VehicleBody> =
        Collections.synchronizedSet(Collections.newSetFromMap(IdentityHashMap()))
    /**
     * Level of each admitted body, captured on the game thread.
     *
     * Shutdown participants run on the physics thread and must not read
     * `entity.level()` there. Identity keys keep two logical sides apart.
     */
    private val bodyLevels: MutableMap<VehicleBody, Level> =
        Collections.synchronizedMap(IdentityHashMap())
    /**
     * Last close future per UUID.
     *
     * A removed entity is no longer in [bodies], so callers that must observe
     * "native objects are actually gone" need the future rather than the
     * management flag. The flag is cleared before teardown finishes.
     */
    private val closeFutures = ConcurrentHashMap<UUID, CompletableFuture<Void>>()
    /** Upper bound for retained close futures; only completed ones are pruned. */
    private const val CLOSE_FUTURE_RETENTION = 256
    /** Barrel-mounted guns with at least this `RecoilForce` stroke the recoil slide. */
    private const val SLIDE_RECOIL_FORCE = 0.3
    /** Normal closing speed (m/s) required before hull contact damages an upright ground vehicle. */
    private const val GROUND_SELF_HURT_IMPACT_MPS = 8.5
    /** Higher impact threshold while overturned so rolling over or resting upside down never spawns an instant wreck. */
    private const val OVERTURNED_SELF_HURT_IMPACT_MPS = 14.0
    private var nextInput = 0L

    fun isWriting(entity: Entity) = entity in capturing || entity in writing
    internal fun isCapturing(entity: Entity) = entity in capturing
    /** True while an eligible entity is being created or is already physical. */
    fun isManaged(entity: Entity) = bodies.containsKey(entity)

    internal fun publishHullObbs(entity: VehicleEntity) {
        val handle = bodies[entity] ?: return
        if (!handle.clientSide) handle.publishHullPose(entity)
    }

    internal fun handlesAirImpacts(entity: Entity): Boolean = bodies[entity]?.airMultibody == true
    /** True only after the Spark body has been inserted into the physics space. */
    fun hasBody(entity: Entity) = bodies[entity]?.ready == true

    /** 当前物理世界线速度（m/s）；未装配返回 null。 */
    fun currentVelocity(entity: Entity): Vec3? = bodies[entity]?.takeIf { it.ready }?.state?.velocity

    /** 当前物理世界角速度（rad/s）；未装配返回 null。 */
    fun currentAngularVelocity(entity: Entity): Vec3? = bodies[entity]?.takeIf { it.ready }?.state?.angularVelocity

    /** 当前物理世界姿态四元数副本；未装配返回 null。 */
    fun currentRotation(entity: Entity): Quaternionf? =
        bodies[entity]?.takeIf { it.ready }?.state?.rotation?.let(::Quaternionf)

    /** 当前物理接地状态。 */
    fun isGrounded(entity: Entity): Boolean = bodies[entity]?.takeIf { it.ready }?.state?.grounded == true

    fun hasGroundDrive(entity: VehicleEntity): Boolean = bodies[entity]?.groundVehicle == true
    /**
     * 物理权威炮塔与炮管呈现状态：直接返回 60 Hz 物理时间轴插值解 [solvedArticulationState]。
     *
     * 模型渲染、1P 锁镜相机（决策 A3）、逻辑 OBB、炮口弹道与物理多体碰撞盒全链路同源，
     * 彻底杜绝 1P 受阻时视角自由穿墙、3P 预测回弹以及物理炮管碰撞盒相对动画模型落后。
     */
    fun articulationState(entity: Entity, partialTick: Float = 1f): ArticulationRenderState? =
        solvedArticulationState(entity, partialTick)

    /**
     * Solved gun-mount joints, or null (no ready body or no multibody gun mount) so callers fall
     * back to commanded angles. A client samples the same presentation tick and [partialTick] as
     * the chassis.
     */
    fun solvedArticulationState(entity: Entity, partialTick: Float = 1f): ArticulationRenderState? {
        val body = bodies[entity]?.takeIf { it.ready } ?: return null
        if (entity.level().isClientSide) {
            body.snapshotTimeline.sampleArticulation(partialTick)?.let { return it }
        }
        return body.renderState.articulation
    }

    /** 从 [GunData] 提取当前武器的弹道参数与独立后坐力系数，供 [WeaponRecoilFormula] 统一计算。 */
    internal fun ballisticsInputOf(gunData: GunData, projectileAmount: Int): WeaponBallisticsInput {
        val rawFactor = gunData.get(GunProp.RECOIL_FACTOR).toDouble()
        return WeaponBallisticsInput(
            damage = gunData.get(GunProp.DAMAGE),
            explosionDamage = gunData.get(GunProp.EXPLOSION_DAMAGE),
            explosionRadius = gunData.get(GunProp.EXPLOSION_RADIUS),
            velocity = gunData.get(GunProp.VELOCITY),
            projectileAmount = projectileAmount,
            recoilFactor = if (rawFactor >= 0.0) rawFactor else null,
            legacyRecoilForce = gunData.get(GunProp.RECOIL_FORCE).toDouble(),
        )
    }

    /**
     * Whether a shot of [gunData] strokes the barrel's recoil slide: a main-barrel-mounted gun
     * (either `Transform: "Barrel"` / `"Barrel:<mainId>"` or a muzzle bone under the main turret
     * pitch bone) with enough recoil. The server's impulse routing and the client's animation
     * filter share it.
     */
    fun drivesRecoilSlide(gunData: GunData, vehicle: VehicleEntity? = null): Boolean {
        val factor = gunData.get(GunProp.RECOIL_FACTOR)
        val effective = if (factor.isFinite() && factor >= 0f) factor else gunData.get(GunProp.RECOIL_FORCE)
        if (!effective.isFinite() || effective < SLIDE_RECOIL_FORCE) return false
        val shootPos = gunData.get(GunProp.SHOOT_POS)
        val mainTurret = vehicle?.mainTurretRuntime()
        val mainId = mainTurret?.def?.id ?: "main"
        val directions = shootPos.directions
        if (directions.any { it.equals("Barrel", ignoreCase = true) || it.equals("Barrel:$mainId", ignoreCase = true) }) {
            return true
        }
        val bones = shootPos.positions.map { it.trim() }.filter { it.isNotEmpty() }
        if (bones.isEmpty()) return false
        val pitchBone = mainTurret?.def?.pitchBone?.takeIf(String::isNotBlank)
        if (vehicle != null && pitchBone != null) {
            if (bones.any { vehicle.boneRuntime.isBoneUnder(it, listOf(pitchBone)) }) return true
        }
        return bones.any { name ->
            val lower = name.lowercase()
            !lower.contains("passenger") && !lower.contains("machine_gun") && !lower.contains("coax") &&
                (lower.contains("main_gun") || lower.contains("cannon") || lower.contains("barrel"))
        }
    }

    /**
     * True when this vehicle's barrel recoil is simulated, on either logical side: the server
     * asks the assembled body, a client reads the recoil bone the server publishes.
     */
    fun hasPhysicalBarrelRecoil(entity: Entity): Boolean {
        val body = bodies[entity]?.takeIf { it.ready } ?: return false
        return body.hasRecoilSlide || body.renderState.articulation?.recoilBone?.isNotEmpty() == true
    }
    /** Read-only debug view for any assembled tracked vehicle (rigid or multibody). */
    fun trackedDebugTarget(entity: Entity) = bodies[entity]?.trackedDebug
    /**
     * Last tracked drive command published by the entity control path.
     *
     * Read-only diagnostic: this exposes what `control()` handed to the running
     * gear so a test can assert the real input path reached it. It does not
     * apply, queue or modify a command.
     */
    fun driveCommand(entity: Entity): TrackedDriveCommand? =
        bodies[entity]?.trackedCommand
    /**
     * Teardown of a removed entity, or null when it was never closed.
     *
     * Use this to assert "owned bodies are gone". [isManaged] becomes false
     * before the queued runtime and hull removal tasks have run.
     */
    fun closeFuture(entity: Entity): CompletableFuture<Void>? = closeFutures[entity.uuid]

    /**
     * Remember the teardown of [uuid], keeping the table bounded.
     *
     * Completed futures stay readable so a caller can assert "the native
     * objects are gone" after the entity is removed. They are pruned once the
     * table grows past [CLOSE_FUTURE_RETENTION] entries.
     */
    private fun rememberClose(uuid: UUID, future: CompletableFuture<Void>) {
        closeFutures[uuid] = future
        if (closeFutures.size <= CLOSE_FUTURE_RETENTION) return
        val stale = closeFutures.entries.filter { it.value.isDone }.map { it.key }
        stale.take(closeFutures.size - CLOSE_FUTURE_RETENTION).forEach { closeFutures.remove(it) }
    }
    fun sequence(entity: Entity) = inputSequences[entity] ?: 0L
    fun diagnostic(entity: Entity): VehiclePhysicsDiagnostic? = bodies[entity]?.diagnostic
    fun observeStability(entity: Entity, steps: Int) { bodies[entity]?.startStabilityObservation(steps) }
    fun stabilityObservation(entity: Entity): VehicleStabilityObservation? = bodies[entity]?.stabilityObservation
    fun renderState(entity: Entity): VehiclePhysicsRenderState = bodies[entity]
        ?.takeIf { it.ready }?.renderState ?: VehiclePhysicsRenderState()

    internal fun renderSnapshot(entity: Entity, partialTick: Float = 1f): VehicleSnapshot? = bodies[entity]?.takeIf { it.ready }?.let {
        if (entity.level().isClientSide) it.snapshotTimeline.sample(partialTick) else it.snapshot
    }

    /**
     * 与 [com.atsuishio.superbwarfare.client.renderer.entity.GeoVehicleRenderer] 完全同源的平滑世界位置：
     * 物理呈现载具直接取 `renderSnapshot(partialTick).rigid.position`，彻底消除骨骼相机与实体渲染的 20 Hz 撕裂。
     */
    @JvmStatic
    fun interpolatedWorldPosition(entity: Entity, partialTick: Float): Vec3 {
        renderSnapshot(entity, partialTick)?.let { return it.rigid.position }
        val t = partialTick.toDouble()
        return Vec3(
            Mth.lerp(t, entity.xo, entity.x),
            Mth.lerp(t, entity.yo, entity.y),
            Mth.lerp(t, entity.zo, entity.z),
        )
    }

    /**
     * 客户端物理呈现时间轴当前 tick 的起点刚体状态（`partialTick = 0f`），
     * 用于在原版 `setOldPosAndRot()` 覆盖 `xo/yRotO` 之后恢复有效的帧间插值区间 `[sample(0f), sample(1f)]`。
     */
    internal fun presentedTickStartRigid(entity: Entity): RigidState? {
        if (!entity.level().isClientSide) return null
        val handle = bodies[entity]?.takeIf { it.ready && it.presented } ?: return null
        return handle.snapshotTimeline.sample(0f)?.rigid
    }

    internal fun managesAirRender(entity: Entity): Boolean =
        bodies[entity]?.let { it.ready && (it.airMultibody || it.shipMultibody) } == true

    internal fun enqueueInboundSnapshot(message: VehiclePhysicsStateMessage) {
        inboundSnapshots.add(message)
        // Defensive cap against unbounded growth if the client world is suspended or disconnected.
        while (inboundSnapshots.size > 4096) {
            inboundSnapshots.poll() ?: break
        }
    }

    internal fun drainInboundSnapshots() {
        while (true) {
            val message = inboundSnapshots.poll() ?: break
            message.applyClientSnapshot()
        }
    }

    /**
     * 物理呈现时间轴已接管该客户端载具的常规运动时，拦截原版周期性 [net.minecraft.network.protocol.game.ClientboundTeleportEntityPacket]
     * 的 `absMoveTo` 硬覆盖，避免车体与座位被拉回滞后的 20 Hz 原版坐标造成“闪回”；真正的远距离传送（>= 16 格）照常放行。
     */
    @JvmStatic
    fun shouldSuppressVanillaTeleport(entity: Entity, x: Double, y: Double, z: Double): Boolean {
        if (!entity.level().isClientSide) return false
        drainInboundSnapshots()
        val handle = bodies[entity]?.takeIf { it.ready && it.presented } ?: return false
        val current = handle.snapshotTimeline.sample(1f)?.rigid?.position ?: return false
        if (!current.finite() || !x.isFinite() || !y.isFinite() || !z.isFinite()) return false
        val dx = x - current.x
        val dy = y - current.y
        val dz = z - current.z
        return dx * dx + dy * dy + dz * dz < 256.0
    }

    internal fun advancePresentation(level: Level, allowStarvePenalty: Boolean = true) {
        drainInboundSnapshots()
        for (entity in bodies.keys) {
            if (entity.level() !== level) continue
            val handle = bodies[entity] ?: continue
            if (!handle.ready || !handle.presented) continue
            handle.snapshotTimeline.advanceTick(allowStarvePenalty = allowStarvePenalty)
            handle.snapshotTimeline.sample(1f)?.let { sample ->
                handle.present(sample)
                apply(entity, sample.rigid, smooth = false, render = sample.render, advanceRenderHistory = true)
            }
            handle.snapshotTimeline.sample(0f)?.rigid?.let { start ->
                restoreEntityInterpolationStart(entity, start)
            }
        }
    }

    private fun restoreEntityInterpolationStart(entity: Entity, start: RigidState) {
        if (!start.position.finite()) return
        entity.xo = start.position.x
        entity.yo = start.position.y
        entity.zo = start.position.z
        entity.xOld = start.position.x
        entity.yOld = start.position.y
        entity.zOld = start.position.z
    }

    internal fun observeDraw(entity: Entity, snapshot: VehicleSnapshot) { bodies[entity]?.observeDraw(snapshot) }

    /**
     * Signed speed along the entity look direction, kilometres per hour.
     *
     * Uses the synced Bullet velocity. Entity position deltas are not reliable
     * here: [begin] applies the physics pose before `positionO` is sampled, so a
     * moving vehicle can otherwise report zero.
     */
    fun displayKmh(entity: Entity): Double {
        val velocity = bodies[entity]?.takeIf { it.ready }?.state?.velocity ?: return Double.NaN
        if (!velocity.finite()) return Double.NaN
        val forward = if (entity is VehicleEntity) entity.getViewVector(1f) else Vec3(0.0, 0.0, 1.0)
        return velocity.dot(forward) * 3.6
    }

    /** Speed magnitude in blocks per tick, for HUDs that multiply by 72. */
    fun speedBlocksPerTick(entity: Entity): Double {
        val velocity = bodies[entity]?.takeIf { it.ready }?.state?.velocity ?: return Double.NaN
        if (!velocity.finite()) return Double.NaN
        return velocity.length() / VehiclePhysicsUnits.TICKS_PER_SECOND
    }

    fun groundLayout(entity: VehicleEntity): GroundVehicleLayoutResult {
        val data = entity.computed()
        val id = VehicleData.getRegistryId(entity.type)
        val model = VehiclePhysicsRegistry.resolveModel(id, data, entity)
        return groundLayout(entity, id, data, model)
    }

    private fun groundLayout(
        entity: VehicleEntity,
        id: String,
        data: DefaultVehicleData,
        model: VehiclePhysicsModel?,
    ): GroundVehicleLayoutResult {
        if (model?.isGround != true) {
            return GroundVehicleLayoutResult(reason = "vehicle does not use ground physics")
        }
        val result = GroundVehicleLayouts.resolve(
            data = data,
            referencePoint = entity.getTrackedChassisOrigin(),
            boneCubes = { bone -> entity.boneRuntime.bindCubes(bone) },
            bonePosition = { bone -> entity.boneRuntime.bindPivotData(bone) },
            fallbackOrigin = Vec3(0.0, entity.bbHeight / 2.0, 0.0),
            model = model,
        )
        if (!result.valid) warnLayoutOnce(id, result.reason ?: "unknown layout error")
        return result
    }

    private val warnedLayouts = ConcurrentHashMap<String, Boolean>()
    private fun warnLayoutOnce(id: String, reason: String) {
        if (warnedLayouts.putIfAbsent(id, true) == null)
            Mod.LOGGER.error("Conventional ground vehicle {} has no usable wheel layout: {}", id, reason)
    }

    fun supportsPhysics(entity: Entity): Boolean =
        entity is VehicleEntity && admittedModel(entity) != null

    private fun admittedModel(entity: VehicleEntity): VehiclePhysicsModel? {
        val data = entity.computed()
        val id = VehicleData.getRegistryId(entity.type)
        val model = VehiclePhysicsRegistry.resolveModel(id, data, entity) ?: return null
        if (!model.isEnabled || !VehiclePhysicsRegistry.allowsEntity(entity, data)) return null
        if (!model.isGround) {
            return model.takeIf { System.getProperty("spark.physics.articulation.level") != "false" }
        }
        if (!groundLayout(entity, id, data, model).valid) return null
        if (model == VehiclePhysicsModel.TRACK_RUN && trackedRejection(entity) != null) return null
        return model
    }

    fun localInput(vehicle: VehicleEntity, keys: Short, sampledNanos: Long = System.nanoTime(),
                   aircraft: AircraftAxes? = null): Long {
        if (!supportsPhysics(vehicle)) return sequence(vehicle)
        val seq = ++nextInput
        inputSequences[vehicle] = seq
        bodies[vehicle]?.sampledInput(seq, sampledNanos)
        localControl[vehicle] = vehicle.tickCount
        vehicle.applyMovementInput(keys, aircraft)
        return seq
    }

    fun serverInput(vehicle: VehicleEntity, keys: Short, sequence: Long, player: Player,
                    sampledNanos: Long = 0, receivedNanos: Long = 0, aircraft: AircraftAxes? = null) {
        val model = admittedModel(vehicle) ?: return
        val changedOwner = controllerOwners.put(vehicle, player.id) != player.id
        if (changedOwner) inputSequences.remove(vehicle)
        if (sequence <= (inputSequences[vehicle] ?: -1L)) return
        inputSequences[vehicle] = sequence
        val now = System.nanoTime()
        val epoch = (inputTimings[vehicle]?.controllerEpoch ?: 0L) + if (changedOwner) 1L else 0L
        inputTimings[vehicle] = VehicleInputTiming(sequence, epoch, sampledNanos,
            receivedNanos.takeIf { it > 0 } ?: now, now)
        val engine = model.controlEngine(vehicle.computed().engineType)
        val flight = aircraft?.takeIf {
            vehicle.firstPassenger === player && (
                engine == EngineType.AIRCRAFT ||
                    engine == EngineType.HELICOPTER ||
                    engine == EngineType.TOM6 ||
                    engine == EngineType.FPV_DRONE
                )
        }
        vehicle.applyMovementInput(keys, flight)
        refreshDriveInput(vehicle, engine)
    }

    /** 鼠标移动包直推入口：避免 20 Hz tick 等待带来的 0–50 ms 俯仰/偏航操控延迟。 */
    fun serverMouseInput(vehicle: VehicleEntity, speedX: Double, speedY: Double, player: Player) {
        val model = admittedModel(vehicle) ?: return
        if (vehicle.getFirstPassenger() !== player) return
        vehicle.mouseInput(speedX, speedY)
        refreshDriveInput(vehicle, model.controlEngine(vehicle.computed().engineType))
    }

    /**
     * Push newly arrived driver keys straight into [VehicleBody.command] on the server thread
     * instead of waiting up to one full 50 ms tick for `VehicleEntity.travel()`.
     */
    private fun refreshDriveInput(vehicle: VehicleEntity, engine: EngineType) {
        val handle = bodies[vehicle]?.takeIf {
            it.ready && !it.clientSide &&
                (it.trackedVehicle || it.wheeledMultibody || it.airMultibody || it.shipMultibody)
        } ?: return
        val forwardInput = vehicle.forwardInputDown
        val backwardInput = vehicle.backInputDown
        val leftInput = vehicle.leftInputDown
        val rightInput = vehicle.rightInputDown
        val upInput = vehicle.upInputDown
        val downInput = vehicle.downInputDown
        val activeInput = forwardInput || backwardInput || leftInput || rightInput || upInput || downInput
        val hasPassenger = vehicle.getActiveDriver() != null
        val power = if (engine.usesGroundMotor) 0.0 else vehicle.power.toDouble().coerceIn(-1.25, 3.0)
        val hasEnergy = !vehicle.hasEnergyStorage() || vehicle.energy > 0
        val engineActive = when (engine) {
            EngineType.HELICOPTER -> HelicopterEngine.active(vehicle, hasPassenger, hasEnergy)
            EngineType.TRACK, EngineType.WHEEL, EngineType.WHEELCHAIR -> GroundEngine.canRun(vehicle, hasPassenger, hasEnergy)
            EngineType.DRONE -> !vehicle.isWreck && hasEnergy && (!vehicle.onGround() || upInput)
            EngineType.FPV_DRONE -> !vehicle.isWreck && hasEnergy &&
                (hasPassenger && (activeInput || abs(power) > .001 || vehicle.engineStartOver) || (!vehicle.onGround() && vehicle.engineStartOver))
            EngineType.AIRSHIP -> !vehicle.isWreck && hasEnergy && hasPassenger && (activeInput || abs(power) > .001)
            EngineType.SHIP -> !vehicle.isWreck && hasEnergy && hasPassenger && (activeInput || abs(power) > .001)
            else -> hasPassenger && !vehicle.isWreck &&
                (activeInput || abs(power) > .001 || vehicle.engineStartOver) && hasEnergy
        }
        val manualChair = engine == EngineType.WHEELCHAIR && GroundEngine.manualChair(vehicle, hasPassenger, hasEnergy)
        val throttle = if (manualChair) 0f else keyThrottle(forwardInput, backwardInput)
        val keySteer = keyThrottle(rightInput, leftInput).toDouble()
        val steer = computeGroundSteer(vehicle, engine, keySteer).toFloat()
        val isJumpWheeled = vehicle.canGroundJump()
        val current = handle.command
        val amphibiousInput = buildAmphibiousWaterInput(vehicle, handle)
        val drive = when {
            handle.trackedVehicle -> current.copy(
                tracked = TrackedDriveCommand(
                    throttle = throttle,
                    steer = steer,
                    brake = upInput,
                    powered = engineActive,
                ),
                amphibiousInput = amphibiousInput,
            )
            handle.airMultibody -> current.copy(
                airInput = buildAirControlInput(
                    vehicle = vehicle,
                    engine = engine,
                    engineActive = engineActive,
                    hasPassenger = hasPassenger,
                    applyLoiterPower = false,
                ),
            )
            handle.shipMultibody -> current.copy(
                shipInput = buildShipControlInput(
                    vehicle = vehicle,
                    handle = handle,
                    engineActive = engineActive,
                    hasPassenger = hasPassenger,
                ),
            )
            else -> current.copy(
                centerDrive = throttle.toDouble(),
                steering = steer.toDouble(),
                chairRoll = if (engine == EngineType.WHEELCHAIR) keySteer else 0.0,
                manualChair = manualChair,
                targetSpeed = targetSpeed(vehicle, reversing = throttle < 0f),
                amphibiousInput = amphibiousInput,
            )
        }
        val turretControlled = hasMainTurretOperator(vehicle)
        handle.command = drive.copy(
            sequence = sequence(vehicle),
            turretControlled = turretControlled,
            engineActive = engineActive,
            awake = engineActive || (manualChair && steer != 0f) || !handle.state.grounded || (amphibiousInput?.hasWater == true),
            brake = drive.airInput?.brakeInput ?: (if (isJumpWheeled) downInput else upInput),
            timing = inputTimings[vehicle]?.copy(publishedNanos = System.nanoTime()),
        )
    }

    private fun computeGroundSteer(
        vehicle: VehicleEntity,
        engine: EngineType,
        keySteer: Double,
    ): Double {
        if (engine != EngineType.WHEELCHAIR) return keySteer
        // The chair follows the driver's gaze. Left/right keys control roll only.
        val driver = vehicle.getActiveDriver() ?: return 0.0
        val diffDeg = Mth.wrapDegrees(driver.yHeadRot - vehicle.yRot).toDouble()
        val error = (abs(diffDeg) - 1.0).coerceAtLeast(0.0)
        return Math.copySign((error / 23.0).coerceAtMost(1.0), diffDeg)
    }

    private fun buildShipControlInput(
        vehicle: VehicleEntity,
        handle: VehicleBody,
        engineActive: Boolean,
        hasPassenger: Boolean,
    ): ShipControlInput {
        val input = ShipControlInput()
        input.hasPilot = hasPassenger
        input.engineActive = engineActive
        input.throttleInput = if (hasPassenger) keyThrottle(vehicle.forwardInputDown, vehicle.backInputDown).toDouble() else 0.0
        input.steerInput = if (hasPassenger) ((if (vehicle.rightInputDown) 1.0 else 0.0) - (if (vehicle.leftInputDown) 1.0 else 0.0)) else 0.0
        input.sprintInput = vehicle.sprintInputDown
        input.mainEngineDamaged = vehicle.mainEngineDamaged
        input.wrecked = vehicle.isWreck || vehicle.health <= 0f
        val shipSpec = handle.shipSpec
        if (shipSpec != null) {
            val bodyRot = rotation(vehicle)
            val bodyWorldCenter = handle.center(vehicle.position(), bodyRot)
            WaterSurfaceSampler.sampleAll(
                level = vehicle.level(),
                bodyWorldCenter = bodyWorldCenter,
                bodyRotation = bodyRot,
                pointsLocal = shipSpec.buoyancyPointsLocal,
                outSurfaceY = input.waterSurfaceY,
            )
        }
        return input
    }

    private fun buildAmphibiousWaterInput(
        vehicle: VehicleEntity,
        handle: VehicleBody,
    ): AmphibiousWaterInput? {
        val amphibSpec = handle.amphibiousSpec ?: return null
        val input = AmphibiousWaterInput()
        input.mainEngineDamaged = vehicle.mainEngineDamaged
        input.wrecked = vehicle.isWreck || vehicle.health <= 0f
        val bodyRot = rotation(vehicle)
        val bodyWorldCenter = handle.center(vehicle.position(), bodyRot)
        WaterSurfaceSampler.sampleAll(
            level = vehicle.level(),
            bodyWorldCenter = bodyWorldCenter,
            bodyRotation = bodyRot,
            pointsLocal = amphibSpec.buoyancyPointsLocal,
            outSurfaceY = input.waterSurfaceY,
        )
        input.refreshHasWater()
        return input
    }

    private fun buildAirControlInput(
        vehicle: VehicleEntity,
        engine: EngineType,
        engineActive: Boolean,
        hasPassenger: Boolean,
        applyLoiterPower: Boolean,
    ): AirControlInput {
        val isHeli = engine == EngineType.HELICOPTER
        val isDrone = engine == EngineType.DRONE
        val isFpv = engine == EngineType.FPV_DRONE
        val isRotorcraft = isHeli || isDrone || isFpv
        val isTom = engine == EngineType.TOM6
        val rollDirection = (if (vehicle.rightInputDown) 1 else 0) - (if (vehicle.leftInputDown) 1 else 0)
        val rollStick = if (hasPassenger) rollDirection * vehicle.rollInputMagnitude else 0.0
        val stickScale = AircraftAxes.pitchScale(isRotorcraft)
        val yawScale = AircraftAxes.yawScale(isRotorcraft)
        val pitchStick = if (hasPassenger) Mth.clamp(vehicle.mouseMoveSpeedY.toDouble() * stickScale, -1.0, 1.0) else 0.0
        val yawStick = if (hasPassenger) Mth.clamp(vehicle.mouseMoveSpeedX.toDouble() * yawScale, -1.0, 1.0) else 0.0
        val pilot = if (hasPassenger) vehicle.getActiveDriver() else null
        val followYaw = when {
            !isTom -> 0f
            pilot is LivingEntity -> pilot.yHeadRot
            pilot != null -> pilot.yRot
            else -> vehicle.yRot
        }
        val followPitch = if (isTom && pilot != null) pilot.xRot else vehicle.xRot

        val loiterEligible = engine == EngineType.AIRCRAFT &&
            !vehicle.onGround() &&
            vehicle.engineStartOver &&
            vehicle.energy > 1024 &&
            !vehicle.isWreck &&
            vehicle.getPassengers().isNotEmpty() &&
            vehicle.loiterActive

        var loiterRoll = 0.0
        var loiterPitch = 0.0
        var loiterYawRate = 0.0
        var loiterSpeedRatio = 1.0
        var effectivePower = vehicle.power
        if (loiterEligible) {
            val guidance = VehicleEngineUtils.computeLoiterGuidance(vehicle)
            loiterRoll = guidance.targetRollDeg
            loiterPitch = guidance.targetPitchDeg
            loiterYawRate = guidance.targetYawRateRadPerS
            if (applyLoiterPower) {
                vehicle.power = guidance.recommendedPower
            }
            effectivePower = guidance.recommendedPower
            loiterSpeedRatio = (guidance.recommendedPower.toDouble() / 0.9).coerceIn(0.65, 1.35)
        }

        val powerNormalized = when (engine) {
            EngineType.HELICOPTER -> (effectivePower / HelicopterEngine.MAX_POWER).toDouble().coerceIn(0.0, 1.0)
            EngineType.FPV_DRONE -> (effectivePower / 0.18f).toDouble().coerceIn(0.0, 1.0)
            EngineType.DRONE -> (effectivePower / 0.20f).toDouble().coerceIn(0.0, 1.0)
            else -> effectivePower.toDouble().coerceIn(-0.25, 3.0)
        }
        val moveForward = if (hasPassenger) ((if (vehicle.forwardInputDown) 1.0 else 0.0) - (if (vehicle.backInputDown) 1.0 else 0.0)) else 0.0
        val moveStrafe = if (hasPassenger) ((if (vehicle.rightInputDown) 1.0 else 0.0) - (if (vehicle.leftInputDown) 1.0 else 0.0)) else 0.0
        val verticalCmd = if (hasPassenger) ((if (vehicle.upInputDown) 1.0 else 0.0) - (if (vehicle.downInputDown) 1.0 else 0.0)) else 0.0
        val sprintMul = if (vehicle.sprintInputDown) engineNumber(vehicle, "SprintMultiply", 1.5).coerceAtLeast(1.0) else 1.0
        val anyPassenger = vehicle.getPassengers().isNotEmpty()
        val airshipClearance = if (engine == EngineType.AIRSHIP && !anyPassenger) {
            val floatHeight = engineNumber(vehicle, "FloatHeight", 2.0).coerceIn(0.3, 12.0)
            val probeDist = max(floatHeight * 3.0, 16.0)
            val origin = vehicle.position()
            val hit = vehicle.level().clip(
                ClipContext(
                    origin,
                    origin.add(0.0, -probeDist, 0.0),
                    ClipContext.Block.COLLIDER,
                    ClipContext.Fluid.ANY,
                    vehicle,
                )
            )
            if (hit.type == HitResult.Type.BLOCK) {
                (origin.y - hit.location.y).coerceAtLeast(0.0)
            } else {
                probeDist + 8.0
            }
        } else {
            Double.NaN
        }

        return AirControlInput(
            engineActive = engineActive,
            hasPilot = hasPassenger,
            hasAnyPassenger = anyPassenger,
            powerNormalized = powerNormalized,
            pitchStick = pitchStick,
            yawStick = yawStick,
            rollStick = rollStick,
            moveForwardInput = moveForward,
            moveStrafeInput = moveStrafe,
            verticalInput = verticalCmd,
            sprintMultiplier = sprintMul,
            airshipGroundClearanceM = airshipClearance,
            brakeInput = engine != EngineType.AIRSHIP && (vehicle.downInputDown || (!isRotorcraft && vehicle.manualFlightAxes == null && vehicle.backInputDown)),
            airbrakeInput = engine == EngineType.AIRCRAFT && vehicle.downInputDown,
            sprintInput = vehicle.sprintInputDown,
            hoverEngaged = (isHeli || isFpv) && vehicle.hoverMode,
            gearUpCommanded = engine == EngineType.AIRCRAFT && vehicle.gearUp,
            manualFlightLayout = vehicle.manualFlightAxes?.followLook == false,
            followTargetYawDeg = followYaw,
            followTargetPitchDeg = followPitch,
            mainEngineDamaged = vehicle.mainEngineDamaged,
            subEngineDamaged = vehicle.subEngineDamaged,
            wreckedOrCritical = vehicle.isWreck || (!isDrone && !isFpv && engine != EngineType.AIRSHIP && vehicle.health <= 0.1f * vehicle.getMaxHealth()) || (engine == EngineType.AIRSHIP && vehicle.health <= 0f),
            loiterActive = loiterEligible,
            loiterRollTargetDeg = loiterRoll,
            loiterPitchTargetDeg = loiterPitch,
            loiterYawRateRadPerS = loiterYawRate,
            loiterSpeedRatio = loiterSpeedRatio,
        )
    }

    /**
     * Throttle read from the keys. The tracked and wheeled multibodies limit their own
     * acceleration, so the slow legacy power integrator would only add input delay.
     */
    private fun keyThrottle(forward: Boolean, backward: Boolean): Float = when {
        forward && !backward -> 1f
        backward && !forward -> -1f
        else -> 0f
    }

    /** Authored top speed of one driving direction, m/s. */
    private fun targetSpeed(vehicle: VehicleEntity, reversing: Boolean): Double {
        vehicle.getGroundTargetSpeedMps(reversing)?.let { return it }
        val rate = if (reversing) {
            abs(engineNumber(vehicle, "MaxBackwardSpeedRate", .1))
        } else {
            engineNumber(vehicle, "MaxForwardSpeedRate", .2)
        }
        return rate.coerceIn(.05, 4.0) * VehiclePhysicsUnits.TICKS_PER_SECOND
    }

    private fun hasMainTurretOperator(vehicle: VehicleEntity): Boolean {
        val main = vehicle.mainTurretRuntime() ?: return false
        if (vehicle.isWreck) return false
        val id = main.def.id
        return vehicle.computed().seats().indices.any { seatIndex ->
            vehicle.seatControlsTurret(seatIndex, id) && vehicle.getNthEntity(seatIndex) != null
        }
    }

    private data class TurretControlCommand(
        val turretYawRad: Float,
        val barrelPitchRad: Float,
        val controlled: Boolean,
        val worldAimDir: Vec3? = null,
        val stabilizerType: StabilizerType =
            StabilizerType.NONE,
        val direct: Boolean = false,
    )

    /**
     * Resolves turret/barrel setpoint (radians), world aim direction, stabilizer mode and whether
     * the servo should hold actively.
     *
     * Active control holds when a controller passenger is aboard or when an unmanned non-wreck
     * vehicle receives an explicit target angle update (commands/AI/tests), yielding immediately
     * if an external collision blocks travel or if no external target was issued so passive impacts
     * deflect the barrel without snapping back.
     */
    private fun resolveTurretControl(vehicle: VehicleEntity): TurretControlCommand {
        val main = vehicle.mainTurretRuntime() ?: return TurretControlCommand(0f, 0f, false)
        val hasOperator = hasMainTurretOperator(vehicle)
        var yawDeg = if (hasOperator && main.servoTargetActive) main.servoTargetYaw else main.yaw
        var pitchDeg = (if (hasOperator && main.servoTargetActive) main.servoTargetPitch else main.pitch)
            .coerceIn(main.minPitch, main.maxPitch)
        val solved = solvedArticulationState(vehicle)
        if (hasOperator && solved != null) {
            val continuousYaw = TurretFireControl.isContinuousYaw(main.minYaw, main.maxYaw)
            yawDeg = TurretFireControl.clampBlockedCommandAngle(
                yawDeg,
                Math.toDegrees(solved.turretYawRad.toDouble()).toFloat(),
                solved.turretBlockedDirection,
                continuousYaw,
                maxAdvanceDeg = 0.5f,
            )
            pitchDeg = TurretFireControl.clampBlockedCommandAngle(
                pitchDeg,
                Math.toDegrees(solved.barrelPitchRad.toDouble()).toFloat(),
                solved.barrelBlockedDirection,
                continuous = false,
                maxAdvanceDeg = 0.5f,
            ).coerceIn(main.minPitch, main.maxPitch)
        }
        val tracker = aimTrackers.computeIfAbsent(vehicle) { AimCommandTracker(yawDeg, pitchDeg, false) }
        val controlled = synchronized(tracker) {
            if (hasOperator) {
                tracker.externalTargetActive = false
                tracker.lastYawDeg = yawDeg
                tracker.lastPitchDeg = pitchDeg
                true
            } else if (!vehicle.isWreck && vehicle.holdsUnmannedTurretServo()) {
                // 无乘员机械锁角炮台（如迫击炮或声明 PreserveEntityAngles 的炮台），非残骸时保持伺服锁角不下垂
                tracker.externalTargetActive = true
                tracker.lastYawDeg = yawDeg
                tracker.lastPitchDeg = pitchDeg
                true
            } else {
                val yawDelta = abs(com.atsuishio.superbwarfare.entity.vehicle.utils.wrapGunYaw(yawDeg - tracker.lastYawDeg))
                val pitchDelta = abs(pitchDeg - tracker.lastPitchDeg)
                if (!vehicle.isWreck && (yawDelta > 0.05f || pitchDelta > 0.05f)) {
                    tracker.externalTargetActive = true
                    tracker.lastYawDeg = yawDeg
                    tracker.lastPitchDeg = pitchDeg
                } else if (
                    tracker.externalTargetActive &&
                    (vehicle.isWreck || solvedArticulationState(vehicle)?.let { it.turretBlockedDirection != 0 || it.barrelBlockedDirection != 0 } == true)
                ) {
                    tracker.externalTargetActive = false
                }
                if (!tracker.externalTargetActive) {
                    val currentSolved = solvedArticulationState(vehicle)
                    if (currentSolved != null) {
                        main.yaw = com.atsuishio.superbwarfare.entity.vehicle.utils.wrapGunYaw(
                            Math.toDegrees(currentSolved.turretYawRad.toDouble()).toFloat()
                        )
                        main.pitch = Math.toDegrees(currentSolved.barrelPitchRad.toDouble()).toFloat()
                            .coerceIn(main.minPitch, main.maxPitch)
                        yawDeg = main.yaw
                        pitchDeg = main.pitch
                        tracker.lastYawDeg = main.yaw
                        tracker.lastPitchDeg = main.pitch
                    }
                }
                tracker.externalTargetActive && !vehicle.isWreck
            }
        }
        val turretYaw = Math.toRadians(yawDeg.toDouble()).toFloat()
        val barrelPitch = Math.toRadians(pitchDeg.coerceIn(main.minPitch, main.maxPitch).toDouble()).toFloat()
        val stabilizer = if (hasOperator && controlled && !main.damaged) {
            vehicle.stabilizerTypeFor(main)
        } else {
            StabilizerType.NONE
        }
        val worldAim = if (hasOperator && controlled) main.worldAimDir else null
        val direct = hasOperator && main.servoTargetActive && !main.damaged && hasGroundDrive(vehicle) &&
            (if (vehicle.level().isClientSide) main.directAimInitialized else main.directActive)
        return TurretControlCommand(turretYaw, barrelPitch, controlled, worldAim, stabilizer, direct)
    }

    /**
     * Push freshly computed turret/barrel target angles into [VehicleBody.command] immediately
     * after `adjustTurretAngle()` so aiming does not wait an extra server tick.
     */
    fun syncAim(vehicle: VehicleEntity) {
        if (vehicle.level().isClientSide || !vehicle.hasTurret()) return
        val handle = bodies[vehicle]?.takeIf { it.ready } ?: return
        val cmd = resolveTurretControl(vehicle)
        val current = handle.command
        if (current.turretYaw != cmd.turretYawRad ||
            current.barrelPitch != cmd.barrelPitchRad ||
            current.turretControlled != cmd.controlled ||
            current.directTurretInput != cmd.direct ||
            current.turretWorldAimDir != cmd.worldAimDir ||
            current.turretStabilizer != cmd.stabilizerType
        ) {
            handle.command = current.copy(
                turretYaw = cmd.turretYawRad,
                barrelPitch = cmd.barrelPitchRad,
                turretControlled = cmd.controlled,
                directTurretInput = cmd.direct,
                turretWorldAimDir = cmd.worldAimDir,
                turretStabilizer = cmd.stabilizerType,
            )
        }
    }

    /**
     * Physical yaw/pitch slew caps in degrees per 20 Hz tick for vehicles with a multibody
     * turret servo, or null otherwise. Bounding the commanded angle by the physical servo cap
     * prevents command lead-ahead and post-stop drift.
     */
    fun turretRateLimitDegPerTick(vehicle: VehicleEntity): Pair<Float, Float>? {
        val body = bodies[vehicle]?.takeIf { it.ready } ?: return null
        val mechanism = body.spec.trackedSpec?.turretMechanism
        val yawRadPerS: Double
        val pitchRadPerS: Double
        if (mechanism != null) {
            yawRadPerS = mechanism.turretMaxRateRadPerS
            pitchRadPerS = mechanism.barrelMaxRateRadPerS
        } else {
            if (!body.wheeledMultibody && !body.airMultibody && !body.shipMultibody && !body.staticTurretMultibody) return null
            yawRadPerS = body.spec.turret?.maxRateRadPerS ?: return null
            pitchRadPerS = body.spec.barrel?.maxRateRadPerS ?: yawRadPerS
        }
        fun degPerTick(radPerS: Double) =
            (Math.toDegrees(radPerS) / VehiclePhysicsUnits.TICKS_PER_SECOND).toFloat()
        return degPerTick(yawRadPerS) to degPerTick(pitchRadPerS)
    }

    /** Game-thread snapshot transmission, deduplicated per epoch/generation/update/sequence. */
    private fun flushSnapshot(entity: Entity) {
        val handle = bodies[entity] ?: return
        handle.flushQueued.set(false)
        if (entity.level().isClientSide || handle.disposed || !handle.ready || !entity.isAlive || entity.isRemoved) return
        val snapshot = handle.snapshot
        val epochChanged = snapshot.worldEpoch != handle.lastSentEpoch
        val genChanged = snapshot.bodyGeneration != handle.lastSentGeneration
        val seqAdvanced = snapshot.snapshotSequence > 0L && snapshot.snapshotSequence > handle.lastSentSequence
        if (!epochChanged && !genChanged && !seqAdvanced && snapshot.update <= handle.lastSentUpdate) return
        handle.lastSentEpoch = snapshot.worldEpoch
        handle.lastSentGeneration = snapshot.bodyGeneration
        handle.lastSentUpdate = snapshot.update
        handle.lastSentSequence = snapshot.snapshotSequence
        sendPacketToTrackingEntity(
            entity,
            VehiclePhysicsStateMessage.of(
                id = entity.id,
                s = snapshot.rigid,
                render = snapshot.render,
                timing = snapshot.timing?.copy(sentNanos = System.nanoTime()),
                worldEpoch = snapshot.worldEpoch,
                bodyGeneration = snapshot.bodyGeneration,
                physicsUpdate = snapshot.physicsUpdate,
                simulationSeconds = snapshot.simulationSeconds,
                snapshotSequence = snapshot.snapshotSequence,
            ),
        )
    }

    private fun rotation(entity: Entity): Quaternionf {
        val value = when (entity) {
        is VehicleEntity -> Quaternionf().rotationYXZ(Math.toRadians(-entity.yRot.toDouble()).toFloat(),
            Math.toRadians(entity.xRot.toDouble()).toFloat(), Math.toRadians(entity.roll.toDouble()).toFloat())
        is TurretWreckEntity -> Quaternionf(entity.getQuaternion(1f))
        else -> Quaternionf()
        }
        return if (value.isFinite && value.lengthSquared() > .0001f) value.normalize() else Quaternionf()
    }

    /**
     * Compiled running gear for a tracked vehicle, or null when it is not ready.
     *
     * A tracked vehicle must not silently fall back to the wheeled suspension
     * path: if the definition does not compile, the vehicle stays out of physics
     * and the reason is logged once per id.
     */
    /**
     * Why this tracked vehicle cannot enter Spark, or null when it can.
     *
     * The compiled spec is cached, so the check is cheap enough to run from
     * [supportsPhysics] on the game thread.
     */
    private fun trackedRejection(entity: VehicleEntity): String? {
        val compiled = trackedSpecFor(entity) ?: return "missing compiled running gear"
        val data = entity.computed()
        val settings = data.physics ?: VehiclePhysicsSettings()
        val reference = (entity.getTrackedChassisOrigin() ?: Vec3.ZERO).add(settings.centerOfMassOffset)
        val (turret, barrel) = if (settings.articulationEnabled) {
            resolveArticulation(entity, data, reference, compiled.turretMechanism)
        } else {
            null to null
        }
        val plan = VehicleMassPlan.tracked(
            totalMassKg = VehiclePhysicsUnits.massKg(entity.mass),
            spec = compiled,
            settings = settings,
            anchored = false,
            turret = turret,
            barrel = barrel,
        )
        val reason = TrackedPhysicsAdmission.rejectReason(compiled, plan)
        if (reason != null && warnedTracked.putIfAbsent(VehicleData.getRegistryId(entity.type), true) == null) {
            Mod.LOGGER.error("Tracked vehicle {} stayed out of physics: {}", entity.type, reason)
        }
        return reason
    }

    private fun trackedSpecFor(entity: Entity): TrackedVehicleSpec? {
        val id = VehicleData.getRegistryId(entity.type)
        val embedded = (entity as? VehicleEntity)?.computed()?.physics?.tracked
        val result = if (embedded != null) {
            TrackedVehicleDefinitions.load(id, embedded)
        } else {
            TrackedVehicleDefinitions.load(id)
        }
        return when (result) {
            is TrackedVehicleDefinitions.Result.Loaded -> result.spec
            is TrackedVehicleDefinitions.Result.Failed -> {
                if (warnedTracked.putIfAbsent(id, true) == null) {
                    Mod.LOGGER.error("Tracked vehicle {} has no compiled running gear: {}", id, result.reason)
                }
                null
            }
        }
    }

    private val warnedTracked = ConcurrentHashMap<String, Boolean>()

    /**
     * Capture every value the Spark worker needs while we are still on the game
     * thread. The result holds no Entity, Level or Bullet reference.
     */
    private fun buildSpec(
        entity: Entity,
        state: RigidState,
        resolvedModel: VehiclePhysicsModel?,
    ): VehiclePhysicsSpec {
        val vehicle = entity as? VehicleEntity
        val data = vehicle?.computed()
        val reference = vehicle?.getTrackedChassisOrigin()
        val settings = data?.physics ?: VehiclePhysicsSettings()
        val id = VehicleData.getRegistryId(entity.type)
        val layout = if (vehicle != null && data != null && resolvedModel?.isGround == true) {
            groundLayout(vehicle, id, data, resolvedModel).layout
        } else null
        val pivot = 0.0
        // Keep the Bullet body origin in the same pivoted frame as the model.
        // Collision parts are resolved directly in the vehicle's local data/skeleton
        // frame (never via world-space OBB inverse transforms, which previously
        // twisted non-bone OBBs by yRot - yRotO whenever spawned off south).
        val center = (reference ?: Vec3(0.0, entity.bbHeight / 2.0, 0.0))
            .add(settings.centerOfMassOffset).add(0.0, -pivot, 0.0)
        if (vehicle != null && data != null) vehicle.updateOBB()
        val airRegistered = resolvedModel?.isAir == true
        val shipRegistered = resolvedModel?.isShip == true
        val staticTurretRegistered = resolvedModel?.isStaticTurret == true
        val trackedSpec = if (resolvedModel == VehiclePhysicsModel.TRACK_RUN) trackedSpecFor(entity) else null
        val isDrone = resolvedModel == VehiclePhysicsModel.DRONE_MULTIBODY
        val rawMassKg = VehiclePhysicsUnits.massKg(vehicle?.mass ?: 1f)
        val authoredMass = when {
            isDrone -> max(rawMassKg, 2.0f)
            shipRegistered || staticTurretRegistered -> max(rawMassKg, 35.0f)
            else -> rawMassKg
        }
        val rawParts = resolveCollisionParts(
            vehicle, data, reference, settings,
            model = resolvedModel,
            vehicleId = id,
        )
        val airSpec = if (airRegistered && data != null) {
            AirVehicleSpecResolver.resolve(
                id, data, settings, authoredMass, rawParts,
                fallbackOriginY = entity.bbHeight / 2.0,
                model = resolvedModel,
                bonePosition = { bone -> vehicle?.boneRuntime?.bindPivotData(bone) },
            )
        } else null
        // 全部物理载具车身/机身/船体/炮台碰撞箱均采用 SBW 上游 OBB（轮子已跳过并由自研物理轮/悬挂承载）。
        val collisionParts = when {
            airSpec != null ->
                AirVehicleSpecResolver.finalizeAirHullParts(rawParts, airSpec)
            else -> rawParts
        }
        val half = collisionParts.fold(Vec3.ZERO) { current, part ->
            Vec3(max(current.x, abs(part.center.x) + part.half.x),
                max(current.y, abs(part.center.y) + part.half.y),
                max(current.z, abs(part.center.z) + part.half.z))
        }.let { if (it == Vec3.ZERO) Vec3(entity.bbWidth / 2.0, entity.bbHeight / 2.0, entity.bbWidth / 2.0) else it }
        val shipSpec = if (shipRegistered && data != null) {
            ShipPhysicsSpecResolver.resolve(
                vehicleId = id,
                data = data,
                settings = settings,
                authoredMassKg = authoredMass,
                hullParts = collisionParts,
                fallbackHalfWidth = entity.bbWidth / 2.0,
                fallbackHeight = entity.bbHeight.toDouble(),
                admitted = shipRegistered,
            )
        } else null
        val staticTurretSpec = if (staticTurretRegistered && data != null) {
            StaticTurretSpecResolver.resolve(
                vehicleId = id,
                data = data,
                settings = settings,
                authoredMassKg = authoredMass,
                hullParts = collisionParts,
                fallbackHalf = half,
                fallbackOriginY = entity.bbHeight / 2.0,
                preserveEntityAngles = vehicle?.preserveStaticTurretAngles() == true,
            )
        } else null
        val amphibiousSpec = if (layout != null && data != null && !airRegistered && !shipRegistered && !staticTurretRegistered) {
            AmphibiousWaterSpecResolver.resolve(
                vehicleId = id,
                data = data,
                settings = settings,
                hullParts = collisionParts,
                wheelStations = layout.stations,
                trackedSpec = trackedSpec,
                fallbackHalfWidth = entity.bbWidth / 2.0,
                fallbackHeight = entity.bbHeight.toDouble(),
            )
        } else null
        val engine = data?.engineType
        val ground = layout != null
        val flight = airSpec != null
        val bodyReference = airSpec?.bodyLocalCenter
            ?: shipSpec?.bodyLocalCenter
            ?: (reference ?: Vec3(0.0, entity.bbHeight / 2.0, 0.0)).add(settings.centerOfMassOffset)
        val (turret, barrel) = if (data != null && settings.articulationEnabled)
            resolveArticulation(
                vehicle, data, bodyReference, trackedSpec?.turretMechanism,
            ) else null to null
        val anchored = engine == EngineType.FIXED && !ground && !flight && !shipRegistered && staticTurretSpec == null
        val massPlan = when {
            airSpec != null -> VehicleMassPlan.air(
                totalMassKg = authoredMass,
                anchored = anchored,
                gearStations = airSpec.gearStations.size,
                gearMassFraction = airSpec.gearMassFraction,
                turret = turret,
                barrel = barrel,
                articulationEnabled = settings.articulationEnabled,
                articulationMassFraction = settings.articulationMassFraction,
            )
            trackedSpec != null -> VehicleMassPlan.tracked(
                totalMassKg = authoredMass,
                spec = trackedSpec,
                settings = settings,
                anchored = anchored,
                turret = turret,
                barrel = barrel,
            )
            shipSpec != null -> VehicleMassPlan.wheeled(
                totalMassKg = authoredMass,
                settings = settings,
                anchored = false,
                hasWheelStations = false,
                turret = turret,
                barrel = barrel,
            )
            staticTurretSpec != null -> VehicleMassPlan.wheeled(
                totalMassKg = authoredMass,
                settings = settings,
                anchored = false,
                hasWheelStations = staticTurretSpec.towedWheels.isNotEmpty(),
                turret = turret,
                barrel = barrel,
            )
            else -> VehicleMassPlan.wheeled(
                totalMassKg = authoredMass,
                settings = settings,
                anchored = anchored,
                hasWheelStations = layout?.stations?.isNotEmpty() == true,
                turret = turret,
                barrel = barrel,
            )
        }
        val effectiveCenter = airSpec?.bodyLocalCenter?.add(0.0, -pivot, 0.0)
            ?: shipSpec?.bodyLocalCenter?.add(0.0, -pivot, 0.0)
            ?: center
        val vehicleRigid = settings.rigidSuspension || engine == EngineType.WHEELCHAIR
        if (ground) {
            for (issue in GroundSuspensionResolver.validateRigidLocks(vehicleRigid, settings.suspensionParts)) {
                Mod.LOGGER.warn("[vehicle-suspension] {}: {}", id, issue)
            }
        }
        val transmissionSpec = if (ground && !anchored) {
            val isTrackedGround = layout?.tracked == true && trackedSpec != null
            val driveRadius = when {
                isTrackedGround -> trackedSpec!!.sides.values.firstOrNull()
                    ?.wheels?.firstOrNull { it.receivesDrive }?.radius
                    ?: 0.45
                else -> layout?.driveRadius(settings.wheelDrive) ?: 0.45
            }
            val defaultFwdMps = when {
                isTrackedGround -> trackedSpec!!.drivetrain.maxSpeedMps
                vehicle != null -> targetSpeed(vehicle, reversing = false)
                else -> 18.0
            }
            val defaultRevMps = when {
                vehicle != null -> targetSpeed(vehicle, reversing = true).coerceAtMost(defaultFwdMps)
                else -> defaultFwdMps * 0.42
            }
            GroundTransmissionResolver.resolve(
                config = settings.transmission,
                vehicleMassKg = authoredMass.toDouble(),
                driveWheelRadiusM = driveRadius,
                isTracked = isTrackedGround,
                isElectricDefault = engine == EngineType.WHEELCHAIR || vehicleRigid,
                defaultMaxForwardSpeedMps = defaultFwdMps,
                defaultMaxReverseSpeedMps = defaultRevMps,
                defaultSteeringResponseSeconds = trackedSpec?.drivetrain?.steerTimeSeconds,
                defaultPivotSpeedMps = trackedSpec?.drivetrain?.pivotSpeedMps,
                defaultRollingResistance = trackedSpec?.drivetrain?.rollingResistance ?: settings.wheelRollingResistance.toDouble(),
                defaultMaxBrakeDecelMps2 = trackedSpec?.drivetrain?.brakeMps2 ?: settings.wheelBrakeDeceleration.toDouble(),
                gravity = settings.gravity,
            )
        } else null
        val mainTurret = vehicle?.mainTurretRuntime()
        return VehiclePhysicsSpec(
            clientSide = entity.level().isClientSide,
            half = half,
            localCenter = effectiveCenter,
            pivot = pivot,
            massKg = authoredMass,
            anchored = anchored,
            groundVehicle = ground,
            trackedVehicle = layout?.tracked == true,
            flightVehicle = flight,
            fixedWing = airSpec?.kind == AirCraftKind.FIXED_WING,
            settings = settings,
            collisionParts = collisionParts,
            wheelStations = layout?.stations ?: emptyList(),
            suspensionSides = layout?.suspensionSides ?: emptyList(),
            turret = turret,
            barrel = barrel,
            initial = state,
            massPlan = massPlan,
            diagnosticName = "${entity.type.descriptionId}/${entity.uuid}",
            wheelChair = engine == EngineType.WHEELCHAIR,
            initialTurretYaw = mainTurret?.let { Math.toRadians(it.yaw.toDouble()).toFloat() } ?: 0f,
            initialBarrelPitch = mainTurret?.let {
                Math.toRadians(it.pitch.coerceIn(it.minPitch, it.maxPitch).toDouble()).toFloat()
            } ?: 0f,
            trackAnimationLength = vehicle?.getTrackAnimationLength()?.toFloat() ?: 100f,
            trackedSpec = trackedSpec,
            barrelRecoil = ArticulationResolver.barrelRecoil(trackedSpec),
            airSpec = airSpec,
            shipSpec = shipSpec,
            amphibiousSpec = amphibiousSpec,
            staticTurretSpec = staticTurretSpec,
            rigidSuspension = vehicleRigid,
            transmissionSpec = transmissionSpec,
        )
    }

    /** Reads the entity multi-turret & skeleton data the pure [ArticulationResolver] needs. */
    private fun resolveArticulation(
        vehicle: VehicleEntity?,
        data: DefaultVehicleData,
        chassisCenter: Vec3,
        mechanism: CompiledTurretMechanism? = null,
    ): Pair<ArticulationSpec?, ArticulationSpec?> {
        val mainRuntime = vehicle?.mainTurretRuntime()
        val mainDef = mainRuntime?.def
            ?: data.turrets.firstOrNull { it.id.equals("main", ignoreCase = true) }
            ?: data.turrets.firstOrNull { it.parent.isBlank() }
            ?: return null to null
        val turretPos = mainRuntime?.pivot
            ?: mainDef.yawBone.takeIf { it.isNotBlank() }?.let { vehicle?.boneRuntime?.bindPivotData(it) }
            ?: return null to null
        val barrelPos = mainRuntime?.barrelPos ?: Vec3.ZERO
        val initialYawDeg = mainRuntime?.initialYaw ?: mainDef.defaultBarrelDirection?.y ?: 0f
        val seatYawRange = data.seats().firstOrNull { seat ->
            seat.turrets().any { it.equals(mainDef.id, ignoreCase = true) }
        }?.let { seat ->
            if (seat.minYaw > -Float.MAX_VALUE / 2f && seat.maxYaw < Float.MAX_VALUE / 2f && seat.minYaw < seat.maxYaw) {
                Vec2(seat.minYaw, seat.maxYaw)
            } else null
        }
        return ArticulationResolver.resolve(
            ArticulationSource(
                turretPos = turretPos,
                barrelPos = barrelPos,
                obb = data.obb,
                yawRangeDeg = mainDef.turretYawRange,
                pitchRangeDeg = mainDef.barrelPitchRange,
                traverseDegPerTick = mainDef.turnSpeed,
                initialYawDeg = initialYawDeg,
                seatYawRangeDeg = seatYawRange,
                mainTurretId = mainDef.id,
                yawBone = mainDef.yawBone,
                pitchBone = mainDef.pitchBone,
                boneCubes = { bone -> vehicle?.boneRuntime?.bindCubes(bone) },
                isUnderBone = { bone, ancestor -> vehicle?.boneRuntime?.isBoneUnder(bone, listOf(ancestor)) == true },
                mountPitchDeg = mainRuntime?.mountPitch ?: 0f,
                mountRollDeg = mainRuntime?.mountRoll ?: 0f,
            ),
            chassisCenter,
            mechanism,
        )
    }

    /** Capture bind geometry and retain the cube mapping for animated chassis parts. */
    private fun resolveCollisionParts(
        vehicle: VehicleEntity?,
        data: DefaultVehicleData?,
        reference: Vec3?,
        settings: VehiclePhysicsSettings,
        model: VehiclePhysicsModel?,
        vehicleId: String = "",
    ): List<CollisionPart> {
        if (data == null) return emptyList()
        val obbSource = vehicle?.obb?.takeIf { it.isNotEmpty() } ?: data.obb
        val runtime = vehicle?.boneRuntime
        return resolveLocalCollisionParts(
            obbSource = obbSource,
            engineType = model?.controlEngine(data.engineType) ?: data.engineType,
            turrets = data.turrets,
            reference = reference,
            settings = settings,
            detailedAirHull = model?.isAir == true,
            separateGear = model?.isAir == true && data.wheels.any { wheel ->
                wheel.resolvePosition { runtime?.bindPivotData(it) } != null
            },
            vehicleId = vehicleId,
            fallbackWidth = vehicle?.bbWidth?.toDouble() ?: 1.0,
            fallbackHeight = vehicle?.bbHeight?.toDouble() ?: 2.0,
            fallbackHullBox = vehicle?.getFallbackHullBox(),
            bindCubes = { bone -> vehicle?.boneRuntime?.bindCubes(bone) },
            isBoneUnder = { bone, ancestors -> vehicle?.boneRuntime?.isBoneUnder(bone, ancestors) == true },
            syncedBones = data.syncedBones,
        )
    }

    /**
     * 判定某空中载具 OBB 骨骼是否属于独立起落架/机轮碰撞盒。
     * 当空中载具已解析出独立 `Wheels` 起落架站位时，跳过此类静态 OBB 盒以防止与缓冲起落架双套打架。
     */
    internal fun isAirLandingGearObbBone(bone: String): Boolean =
        bone.contains("gear", ignoreCase = true) || bone.contains("wheel", ignoreCase = true)

    /** 计算旋转碰撞盒在模型空间中的世界 Y 轴最低高度，用于识别 bind-pose 插入地下的驻锄/支腿活动盒。 */
    private fun rotatedCubeMinY(center: Vec3, half: Vec3, rotation: Quaternionf): Double {
        val m = org.joml.Matrix3f().rotation(rotation)
        val extentY = abs(m.m01.toDouble()) * half.x + abs(m.m11.toDouble()) * half.y + abs(m.m21.toDouble()) * half.z
        return center.y - extentY
    }

    /**
     * 纯局部 OBB → Bullet [CollisionPart] 解析器（免疫实体朝向 `yRot/yRotO`、俯仰、滚转与瞬时动画污染，
     * 与 SBW 原版载具 OBB 局部几何 1:1 对齐，支持任意附属模组载具）。
     */
    fun resolveLocalCollisionParts(
        obbSource: List<OBBInfo>,
        engineType: EngineType?,
        turrets: List<TurretInfo>,
        reference: Vec3? = null,
        settings: VehiclePhysicsSettings,
        detailedAirHull: Boolean = false,
        vehicleId: String = "",
        fallbackWidth: Double = 1.0,
        fallbackHeight: Double = 2.0,
        fallbackHullBox: Pair<Vec3, Vec3>? = settings.fallbackHullSize?.let { half ->
            half to (settings.fallbackHullCenter ?: Vec3(0.0, half.y, 0.0))
        },
        bindCubes: (String) -> List<VehicleSkeleton.BindCube>? = { null },
        isBoneUnder: (String, Collection<String>) -> Boolean = { _, _ -> false },
        separateGear: Boolean = false,
        syncedBones: Collection<String> = emptyList(),
    ): List<CollisionPart> {
        val chassisOrigin = reference ?: Vec3(0.0, fallbackHeight / 2.0, 0.0)
        val turretBones = turrets.flatMap { listOfNotNull(it.yawBone, it.pitchBone) }.filter { it.isNotBlank() }
        val isStaticTurret = settings.model?.isStaticTurret == true ||
            engineType == EngineType.FIXED ||
            VehiclePhysicsAllowlist.isStaticTurretRegistered(vehicleId)
        val isMobileGroundHull = !isStaticTurret && (
            engineType == EngineType.TRACK ||
                engineType == EngineType.WHEEL ||
                engineType == EngineType.WHEELCHAIR
            )
        val nonWheelHullBoneCount = if (isMobileGroundHull) {
            obbSource.count {
                it.part != OBB.Part.INTERACTIVE &&
                    it.part != OBB.Part.WHEEL_LEFT &&
                    it.part != OBB.Part.WHEEL_RIGHT &&
                    it.part != OBB.Part.TURRET &&
                    it.turretId.isNullOrBlank()
            }
        } else {
            0
        }

        val detailedGroundHull = (
            engineType == EngineType.TRACK ||
                engineType == EngineType.WHEEL ||
                engineType == EngineType.SHIP ||
                detailedAirHull ||
                isStaticTurret
            ) &&
            obbSource.any {
                it.part != OBB.Part.INTERACTIVE &&
                    it.part != OBB.Part.WHEEL_LEFT &&
                    it.part != OBB.Part.WHEEL_RIGHT &&
                    it.part != OBB.Part.TURRET &&
                    it.turretId.isNullOrBlank() &&
                    (it.transform == null || it.transform.equals("default", true))
            }

        val parts = ArrayList<CollisionPart>()
        for ((obbIndex, info) in obbSource.withIndex()) {
            if (info.part == OBB.Part.INTERACTIVE) continue
            val transform = info.transform?.lowercase() ?: "default"
            val bone = info.bone
            val isTurretBox = info.part == OBB.Part.TURRET ||
                !info.turretId.isNullOrBlank() ||
                transform.startsWith("turret") ||
                transform.startsWith("barrel") ||
                transform.contains("weapon") ||
                (bone != null && turretBones.isNotEmpty() && isBoneUnder(bone, turretBones))
            if ((settings.articulationEnabled && isTurretBox) ||
                transform.contains("weapon") ||
                info.part == OBB.Part.WHEEL_LEFT ||
                info.part == OBB.Part.WHEEL_RIGHT
            ) continue
            // Only omit gear/wheel OBBs when the air landing-gear assembly actually has stations to carry them.
            if (separateGear && bone != null && isAirLandingGearObbBone(bone)) continue

            if (bone != null) {
                val cubes = bindCubes(bone)
                if (!cubes.isNullOrEmpty()) {
                    val isDeployableGroundAttachment = isMobileGroundHull && (
                        (syncedBones.isNotEmpty() && (bone in syncedBones || isBoneUnder(bone, syncedBones))) ||
                            (nonWheelHullBoneCount > 1 && !bone.equals("obb_body", ignoreCase = true) && info.part != OBB.Part.MAIN_ENGINE)
                        )
                    if (isDeployableGroundAttachment) {
                        val penetratesGroundPlane = cubes.any { cube ->
                            val h = cube.halfExtents
                            val c = cube.center
                            if (!h.isFinite || !c.isFinite || h.x <= .001 || h.y <= .001 || h.z <= .001) {
                                false
                            } else {
                                val rot = Quaternionf(
                                    cube.rotation.x.toFloat(), cube.rotation.y.toFloat(),
                                    cube.rotation.z.toFloat(), cube.rotation.w.toFloat(),
                                ).takeIf { it.isFinite && it.lengthSquared() > 1e-6f }?.normalize() ?: Quaternionf()
                                rotatedCubeMinY(Vec3(c.x, c.y, c.z), Vec3(h.x, h.y, h.z), rot) <= 0.05
                            }
                        }
                        if (penetratesGroundPlane) continue
                    }
                    for ((index, cube) in cubes.withIndex()) {
                        val h = cube.halfExtents
                        val c = cube.center
                        if (!h.isFinite || !c.isFinite || h.x <= .001 || h.y <= .001 || h.z <= .001) continue
                        val rot = Quaternionf(
                            cube.rotation.x.toFloat(), cube.rotation.y.toFloat(),
                            cube.rotation.z.toFloat(), cube.rotation.w.toFloat()
                        ).takeIf { it.isFinite && it.lengthSquared() > 1e-6f }?.normalize() ?: Quaternionf()
                        parts += CollisionPart(
                            half = Vec3(h.x, h.y, h.z),
                            center = Vec3(c.x, c.y, c.z).subtract(chassisOrigin).subtract(settings.centerOfMassOffset),
                            rotation = rot,
                            obbIndex = obbIndex,
                            cubeIndex = index,
                        )
                    }
                    continue
                }
            }

            val half = info.size
            if (!half.x.isFinite() || !half.y.isFinite() || !half.z.isFinite() ||
                half.x <= .001 || half.y <= .001 || half.z <= .001
            ) continue
            parts += CollisionPart(
                half = half,
                center = info.position.subtract(chassisOrigin).subtract(settings.centerOfMassOffset),
                obbIndex = obbIndex,
                rotation = Quaternionf()
                    .rotateY(Math.toRadians(info.customRotate.y).toFloat())
                    .rotateX(Math.toRadians(info.customRotate.x).toFloat())
                    .rotateZ(Math.toRadians(info.customRotate.z).toFloat()),
            )
        }

        // 无静态底盘 OBB 的载具按各自实体几何生成贴合底盘盒（轮式小车留出车轮间隙，固定炮台贴地稳固）
        if (parts.isEmpty()) {
            val explicitFallback = fallbackHullBox ?: settings.fallbackHullSize?.let { half ->
                half to (settings.fallbackHullCenter ?: Vec3(0.0, half.y, 0.0))
            }
            when {
                explicitFallback != null -> {
                    val (half, center) = explicitFallback
                    parts += CollisionPart(
                        half = half,
                        center = center.subtract(chassisOrigin).subtract(settings.centerOfMassOffset),
                    )
                }
                engineType == EngineType.DRONE || engineType == EngineType.FPV_DRONE -> {
                    parts += CollisionPart(
                        half = Vec3(0.28, 0.08, 0.28),
                        center = Vec3(0.0, 0.08 - chassisOrigin.y, 0.0).subtract(settings.centerOfMassOffset),
                    )
                }
                engineType == EngineType.WHEELCHAIR -> {
                    parts += CollisionPart(
                        half = Vec3(0.36, 0.34, 0.36),
                        center = Vec3(0.0, 0.58 - chassisOrigin.y, 0.0).subtract(settings.centerOfMassOffset),
                    )
                }
                isStaticTurret -> {
                    val hx = max(fallbackWidth * 0.46, 0.22)
                    val hy = max(fallbackHeight * 0.48, 0.22)
                    parts += CollisionPart(
                        half = Vec3(hx, hy, hx),
                        center = Vec3(0.0, hy - chassisOrigin.y, 0.0).subtract(settings.centerOfMassOffset),
                    )
                }
            }
        }
        return parts
    }

    fun begin(entity: Entity) {
        if (entity.isRemoved) return
        // Non-vehicle entities never own a body, so they must not touch the
        // physics level on every baseTick.
        if (entity !is VehicleEntity && entity !is TurretWreckEntity) return
        val level = entity.level()
        val physics = registerShutdownParticipant(level) ?: return
        // Only consume a snapshot that belongs to this instance. A new instance
        // with the same UUID must not erase a save that the leaving instance
        // has not written yet.
        chunkUnloadState.computeIfPresent(entity.uuid) { _, parked ->
            if (parked.source === entity) null else parked
        }
        val resolvedModel = (entity as? VehicleEntity)?.let(::admittedModel)
        if (entity is VehicleEntity && resolvedModel == null) {
            if (bodies.containsKey(entity)) remove(entity)
            return
        }
        val existingBody = bodies[entity]
        val handle = existingBody ?: run {
            val vehicleId = VehicleData.getRegistryId(entity.type)
            if (MinecraftForge.EVENT_BUS.post(VehiclePhysicsEvent.RegisterBody(entity, vehicleId, resolvedModel))) {
                return
            }
            bodies.computeIfAbsent(entity) {
                closeFutures[entity.uuid]?.let { previous ->
                    if (previous.isDone) closeFutures.remove(entity.uuid, previous)
                }
                val restored = saved.remove(entity)
                val relocated = restored != null && restored.position.distanceToSqr(entity.position()) > .0001
                val state = if (restored != null && !relocated) restored.copy(position = entity.position()) else RigidState(0, 0, entity.position(), rotation(entity),
                    if (relocated) Vec3.ZERO else VehiclePhysicsUnits.velocity(entity.deltaMovement), Vec3.ZERO, false)
                val spec = buildSpec(entity, state, resolvedModel)
                val server = (level as? ServerLevel)?.server
                val onSnapshotReady: (() -> Unit)? = server?.let { srv -> { srv.execute { flushSnapshot(entity) } } }
                VehicleBody(physics, SparkPhysics.host(entity), spec, state, onSnapshotReady).also { body ->
                    bodyLevels[body] = level
                    body.physics.submitTask("vehicle body create ${spec.diagnosticName}", PPhase.FRAME_PRE) {
                        body.create()
                    }.whenComplete { _, error ->
                        if (error != null) {
                            Mod.LOGGER.error("Vehicle body create failed for {}", spec.diagnosticName, error)
                            body.markAssemblyFailed()
                        }
                    }
                }
            }
        }
        if (handle.assemblyFailed) {
            // Stay managed until teardown finishes so a retry cannot build a
            // second assembly on top of the one being rolled back.
            if (!handle.closeInProgress()) observeClose(handle)
            return
        }
        val pendingSnapshot = pendingSnapshots.remove(entity)
        if (pendingSnapshot != null) {
            if (handle.presented) handle.acceptSnapshot(pendingSnapshot)
            else {
                handle.authoritative = pendingSnapshot.rigid
                handle.authoritativeRender = pendingSnapshot.render
            }
        }
        handle.maintainArticulatedTerrain()
        if (!handle.ready) {
            // Body creation runs on Spark's worker. Until it is inserted, the
            // vanilla Entity tick must not accumulate gravity or steering
            // velocity that would be handed to Bullet as a large first-step
            // impulse. Keep the entity at its placement pose and let Bullet
            // start the simulation from a clean zero velocity.
            writing.add(entity)
            try {
                entity.deltaMovement = Vec3.ZERO
            } finally {
                writing.remove(entity)
            }
            return
        }

        // 若当前实体正作为乘客骑乘于另一载具上（例如迫击炮被轮椅吸上座位），物理体跟随载体而不反拉实体
        if (entity.isPassenger) {
            if (!entity.level().isClientSide) {
                val followState = handle.state.copy(
                    position = entity.position(),
                    rotation = rotation(entity),
                    velocity = Vec3.ZERO,
                    angularVelocity = Vec3.ZERO,
                )
                handle.physics.submitImmediateTask(PPhase.FRAME_PRE) { handle.reset(followState) }
            }
            appliedPositions[entity] = entity.position()
            appliedRotations[entity] = rotation(entity)
            if (entity is VehicleEntity) {
                appliedEuler[entity] = VehiclePoseGuard.EulerPose(entity.yRot, entity.xRot, entity.roll)
            }
            return
        }

        val previous = appliedPositions[entity]
        val entityRotation = rotation(entity)
        val appliedRotation = appliedRotations[entity]
        val lastEuler = appliedEuler[entity]
        val preserveEntityAngles = handle.staticTurretSpec?.preserveEntityAngles == true
        // Compare against what this thread last wrote, not the asynchronously
        // advancing Bullet pose. Normal pitch/yaw motion—or Euler wraparound
        // at gimbal-lock pitch while overturned—must never reset the tree.
        val externallyRotated = when {
            preserveEntityAngles -> false
            entity is VehicleEntity && lastEuler != null ->
                VehiclePoseGuard.externallyRotatedWithQuaternion(
                    VehiclePoseGuard.EulerPose(entity.yRot, entity.xRot, entity.roll),
                    lastEuler,
                    appliedRotation,
                )
            appliedRotation != null ->
                VehiclePoseGuard.externallyRotated(entityRotation, appliedRotation)
            else -> false
        }
        val liveSnapshot = if (handle.presented) handle.snapshotTimeline.sample() else null
        val liveState = liveSnapshot?.rigid ?: handle.state
        val liveRender = liveSnapshot?.render ?: handle.renderState
        if (!entity.level().isClientSide && previous != null &&
            (entity.position().distanceToSqr(previous) > 1.0 || externallyRotated)
        ) {
            val reset = liveState.copy(position = entity.position(), rotation = entityRotation,
                angularVelocity = Vec3.ZERO)
            // The reset may close and rebuild the tree; it runs in FRAME_PRE like creation and teardown (0189).
            handle.physics.submitImmediateTask(PPhase.FRAME_PRE) { handle.reset(reset) }
        }
        // The client never simulates the vehicle; it only interpolates toward
        // the last snapshot the server published.
        val allowGearSyncBack = entity.level().isClientSide || liveState.sequence >= sequence(entity)
        apply(
            entity = entity,
            state = liveState,
            smooth = entity.level().isClientSide && !handle.presented,
            render = liveRender,
            advanceRenderHistory = !entity.level().isClientSide || !handle.presented,
            syncGearCommand = allowGearSyncBack,
        )
        if (entity.level().isClientSide && handle.presented) {
            handle.snapshotTimeline.sample(0f)?.rigid?.let { start ->
                restoreEntityInterpolationStart(entity, start)
            }
        }
        appliedPositions[entity] = entity.position()
        appliedRotations[entity] = rotation(entity)
        if (entity is VehicleEntity) {
            appliedEuler[entity] = VehiclePoseGuard.EulerPose(entity.yRot, entity.xRot, entity.roll)
        }
        if (!entity.level().isClientSide) {
            var maxImpact = 0.0
            var dominantClosing = 0.0
            var dominantNormalY = 1.0
            var dominantOther: Entity? = null
            val struck = HashMap<LivingEntity, Double>()
            while (true) {
                val event = handle.impacts.poll() ?: break
                val contact = event.contact
                val closing = contact.closingSpeed.coerceAtLeast(0.0)
                val effectiveImpact = min(contact.normalImpulse / handle.mass.toDouble(), closing)
                if (effectiveImpact >= maxImpact) {
                    maxImpact = effectiveImpact
                    dominantClosing = closing
                    dominantNormalY = contact.normal.y
                    dominantOther = event.otherOwner as? Entity
                }
                val other = event.otherOwner as? LivingEntity
                if (other != null && (other !is Player || !other.isSpectator))
                    struck[other] = max(struck[other] ?: 0.0, contact.closingSpeed)
            }
            if (entity is VehicleEntity && entity.collisionCoolDown <= 0) {
                struck.forEach { (other, reportedSpeed) ->
                    // The physics proxy can be a tick behind a carried mob. Its normal speed
                    // cannot exceed the actual relative speed at the supporting deck point.
                    val relative = VehicleDeckCarry.relativeImpact(entity, other)
                    val speed = if (relative == null) reportedSpeed else min(reportedSpeed, relative.length() * 20.0)
                    if (speed > 6.0 && other.isAlive && other.vehicle !== entity) {
                        other.hurt(ModDamageTypes.causeVehicleStrikeDamage(entity.level().registryAccess(), entity,
                            entity.firstPassenger ?: entity), ((speed - 6.0).pow(2) * .5).toFloat())
                    }
                }
            }
            if (entity is VehicleEntity) {
                val upY = VehiclePoseGuard.chassisUpY(liveState.rotation)
                val impactCancelled = maxImpact > 0.0 && MinecraftForge.EVENT_BUS.post(
                    VehiclePhysicsEvent.Impact(
                        entity = entity,
                        effectiveImpactMps = maxImpact,
                        closingSpeedMps = dominantClosing,
                        contactNormalY = dominantNormalY,
                        chassisUpY = upY.toDouble(),
                        otherEntity = dominantOther,
                    ),
                )
                val bodyAirSpec = handle.airSpec
                if (!impactCancelled && bodyAirSpec != null && maxImpact > 0.0) {
                    // 自杀/挂弹无人机发生物理撞击时，触发挂载系统的引爆检测（RPG/C4/迫击炮弹）
                    if (entity.isDroneEngine && previous != null && maxImpact > 1.8) {
                        val impactMotion = entity.position().subtract(previous)
                        val prevH = entity.horizontalCollision
                        val prevV = entity.verticalCollision
                        entity.horizontalCollision = abs(dominantNormalY) < 0.72
                        entity.verticalCollision = abs(dominantNormalY) >= 0.72
                        try {
                            entity.mounts.onImpact(previous, impactMotion)
                        } finally {
                            entity.horizontalCollision = prevH
                            entity.verticalCollision = prevV
                        }
                        if (entity.isRemoved) return
                    }
                    val outcome = AirImpactClassifier.classifyHullImpact(
                        kind = bodyAirSpec.kind,
                        gearLayout = bodyAirSpec.gearLayout,
                        effectiveImpactMps = maxImpact,
                        closingSpeedMps = dominantClosing,
                        contactNormalY = dominantNormalY,
                        chassisUpY = upY.toDouble(),
                        gearDeploy = handle.currentAirGearDeploy,
                        maxHealth = entity.getMaxHealth(),
                        currentHealth = entity.health,
                        isWreck = entity.isWreck,
                        sympatheticDetonated = entity.sympatheticDetonated,
                    )
                    if (outcome.spawnScrapeSparks && entity.tickCount % 3 == 0) {
                        (entity.level() as? ServerLevel)?.sendParticles(
                            ParticleTypes.CRIT,
                            entity.x,
                            entity.y + 0.15,
                            entity.z,
                            4,
                            0.6,
                            0.1,
                            0.6,
                            0.12,
                        )
                    }
                    val allowImpactDamage = entity.collisionCoolDown <= 0 ||
                        outcome.severity == AirImpactSeverity.CATASTROPHIC_CRASH
                    if (allowImpactDamage && outcome.damageAmount > 0.1f) {
                        entity.collisionCoolDown = outcome.cooldownTicks
                        if (outcome.severity == AirImpactSeverity.CATASTROPHIC_CRASH) {
                            entity.crash = true
                        }
                        entity.hurt(
                            ModDamageTypes.causeVehicleStrikeDamage(entity.level().registryAccess(), entity, entity.lastDriver ?: entity),
                            outcome.damageAmount,
                        )
                    }
                } else if (!impactCancelled && entity.collisionCoolDown <= 0) {
                    val threshold = if (upY < VehiclePoseGuard.OVERTURN_ENTER_UP_Y) {
                        OVERTURNED_SELF_HURT_IMPACT_MPS
                    } else {
                        GROUND_SELF_HURT_IMPACT_MPS
                    }
                    if (maxImpact > threshold) {
                        entity.collisionCoolDown = 12
                        val rawDamage = ((maxImpact - threshold).pow(2) * .25).toFloat()
                        val cappedDamage = min(rawDamage, entity.getMaxHealth() * 0.25f)
                        if (cappedDamage > 0.1f) {
                            entity.hurt(
                                ModDamageTypes.causeVehicleStrikeDamage(entity.level().registryAccess(), entity, entity.lastDriver ?: entity),
                                cappedDamage,
                            )
                        }
                    }
                }
            }
            if (entity is TurretWreckEntity && maxImpact > 4.0 && entity.collisionCoolDown <= 0) {
                entity.collisionCoolDown = 4
                entity.hurt(ModDamageTypes.causeVehicleStrikeDamage(entity.level().registryAccess(), entity, entity),
                    ((maxImpact - 4.0).pow(2) * .3).toFloat())
            }
            val now = System.nanoTime()
            if ((handle.trackedVehicle || handle.wheeledMultibody || handle.airMultibody) &&
                now >= (progressReports[handle.physics] ?: 0L)
            ) {
                progressReports[handle.physics] = now + 2_000_000_000L
                val frame = handle.physics.latestFrame
                Mod.LOGGER.info("[vehicle-physics-progress] vehicle={} state={} progress={} lagMs={} frameAgeMs={} frameMs={} metrics={}",
                    entity.uuid, handle.physics.state, handle.physics.stepProgress, handle.physics.stepProgress.lagSeconds * 1000,
                    (now - frame.completedAtNanos) / 1e6, frame.stepNanos / 1e6, frame.metrics)
            }
            flushSnapshot(entity)
        }
    }

    private fun apply(
        entity: Entity,
        state: RigidState,
        smooth: Boolean,
        render: VehiclePhysicsRenderState? = null,
        advanceRenderHistory: Boolean = false,
        syncGearCommand: Boolean = true,
    ) {
        if (!state.position.finite() || !state.velocity.finite()) return
        writing.add(entity)
        try {
            val distance = entity.position().distanceToSqr(state.position)
            entity.setPos(if (smooth && distance < 256) entity.position().lerp(state.position, .5) else state.position)
            entity.deltaMovement = VehiclePhysicsUnits.motion(state.velocity)
            entity.setOnGround(state.grounded)
            entity.verticalCollisionBelow = state.grounded
            val q = if (smooth) rotation(entity).slerp(state.rotation, .5f) else Quaternionf(state.rotation)
            if (entity is VehicleEntity) {
                val preserveEntityAngles = bodies[entity]?.staticTurretSpec?.preserveEntityAngles == true
                if (!preserveEntityAngles) {
                    entity.physicsRotation = Quaternionf(q)
                    val angles = q.getEulerAnglesYXZ(org.joml.Vector3f())
                    entity.yRot = -Math.toDegrees(angles.y.toDouble()).toFloat()
                    entity.xRot = Math.toDegrees(angles.x.toDouble()).toFloat()
                    entity.setZRot(Math.toDegrees(angles.z.toDouble()).toFloat())
                }
                render?.air?.let { air ->
                    applyAirRenderState(
                        vehicle = entity,
                        air = air,
                        airSpec = bodies[entity]?.airSpec,
                        advanceHistory = advanceRenderHistory,
                        syncGearCommand = syncGearCommand,
                    )
                }
                entity.updateOBB()
            } else if (entity is TurretWreckEntity) entity.setQuaternion(org.joml.Quaterniond(q))
        } finally { writing.remove(entity) }
    }

    private fun applyAirRenderState(
        vehicle: VehicleEntity,
        air: AirRenderState,
        airSpec: AirPhysicsSpec?,
        advanceHistory: Boolean,
        syncGearCommand: Boolean,
    ) {
        val twoPi = (Math.PI * 2.0).toFloat()
        val mod = ((air.rotorPhaseRad % twoPi) + twoPi) % twoPi
        val baseWrapped = ((vehicle.propellerRot % twoPi) + twoPi) % twoPi
        var phaseDelta = mod - baseWrapped
        if (air.rotorRpm > 0.05f) {
            // 高速螺旋桨/旋翼单 tick 可前进超过 π 弧度，沿正转方向展开 (0, 2π] 防止车轮倒转错觉
            if (phaseDelta < -0.15f) phaseDelta += twoPi
        } else {
            if (phaseDelta > Math.PI.toFloat()) phaseDelta -= twoPi
            if (phaseDelta < -Math.PI.toFloat()) phaseDelta += twoPi
        }

        if (advanceHistory) {
            vehicle.propellerRotO = vehicle.propellerRot
            val turns = floor((vehicle.propellerRotO / twoPi).toDouble()).toFloat() * twoPi
            if (turns != 0f) {
                vehicle.propellerRotO -= turns
                vehicle.propellerRot -= turns
            }
            vehicle.flap1LRotO = vehicle.flap1LRot
            vehicle.flap1RRotO = vehicle.flap1RRot
            vehicle.flap1L2RotO = vehicle.flap1L2Rot
            vehicle.flap1R2RotO = vehicle.flap1R2Rot
            vehicle.flap2LRotO = vehicle.flap2LRot
            vehicle.flap2RRotO = vehicle.flap2RRot
            vehicle.flap3RotO = vehicle.flap3Rot
        }

        vehicle.propellerRot += phaseDelta
        val airKind = airSpec?.kind
        vehicle.synchedPropellerRot = when {
            airKind == AirCraftKind.HELICOPTER ||
                vehicle.computed().engineType == EngineType.HELICOPTER ->
                (air.rotorRpm * 0.12f).coerceIn(0f, 0.14f)
            airKind == AirCraftKind.FPV_DRONE ||
                vehicle.computed().engineType == EngineType.FPV_DRONE ->
                (air.rotorRpm * 0.18f).coerceIn(0f, 0.20f)
            airKind == AirCraftKind.DRONE ||
                vehicle.computed().engineType == EngineType.DRONE ->
                air.rotorRpm.coerceIn(0f, 1f)
            else -> air.rotorRpm
        }

        if (syncGearCommand) {
            vehicle.gearUp = air.gearUpCommanded
        }
        val gearClosed = (1f - air.gearDeploy).coerceIn(0f, 1f)
        vehicle.synchedGearRot = gearClosed

        vehicle.flap1LRot = air.flapAileronL
        vehicle.flap1RRot = air.flapAileronR
        vehicle.flap1L2Rot = air.flapAileronL
        vehicle.flap1R2Rot = air.flapAileronR
        vehicle.flap2LRot = air.flapElevatorL
        vehicle.flap2RRot = air.flapElevatorR
        vehicle.flap3Rot = air.flapRudder
        vehicle.planeBreak = air.airbrakeDeg
        val eng = vehicle.computed().engineType
        if (eng == EngineType.AIRSHIP || eng == EngineType.SHIP) {
            vehicle.rudderRot = (-air.flapRudder / 28f).coerceIn(-1f, 1f)
        }
    }

    private fun engineNumber(vehicle: VehicleEntity, key: String, fallback: Double): Double =
        vehicle.computed().engineInfo[key]?.jsonPrimitive?.doubleOrNull?.takeIf { it.isFinite() } ?: fallback

    /** Only the server game tick accounts for shaft demand; packet refreshes never bill energy. */
    fun control(vehicle: VehicleEntity, action: () -> Unit) {
        val model = admittedModel(vehicle)
        val handle = bodies[vehicle]?.takeIf { it.ready }
        if (model == null || handle == null) {
            vehicle.helicopterEngine?.stop(vehicle)
            vehicle.groundEngine?.stop()
            vehicle.groundRunningSound?.stop()
            return
        }
        val motion = vehicle.deltaMovement
        val origin = vehicle.position()
        val q = rotation(vehicle)
        val originalYaw = vehicle.yRot
        val originalPitch = vehicle.xRot
        val originalRoll = vehicle.roll
        val originalOnGround = vehicle.onGround()
        val sparkGrounded = handle.state.grounded
        val hasPassenger = vehicle.getActiveDriver() != null
        val forwardInput = vehicle.forwardInputDown
        val backwardInput = vehicle.backInputDown
        val leftInput = vehicle.leftInputDown
        val rightInput = vehicle.rightInputDown
        val upInput = vehicle.upInputDown
        val downInput = vehicle.downInputDown
        capturing.add(vehicle)
        try {
            vehicle.setOnGround(sparkGrounded)
            val engine = model.controlEngine(vehicle.computed().engineType)
            if (engine != EngineType.HELICOPTER) action()
            val ground = handle.groundVehicle
            val groundMotor = ground && engine.usesGroundMotor
            if (!handle.clientSide) {
                if (engine == EngineType.HELICOPTER) {
                    val motor = vehicle.helicopterEngine ?: HelicopterEngine(vehicle.computed().engineInfo).also {
                        vehicle.helicopterEngine = it
                    }
                    motor.tick(vehicle, handle.renderState.air, hasPassenger)
                } else vehicle.helicopterEngine?.let {
                    it.stop(vehicle)
                    vehicle.helicopterEngine = null
                }
                if (groundMotor && hasPassenger) {
                    val motor = vehicle.groundEngine ?: GroundEngine().also { vehicle.groundEngine = it }
                    motor.tick(vehicle, handle.animatedBelt?.lastTransmission ?: handle.wheeledTree?.lastTransmission,
                        handle.wheeledTree?.chair)
                } else vehicle.groundEngine?.stop()
                if (groundMotor && !vehicle.isRemoved) {
                    val sound = vehicle.groundRunningSound ?: GroundRunningSound(handle.trackedVehicle, vehicle.computed().engineInfo).also {
                        vehicle.groundRunningSound = it
                    }
                    val motion = handle.animatedBelt?.contactMotion ?: handle.wheeledTree?.contactMotion ?: GroundContactMotion.REST
                    sound.tick(vehicle, motion, sparkGrounded, handle.state.velocity.horizontalDistance(),
                        handle.amphibiousSpec != null, handle.renderState.tracked,
                        handle.animatedBelt?.groundSlip ?: handle.wheeledTree?.groundSlip ?: 0f)
                } else vehicle.groundRunningSound?.stop()
            }
            val mode = when {
                handle.trackedVehicle -> VehicleControlMode.GROUND_TRACK
                ground -> VehicleControlMode.GROUND_WHEEL
                handle.flightVehicle -> VehicleControlMode.FLIGHT
                else -> VehicleControlMode.PASSIVE
            }
            val activeInput = forwardInput || backwardInput || leftInput || rightInput || upInput || downInput
            val power = if (groundMotor) 0.0 else vehicle.power.toDouble().coerceIn(-1.25, 3.0)
            val hasEnergy = !vehicle.hasEnergyStorage() || vehicle.energy > 0
            val engineActive = when (engine) {
                EngineType.HELICOPTER -> HelicopterEngine.active(vehicle, hasPassenger, hasEnergy)
                EngineType.TRACK, EngineType.WHEEL, EngineType.WHEELCHAIR -> GroundEngine.canRun(vehicle, hasPassenger, hasEnergy)
                EngineType.DRONE -> !vehicle.isWreck && hasEnergy && (!sparkGrounded || upInput)
                EngineType.FPV_DRONE -> !vehicle.isWreck && hasEnergy &&
                    (hasPassenger && (activeInput || abs(power) > .001 || vehicle.engineStartOver) || (!sparkGrounded && vehicle.engineStartOver))
                EngineType.AIRSHIP -> !vehicle.isWreck && hasEnergy && hasPassenger && (activeInput || abs(power) > .001)
                EngineType.SHIP -> !vehicle.isWreck && hasEnergy && hasPassenger && (activeInput || abs(power) > .001)
                else -> hasPassenger && !vehicle.isWreck &&
                    (activeInput || abs(power) > .001 || vehicle.engineStartOver) && hasEnergy
            }
            val turretCmd = resolveTurretControl(vehicle)

            val command = if (ground) {
                val keySteer = keyThrottle(rightInput, leftInput).toDouble()
                val steering = computeGroundSteer(vehicle, engine, keySteer)
                val differentialKey = if (handle.trackedVehicle) "TrackDifferential" else "WheelDifferential"
                val differential = engineNumber(vehicle, differentialKey, .35).coerceIn(0.0, 1.5)
                // Keep throttle independent of differential steering, including zero-speed pivots.
                val manualChair = engine == EngineType.WHEELCHAIR && GroundEngine.manualChair(vehicle, hasPassenger, hasEnergy)
                val keys = if (manualChair) 0.0 else keyThrottle(forwardInput, backwardInput).toDouble()
                val centerDrive = if (groundMotor || handle.wheeledMultibody) keys else power.coerceIn(-1.25, 1.25)
                val turnDrive = (steering * differential).coerceIn(-1.5, 1.5)
                // +steering is a right turn: the left contact group drives
                // faster and the right group slower.
                val leftDrive = centerDrive + turnDrive
                val rightDrive = centerDrive - turnDrive
                val isJumpWheeled = vehicle.canGroundJump()
                val amphibiousInput = buildAmphibiousWaterInput(vehicle, handle)
                DriveFrame(
                    sequence = sequence(vehicle),
                    mode = mode,
                    leftDrive = leftDrive,
                    rightDrive = rightDrive,
                    centerDrive = centerDrive,
                    targetSpeed = targetSpeed(vehicle, reversing = centerDrive < 0.0),
                    steering = steering,
                    chairRoll = if (engine == EngineType.WHEELCHAIR) keySteer else 0.0,
                    manualChair = manualChair,
                    turretYaw = turretCmd.turretYawRad,
                    barrelPitch = turretCmd.barrelPitchRad,
                    turretControlled = turretCmd.controlled,
                    turretWorldAimDir = turretCmd.worldAimDir,
                    turretStabilizer = turretCmd.stabilizerType,
                    directTurretInput = turretCmd.direct,
                    engineActive = engineActive,
                    awake = engineActive || (manualChair && steering != 0.0) || !sparkGrounded || (amphibiousInput?.hasWater == true),
                    brake = if (isJumpWheeled) downInput else upInput,
                    amphibiousInput = amphibiousInput,
                )
            } else if (handle.airMultibody) {
                val airInput = buildAirControlInput(
                    vehicle = vehicle,
                    engine = engine,
                    engineActive = engineActive,
                    hasPassenger = hasPassenger,
                    applyLoiterPower = true,
                )
                if (!vehicle.level().isClientSide && vehicle.isInFluidType && engine != EngineType.AIRSHIP) {
                    val submergedEnough = engine != EngineType.HELICOPTER ||
                        VehicleVecUtils.getSubmergedHeight(vehicle) > 0.5 * vehicle.bbHeight
                    val lastDitch = airFluidDitchTick[vehicle]
                    if (submergedEnough && AirImpactClassifier.canApplyDitching(vehicle.tickCount, lastDitch)) {
                        airFluidDitchTick[vehicle] = vehicle.tickCount
                        val vel = handle.state.velocity
                        handle.impulse(vel.scale(-0.38 * handle.mass.toDouble()))
                        val ditchOutcome = AirImpactClassifier.classifyFluidDitching(
                            speedMps = vel.length(),
                            maxHealth = vehicle.getMaxHealth(),
                            currentHealth = vehicle.health,
                            isWreck = vehicle.isWreck,
                            sympatheticDetonated = vehicle.sympatheticDetonated,
                        )
                        if (ditchOutcome.damageAmount > 0.1f) {
                            vehicle.crash = true
                            vehicle.hurt(
                                ModDamageTypes.causeVehicleStrikeDamage(
                                    vehicle.level().registryAccess(),
                                    vehicle,
                                    vehicle.firstPassenger ?: vehicle,
                                ),
                                ditchOutcome.damageAmount,
                            )
                        }
                    }
                }
                DriveFrame(
                    sequence = sequence(vehicle),
                    mode = VehicleControlMode.FLIGHT,
                    turretYaw = turretCmd.turretYawRad,
                    barrelPitch = turretCmd.barrelPitchRad,
                    turretControlled = turretCmd.controlled,
                    turretWorldAimDir = turretCmd.worldAimDir,
                    turretStabilizer = turretCmd.stabilizerType,
                    engineActive = engineActive,
                    awake = engineActive || !sparkGrounded || engine == EngineType.AIRSHIP,
                    brake = airInput.brakeInput,
                    airInput = airInput,
                )
            } else if (handle.shipMultibody) {
                val shipInput = buildShipControlInput(
                    vehicle = vehicle,
                    handle = handle,
                    engineActive = engineActive,
                    hasPassenger = hasPassenger,
                )
                DriveFrame(
                    sequence = sequence(vehicle),
                    mode = VehicleControlMode.PASSIVE,
                    turretYaw = turretCmd.turretYawRad,
                    barrelPitch = turretCmd.barrelPitchRad,
                    turretControlled = turretCmd.controlled,
                    turretWorldAimDir = turretCmd.worldAimDir,
                    turretStabilizer = turretCmd.stabilizerType,
                    engineActive = engineActive,
                    awake = engineActive || !sparkGrounded || vehicle.isInFluidType,
                    shipInput = shipInput,
                )
            } else if (handle.staticTurretMultibody) {
                DriveFrame(
                    sequence = sequence(vehicle),
                    mode = VehicleControlMode.PASSIVE,
                    turretYaw = turretCmd.turretYawRad,
                    barrelPitch = turretCmd.barrelPitchRad,
                    turretControlled = turretCmd.controlled,
                    turretWorldAimDir = turretCmd.worldAimDir,
                    turretStabilizer = turretCmd.stabilizerType,
                    engineActive = false,
                    awake = turretCmd.controlled || !sparkGrounded,
                )
            } else {
                val pitchSpeed = engineNumber(vehicle, "PitchSpeed", 1.0)
                val yawSpeed = engineNumber(vehicle, "YawSpeed", 1.0)
                val rollSpeed = engineNumber(vehicle, "RollSpeed", 1.0)
                val liftSpeed = engineNumber(vehicle, "LiftSpeed", 1.0)
                val speedRate = engineNumber(vehicle, "SpeedRate", engineNumber(vehicle, "Speed", 1.0))
                val gravity = handle.settings.gravity
                val thrust = if (engineActive && forwardInput) {
                    power.coerceAtLeast(.05) * 8.0 * speedRate
                } else 0.0
                val lift = when (engine) {
                    EngineType.AIRSHIP ->
                        if (engineActive && upInput) gravity * liftSpeed.coerceIn(.05, 3.0) *
                            (power.coerceAtLeast(.1) + .35) else 0.0
                    else -> 0.0
                }
                val angular = if (engineActive) {
                    Vec3(
                        -Math.toRadians(vehicle.mouseMoveSpeedY.toDouble()) * pitchSpeed,
                        Math.toRadians(vehicle.mouseMoveSpeedX.toDouble()) * yawSpeed,
                        Math.toRadians(((if (rightInput) 1 else 0) - (if (leftInput) 1 else 0)) * 8.0) * rollSpeed,
                    ).limited(8.0)
                } else Vec3.ZERO
                DriveFrame(
                    sequence = sequence(vehicle),
                    mode = mode,
                    acceleration = Vec3(0.0, lift, thrust).limited(80.0),
                    angularVelocity = angular,
                    aerodynamicLift = engine == EngineType.AIRCRAFT || engine == EngineType.TOM6,
                    engineActive = engineActive,
                    awake = engineActive || !sparkGrounded,
                )
            }
            // S4: publish the tracked drive demand for the running gear. This is
            // the same input the legacy DriveFrame above consumes, so the two
            // paths cannot disagree about throttle, steer or brake.
            val trackedCommand = if (handle.trackedVehicle) {
                // Local terrain sampling is driven by the game-thread auto
                // sampler. It consumes the chassis pose published by the
                // physics thread and never reads Bullet objects here.
                // The legacy power integrator is intentionally slow. Closed-loop tracks
                // use the actual direction immediately; drivetrain accel remains the
                // only speed ramp.
                val trackedThrottle = keyThrottle(forwardInput, backwardInput)
                TrackedDriveCommand(
                    throttle = trackedThrottle,
                    steer = ((if (rightInput) 1f else 0f) - (if (leftInput) 1f else 0f)),
                    brake = upInput,
                    powered = engineActive,
                )
            } else TrackedDriveCommand.COAST
            handle.command = command.copy(tracked = trackedCommand,
                timing = inputTimings[vehicle]?.copy(publishedNanos = System.nanoTime()))
        } finally {
            capturing.remove(vehicle)
            vehicle.setPos(origin)
            vehicle.deltaMovement = motion
            vehicle.setOnGround(originalOnGround)
            if (handle.staticTurretSpec?.preserveEntityAngles != true) {
                vehicle.yRot = originalYaw
                vehicle.xRot = originalPitch
                vehicle.setZRot(originalRoll)
            }
            vehicle.updateOBB()
            if (!vehicle.level().isClientSide && !vehicle.enableAABB()) {
                publishHullObbs(vehicle)
            }
        }
    }

    fun velocityChanged(entity: Entity, old: Vec3, value: Vec3): Boolean {
        val body = bodies[entity]?.takeIf { it.ready } ?: return false
        if (isWriting(entity)) return false
        if (!entity.level().isClientSide) body.impulse(value.subtract(old).scale(20.0 * body.mass))
        return true
    }

    fun impulse(entity: Entity, impulse: Vec3, position: Vec3? = null) {
        if (!entity.level().isClientSide) bodies[entity]?.takeIf { it.ready }?.impulse(impulse, position)
    }

    /**
     * 统一经 [WeaponRecoilFormula] 计算单个载具武器的物理后坐冲量并施加到物理载具上。
     *
     * - 支持同一载具上的每个武器独立配置 `RecoilFactor`（或兼容旧 `RecoilForce`）；
     * - 拥有物理炮管滑轨且该武器挂载于主炮架时，按滑轨/炮架通道驱动真实驻退复进；
     * - 其余武器与无滑轨载具（轮式、空载、舰艇、固定炮台等）在对应炮口世界位置施加真实冲量。
     */
    @JvmOverloads
    fun fireRecoil(
        entity: Entity,
        gunData: GunData,
        shootVec: Vec3,
        position: Vec3,
        projectileAmount: Int = gunData.get(GunProp.PROJECTILE_AMOUNT),
    ): Boolean {
        if (entity.level().isClientSide || shootVec.lengthSqr() < 1.0e-12) return false
        val body = bodies[entity]?.takeIf { it.ready } ?: return false
        val ballistics = ballisticsInputOf(gunData, projectileAmount)
        val vehicleFactor = WeaponRecoilFormula.resolveVehicleFactor(body.settings)
        val recoilDir = shootVec.normalize().scale(-1.0)
        val recoil = body.spec.barrelRecoil
        if (body.hasRecoilSlide && recoil != null) {
            val vehicle = entity as? VehicleEntity
            val drivesSlide = drivesRecoilSlide(gunData, vehicle)
            val mainId = vehicle?.mainTurretRuntime()?.def?.id ?: "main"
            val shootPos = gunData.get(GunProp.SHOOT_POS)
            val onBarrel = drivesSlide || shootPos.directions.any {
                it.equals("Barrel", ignoreCase = true) || it.equals("Barrel:$mainId", ignoreCase = true)
            }
            val impulseNs = WeaponRecoilFormula.computeShotImpulseNs(
                weapon = ballistics,
                vehicleRecoilFactor = vehicleFactor,
                slideRecoilFactor = if (drivesSlide) recoil.recoilFactor else null,
                explicitSlideImpulseNs = if (drivesSlide && recoil.useExplicitImpulse) recoil.recoilImpulseNs else null,
            )
            if (impulseNs > 0.0) {
                body.fireRecoil(
                    TreeImpulseEvent.Recoil(
                        impulseNs = impulseNs,
                        worldDirection = recoilDir,
                        worldPoint = position,
                        drivesBarrelSlide = drivesSlide,
                        onCradle = onBarrel,
                    ),
                )
            }
            return true
        }
        val impulseNs = WeaponRecoilFormula.computeShotImpulseNs(
            weapon = ballistics,
            vehicleRecoilFactor = vehicleFactor,
        )
        if (impulseNs > 0.0) {
            body.impulse(recoilDir.scale(impulseNs), position)
        }
        return true
    }

    fun angularImpulse(entity: Entity, deltaAngularVelocity: Vec3) {
        if (!entity.level().isClientSide) bodies[entity]?.takeIf { it.ready }?.angularImpulse(deltaAngularVelocity)
    }

    fun explosion(entity: Entity, center: Vec3, strength: Double) {
        val body = bodies[entity]?.takeIf { it.ready } ?: return
        val direction = center.vectorTo(entity.boundingBox.center).normalize()
        impulse(entity, direction.scale(strength * body.settings.explosionScale), entity.boundingBox.center)
    }

    /** 供 [com.atsuishio.superbwarfare.api.physics.VehiclePhysicsApi] 施加外部武器后坐力冲量。 */
    fun applyExternalRecoil(
        entity: Entity,
        direction: Vec3,
        force: Double,
        muzzleWorldPos: Vec3? = null,
        strokeBarrelSlide: Boolean = false,
    ) {
        if (entity.level().isClientSide || !force.isFinite() || force <= 0.0 || direction.lengthSqr() < 1e-12) return
        val body = bodies[entity]?.takeIf { it.ready } ?: return
        val unitDir = direction.normalize()
        val effectiveScale = WeaponRecoilFormula.resolveVehicleFactor(body.settings) *
            WeaponRecoilFormula.LEGACY_RECOIL_SCALE_REFERENCE
        val impulseNs = force * effectiveScale
        if (impulseNs <= 0.0) return
        val point = muzzleWorldPos ?: entity.boundingBox.center
        if (body.hasRecoilSlide && strokeBarrelSlide) {
            body.fireRecoil(
                TreeImpulseEvent.Recoil(
                    impulseNs = impulseNs,
                    worldDirection = unitDir.scale(-1.0),
                    worldPoint = point,
                    drivesBarrelSlide = true,
                    onCradle = true,
                ),
            )
        } else {
            impulse(entity, unitDir.scale(-impulseNs), point)
        }
    }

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
    ) {
        val body = bodies[entity]
        if (body != null && render != null && body.presented) {
            body.acceptSnapshot(
                VehicleSnapshot(
                    rigid = value,
                    render = render,
                    timing = timing,
                    receivedNanos = receivedNanos,
                    worldEpoch = worldEpoch,
                    bodyGeneration = bodyGeneration,
                    physicsUpdate = physicsUpdate,
                    simulationSeconds = simulationSeconds,
                    snapshotSequence = snapshotSequence,
                ),
            )
            return
        }
        val incoming = VehicleSnapshot(
            rigid = value,
            render = render ?: VehiclePhysicsRenderState(physicsFrame = value.frame),
            timing = timing,
            receivedNanos = receivedNanos,
            worldEpoch = worldEpoch,
            bodyGeneration = bodyGeneration,
            physicsUpdate = physicsUpdate,
            simulationSeconds = simulationSeconds,
            snapshotSequence = snapshotSequence,
        )
        val previous = pendingSnapshots[entity]
        if (previous != null) {
            if (incoming.worldEpoch < previous.worldEpoch) return
            if (incoming.worldEpoch == previous.worldEpoch && incoming.bodyGeneration < previous.bodyGeneration) return
            if (incoming.worldEpoch == previous.worldEpoch && incoming.bodyGeneration == previous.bodyGeneration &&
                incoming.update <= previous.update
            ) {
                return
            }
        } else if (body != null && value.frame < (body.authoritative?.frame ?: -1)) {
            return
        }
        if (body != null) {
            body.authoritative = value
            if (render != null) body.authoritativeRender = render
        } else {
            pendingSnapshots[entity] = incoming
        }
    }

    fun save(entity: Entity, tag: CompoundTag) {
        val parked = chunkUnloadState[entity.uuid]?.takeIf { it.source === entity }
        val state = bodies[entity]?.state ?: parked?.state ?: return
        if (parked != null && bodies[entity] == null) {
            chunkUnloadState.computeIfPresent(entity.uuid) { _, current ->
                if (current === parked) null else current
            }
        }
        val data = CompoundTag()
        data.putInt("Version", 1)
        listOf(state.rotation.x, state.rotation.y, state.rotation.z, state.rotation.w).forEachIndexed { i, f -> data.putFloat("Q$i", f) }
        listOf(state.velocity.x, state.velocity.y, state.velocity.z, state.angularVelocity.x, state.angularVelocity.y, state.angularVelocity.z)
            .forEachIndexed { i, d -> data.putDouble("V$i", d) }
        tag.put("SparkPhysics", data)
    }

    fun load(entity: Entity, tag: CompoundTag) {
        if (!tag.contains("SparkPhysics")) return
        val data = tag.getCompound("SparkPhysics")
        val q = Quaternionf(data.getFloat("Q0"), data.getFloat("Q1"), data.getFloat("Q2"), data.getFloat("Q3"))
        val v = Vec3(data.getDouble("V0"), data.getDouble("V1"), data.getDouble("V2"))
        val w = Vec3(data.getDouble("V3"), data.getDouble("V4"), data.getDouble("V5"))
        if (q.isFinite && q.lengthSquared() > .001 && v.finite() && w.finite())
            saved[entity] = RigidState(0, 0, entity.position(), q.normalize(), v, w, false)
    }

    @SubscribeEvent fun leave(event: EntityLeaveLevelEvent) = remove(event.entity)
    @SubscribeEvent(priority = EventPriority.HIGHEST)
    fun join(event: EntityJoinLevelEvent) {
        if (event.entity is TurretWreckEntity || event.entity is VehicleEntity && supportsPhysics(event.entity)) {
            begin(event.entity)
        }
    }
    private fun clearEntityTracking(entity: Entity) {
        saved.remove(entity)
        pendingSnapshots.remove(entity)
        inputSequences.remove(entity)
        inputTimings.remove(entity)
        controllerOwners.remove(entity)
        localControl.remove(entity)
        appliedPositions.remove(entity)
        appliedRotations.remove(entity)
        appliedEuler.remove(entity)
        airFluidDitchTick.remove(entity)
        aimTrackers.remove(entity)
        capturing.remove(entity)
        writing.remove(entity)
    }

    private fun remove(entity: Entity) {
        val removed = bodies.remove(entity)
        clearEntityTracking(entity)
        bodyLevels.remove(removed)
        if (entity.removalReason == Entity.RemovalReason.UNLOADED_TO_CHUNK && removed != null) {
            chunkUnloadState[entity.uuid] = ChunkUnloadSnapshot(entity, removed.state, entity.tickCount)
        } else {
            chunkUnloadState.computeIfPresent(entity.uuid) { _, parked ->
                if (parked.source === entity) null else parked
            }
        }
        removed?.let {
            rememberClose(entity.uuid, observeClose(it))
            MinecraftForge.EVENT_BUS.post(VehiclePhysicsEvent.RemoveBody(entity))
        }
    }

    /**
     * Keep a failed teardown reachable. [closeAsync] is idempotent while running
     * and retryable after an exceptional completion, so a later tick or unload
     * can finish the native cleanup instead of logging and forgetting it.
     */
    private fun observeClose(body: VehicleBody): CompletableFuture<Void> {
        closing.add(body)
        val future = body.closeAsync()
        future.whenComplete { _, error ->
            if (error != null) {
                Mod.LOGGER.error("Vehicle physics teardown failed for {}", body.spec.diagnosticName, error)
            } else {
                closing.remove(body)
                bodyLevels.remove(body)
                bodies.keys.filter { bodies[it] === body }.forEach { bodies.remove(it) }
            }
        }
        return future
    }

    @SubscribeEvent
    fun retryFailedCloses(event: TickEvent.LevelTickEvent) {
        if (event.phase != TickEvent.Phase.END) return
        // Once admission closes, the shutdown participant owns native cleanup.
        val retry = synchronized(closing) {
            closing.filter { it.closeNeedsRetry() && it.physics.isAcceptingTasks() }
        }
        retry.forEach { observeClose(it) }
    }

    /**
     * Close every vehicle in [level] while that level's physics thread is still
     * accepting work. A test can call this without unloading the level.
     *
     * Level unload must not call this and then race [PhysicsLevel.close].
     * [closeVehiclesNow] is the shutdown participant for that path.
     */
    fun closeVehicles(level: Level): CompletableFuture<Void> {
        val futures = ArrayList<CompletableFuture<Void>>()
        for (key in bodies.keys.filter { it.level() === level }) {
            val body = bodies.remove(key) ?: continue
            bodyLevels.remove(body)
            clearEntityTracking(key)
            val future = observeClose(body)
            rememberClose(key.uuid, future)
            futures += future
        }
        if (futures.isEmpty()) return CompletableFuture.completedFuture(null)
        return CompletableFuture.allOf(*futures.toTypedArray())
    }

    @SubscribeEvent
    fun onLevelLoad(event: LevelEvent.Load) {
        (event.level as? Level)?.let { registerShutdownParticipant(it) }
    }

    @SubscribeEvent(priority = EventPriority.HIGHEST) fun unload(event: LevelEvent.Unload) {
        // Do not queue closeVehicles() here. Core stops admitting tasks before
        // those tasks run, and a rejected close must not be reported as done.
        // The participant registered below runs inside PhysicsLevel cleanup,
        // on the physics thread, before native teardown.
        (event.level as? Level)?.let { registerShutdownParticipant(it) }
    }

    private fun registerShutdownParticipant(level: Level): PhysicsLevel? {
        val physics = SparkPhysics.get(level)
        // Shutdown already began: nothing can be registered any more, and the
        // teardown owns whatever native objects are left.
        if (!physics.isAcceptingTasks()) return null
        if (shutdownParticipants.containsKey(physics)) return physics
        val subscription = physics.addShutdownParticipant {
            try {
                closeVehiclesNow(level)
            } finally {
                shutdownParticipants.remove(physics)
                progressReports.remove(physics)
            }
        }
        shutdownParticipants.putIfAbsent(physics, subscription)?.dispose()
        return physics
    }
    /**
     * Ordered vehicle teardown on the physics thread.
     *
     * Called by the level shutdown participant. It removes running gear before
     * the hull and does not submit another task.
     */
    internal fun closeVehiclesNow(level: Level) {
        val physics = SparkPhysics.get(level)
        val owned = LinkedHashSet<VehicleBody>()
        // The level is captured on the game thread in `begin`. Reading
        // `entity.level()` here would touch Minecraft state from the physics
        // worker.
        val parked = synchronized(bodyLevels) {
            bodyLevels.entries.filter { it.value === level }.map { it.key }
        }
        for (body in parked) {
            val key = bodies.keys.firstOrNull { bodies[it] === body }
            if (key != null) {
                bodies.remove(key)
                clearEntityTracking(key)
            }
            bodyLevels.remove(body)
            owned += body
        }
        synchronized(closing) {
            closing.filter { it.physics === physics }.forEach { owned += it }
        }
        if (!physics.isPhysicsThread()) {
            // The worker never started, so no native object exists for these
            // bodies. Drop the references instead of failing the close on a
            // thread assertion.
            for (body in owned) {
                closing.remove(body)
                bodyLevels.remove(body)
            }
            return
        }
        physics.assertPhysicsThread()
        val failures = ArrayList<Throwable>()
        for (body in owned) {
            try {
                body.closeNow()
                closing.remove(body)
                bodyLevels.remove(body)
            } catch (error: Throwable) {
                failures += error
            }
        }
        if (failures.isNotEmpty()) {
            val primary = failures.first()
            failures.drop(1).forEach { primary.addSuppressed(it) }
            throw primary
        }
    }

    private data class ChunkUnloadSnapshot(
        val source: Entity,
        val state: RigidState,
        val tick: Int,
    )
}
