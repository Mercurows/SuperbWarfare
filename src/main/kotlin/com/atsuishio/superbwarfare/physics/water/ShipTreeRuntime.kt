package com.atsuishio.superbwarfare.physics.water

import com.atsuishio.superbwarfare.physics.DeckMotion
import cn.solarmoon.spark_core.physics.PhysicsHost
import cn.solarmoon.spark_core.physics.articulation.MultiBodyDefinition
import cn.solarmoon.spark_core.physics.articulation.MultiBodyInitialState
import cn.solarmoon.spark_core.physics.articulation.MultiBodyQueries
import cn.solarmoon.spark_core.physics.articulation.Rotation3d
import cn.solarmoon.spark_core.physics.articulation.Vector3d
import cn.solarmoon.spark_core.physics.body.BodyRuntime
import cn.solarmoon.spark_core.physics.body.CollisionGroups
import cn.solarmoon.spark_core.physics.body.collideWithOwnerGroups
import cn.solarmoon.spark_core.physics.body.name
import cn.solarmoon.spark_core.physics.body.onResolvedContact
import cn.solarmoon.spark_core.physics.body.owner
import cn.solarmoon.spark_core.physics.level.PhysicsLevel
import cn.solarmoon.spark_core.util.Subscription
import com.atsuishio.superbwarfare.physics.AirRenderState
import com.atsuishio.superbwarfare.physics.DriveFrame
import com.atsuishio.superbwarfare.physics.RigidState
import com.atsuishio.superbwarfare.physics.VehiclePhysicsRenderState
import com.atsuishio.superbwarfare.physics.VehiclePhysicsSpec
import com.atsuishio.superbwarfare.physics.VehicleTreeRuntime
import com.atsuishio.superbwarfare.physics.air.AirVehicleTreeRuntime
import com.atsuishio.superbwarfare.physics.joml
import com.atsuishio.superbwarfare.physics.tracked.GunMountAssembly
import com.atsuishio.superbwarfare.physics.tracked.GunMountState
import com.atsuishio.superbwarfare.physics.tracked.TrackedCollisionDebug
import com.atsuishio.superbwarfare.physics.tracked.TrackedDebugInspectable
import com.atsuishio.superbwarfare.physics.tracked.TrackedTerrainDebugMesh
import com.atsuishio.superbwarfare.physics.tracked.TreeImpulseEvent
import com.atsuishio.superbwarfare.physics.tracked.TreeImpulses
import com.atsuishio.superbwarfare.physics.tracked.TurretArticulationController
import com.atsuishio.superbwarfare.physics.tracked.linkMaterial
import com.atsuishio.superbwarfare.physics.tracked.toArticulation
import com.jme3.bullet.MultiBody
import com.jme3.bullet.MultiBodySpace
import com.jme3.bullet.collision.shapes.CollisionShape
import com.jme3.bullet.objects.MultiBodyCollider
import com.jme3.math.Vector3f
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.Vec3
import org.joml.Quaternionf
import java.util.Queue
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.max
import kotlin.math.sqrt
import com.atsuishio.superbwarfare.data.vehicle.subdata.StabilizerType
import com.atsuishio.superbwarfare.physics.tracked.TrackedTerrainDebugService
import com.atsuishio.superbwarfare.physics.tracked.TurretStabilizerInput
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.exp

/**
 * 船舰 60 Hz 多体水动力运行时（覆盖 `speedboat` 与 `tiny_speedboat`）。
 *
 * 船体完全采用 SBW 上游精细 OBB，支持可选可动炮塔（如 `speedboat` 船艏机枪），
 * 基于主线程采样的 5 点水面高度实现 60 Hz 阿基米德分布式浮力、滑行抬头、龙骨抗侧滑、
 * 过弯自然内倾与陆地搁浅高摩擦碰撞。
 */
internal class ShipTreeRuntime(
    private val level: PhysicsLevel,
    private val host: PhysicsHost,
    private val vehicle: VehiclePhysicsSpec,
    private val shipSpec: ShipPhysicsSpec,
    private val hullShape: CollisionShape,
    turretShape: CollisionShape?,
    barrelShape: CollisionShape?,
) : VehicleTreeRuntime, TrackedDebugInspectable {

    private val nominalStepSeconds = level.stepSeconds.toDouble()
    private val bindings = ArrayDeque<AutoCloseable>()
    private val gunAssembly: GunMountAssembly?
    private val definition: MultiBodyDefinition
    private val baseInertia: Vector3d

    private lateinit var tree: MultiBody
    override lateinit var chassis: MultiBodyCollider
        private set
    private var space: MultiBodySpace? = null
    private var queries: MultiBodyQueries? = null
    private var gunMount: TurretArticulationController? = null
    private var rebuild: Subscription? = null
    private val hullColliders = ArrayList<MultiBodyCollider>(4)

    private var initialTerrainReady = false
    private var pendingGroundTouch = false
    private var supported = false
    private var inWater = false
    private var throttleSmoothed = 0.0
    private var steerSmoothed = 0.0
    private var propPhaseRad = 0.0
    private var aimYawRad = 0.0
    private var aimPitchRad = 0.0
    private var aimActive = false
    private var aimWorldDir: Vec3? = null
    private var aimStabilizer = StabilizerType.NONE
    private val stabilizerInput = TurretStabilizerInput()
    @Volatile internal var captureCollisionForDiagnostics = false
    @Volatile private var collisionDebug: TrackedCollisionDebug.Snapshot? = null
    private val collisionDebugEpoch = AtomicLong()

    private val currentInput = ShipControlInput()
    private val tmpPos = Vector3f()
    private val tmpVel = Vector3f()
    private val tmpAngVel = Vector3f()
    private val tmpQuatJme = com.jme3.math.Quaternion()
    private val tmpQuat = Quaternionf()
    private val tmpLocalPt = org.joml.Vector3f()
    private val tmpR = org.joml.Vector3f()
    private val tmpLocalVel = org.joml.Vector3f()
    private val tmpLocalAng = org.joml.Vector3f()
    private val tmpFwd = org.joml.Vector3f()
    private val tmpRight = org.joml.Vector3f()
    private val tmpUp = org.joml.Vector3f()
    private val tmpForce = org.joml.Vector3f()
    private val tmpTorque = org.joml.Vector3f()
    private val tmpCross = org.joml.Vector3f()

    init {
        val plan = vehicle.massPlan
        require(plan.valid) { "${vehicle.diagnosticName} ship mass plan invalid: ${plan.problems}" }

        val links = ArrayList<MultiBodyDefinition.Link>()
        gunAssembly = if (vehicle.turret != null && turretShape != null && plan.turretMassKg > 0f) {
            val assembly = GunMountAssembly(
                vehicle.turret,
                vehicle.barrel,
                vehicle.barrelRecoil,
                mechanism = null,
                plan = plan,
            )
            assembly.appendLinks(links, BASE, turretShape, barrelShape)
            assembly
        } else {
            null
        }

        val baseMassKg = (plan.chassisMassKg.toDouble() - (gunAssembly?.hullBalanceMassKg ?: 0.0))
            .coerceAtLeast(10.0)
        val rawMat = linkMaterial(hullShape, baseMassKg.toFloat())
        baseInertia = AirVehicleTreeRuntime.clampPositiveInertia(
            rawMat.inertia(),
            baseMassKg,
            shipSpec.chassisHalfExtents,
        )
        definition = MultiBodyDefinition(MultiBodyDefinition.Material(baseMassKg, baseInertia), false, true, links)
    }

    override val hasRecoilSlide: Boolean get() = (gunAssembly?.recoilLink ?: -1) >= 0
    override val consumesImpulses: Boolean get() = queries != null
    override fun isSupported(): Boolean = supported

    override fun place(center: Vec3, state: RigidState, turretYaw: Float, barrelPitch: Float) {
        level.assertPhysicsThread()
        val current = level.physicsSpace() as MultiBodySpace
        check(!::tree.isInitialized) { "ShipTreeRuntime cannot be placed twice" }

        tree = definition.create(0.0, 0.0)
        val rot = state.rotation
        val coords = DoubleArray(tree.countPositionVariables())
        aimYawRad = turretYaw.toDouble()
        aimPitchRad = barrelPitch.toDouble()
        gunAssembly?.let { assembly ->
            val mount = assembly.createController(turretYaw.toDouble(), barrelPitch.toDouble())
            coordinatesOrZero(coords, assembly.turretLink, mount.initialYawRad)
            if (assembly.pitchLink >= 0) coordinatesOrZero(coords, assembly.pitchLink, mount.initialPitchRad)
            gunMount = mount
        }

        MultiBodyInitialState.initialize(
            tree,
            center.toArticulation(),
            Rotation3d(rot.x.toDouble(), rot.y.toDouble(), rot.z.toDouble(), rot.w.toDouble()),
            state.velocity.toArticulation(),
            state.angularVelocity.toArticulation(),
            coords,
            DoubleArray(tree.countDofs()),
        )

        chassis = tree.addBaseCollider(hullShape)
        chassis.name = "sbw_ship_chassis"
        chassis.owner = host
        chassis.collisionGroup = CollisionGroups.CHASSIS
        chassis.setCollideWithGroups(SHIP_BODY_MASK)
        chassis.collideWithOwnerGroups = CollisionGroups.NONE
        chassis.friction = 0.85f
        chassis.restitution = 0.02f
        DeckMotion.attachHull(chassis)
        chassis.onResolvedContact { event ->
            val snap = event.snapshot
            if (snap.normalImpulse.isFinite() && snap.normalImpulse > 0f && snap.normal.y >= 0.35) {
                pendingGroundTouch = true
            }
        }
        hullColliders += chassis

        gunAssembly?.parts?.forEach { part ->
            val c = tree.getLink(part.link).addCollider(part.shape)
            c.name = part.name
            c.owner = host
            c.collisionGroup = CollisionGroups.CHASSIS
            c.setCollideWithGroups(SHIP_BODY_MASK)
            c.collideWithOwnerGroups = CollisionGroups.NONE
            c.friction = GunMountAssembly.GUN_COLLIDER_FRICTION
            c.restitution = GunMountAssembly.GUN_COLLIDER_RESTITUTION
            hullColliders += c
        }

        bind(current)
        rebuild = level.addPhysicsSpaceRebuildParticipant(
            beforeDestroy = ::releaseBindings,
            afterRebuild = { bind(it as MultiBodySpace) },
        )
    }

    private fun coordinatesOrZero(coords: DoubleArray, index: Int, value: Double) {
        if (index in coords.indices) coords[index] = value
    }

    private fun bind(current: MultiBodySpace) {
        space = current
        current.addMultiBody(tree)
        val q = MultiBodyQueries(current, tree)
        bindings.addLast(q)
        queries = q
        gunMount?.bind(current, tree, nominalStepSeconds)?.forEach(bindings::addLast)
    }

    private fun releaseBindings() {
        while (bindings.isNotEmpty()) {
            bindings.last().close()
            bindings.removeLast()
        }
        gunMount?.unbind()
        queries = null
        supported = false
    }

    override fun aimGuns(
        turretYawRad: Double,
        barrelPitchRad: Double,
        active: Boolean,
        worldAimDir: Vec3?,
        stabilizerType: StabilizerType,
    ) {
        aimYawRad = turretYawRad
        aimPitchRad = barrelPitchRad
        aimActive = active
        aimWorldDir = worldAimDir
        aimStabilizer = stabilizerType
    }

    private var lastStepSlept = false

    override fun applyImpulses(source: Queue<TreeImpulseEvent>) {
        val q = queries ?: return
        val activeSpace = space ?: return
        if (source.isNotEmpty()) {
            q.wakeUp()
        }
        TreeImpulses.applyQueued(source, activeSpace, tree, q, gunMount, baseInertia, rotation())
    }

    override fun prepare(input: DriveFrame): Boolean {
        level.assertPhysicsThread()
        val q = queries ?: return false
        val dt = level.substepStamp?.dtSeconds ?: nominalStepSeconds
        if (!dt.isFinite() || dt <= 0.0) return false

        input.shipInput?.let(currentInput::setFrom) ?: currentInput.clear()
        val hasWaterSample = currentInput.waterSurfaceY.any { it.isFinite() }
        val wantsActive = input.awake || inWater || hasWaterSample || !supported || !initialTerrainReady ||
            (currentInput.hasPilot && currentInput.engineActive) || aimActive ||
            abs(currentInput.throttleInput) > 1.0e-3 || abs(currentInput.steerInput) > 1.0e-3
        if (q.isSleeping()) {
            if (!wantsActive) {
                lastStepSlept = true
                return true
            }
            q.wakeUp()
        }
        lastStepSlept = false

        chassis.getPhysicsLocation(tmpPos)
        tree.baseVelocity(tmpVel)

        if (!initialTerrainReady) {
            val ext = shipSpec.chassisHalfExtents
            val hx = max(ext.x, 1.0) + 0.5
            val hy = max(ext.y, 1.0) + 1.5
            val hz = max(ext.z, 1.0) + 0.5
            val spawnBox = AABB(
                tmpPos.x - hx, tmpPos.y - hy - 1.0, tmpPos.z - hz,
                tmpPos.x + hx, tmpPos.y + hy, tmpPos.z + hz,
            )
            if (!level.terrainManager.isReady(spawnBox)) {
                tree.clearForcesAndTorques()
                tree.setBaseVelocity(Vector3f.ZERO)
                tree.setBaseAngularVelocity(Vector3f.ZERO)
                return false
            }
            initialTerrainReady = true
        }

        tree.clearForcesAndTorques()
        pendingGroundTouch = false

        chassis.getPhysicsRotation(tmpQuatJme)
        tree.baseAngularVelocity(tmpAngVel)
        tmpQuat.set(tmpQuatJme.x, tmpQuatJme.y, tmpQuatJme.z, tmpQuatJme.w).normalize()

        val invQ = Quaternionf(tmpQuat).conjugate()
        tmpLocalVel.set(tmpVel.x, tmpVel.y, tmpVel.z).rotate(invQ)
        tmpLocalAng.set(tmpAngVel.x, tmpAngVel.y, tmpAngVel.z).rotate(invQ)
        tmpFwd.set(0f, 0f, 1f).rotate(tmpQuat).normalize()
        tmpRight.set(-1f, 0f, 0f).rotate(tmpQuat).normalize()
        tmpUp.set(0f, 1f, 0f).rotate(tmpQuat).normalize()

        val mass = shipSpec.massKg
        val weightN = mass * shipSpec.gravity
        val pointCount = shipSpec.buoyancyPointsLocal.size
        val pointWeightN = weightN / pointCount.toDouble()
        val draft = shipSpec.designDraftM

        tmpForce.set(0f, 0f, 0f)
        tmpTorque.set(0f, 0f, 0f)

        // 1. 五点分布式阿基米德浮力与垂直水阻尼
        var submergedCount = 0
        var totalSubFraction = 0.0
        var maxWaterSurfaceY = Double.NEGATIVE_INFINITY
        val buoyancyMult = if (currentInput.wrecked) 0.25 else 1.0
        for (i in 0 until pointCount) {
            val surfaceY = currentInput.waterSurfaceY[i]
            if (!surfaceY.isFinite()) continue
            if (surfaceY > maxWaterSurfaceY) maxWaterSurfaceY = surfaceY
            val lp = shipSpec.buoyancyPointsLocal[i]
            tmpLocalPt.set(lp.x.toFloat(), lp.y.toFloat(), lp.z.toFloat())
            tmpR.set(tmpLocalPt).rotate(tmpQuat)
            val worldY = tmpPos.y.toDouble() + tmpR.y.toDouble()
            val depth = surfaceY - worldY
            if (depth <= 0.0) continue

            submergedCount++
            val frac = (depth / draft).coerceIn(0.0, 2.6)
            totalSubFraction += frac.coerceAtMost(1.0)
            val ptVy = tmpVel.y.toDouble() +
                (tmpAngVel.z.toDouble() * tmpR.x.toDouble() - tmpAngVel.x.toDouble() * tmpR.z.toDouble())
            val fy = (pointWeightN * frac * buoyancyMult - (mass / pointCount) * 3.4 * ptVy)
                .coerceIn(-weightN * 0.8, weightN * 1.4)
            tmpForce.y += fy.toFloat()
            tmpTorque.x += (-tmpR.z * fy).toFloat()
            tmpTorque.z += (tmpR.x * fy).toFloat()
        }

        // 若船体因外力/爆炸倒扣在水面导致龙骨 5 点暂时悬空，仍以船体 COM 相对水面的浸深提供基础托浮与自扶正通道，防止扣在水面起不来
        val capsizedOnWater = submergedCount == 0 &&
            maxWaterSurfaceY.isFinite() &&
            tmpPos.y.toDouble() <= maxWaterSurfaceY + shipSpec.chassisHalfExtents.y + 0.35
        if (capsizedOnWater) {
            val comDepth = (maxWaterSurfaceY - (tmpPos.y.toDouble() - shipSpec.chassisHalfExtents.y * 0.5))
                .coerceIn(0.0, draft * 2.0)
            val frac = (comDepth / draft).coerceIn(0.0, 2.0)
            val fy = (weightN * frac * buoyancyMult - mass * 3.2 * tmpVel.y.toDouble())
                .coerceIn(-weightN * 0.8, weightN * 1.6)
            tmpForce.y += fy.toFloat()
            totalSubFraction = (frac * pointCount.toDouble() * 0.6).coerceIn(0.0, pointCount.toDouble())
        }

        val wetRatio = (totalSubFraction / pointCount.toDouble()).coerceIn(0.0, 1.0)
        inWater = submergedCount > 0 || capsizedOnWater
        // 水中航行降低船体碰岸摩擦防止擦碰方块壁粘死锁舵，离水搁浅恢复高摩擦防陆地乱滑
        val desiredFriction = if (inWater) 0.15f else 0.75f
        if (chassis.friction != desiredFriction) {
            chassis.friction = desiredFriction
        }
        if (inWater || input.awake || tmpVel.lengthSquared() > 0.01f) {
            chassis.activate(true)
        }

        // 2. 推进与水动力学
        val uprightEnough = tmpUp.y >= 0.35f
        val canDrive = inWater && uprightEnough && !currentInput.wrecked && currentInput.hasPilot && currentInput.engineActive
        val targetThrottle = if (canDrive) currentInput.throttleInput.coerceIn(-1.0, 1.0) else 0.0
        val targetSteer = if (canDrive) currentInput.steerInput.coerceIn(-1.0, 1.0) else 0.0
        throttleSmoothed += (targetThrottle - throttleSmoothed) * (1.0 - exp(-3.2 * dt))
        steerSmoothed += (targetSteer - steerSmoothed) * (1.0 - exp(-5.0 * dt))

        if (inWater) {
            val dmgMul = if (currentInput.mainEngineDamaged) 0.72 else 1.0
            val sprintMul = if (currentInput.sprintInput && throttleSmoothed > 0.0) 1.3 else 1.0
            val maxSpeed = if (throttleSmoothed >= 0.0) {
                shipSpec.maxForwardSpeedMps * sprintMul * dmgMul
            } else {
                shipSpec.maxBackwardSpeedMps * dmgMul
            }
            val targetFwd = throttleSmoothed * maxSpeed

            val vxLocal = tmpLocalVel.x.toDouble()
            val vzLocal = tmpLocalVel.z.toDouble()
            val waterGrip = (0.35 + 0.65 * wetRatio)
            val fwdAccel = ((targetFwd - vzLocal) * 2.2 * waterGrip).coerceIn(-28.0, 32.0)
            // 龙骨强横向阻尼，转弯干净利落不侧滑漂移
            val latAccel = (-vxLocal * 4.5 * waterGrip).coerceIn(-35.0, 35.0)

            tmpCross.set((mass * latAccel).toFloat(), 0f, (mass * fwdAccel).toFloat()).rotate(tmpQuat)
            tmpForce.add(tmpCross)

            val pitchRad = atan2(tmpFwd.y.toDouble(), sqrt((tmpFwd.x * tmpFwd.x + tmpFwd.z * tmpFwd.z).toDouble()))
            // 全域 [-π, π] 精确计算右倾角（不截断 tmpUp.y），确保即便被外力掀翻/倒扣也能沿最短方向自扶正
            val rollRad = atan2(-tmpRight.y.toDouble(), tmpUp.y.toDouble())

            val speedRatio = (abs(vzLocal) / shipSpec.maxForwardSpeedMps.coerceAtLeast(4.0)).coerceIn(0.0, 1.2)
            val desiredPitchRad = if (!currentInput.wrecked && uprightEnough && vzLocal > 0.5) {
                Math.toRadians((6.5 * shipSpec.bodyPitchRate * speedRatio).coerceIn(0.0, 11.0))
            } else {
                0.0
            }
            // 右手系 +Z 向前、+X 向左：右转（steerSmoothed > 0）应温和向弯心右侧微倾（desiredRollRad > 0）
            val desiredRollRad = if (!currentInput.wrecked && uprightEnough) {
                Math.toRadians((steerSmoothed * 7.5 * shipSpec.bodyRollRate * speedRatio).coerceIn(-12.0, 12.0))
            } else {
                0.0
            }

            val steerAuthority = (0.35 + 0.65 * speedRatio).coerceIn(0.35, 1.1)
            val reverseSign = if (vzLocal < -1.0 && throttleSmoothed < 0.0) -1.0 else 1.0
            val targetWy = if (uprightEnough) {
                -steerSmoothed * shipSpec.maxYawRateRadPerS * steerAuthority * reverseSign
            } else {
                0.0
            }

            // 右手系校验：
            // - 绕 +X：+τ_x 为低头，船头上仰 pitchRad > 0 时需要 +τ_x 压低（负反馈）
            // - 绕 +Z：+τ_z 为右倾，船向右倾 rollRad > 0 时必须施加 -τ_z 向左扶正（负反馈！）
            val alphaX = if (!currentInput.wrecked) {
                ((pitchRad - desiredPitchRad) * 9.5 - tmpLocalAng.x * 5.5).coerceIn(-12.0, 12.0)
            } else {
                (-tmpLocalAng.x * 3.0).coerceIn(-8.0, 8.0)
            }
            val alphaZ = if (!currentInput.wrecked) {
                (-(rollRad - desiredRollRad) * 14.0 - tmpLocalAng.z * 6.5).coerceIn(-16.0, 16.0)
            } else {
                (-tmpLocalAng.z * 3.0).coerceIn(-8.0, 8.0)
            }
            val alphaY = ((targetWy - tmpLocalAng.y) * 5.5).coerceIn(-8.0, 8.0)

            tmpCross.set(
                (baseInertia.x() * alphaX).toFloat(),
                (baseInertia.y() * alphaY).toFloat(),
                (baseInertia.z() * alphaZ).toFloat(),
            ).rotate(tmpQuat)
            tmpTorque.add(tmpCross)
        } else if (tmpLocalAng.lengthSquared() > 1.0e-4f) {
            // 离水（空中/陆地搁浅）：温和抗翻滚角阻尼防止小艇磕碰乱转；静止搁浅时不再施加微小阻尼力矩以允许休眠
            tmpCross.set(
                (baseInertia.x() * (-tmpLocalAng.x * 1.6)).toFloat(),
                (baseInertia.y() * (-tmpLocalAng.y * 1.8)).toFloat(),
                (baseInertia.z() * (-tmpLocalAng.z * 1.6)).toFloat(),
            ).rotate(tmpQuat)
            tmpTorque.add(tmpCross)
        }

        if (tmpForce.lengthSquared() > 0f && tmpForce.isFinite) {
            tree.addBaseForce(Vector3f(tmpForce.x, tmpForce.y, tmpForce.z))
        }
        if (tmpTorque.lengthSquared() > 0f && tmpTorque.isFinite) {
            tree.addBaseTorque(Vector3f(tmpTorque.x, tmpTorque.y, tmpTorque.z))
        }

        // 炮塔伺服（如 speedboat 船艏机枪，单次 kinematics 零重复 JNI）
        gunMount?.let { mount ->
            val kin = q.kinematics()
            stabilizerInput.set(
                stabilizerMode = aimStabilizer,
                worldAimDir = aimWorldDir,
                hullRotation = tmpQuat,
                hullOmegaWorldX = tmpAngVel.x.toDouble(),
                hullOmegaWorldY = tmpAngVel.y.toDouble(),
                hullOmegaWorldZ = tmpAngVel.z.toDouble(),
                mountPitchRad = gunAssembly?.mountPitchRad ?: 0.0,
                mountRollRad = gunAssembly?.mountRollRad ?: 0.0,
            )
            mount.prepare(
                kin.jointPositions(),
                kin.jointVelocities(),
                aimYawRad,
                aimPitchRad,
                dt,
                active = aimActive,
                overturned = tmpUp.y < 0.25f,
                stabilizer = stabilizerInput,
            )
        }

        propPhaseRad = (propPhaseRad + (0.2 + abs(throttleSmoothed) * 18.0) * dt) % (2.0 * PI)
        return true
    }

    override fun afterSolve() {
        level.assertPhysicsThread()
        if (lastStepSlept && queries?.isSleeping() == true && supported) {
            return
        }
        supported = inWater || pendingGroundTouch
    }

    override fun wakeUp() {
        queries?.wakeUp()
        chassis.activate(true)
    }

    override fun baseMotion(): MultiBodyQueries.PointState = checkNotNull(queries).point(BASE_POINT)

    override fun rotation(): Quaternionf {
        chassis.getPhysicsRotation(tmpQuatJme)
        return tmpQuatJme.joml().normalize()
    }

    override fun gunMountState(): GunMountState? {
        val mount = gunMount ?: return null
        val q = queries ?: return null
        return mount.state(q.jointPositions(), q.jointVelocities())
    }

    override fun captureRunningGear(
        frame: Long,
        update: Long,
        seconds: Double,
        base: MultiBodyQueries.PointState,
        rotation: Quaternionf,
    ): VehiclePhysicsRenderState {
        if (captureCollisionForDiagnostics ||
            TrackedTerrainDebugService.watchingAnyone()
        ) {
            collisionDebug = TrackedCollisionDebug.captureTreeSnapshot(
                epoch = collisionDebugEpoch.incrementAndGet(),
                update = update,
                vehicle = vehicle,
                tree = tree,
                base = base,
                rotation = rotation,
                gunAssembly = gunAssembly,
            )
        } else if (collisionDebug != null) {
            collisionDebug = null
        }
        val airMirror = AirRenderState(
            rotorPhaseRad = propPhaseRad.toFloat(),
            rotorRpm = abs(throttleSmoothed).toFloat(),
            powerDisplay = throttleSmoothed.toFloat(),
            flapRudder = (-steerSmoothed * 28.0).toFloat(),
            airspeedMps = base.velocity().let { sqrt(it.x() * it.x() + it.y() * it.y() + it.z() * it.z()).toFloat() },
        )
        return VehiclePhysicsRenderState(
            physicsFrame = frame,
            grounded = supported,
            air = airMirror,
        )
    }

    override fun terrainDebugMesh(): TrackedTerrainDebugMesh? = null
    override fun terrainDebugEpoch(): Long = 0L
    override fun terrainInstalledHash(): Long = 0L
    override fun terrainRampCount(): Int = 0
    override fun terrainReady(): Boolean = initialTerrainReady
    override fun collisionDebugSnapshot(): TrackedCollisionDebug.Snapshot? = collisionDebug
    override fun debugSupportSummary(): String =
        "ship inWater=$inWater ground=$pendingGroundTouch pilot=${currentInput.hasPilot} eng=${currentInput.engineActive} " +
            "thr=${"%.2f".format(throttleSmoothed)} steer=${"%.2f".format(steerSmoothed)} wy=${"%.2f".format(tmpLocalAng.y)}"

    override fun close() {
        level.assertPhysicsThread()
        releaseBindings()
        space?.removeMultiBody(tree)
        space = null
        rebuild?.dispose()
        rebuild = null
        for (collider in hullColliders) {
            collider.owner = null
            BodyRuntime.remove(collider)
        }
        hullColliders.clear()
    }

    companion object {
        private const val BASE = TreeImpulses.BASE_LINK
        private val BASE_POINT = MultiBodyQueries.Point(BASE, Vector3d.ZERO)
        private const val SHIP_BODY_MASK = CollisionGroups.DRIVABLE or
            CollisionGroups.CHASSIS or
            CollisionGroups.PHYSICS_BODY or
            CollisionGroups.PAWN or
            CollisionGroups.WHEEL or
            CollisionGroups.TRACK_LINK
    }
}
