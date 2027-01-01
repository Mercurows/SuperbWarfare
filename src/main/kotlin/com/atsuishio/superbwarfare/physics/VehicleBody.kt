package com.atsuishio.superbwarfare.physics

import cn.solarmoon.spark_core.api.isChunkTerrainReady
import cn.solarmoon.spark_core.api.physicsLevelOrNull
import cn.solarmoon.spark_core.api.scheduleChunkLoad
import cn.solarmoon.spark_core.physics.PhysicsHost
import cn.solarmoon.spark_core.physics.body.CollisionGroups
import cn.solarmoon.spark_core.physics.body.onCollideProcessed
import cn.solarmoon.spark_core.physics.body.onCollidePre
import cn.solarmoon.spark_core.physics.body.onCollideSolved
import cn.solarmoon.spark_core.physics.body.onPostPhysicsTick
import cn.solarmoon.spark_core.physics.body.onPrePhysicsTick
import cn.solarmoon.spark_core.physics.body.owner
import cn.solarmoon.spark_core.physics.body.stateOf
import cn.solarmoon.spark_core.physics.level.PhysicsLevel
import cn.solarmoon.spark_core.physics.platform.MovingPlatforms
import cn.solarmoon.spark_core.physics.platform.PlatformTerrainTicket
import cn.solarmoon.spark_core.util.PPhase
import cn.solarmoon.spark_core.util.Subscription
import com.atsuishio.superbwarfare.Mod
import com.atsuishio.superbwarfare.compat.movingplatform.MovingPlatformCompat
import com.atsuishio.superbwarfare.compat.movingplatform.PlatformAssembly
import com.atsuishio.superbwarfare.compat.movingplatform.passThrough
import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity
import com.atsuishio.superbwarfare.entity.vehicle.utils.VehicleBlockCollision
import com.atsuishio.superbwarfare.physics.NativeBodyBuilder.fmt
import com.atsuishio.superbwarfare.physics.air.AirCraftKind
import com.atsuishio.superbwarfare.physics.ground.GroundRunningSound
import com.atsuishio.superbwarfare.physics.terrain.SmoothTerrainContactMath
import com.atsuishio.superbwarfare.physics.terrain.passThroughBlock
import com.atsuishio.superbwarfare.physics.towing.TowHull
import com.jme3.math.Vector3f
import com.jme3.bullet.joints.PhysicsJoint
import com.jme3.bullet.objects.PhysicsRigidBody
import com.simsilica.mathd.Vec3d
import net.minecraft.server.level.ServerLevel
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.Vec3
import org.joml.Quaternionf
import java.util.concurrent.atomic.AtomicLong

/**
 * 单个载具的服务端专属原生 Spark 多体装配会话（基座 + 可组合子系统模块）。
 *
 * 本类只负责所有载具共通的底座职责：
 * 1. 地形预约与就绪等待（覆盖车体与所有子模块包围体）；
 * 2. 车体刚体与各子模块的世界外构造，及物理线程原子挂接与异常回滚；
 * 3. 幂等关闭、先子后父移除关节与刚体（含最多 3 次下一物理步重试）；
 * 4. 物理步后统一的根位姿回读、线程安全任务派发与整车唤醒。
 *
 * 具体子系统能力通过组合挂载：[groundModule]（轮式或履带行走）、[shipModule]（水面浮力与水动力推进）
 * 与 [turretModules]（单炮塔、多炮塔及炮塔叠炮塔/遥控武器站，按父先子后顺序排列）。客户端实例不持有任何
 * Bullet 对象。
 */
internal class VehicleBody private constructor(
    val entity: VehicleEntity?,
    val ownedLevel: ServerLevel?,
    val vehicleId: String,
    val massKg: Float,
    private val hullPlan: NativeHullPlan?,
    private val hullTuning: RigidBodyTuning?,
    val groundModule: GroundDriveModule?,
    val shipModule: ShipDriveModule?,
    val airModule: AirFlightModule?,
    val amphibiousModule: AmphibiousBuoyancyModule?,
    val landingGearModule: LandingGearModule? = null,
    val turretModules: List<TurretMountModule>,
    private val chassis: ChassisJointModule? = null,
    initialPosition: Vec3,
    initialRotation: Quaternionf,
) {
    private data class NativeAssemblySet(
        val hull: PhysicsRigidBody,
        val attachOrderBodies: List<PhysicsRigidBody>,
        val detachOrderBodies: List<PhysicsRigidBody>,
        val attachOrderJoints: List<PhysicsJoint>,
        val detachOrderJoints: List<PhysicsJoint>,
        val contacts: AssemblyGroundContacts = AssemblyGroundContacts(attachOrderBodies.size),
        val platforms: PlatformAssembly?,
    )

    // Static mounts already include their boxes. Retractable wheels have independent native bodies.
    private val animatedHull = if (entity != null && hullPlan != null && landingGearModule == null &&
        (groundModule != null || airModule != null || shipModule != null)
    ) AnimatedHull.create(entity, hullPlan) else null

    private val terrainImpacts = TerrainImpacts()
    val blockContacts = BlockContacts()

    private val modules: List<NativeAssemblyModule> = buildList(5 + turretModules.size) {
        if (chassis != null) add(chassis)
        if (groundModule != null) add(groundModule)
        if (shipModule != null) add(shipModule)
        if (airModule != null) add(airModule)
        if (landingGearModule != null) add(landingGearModule)
        if (amphibiousModule != null) add(amphibiousModule)
        addAll(turretModules)
    }

    @Volatile
    var ready: Boolean = false
        private set

    @Volatile
    var failed: Boolean = false
        private set

    @Volatile
    var closed: Boolean = false
        private set

    @Volatile
    private var attached: Boolean = false

    @Volatile
    private var attachQueued: Boolean = false

    @Volatile
    private var status: String = "planning"

    @Volatile
    private var registeredChunks: List<ReadyProbe> = emptyList()

    private var lastTerrainScheduleTick: Long = Long.MIN_VALUE

    @Volatile
    private var nativeAssembly: NativeAssemblySet? = null

    @Volatile
    private var disposalSubscriptions: List<Subscription> = emptyList()
    private var platformTickets: List<PlatformTerrainTicket> = emptyList()

    /** 串行化游戏线程关闭操作与物理线程挂接发布。 */
    private val lifecycleLock = Any()

    @Volatile
    private var sample: NativeRootSample = NativeRootSample(
        position = initialPosition,
        rotation = Quaternionf(initialRotation).normalize(),
        linearVelocity = Vec3.ZERO,
        angularVelocity = Vec3.ZERO,
        grounded = false,
        active = false,
        frame = 0L,
    )

    // Publish only after all modules have sampled the same physics step.
    @Volatile
    var publishedSnapshot: VehicleSnapshot? = null
        private set
    private var simulationSeconds = 0.0
    private val generation = System.nanoTime()

    private val initialRootPosition: Vec3 = initialPosition
    private val initialRootRotation: Quaternionf = Quaternionf(initialRotation).normalize()

    val attachedNative: Boolean get() = attached
    val currentStatus: String get() = status
    val currentSample: NativeRootSample get() = sample

    fun savedFlight(): SavedFlight? = publishedSnapshot?.let { airModule?.saveFlight(it) }
    @Volatile
    var assemblyCenter: Vec3? = null
        private set

    val localCenter: Vec3 = hullPlan?.massCenter?.let { Vec3(it.x, it.y, it.z) } ?: Vec3.ZERO

    @Volatile
    var grip: VehicleGrip? = null

    @Volatile
    var towHull: TowHull? = null
        private set

    fun clipHull(start: Vec3, end: Vec3, pose: NativeRootSample = currentSample): Vec3? {
        val plan = hullPlan ?: return null
        val center = pose.position.add(pose.rotation.rotate(localCenter))
        if (start.distanceTo(center) > start.distanceTo(end) + plan.boundingRadius) return null
        return plan.clipHull(pose, start, end)
    }

    // 旧存档没有挂点，穿过最大车体盒取表面交点，避开复合碰撞箱的空隙
    fun towRayCenter(): Vec3? {
        val box = hullPlan?.boxes?.maxByOrNull { it.halfExtents.lengthSquared() } ?: return null
        val pose = currentSample
        val c = box.center
        return pose.position.add(pose.rotation.rotate(Vec3(c.x, c.y, c.z)))
    }

    val hullBoxCount: Int get() = (hullPlan?.boxes?.size ?: 0) + (animatedHull?.bindBoxes?.size ?: 0)
    val bodyCount: Int get() = if (attached) 1 + modules.sumOf { it.extraBodyCount } else 0
    val jointCount: Int get() = if (attached) modules.sumOf { it.extraJointCount } else 0
    val mainTurretModule: TurretMountModule? get() = turretModules.firstOrNull()
    val usesPhysicalTurret: Boolean get() = turretModules.isNotEmpty()
    val hasPhysicalRecoilSlide: Boolean get() = turretModules.any { it.hasRecoilSlide }
    val hasGroundDrive: Boolean get() = groundModule != null
    val hasShipDrive: Boolean get() = shipModule != null
    val hasAirDrive: Boolean get() = airModule != null

    fun turretModule(turretId: String = TurretMountModule.DEFAULT_TURRET_ID): TurretMountModule? =
        turretModules.firstOrNull { it.turretId == turretId }

    private fun renderStateSnapshot(): VehiclePhysicsRenderState? =
        groundModule?.latestRenderState ?: shipModule?.latestRenderState ?: airModule?.latestRenderState

    /** 实体保持准入期间，每个服务端 tick 调用一次。 */
    fun poll(level: ServerLevel) {
        if (platformTickets.isNotEmpty() && (ready || closed || failed)) releasePlatformTickets()
        if (closed || failed) return
        val veh = entity
        if (veh != null && ready) {
            blockContacts.beginTick(VehicleBlockCollision.enabled(veh))
            if (publishedSnapshot != null) veh.pendingFlight = null
            animatedHull?.update(veh, this)
            for (module in modules) module.onServerTick(veh, level)
            veh.applyTerrainImpact(terrainImpacts)
            if (groundModule != null) updateRunningSound(veh)
        }
        if (ready || attachQueued) return

        val physics = level.physicsLevelOrNull
        if (physics == null || physics.isTaskOfficeClosed) {
            status = "waiting-for-spark-physics-level"
            return
        }
        val hull = hullPlan
        val tuning = hullTuning
        if (hull == null || tuning == null) {
            failed = true
            status = "missing-hull-plan"
            return
        }
        val probes = registeredChunks
        if (probes.isEmpty()) {
            val allBoxes = buildList {
                addAll(hull.boxes)
                animatedHull?.let { addAll(it.bindBoxes) }
                for (m in modules) addAll(m.extraTerrainBoxes())
            }
            val allSpheres = modules.flatMap { it.extraTerrainSpheres() }
            val padXZ = modules.maxOfOrNull { it.terrainPadXZ() } ?: 0.5
            val padY = modules.maxOfOrNull { it.terrainPadY() } ?: 1.0
            val builtProbes = NativeBodyBuilder.buildTerrainProbes(
                boxes = allBoxes,
                spheres = allSpheres,
                initialRootPosition = initialRootPosition,
                initialRootRotation = initialRootRotation,
                padXZ = padXZ,
                padY = padY,
            )
            registeredChunks = builtProbes
            lastTerrainScheduleTick = Long.MIN_VALUE
            if (builtProbes.isEmpty() || builtProbes.first().yMax - builtProbes.first().yMin > level.height) {
                failed = true
                status = "invalid-terrain-footprint"
                return
            }
            if (MovingPlatforms.isAvailable()) {
                // 复用地形探针覆盖的区块矩形。水平跨度受装配上限约束，竖向按预约上限分段。
                val first = builtProbes.first()
                val last = builtProbes.last()
                platformTickets = buildList {
                    var y = first.yMin - 4.0
                    val top = first.yMax + 5.0
                    while (y < top) {
                        val ceiling = minOf(top, y + 256.0)
                        val bounds = AABB(first.chunk.minBlockX - 4.0, y, first.chunk.minBlockZ - 4.0,
                            last.chunk.maxBlockX + 5.0, ceiling, last.chunk.maxBlockZ + 5.0)
                        add(MovingPlatforms.prepareTerrain(level, bounds, TERRAIN_RESCHEDULE_TICKS.toInt()))
                        y = ceiling
                    }
                }
            }
        }
        val activeProbes = registeredChunks
        val now = level.gameTime
        if (lastTerrainScheduleTick == Long.MIN_VALUE || now - lastTerrainScheduleTick >= TERRAIN_RESCHEDULE_TICKS) {
            for (probe in activeProbes) {
                level.scheduleChunkLoad(
                    probe.chunk,
                    probe.yMin,
                    probe.yMax,
                    delayTicks = 0,
                    holdTicks = TERRAIN_HOLD_PHYSICS_STEPS,
                )
            }
            lastTerrainScheduleTick = now
        }
        if (platformTickets.any { !it.renew(TERRAIN_RESCHEDULE_TICKS.toInt()) }) {
            // 物理世界重启或长时间中断后，按完整装配重新收集预约。
            registeredChunks = emptyList()
            releasePlatformTickets()
            return
        }
        if (platformTickets.any { !it.isReady() } ||
            !activeProbes.all { level.isChunkTerrainReady(it.chunk, it.yMin, it.yMax) }) {
            status = "waiting-for-terrain"
            return
        }

        // 在所属服务端线程上于世界外构造刚体与关节，并提前初始化线程受限的 stateOf(body)。
        val built = try {
            buildNativeAssembly(hull, tuning).also { assembly ->
                for (body in assembly.attachOrderBodies) stateOf(body)
            }
        } catch (t: Throwable) {
            Mod.LOGGER.error("[SBW physics] failed to construct native assembly for {}", vehicleId, t)
            failed = true
            status = "construction-failed"
            releasePlatformTickets()
            return
        }
        nativeAssembly = built
        attachQueued = true
        status = "attaching"

        physics.submitImmediateTask(PPhase.ALL) {
            var published = false
            val subscriptions = ArrayList<Subscription>(16)
            try {
                val cancel = synchronized(lifecycleLock) {
                    closed || entity?.isRemoved == true || entity?.level() !== level
                }
                if (cancel) {
                    synchronized(lifecycleLock) {
                        if (!closed) status = "attach-cancelled"
                    }
                    return@submitImmediateTask
                }
                val world = physics.world
                for (body in built.attachOrderBodies) world.attachBody(body)
                airModule?.initialFlight?.let { flight ->
                    val center = built.hull.getPhysicsLocationDp(Vec3d())
                    val omega = flight.angularVelocity
                    for (body in built.attachOrderBodies) {
                        val p = body.getPhysicsLocationDp(Vec3d())
                        val v = flight.velocityAt(Vec3(p.x - center.x, p.y - center.y, p.z - center.z))
                        body.setLinearVelocityDp(Vec3d(v.x, v.y, v.z))
                        body.setAngularVelocityDp(Vec3d(omega.x, omega.y, omega.z))
                    }
                }
                for (joint in built.attachOrderJoints) world.addJoint(joint)

                val stepProvider = { currentStepSeconds(physics) }
                val wakeAll = { wakeAssembly(built) }
                // Filter every part before suspension, ground sensing and deck support.
                for (body in built.attachOrderBodies) {
                    subscriptions += body.onCollidePre { event ->
                        val platform = MovingPlatforms.surfaceOf(event.o2)
                        if (platform != null) return@onCollidePre !platform.passThrough(event.o2Point)
                        val pos = event.passThroughBlock() ?: return@onCollidePre true
                        // A rejected manifold never reaches the ordinary solid-block collector.
                        if (blockContacts.enabled) {
                            blockContacts.observe(sample.linearVelocity, event.o2Point.getNormalWorld(Vector3f()), pos)
                        }
                        false
                    }
                    subscriptions += body.onCollideProcessed { event ->
                        val platform = MovingPlatforms.surfaceOf(event.o2)
                        if (platform != null) {
                            if (platform.passThrough(event.o2Point)) {
                                event.o1Point.setDistance(SmoothTerrainContactMath.DISABLED_CONTACT_DISTANCE)
                                SmoothTerrainContactMath.clearImpulses(event.o1Point)
                            }
                            return@onCollideProcessed
                        }
                        val pos = event.passThroughBlock()
                        if (pos != null) {
                            if (blockContacts.enabled && event.o1Point.distance <= 0.01f) {
                                blockContacts.observe(sample.linearVelocity, event.o2Point.getNormalWorld(Vector3f()), pos)
                            }
                            event.o1Point.setDistance(SmoothTerrainContactMath.DISABLED_CONTACT_DISTANCE)
                            SmoothTerrainContactMath.clearImpulses(event.o1Point)
                        }
                    }
                }
                for (module in modules) {
                    subscriptions += module.onAttachedOnPhysicsThread(physics, built.hull, hull, stepProvider, wakeAll)
                }
                // Observe contacts after wheel/terrain corrections. Deck support is resolved after the solve.
                for ((index, body) in built.attachOrderBodies.withIndex()) {
                    built.platforms?.parts?.get(index)?.let { part ->
                        subscriptions += body.onCollideSolved(part::observe)
                    }
                    val helicopterHull = body === built.hull && airModule?.plan?.airSpec?.kind == AirCraftKind.HELICOPTER
                    val normal = Vector3f()
                    val terrainPoint = Vector3f()
                    subscriptions += body.onCollideProcessed { event ->
                        val other = event.o2
                        val owner = other.owner
                        if (owner === body.owner) return@onCollideProcessed
                        val point = event.o1Point
                        val distance = point.distance
                        val n = event.o2Point.getNormalWorld(normal)
                        val frame = MovingPlatforms.surfaceOf(other)?.frame
                        val rotation = if (helicopterHull) sample.rotation else null
                        if (frame != null) {
                            val assembly = built.platforms ?: return@onCollideProcessed
                            if (distance <= SmoothTerrainContactMath.WHEEL_SUPPORT_MAX_DISTANCE) {
                                terrainImpacts.observePlatform(assembly.hullMotion.read(built.hull),
                                    assembly.deck.read(frame),
                                    event.o2Point.getPositionWorldDp(assembly.point), n, distance, airModule != null, rotation)
                            }
                            return@onCollideProcessed
                        }
                        built.contacts.observe(index, n, distance)
                        if (entity != null && (other.collisionGroup and CollisionGroups.TERRAIN) != 0) {
                            terrainImpacts.observe(sample.linearVelocity, n, distance, airModule != null, rotation)
                            if (blockContacts.enabled && distance <= 0.01f) {
                                blockContacts.observe(sample.linearVelocity, n, event.o2Point.getPositionWorld(terrainPoint))
                            }
                        }
                        if (owner is VehicleEntity && other is PhysicsRigidBody &&
                            distance <= SmoothTerrainContactMath.WHEEL_SUPPORT_MAX_DISTANCE && DeckMotion.isSupport(n.y)) {
                            point.setCombinedFriction(DeckMotion.supportFriction(body.friction * other.friction))
                        }
                    }
                }
                subscriptions += built.hull.onPrePhysicsTick {
                    if (!closed) grip?.let {
                        if (!built.hull.isActive) wakeAll()
                        it.step(built.hull, massKg.toDouble(), stepProvider().toDouble())
                    }
                }
                subscriptions += built.hull.onPostPhysicsTick {
                    capture(built, hull, physics.tickCount.toLong(), wakeAll, stepProvider())
                }
                val attachSample = NativeBodyBuilder.sampleHullRoot(
                    hull = built.hull,
                    hullPlan = hull,
                    grounded = false,
                    frame = 0L,
                    fallback = sample,
                )
                synchronized(lifecycleLock) {
                    if (!closed) {
                        towHull = TowHull(built.hull, world, localCenter, wakeAll) { active ->
                            groundModule?.underTow = active
                        }

                        attached = true
                        disposalSubscriptions = subscriptions.toList()
                        sample = attachSample
                        status = "running"
                        ready = true
                        published = true
                    }
                }
                if (!published) {
                    disposeNativeAssembly(built, physics, subscriptions.toList(), attempt = 0, announce = false)
                    return@submitImmediateTask
                }
                val moduleDesc = modules.mapNotNull { it.describeAttachLog().ifBlank { null } }.joinToString("; ")
                Mod.LOGGER.info(
                    "[SBW physics] attached native assembly: type={}, entityId={}, bodies={}, joints={}, totalMassKg={}, hullCenter={}, hullBoxes={}, modules=[{}]",
                    vehicleId,
                    entity?.id,
                    built.attachOrderBodies.size,
                    built.attachOrderJoints.size,
                    fmt(massKg),
                    localCenter,
                    hullBoxCount,
                    moduleDesc,
                )
            } catch (t: Throwable) {
                if (!published) {
                    for (sub in subscriptions) runCatching { sub.dispose() }
                    disposeNativeAssembly(built, physics, subscriptions.toList(), attempt = 0, announce = false)
                    synchronized(lifecycleLock) {
                        disposalSubscriptions = emptyList()
                        attached = false
                        ready = false
                        status = if (closed) "closed" else "attach-failed"
                        if (!closed) failed = true
                    }
                }
                Mod.LOGGER.error("[SBW physics] failed to attach native assembly for {}", vehicleId, t)
            }
        }
    }

    /** 主线程在装配接管采样、退出或构造失败时释放预约。 */
    private fun releasePlatformTickets() {
        for (i in platformTickets.indices) platformTickets[i].release()
        platformTickets = emptyList()
    }

    /** 释放原生所有权；可幂等重复调用（覆盖 `VehicleEntity.remove` / `onRemovedFromWorld` / `LevelEvent.Unload`）。 */
    fun close() {
        releasePlatformTickets()
        grip = null
        val assembly: NativeAssemblySet
        val physics: PhysicsLevel?
        synchronized(lifecycleLock) {
            if (closed) return
            closed = true
            towHull?.live = false
            ready = false
            status = "closed"
            for (module in modules) module.onCloseOnServerThread(entity)
            entity?.groundRunningSound?.stop()
            entity?.groundRunningSound = null
            assembly = nativeAssembly ?: return
            physics = ownedLevel?.physicsLevelOrNull
        }
        // 不能在这里就丢掉 nativeAssembly：从这一刻到物理线程真正摘除关节/刚体之间，
        // 它是这些 Java 刚体的长生命周期强引用。Bullet 只持有弱全局引用，若此时被 GC，
        // 清理器会在物理线程步进期间并发释放原生对象（弱引用槽位复用后甚至会被解析成别的对象）。
        // nativeAssembly 由 disposeNativeAssembly 在成功摘除后清空。
        if (physics == null || physics.isTaskOfficeClosed) {
            disposalSubscriptions = emptyList()
            attached = false
            return
        }
        val subscriptions = disposalSubscriptions
        physics.submitImmediateTask(PPhase.ALL) {
            disposeNativeAssembly(assembly, physics, subscriptions, attempt = 0, announce = true)
        }
    }

    /** 服务端线程上的根体/装配任务派发入口。 */
    fun submitPhysics(description: String, action: (PhysicsRigidBody, NativeRootSample) -> Unit) {
        submitPhysicsChecked(description, action)
    }

    /** 服务端线程任务派发入口；任务成功入队时返回 true。 */
    internal fun submitPhysicsChecked(
        description: String,
        action: (PhysicsRigidBody, NativeRootSample) -> Unit,
    ): Boolean {
        if (closed || !ready) return false
        val assembly = nativeAssembly ?: return false
        val physics = ownedLevel?.physicsLevelOrNull ?: return false
        if (physics.isTaskOfficeClosed) return false
        physics.submitImmediateTask(PPhase.ALL) {
            if (closed && !attached) return@submitImmediateTask
            try {
                action(assembly.hull, sample)
            } catch (t: Throwable) {
                Mod.LOGGER.error("[SBW physics] native request '{}' failed", description, t)
            }
        }
        return true
    }

    /** 仅物理线程调用：唤醒整车所有刚体。 */
    internal fun wakeAllBodiesOnPhysicsThread() {
        val assembly = nativeAssembly ?: return
        wakeAssembly(assembly)
    }

    fun diagnostic(): VehiclePhysicsDiagnostic {
        val s = sample
        val suffix = if (ready) {
            modules.joinToString("") { it.diagnosticStatusSuffix() }
        } else ""
        var diag = VehiclePhysicsDiagnostic(
            frame = s.frame,
            waitingForTerrain = !ready,
            position = s.position,
            velocity = s.linearVelocity,
            rotation = Quaternionf(s.rotation),
            angularVelocity = s.angularVelocity,
            ready = ready,
            active = s.active,
            grounded = s.grounded,
            boxes = hullBoxCount,
            massKg = massKg,
            status = status + suffix,
            bodies = bodyCount,
            joints = jointCount,
        )
        for (module in modules) {
            diag = module.enrichDiagnostic(diag)
        }
        return diag
    }

    private fun buildNativeAssembly(
        hullPlan: NativeHullPlan,
        tuning: RigidBodyTuning,
    ): NativeAssemblySet {
        // 直接使用载具实体自身作为 SparkCore PhysicsHost，省去中间代理并让射线/碰撞回调直接拿到实体身份。
        val host: PhysicsHost = requireNotNull(entity) { "native assembly requires a VehicleEntity host" }
        val baseTag = vehicleId.substringAfter(':').replace(Regex("[^a-zA-Z0-9_]"), "_")
        // SparkCore 的 PhysicsHost.allPhysicsBodies 以 name 为键，owner=null 时按 name 删除。
        // 卸载/重载会给同一辆车重建整套刚体；若新旧两代沿用同一个 name，旧装配在物理线程
        // 延迟执行 owner=null 时会把新装配的登记项从 host 表里删掉。给每一代装配一个唯一 tag，
        // 保证新旧刚体在 host 表中互不覆盖。
        val tag = "${baseTag}_e${entity?.id ?: 0}_${ASSEMBLY_SEQUENCE.incrementAndGet()}"
        val hull = NativeBodyBuilder.buildCompoundBoxBody(
            name = "sbw_${tag}_hull",
            part = animatedHull?.initialPlan(entity, hullPlan) ?: hullPlan,
            host = host,
            tuning = tuning,
            initialRootPosition = initialRootPosition,
            initialRootRotation = initialRootRotation,
        )
        animatedHull?.bind(hull)
        val bodies = ArrayList<PhysicsRigidBody>(1 + modules.sumOf { it.extraBodyCount })
        val joints = ArrayList<PhysicsJoint>(modules.sumOf { it.extraJointCount })
        bodies += hull
        for (module in modules) {
            val start = if (module is TurretMountModule) chassis?.frame(module.chassisId) else null
            val parts = module.constructOnServerThread(
                tag = tag,
                host = host,
                hull = hull,
                hullPlan = hullPlan,
                initialRootPosition = start?.position ?: initialRootPosition,
                initialRootRotation = start?.rotation ?: initialRootRotation,
            )
            bodies.addAll(parts.bodies)
            joints.addAll(parts.joints)
        }
        val assembledKg = bodies.sumOf { it.mass.toDouble() }.toFloat()
        require(massMatches(massKg, assembledKg)) { "$vehicleId: OBB total $massKg kg, assembled $assembledKg kg" }
        return NativeAssemblySet(
            hull = hull,
            attachOrderBodies = bodies.toList(),
            detachOrderBodies = bodies.asReversed().toList(),
            attachOrderJoints = joints.toList(),
            detachOrderJoints = joints.asReversed().toList(),
            // 无外部平台时，地面载具和带起落架的飞机仍可由其他 SBW 载具承托。
            platforms = if (groundModule != null || landingGearModule != null || MovingPlatforms.isAvailable())
                PlatformAssembly(bodies) else null,
        )
    }

    // Independent of driver and ignition: a towed or coasting vehicle still rolls.
    private fun updateRunningSound(vehicle: VehicleEntity) {
        val snapshot = publishedSnapshot
        val motion = snapshot?.contactMotion
        if (motion == null || vehicle.isRemoved || !vehicle.computed().engineType.usesGroundMotor) {
            vehicle.groundRunningSound?.stop()
            return
        }
        val sound = vehicle.groundRunningSound ?: GroundRunningSound(
            groundModule is TrackedDriveModule, vehicle.computed().engineInfo,
        ).also { vehicle.groundRunningSound = it }
        sound.tick(
            vehicle, motion, snapshot.rigid.grounded, snapshot.rigid.velocity.horizontalDistance(),
            amphibiousModule != null, snapshot.render.tracked
        )
    }

    private fun capture(
        assembly: NativeAssemblySet,
        hullPlan: NativeHullPlan,
        frame: Long,
        wakeAll: () -> Unit,
        stepSeconds: Float,
    ) {
        if (closed) return
        assembly.platforms?.finishStep()
        for (module in modules) {
            module.onPostPhysicsStep(assembly.hull, hullPlan, frame, wakeAll)
        }
        val bodies = assembly.attachOrderBodies
        val grounded = assembly.contacts.finishStep(
            active = { bodies[it].isActive },
            enabled = { bodies[it].collideWithGroups != 0 },
            platform = { MovingPlatformCompat.grounded(bodies[it], false) },
        )
        sample = NativeBodyBuilder.sampleHullRoot(
            hull = assembly.hull,
            hullPlan = hullPlan,
            grounded = grounded,
            frame = frame,
            fallback = sample,
        )
        // Sample Bullet only on the physics thread, including independent wheels and moving mounts.
        val point = com.simsilica.mathd.Vec3d()
        var x = 0.0
        var y = 0.0
        var z = 0.0
        var kg = 0.0
        for (body in assembly.attachOrderBodies) {
            body.getPhysicsLocationDp(point)
            val m = body.mass.toDouble()
            x += m * point.x
            y += m * point.y
            z += m * point.z
            kg += m
        }
        val combined = Vec3(x / kg, y / kg, z / kg)
        assemblyCenter = combined
        val hullOffset = sample.rotation.rotate(localCenter)
        val totalOffset = combined.subtract(sample.position)
        val centers = MassCenters(
            hullOffset.x.toFloat(), hullOffset.y.toFloat(), hullOffset.z.toFloat(),
            totalOffset.x.toFloat(), totalOffset.y.toFloat(), totalOffset.z.toFloat(),
        )
        simulationSeconds += stepSeconds
        val root = sample
        val mounts = turretModules.associate { module ->
            val joint = module.currentSample
            module.turretId to ArticulationRenderState(
                joint.turretYawRad, joint.barrelPitchRad, joint.barrelRecoilM, joint.barrelRecoilVelMps,
                recoilBone = module.recoilBone,
            )
        }
        val render = (renderStateSnapshot() ?: VehiclePhysicsRenderState(physicsFrame = frame))
            .copy(chassis = chassis?.rotations.orEmpty(), grounded = root.grounded, skidGain = groundModule?.contactMotion?.skidGain ?: 0f, massCenters = centers)
        publishedSnapshot = VehicleSnapshot(
            contactMotion = groundModule?.contactMotion,
            rigid = RigidState(
                root.frame, 0L, root.position, Quaternionf(root.rotation),
                root.linearVelocity, root.angularVelocity, root.grounded
            ),
            render = if (mounts.isEmpty()) render else render.copy(mounts = mounts),
            bodyGeneration = generation,
            simulationSeconds = simulationSeconds,
        )
    }

    private fun disposeNativeAssembly(
        assembly: NativeAssemblySet,
        physics: PhysicsLevel,
        subscriptions: List<Subscription>,
        attempt: Int,
        announce: Boolean,
    ) {
        for (sub in subscriptions) runCatching { sub.dispose() }
        if (disposalSubscriptions === subscriptions) disposalSubscriptions = emptyList()
        try {
            val world = physics.world
            towHull?.live = false
            towHull = null

            for (joint in assembly.detachOrderJoints) {
                if (world.contains(joint)) world.removeJoint(joint)
            }
            for (body in assembly.detachOrderBodies) {
                if (body.isInWorld) world.detachBody(body)
                (body as? VehicleRigidBody)?.platformSupport = null
                body.owner = null
            }
            for (module in modules) module.onDetachedOnPhysicsThread()
            attached = false
            if (nativeAssembly === assembly) nativeAssembly = null
            if (announce) {
                Mod.LOGGER.info(
                    "[SBW physics] detached native assembly: type={}, entityId={}",
                    vehicleId,
                    entity?.id,
                )
            }
        } catch (t: Throwable) {
            Mod.LOGGER.error(
                "[SBW physics] failed to detach native assembly for {} (attempt {})",
                vehicleId,
                attempt + 1,
                t,
            )
            if (attempt < MAX_DETACH_RETRIES && !physics.isTaskOfficeClosed) {
                physics.submitDelayedTask(
                    "sbw_assembly_detach_${System.identityHashCode(assembly)}_${attempt + 1}",
                    PPhase.ALL,
                    1,
                ) {
                    disposeNativeAssembly(assembly, physics, subscriptions, attempt + 1, announce)
                }
            }
        }
    }

    private fun wakeAssembly(assembly: NativeAssemblySet) {
        for (body in assembly.attachOrderBodies) body.activate(true)
    }

    private fun currentStepSeconds(physics: PhysicsLevel): Float {
        // Spark PhysicsLevel.tps 已包含 baseStep * 20，每次 world.update 的固定步长即为 1 / tps。
        return 1f / physics.tps.coerceAtLeast(20).toFloat()
    }

    companion object {
        /** 装配代次：同一辆载具每次卸载重载/重建都会得到新的刚体名。 */
        private val ASSEMBLY_SEQUENCE = AtomicLong()

        private const val TERRAIN_HOLD_PHYSICS_STEPS = 1200
        private const val TERRAIN_RESCHEDULE_TICKS = 40L
        private const val MAX_DETACH_RETRIES = 3

        private const val TURRET_BODY_RESTITUTION = 0.0f
        private const val TURRET_BODY_LINEAR_DAMPING = 0.05f
        private const val TURRET_BODY_ANGULAR_DAMPING = 0.2f
        private const val TURRET_SLEEP_THRESHOLD = 0.05f
        private const val TURRET_CCD_MOTION_THRESHOLD = 0.2f
        private const val TURRET_CCD_SWEPT_SPHERE_RADIUS = 0.08f

        private const val WHEELED_HULL_RESTITUTION = 0.0f
        private const val WHEELED_HULL_LINEAR_DAMPING = 0.03f
        private const val WHEELED_HULL_ANGULAR_DAMPING = 0.15f
        private const val WHEELED_SLEEP_THRESHOLD = 0.08f
        private const val WHEELED_CCD_MOTION_THRESHOLD = 0.25f
        private const val WHEELED_CCD_SWEPT_SPHERE_RADIUS = 0.10f

        fun turretBodyTuning(friction: Float): RigidBodyTuning = RigidBodyTuning(
            friction = friction,
            restitution = TURRET_BODY_RESTITUTION,
            linearDamping = TURRET_BODY_LINEAR_DAMPING,
            angularDamping = TURRET_BODY_ANGULAR_DAMPING,
            linearSleepingThreshold = TURRET_SLEEP_THRESHOLD,
            angularSleepingThreshold = TURRET_SLEEP_THRESHOLD,
            ccdMotionThreshold = TURRET_CCD_MOTION_THRESHOLD,
            ccdSweptSphereRadius = TURRET_CCD_SWEPT_SPHERE_RADIUS,
        )

        fun wheeledHullTuning(friction: Float): RigidBodyTuning = RigidBodyTuning(
            friction = friction,
            restitution = WHEELED_HULL_RESTITUTION,
            linearDamping = WHEELED_HULL_LINEAR_DAMPING,
            angularDamping = WHEELED_HULL_ANGULAR_DAMPING,
            linearSleepingThreshold = WHEELED_SLEEP_THRESHOLD,
            angularSleepingThreshold = WHEELED_SLEEP_THRESHOLD,
            ccdMotionThreshold = WHEELED_CCD_MOTION_THRESHOLD,
            ccdSweptSphereRadius = WHEELED_CCD_SWEPT_SPHERE_RADIUS,
        )

        /** 空中载具零人工阻尼调优：全部阻力与稳定力矩均由 6-DOF 气动/浮空求解器显式提供。 */
        fun airHullTuning(friction: Float): RigidBodyTuning = RigidBodyTuning(
            friction = friction,
            restitution = 0.0f,
            linearDamping = 0f,
            angularDamping = 0f,
            linearSleepingThreshold = WHEELED_SLEEP_THRESHOLD,
            angularSleepingThreshold = WHEELED_SLEEP_THRESHOLD,
            ccdMotionThreshold = WHEELED_CCD_MOTION_THRESHOLD,
            ccdSweptSphereRadius = WHEELED_CCD_SWEPT_SPHERE_RADIUS,
        )

        /** 构造固定炮台会话（车体 + 一个或多个原生炮塔模块）。 */
        fun createTurret(
            entity: VehicleEntity,
            level: ServerLevel,
            mountPlan: NativeTurretMountPlan,
            profile: StaticTurretPhysicsProfile,
            position: Vec3,
            rotation: Quaternionf,
        ): VehicleBody {
            val tuning = turretBodyTuning(profile.friction)
            return VehicleBody(
                entity = entity,
                ownedLevel = level,
                vehicleId = profile.vehicleId,
                massKg = profile.massKg,
                hullPlan = mountPlan.hull,
                hullTuning = entity.computed().physics.hullTuning(tuning),
                groundModule = null,
                shipModule = null,
                airModule = null,
                amphibiousModule = null,
                turretModules = listOf(TurretMountModule(mountPlan, tuning)),
                initialPosition = position,
                initialRotation = rotation,
            )
        }

        /** 构造轮式载具会话（车体 + 轮式行走模块 + 可选两栖浮渡与炮塔模块）。 */
        fun createWheeled(
            entity: VehicleEntity,
            level: ServerLevel,
            wheeledPlan: NativeWheeledPlan,
            profile: WheeledPhysicsProfile,
            position: Vec3,
            rotation: Quaternionf,
            turretModules: List<TurretMountModule> = emptyList(),
            amphibiousPlan: NativeAmphibiousPlan? = null,
        ): VehicleBody {
            val tuning = entity.computed().physics.hullTuning(wheeledHullTuning(wheeledPlan.hullFriction))
            val chassis = wheeledPlan.sections.takeIf { it.isNotEmpty() }?.let {
                ChassisJointModule(it, tuning, entity.pendingChassis)
            }
            if (chassis != null) for (module in turretModules) {
                module.chassis = chassis
                module.chassisId = entity.chassisOwner(entity.turretRuntime(module.turretId)?.def?.yawBone)
            }
            val ground = WheeledDriveModule(wheeledPlan, profile.stepHeightM, profile.massKg, chassis)
            return VehicleBody(
                entity = entity,
                ownedLevel = level,
                vehicleId = profile.vehicleId,
                massKg = profile.massKg,
                hullPlan = wheeledPlan.hull,
                hullTuning = tuning,
                chassis = chassis,
                groundModule = ground,
                shipModule = null,
                airModule = null,
                amphibiousModule = amphibiousPlan?.let { AmphibiousBuoyancyModule(it, ground) },
                turretModules = turretModules,
                initialPosition = position,
                initialRotation = rotation,
            )
        }

        /** 构造履带载具会话（车体 + 履带行走模块 + 可选两栖浮渡与炮塔/遥控武器站模块）。 */
        fun createTracked(
            entity: VehicleEntity,
            level: ServerLevel,
            trackedPlan: NativeTrackedPlan,
            profile: TrackedPhysicsProfile,
            position: Vec3,
            rotation: Quaternionf,
            turretModules: List<TurretMountModule> = emptyList(),
            amphibiousPlan: NativeAmphibiousPlan? = null,
        ): VehicleBody {
            val ground = TrackedDriveModule(trackedPlan, profile.stepHeightM, profile.massKg)
            return VehicleBody(
                entity = entity,
                ownedLevel = level,
                vehicleId = profile.vehicleId,
                massKg = profile.massKg,
                hullPlan = trackedPlan.hull,
                hullTuning = entity.computed().physics.hullTuning(wheeledHullTuning(trackedPlan.hullFriction)),
                groundModule = ground,
                shipModule = null,
                airModule = null,
                amphibiousModule = amphibiousPlan?.let { AmphibiousBuoyancyModule(it, ground) },
                turretModules = turretModules,
                initialPosition = position,
                initialRotation = rotation,
            )
        }

        /** 构造船舰会话（船体 + 原生 Spark 浮力水动力模块 + 可选船载炮塔模块）。 */
        fun createShip(
            entity: VehicleEntity,
            level: ServerLevel,
            shipPlan: NativeShipPlan,
            profile: ShipPhysicsProfile,
            position: Vec3,
            rotation: Quaternionf,
            turretModules: List<TurretMountModule> = emptyList(),
        ): VehicleBody = VehicleBody(
            entity = entity,
            ownedLevel = level,
            vehicleId = profile.vehicleId,
            massKg = profile.massKg,
            hullPlan = shipPlan.hull,
            hullTuning = entity.computed().physics.hullTuning(wheeledHullTuning(shipPlan.landFriction)),
            groundModule = null,
            shipModule = ShipDriveModule(shipPlan),
            airModule = null,
            amphibiousModule = null,
            turretModules = turretModules,
            initialPosition = position,
            initialRotation = rotation,
        )

        /** 构造空中载具会话（机身 + 通用 6-DOF 飞行模块 + 可选起落架模块与机载物理炮塔模块）。 */
        fun createAir(
            entity: VehicleEntity,
            level: ServerLevel,
            airPlan: NativeAirPlan,
            profile: AirPhysicsProfile,
            position: Vec3,
            rotation: Quaternionf,
            turretModules: List<TurretMountModule> = emptyList(),
        ): VehicleBody {
            val gearModule = if (airPlan.gearWheels.isNotEmpty()) LandingGearModule(airPlan) else null
            val saved = entity.pendingFlight?.takeIf { it.kind == airPlan.airSpec.kind }
            val flight = AirFlightModule(airPlan, landingGear = gearModule, initialFlight = saved)
            if (saved != null) flight.restoreFlight(entity, saved)
            return VehicleBody(
                entity = entity,
                ownedLevel = level,
                vehicleId = profile.vehicleId,
                massKg = profile.massKg,
                hullPlan = airPlan.hull,
                hullTuning = entity.computed().physics.hullTuning(airHullTuning(airPlan.friction)),
                groundModule = null,
                shipModule = null,
                airModule = flight,
                amphibiousModule = null,
                landingGearModule = gearModule,
                turretModules = turretModules,
                initialPosition = position,
                initialRotation = rotation,
            )
        }
    }
}
