package com.atsuishio.superbwarfare.physics

import com.atsuishio.superbwarfare.Mod
import com.atsuishio.superbwarfare.data.gun.GunData
import com.atsuishio.superbwarfare.data.gun.GunProp
import com.atsuishio.superbwarfare.data.vehicle.VehicleData
import com.atsuishio.superbwarfare.data.vehicle.subdata.EngineType
import com.atsuishio.superbwarfare.entity.vehicle.TurretWreckEntity
import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity
import com.atsuishio.superbwarfare.network.message.receive.VehiclePhysicsStateMessage
import com.atsuishio.superbwarfare.physics.tracked.TrackedDriveCommand
import net.minecraft.network.chat.Component
import net.minecraft.server.level.ServerLevel
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.EntityType
import net.minecraft.world.entity.player.Player
import net.minecraft.world.level.Level
import net.minecraft.world.phys.Vec3
import org.joml.Quaternionf
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap

/**
 * 已迁移至 Spark Core 2.0.0 的载具物理运行时持有者。
 *
 * **当前范围：** 内置载具中仅 `superbwarfare:mk_42` 拥有服务端权威的原生根刚体。
 * 它是固定炮台：原生刚体将车体/底座作为单个刚体承载，炮塔与炮管仍是既有的逻辑
 * 旋转子节点。当前不包含炮塔关节运动、炮口物理后坐滑移、驾驶输入或自定义快照
 * 时间线。
 *
 * 呈现层刻意复用原版受跟踪实体的 20 Hz 通道：服务端 tick 将原生根位姿写回
 * [VehicleEntity]，根四元数通过既有 `BODY_Q*` 同步数据下发，客户端在 `partialTick`
 * 中对最近两个接收位姿做球面插值。客户端不存在任何 Bullet 对象。
 *
 * 其他所有载具类实体仍走明确的拒绝路径，不退回旧物理或原版驾驶移动。
 */
object VehiclePhysics {
    /** 原生白名单之外所有类型的稳定拒绝原因。 */
    const val UNAVAILABLE_REASON: String =
        "only superbwarfare:mk_42 has a native Spark root body; this vehicle type is not migrated yet"

    private val reportedTypes = ConcurrentHashMap.newKeySet<String>()

    /** 仅服务端存在的会话。以实体身份为键；逻辑客户端永不写入。 */
    private val sessions = ConcurrentHashMap<Entity, VehicleBody>()

    /**
     * 原生准入闸门。只有精确匹配的 Mk42 载具拥有原生根刚体。
     *
     * 这里刻意不查询 [VehiclePhysicsAllowlist]：该注册表描述计划支持的完整车型
     * 名单，而非当前已实现原生刚体的范围。
     */
    fun supportsPhysics(entity: Entity): Boolean {
        if (entity !is VehicleEntity) return false
        return StaticTurretPhysicsPolicy.admits(VehicleData.getRegistryId(entity.type))
    }

    /** 实体创建前由物品/部署闸门使用的按类型判定形式。 */
    fun supportsPhysicsType(type: EntityType<*>): Boolean =
        StaticTurretPhysicsPolicy.admits(VehicleData.getRegistryId(type))

    private fun profileOf(entity: VehicleEntity): StaticTurretPhysicsProfile? =
        StaticTurretPhysicsPolicy.profileFor(VehicleData.getRegistryId(entity.type))
        ?.takeIf { entity.computed().engineType == EngineType.FIXED }

    /**
     * tick 与渲染入口。对准入通过的客户端 Mk42 返回非原生哨兵，使实体继续 tick
     * 与渲染；对不支持的实体保持明确的拒绝并丢弃行为，不回退旧实现。
     */
    internal fun begin(entity: Entity): VehicleBody? {
        if (entity !is VehicleEntity) {
            if (entity is TurretWreckEntity) reportUnavailable(entity)
            return null
        }
        val profile = profileOf(entity)
        if (profile == null) {
            reportUnavailable(entity)
            return null
        }
        if (entity.level().isClientSide) return VehicleBody.CLIENT_VIEW
        val level = entity.level() as? ServerLevel ?: return null

        val existing = sessions[entity]
        if (existing != null) {
            if (existing.closed) {
                sessions.remove(entity, existing)
                return null
            }
            existing.poll(level)
            if (existing.failed) {
                sessions.remove(entity, existing)
                reportAssemblyFailure(entity, profile.vehicleId, existing.currentStatus)
                return null
            }
            return existing
        }

        val hull = planHull(entity, profile) ?: run {
            reportAssemblyFailure(entity, profile.vehicleId, "obb_body is missing or has no usable finite boxes")
            return null
        }
        val initialRotation = rootRotation(entity)
        val session = VehicleBody.createServer(
            entity = entity,
            level = level,
            plan = hull,
            profile = profile,
            position = entity.position(),
            rotation = initialRotation,
        )
        sessions[entity] = session
        session.poll(level)
        if (session.failed) {
            sessions.remove(entity, session)
            reportAssemblyFailure(entity, profile.vehicleId, session.currentStatus)
            return null
        }
        return session
    }

    private fun planHull(entity: VehicleEntity, profile: StaticTurretPhysicsProfile): NativeHullPlan? {
        val cubes = runCatching { entity.boneRuntime.bindCubes(StaticTurretPhysicsPolicy.HULL_BONE) }.getOrNull()
            ?: return null
        val boxes = cubes.mapNotNull { cube ->
            val c = cube.center
            val h = cube.halfExtents
            val r = cube.rotation
            if (!c.isFinite || !h.isFinite || !r.isFinite) return@mapNotNull null
            if (r.lengthSquared() <= 1.0e-12) return@mapNotNull null
            val normalized = org.joml.Quaterniond(r).normalize()
            NativeHullBox(
                center = org.joml.Vector3d(c.x, c.y, c.z),
                halfExtents = org.joml.Vector3d(h.x, h.y, h.z),
                rotation = normalized,
            )
        }
        return NativeHullPlan.fromBindBoxes(boxes, profile.massKg)
    }

    /** 与既有载具/OBB 代码共用的根朝向约定。 */
    private fun rootRotation(entity: VehicleEntity): Quaternionf {
        val q = Quaternionf().rotationYXZ(
            Math.toRadians(-entity.yRot.toDouble()).toFloat(),
            Math.toRadians(entity.xRot.toDouble()).toFloat(),
            Math.toRadians(entity.roll.toDouble()).toFloat(),
        )
        return if (q.isFinite && q.lengthSquared() > 1.0e-8f) q.normalize() else Quaternionf()
    }

    /** 处理未经过物品闸门而进入世界的实体。 */
    private fun reportUnavailable(entity: Entity) {
        val server = !entity.level().isClientSide
        if (server) {
            val id = entity.type.descriptionId
            if (reportedTypes.add(id)) {
                Mod.LOGGER.warn(
                    "[SBW physics] {} is unavailable: {}. The entity is discarded; legacy 1.4.8 physics, unmigrated fixed turrets and vanilla driving fallback are disabled.",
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
        } else {
            val id = entity.type.descriptionId
            // 客户端世界可能在服务端已记录该类型之后才加入；每个客户端会话输出
            // 一行简明日志即可诊断被拒绝的生成预测，又不会刷屏。
            if (reportedTypes.add("client:$id")) {
                Mod.LOGGER.warn("[SBW physics] client discarded unavailable {}: {}", id, UNAVAILABLE_REASON)
            }
        }
        if (!entity.isRemoved) entity.discard()
    }

    private fun reportAssemblyFailure(entity: VehicleEntity, vehicleId: String, reason: String) {
        if (entity.level().isClientSide) return
        Mod.LOGGER.error(
            "[SBW physics] {} cannot assemble its Mk42 root body: {}. Refusing the entity rather than falling back to vanilla movement.",
            vehicleId,
            reason,
        )
        entity.level().players().asSequence()
            .filter { it.distanceToSqr(entity) <= 64.0 * 64.0 }
            .forEach { it.displayClientMessage(Component.translatable("message.superbwarfare.vehicle_physics_unavailable"), true) }
        if (!entity.isRemoved) entity.discard()
    }

    /**
     * 当准入的 Mk42 由原生根设计驱动时返回 true：服务端涵盖创建中/已就绪，
     * 客户端仅覆盖渲染/呈现。旧移动载具的控制分支对它保持禁用。
     */
    fun isManaged(entity: Entity): Boolean {
        if (!supportsPhysics(entity)) return false
        if (entity.level().isClientSide) return true
        return sessions[entity]?.closed == false
    }

    /** 仅当服务端原生刚体已挂接并正在发布位姿时为 true。 */
    fun hasBody(entity: Entity): Boolean =
        !entity.level().isClientSide && sessions[entity]?.ready == true

    /** 服务端实体 tick 使用的最新完整根位姿；挂接前为 null。 */
    internal fun rootSample(entity: Entity): NativeRootSample? =
        if (entity.level().isClientSide) null
        else sessions[entity]?.takeIf { it.ready && !it.closed }?.currentSample

    fun isAvailable(): Boolean = true

    /** 各早期生成闸门共用的动作栏反馈。客户端不执行任何操作。 */
    fun notifyUnavailable(player: Player?) {
        if (player == null || player.level().isClientSide) return
        player.displayClientMessage(
            Component.translatable("message.superbwarfare.vehicle_physics_unavailable"),
            true,
        )
    }

    internal fun isCapturing(entity: Entity): Boolean = false

    fun isWriting(entity: Entity): Boolean = false

    fun currentVelocity(entity: Entity): Vec3? =
        sessions[entity]?.takeIf { it.ready && !it.closed }?.currentSample?.linearVelocity

    fun currentAngularVelocity(entity: Entity): Vec3? =
        sessions[entity]?.takeIf { it.ready && !it.closed }?.currentSample?.angularVelocity

    fun currentRotation(entity: Entity): Quaternionf? =
        sessions[entity]?.takeIf { it.ready && !it.closed }?.currentSample?.rotation?.let(::Quaternionf)

    fun isGrounded(entity: Entity): Boolean =
        sessions[entity]?.takeIf { it.ready && !it.closed }?.currentSample?.grounded == true

    fun hasGroundDrive(entity: VehicleEntity): Boolean = false

    internal fun handlesAirImpacts(entity: Entity): Boolean = false

    internal fun publishHullObbs(entity: VehicleEntity) = Unit

    /** 当前不存在原生炮塔/炮管/后坐链。 */
    fun articulationState(entity: Entity, partialTick: Float = 1f): ArticulationRenderState? = null

    fun solvedArticulationState(entity: Entity, partialTick: Float = 1f): ArticulationRenderState? = null

    /** 物理炮管后坐滑移尚未接入；当前保留既有的开火动画。 */
    fun drivesRecoilSlide(gunData: GunData, vehicle: VehicleEntity? = null): Boolean = false

    fun hasPhysicalBarrelRecoil(entity: Entity): Boolean = false

    /**
     * 当前没有自定义渲染快照流。调用方回退到原版受跟踪位姿，并叠加由
     * `BODY_Q*` 承载的根四元数。
     */
    internal fun renderSnapshot(entity: Entity, partialTick: Float = 1f): VehicleSnapshot? = null

    fun renderState(entity: Entity): VehiclePhysicsRenderState = VehiclePhysicsRenderState()

    @JvmStatic
    fun interpolatedWorldPosition(entity: Entity, partialTick: Float): Vec3 {
        val t = partialTick.toDouble()
        return Vec3(
            net.minecraft.util.Mth.lerp(t, entity.xo, entity.x),
            net.minecraft.util.Mth.lerp(t, entity.yo, entity.y),
            net.minecraft.util.Mth.lerp(t, entity.zo, entity.z),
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

    fun displayKmh(entity: Entity): Double {
        val v = currentVelocity(entity) ?: return Double.NaN
        return v.length() * 3.6
    }

    fun speedBlocksPerTick(entity: Entity): Double {
        val v = currentVelocity(entity) ?: return Double.NaN
        return v.length() / 20.0
    }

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

    /** 炮塔角度是逻辑角度；没有需要同步的物理伺服指令。 */
    fun syncAim(vehicle: VehicleEntity) = Unit

    fun turretRateLimitDegPerTick(vehicle: VehicleEntity): Pair<Float, Float>? = null

    /** 当前没有任何履带运行时发布指令。 */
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

    /** 原生根载具不得运行任何旧版 `travel()`/fixedEngine 路径。 */
    fun control(vehicle: VehicleEntity, action: () -> Unit) = Unit

    fun velocityChanged(entity: Entity, old: Vec3, value: Vec3): Boolean = false

    /**
     * 对 Mk42 根刚体施加真实的世界空间线冲量（N·s）。
     * [position] 非空时表示世界空间施力点，会产生绕原生质心的力矩；
     * 为 null 时施加质心冲量。
     */
    fun impulse(entity: Entity, impulse: Vec3, position: Vec3? = null) {
        if (entity.level().isClientSide || !impulse.finite() || impulse.lengthSqr() < 1.0e-18) return
        val body = sessions[entity]?.takeIf { it.ready && !it.closed } ?: return
        val ix = impulse.x.toFloat()
        val iy = impulse.y.toFloat()
        val iz = impulse.z.toFloat()
        if (!ix.isFinite() || !iy.isFinite() || !iz.isFinite()) return
        body.submitPhysics("impulse") { native, _ ->
            val jmeImpulse = com.jme3.math.Vector3f(ix, iy, iz)
            if (position == null) {
                native.applyCentralImpulse(jmeImpulse)
            } else {
                val center = native.getPhysicsLocationDp(com.simsilica.mathd.Vec3d())
                val offset = com.jme3.math.Vector3f(
                    (position.x - center.x).toFloat(),
                    (position.y - center.y).toFloat(),
                    (position.z - center.z).toFloat(),
                )
                if (!offset.x.isFinite() || !offset.y.isFinite() || !offset.z.isFinite()) return@submitPhysics
                native.applyImpulse(jmeImpulse, offset)
            }
        }
    }

    /**
     * 对根刚体施加角速度增量（rad/s），等效于瞬时角冲量。刚体会自动唤醒。
     */
    fun angularImpulse(entity: Entity, deltaAngularVelocity: Vec3) {
        if (entity.level().isClientSide || !deltaAngularVelocity.finite()) return
        val body = sessions[entity]?.takeIf { it.ready && !it.closed } ?: return
        val dx = deltaAngularVelocity.x.toFloat()
        val dy = deltaAngularVelocity.y.toFloat()
        val dz = deltaAngularVelocity.z.toFloat()
        if (!dx.isFinite() || !dy.isFinite() || !dz.isFinite()) return
        body.submitPhysics("angularImpulse") { native, _ ->
            val current = native.getAngularVelocity(com.jme3.math.Vector3f())
            current.addLocal(dx, dy, dz)
            native.setAngularVelocity(current)
        }
    }

    /**
     * 对根刚体施加标准 SBW 爆炸冲量缩放。当前力指向实体根原点（尚无关节部件），
     * 伤害仍由常规游戏伤害路径负责。
     */
    fun explosion(entity: Entity, center: Vec3, strength: Double) {
        if (entity.level().isClientSide || !center.finite() || !strength.isFinite() || strength <= 0.0) return
        val vehicle = entity as? VehicleEntity ?: return
        val scale = runCatching { vehicle.computed().physics.explosionScale }.getOrDefault(100.0)
        val origin = vehicle.position()
        val direction = center.vectorTo(origin)
        if (direction.lengthSqr() < 1.0e-12) return
        val magnitude = strength * scale
        if (!magnitude.isFinite() || magnitude <= 0.0) return
        // 当前单个刚体用根原点近似车体中心。
        impulse(entity, direction.normalize().scale(magnitude), null)
    }

    /**
     * 仅作用于根刚体的武器后坐部分。沿用弹道公式算出的整发冲量施加在单个
     * 根刚体的炮口位置；尚无炮管滑移或物理炮塔。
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
        val body = sessions[entity]?.takeIf { it.ready && !it.closed } ?: return false
        val vehicle = entity as? VehicleEntity
        val settings = runCatching { vehicle?.computed()?.physics }.getOrNull() ?: VehiclePhysicsSettings()
        val rawFactor = gunData.get(GunProp.RECOIL_FACTOR).toDouble()
        val ballistics = WeaponBallisticsInput(
            damage = gunData.get(GunProp.DAMAGE),
            explosionDamage = gunData.get(GunProp.EXPLOSION_DAMAGE),
            explosionRadius = gunData.get(GunProp.EXPLOSION_RADIUS),
            velocity = gunData.get(GunProp.VELOCITY),
            projectileAmount = projectileAmount,
            recoilFactor = if (rawFactor >= 0.0) rawFactor else null,
            legacyRecoilForce = gunData.get(GunProp.RECOIL_FORCE).toDouble(),
        )
        val impulseNs = WeaponRecoilFormula.computeShotImpulseNs(
            ballistics,
            WeaponRecoilFormula.resolveVehicleFactor(settings),
        )
        if (!impulseNs.isFinite() || impulseNs <= 0.0) return false
        val recoilDir = shootVec.normalize().scale(-impulseNs)
        if (!recoilDir.finite()) return false
        impulse(entity, recoilDir, position)
        return true
    }

    /** 外部后坐 API；当前将其全部导向单个根刚体。 */
    fun applyExternalRecoil(
        entity: Entity,
        direction: Vec3,
        force: Double,
        muzzleWorldPos: Vec3? = null,
        strokeBarrelSlide: Boolean = false,
    ) {
        if (entity.level().isClientSide || !force.isFinite() || force <= 0.0 || direction.lengthSqr() < 1.0e-12) return
        val vehicle = entity as? VehicleEntity ?: return
        val settings = runCatching { vehicle.computed().physics }.getOrDefault(VehiclePhysicsSettings())
        val impulseNs = force * WeaponRecoilFormula.resolveVehicleFactor(settings) *
            WeaponRecoilFormula.LEGACY_RECOIL_SCALE_REFERENCE
        if (!impulseNs.isFinite() || impulseNs <= 0.0) return
        val point = muzzleWorldPos ?: vehicle.boundingBox.center
        impulse(entity, direction.normalize().scale(-impulseNs), point)
    }

    /** 从保存的实体位姿重建原生刚体；不序列化任何 Bullet 对象。 */
    fun save(entity: Entity, tag: net.minecraft.nbt.CompoundTag) = Unit

    fun load(entity: Entity, tag: net.minecraft.nbt.CompoundTag) = Unit

    /** 请求摘除 [level] 拥有的全部会话；可安全重复调用。 */
    fun closeVehicles(level: Level): CompletableFuture<Void> {
        if (level !is ServerLevel) return CompletableFuture.completedFuture(null)
        closeVehiclesNow(level)
        return CompletableFuture.completedFuture(null)
    }

    internal fun closeVehiclesNow(level: Level) {
        if (level !is ServerLevel) return
        sessions.entries.removeIf { (_, body) ->
            if (body.ownedLevel === level) {
                body.close()
                true
            } else false
        }
    }

    /** 供实体移除与离开世界事件调用的幂等摘除入口。 */
    fun releaseEntity(entity: Entity) {
        val body = sessions.remove(entity) ?: return
        body.close()
    }

    fun diagnostic(entity: Entity): VehiclePhysicsDiagnostic? {
        val session = sessions[entity] ?: return null
        val s = session.currentSample
        return VehiclePhysicsDiagnostic(
            frame = s.frame,
            waitingForTerrain = !session.ready,
            position = s.position,
            velocity = s.linearVelocity,
            rotation = Quaternionf(s.rotation),
            angularVelocity = s.angularVelocity,
            ready = session.ready,
            active = s.active,
            grounded = s.grounded,
            boxes = session.plan?.boxes?.size ?: 0,
            massKg = session.profile?.massKg ?: 0f,
            status = session.currentStatus,
        )
    }

    /** 当前由原生物理会话拥有的已加载服务端实体（诊断/测试用）。 */
    internal fun debugManagedEntities(): List<VehicleEntity> =
        sessions.entries.filter { !it.value.closed }.mapNotNull { it.key as? VehicleEntity }

    /** 仅当原生刚体已确认挂接且样本可用时为 true。 */
    internal fun debugAttached(entity: Entity): Boolean = sessions[entity]?.attachedNative == true

    fun observeStability(entity: Entity, steps: Int) = Unit

    fun stabilityObservation(entity: Entity): VehicleStabilityObservation? = null
}
