package com.atsuishio.superbwarfare.physics.turret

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
import com.atsuishio.superbwarfare.physics.DriveFrame
import com.atsuishio.superbwarfare.physics.RigidState
import com.atsuishio.superbwarfare.physics.VehiclePhysicsRenderState
import com.atsuishio.superbwarfare.physics.VehiclePhysicsSpec
import com.atsuishio.superbwarfare.physics.VehicleTreeRuntime
import com.atsuishio.superbwarfare.physics.WheelRenderState
import com.atsuishio.superbwarfare.physics.WheelStationSpec
import com.atsuishio.superbwarfare.physics.air.AirVehicleTreeRuntime
import com.atsuishio.superbwarfare.physics.joml
import com.atsuishio.superbwarfare.physics.tracked.GunMountAssembly
import com.atsuishio.superbwarfare.physics.tracked.GunMountState
import com.atsuishio.superbwarfare.physics.tracked.TrackedCollisionDebug
import com.atsuishio.superbwarfare.physics.tracked.TrackedDebugInspectable
import com.atsuishio.superbwarfare.physics.tracked.TrackedMassProperties
import com.atsuishio.superbwarfare.physics.tracked.TrackedTerrainDebugMesh
import com.atsuishio.superbwarfare.physics.tracked.TreeImpulseEvent
import com.atsuishio.superbwarfare.physics.tracked.TreeImpulses
import com.atsuishio.superbwarfare.physics.tracked.TurretArticulationController
import com.atsuishio.superbwarfare.physics.tracked.linkMaterial
import com.atsuishio.superbwarfare.physics.tracked.toArticulation
import com.atsuishio.superbwarfare.physics.wheeled.WheeledTreeRuntime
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
import kotlin.math.atan2
import kotlin.math.max
import kotlin.math.sqrt
import com.atsuishio.superbwarfare.data.vehicle.subdata.StabilizerType
import com.atsuishio.superbwarfare.physics.tracked.TrackedTerrainDebugService
import com.atsuishio.superbwarfare.physics.tracked.TurretStabilizerInput
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs

/**
 * 固定炮台、防空塔与 63 式牵引火炮 60 Hz 多体物理运行时。
 *
 * 底座带重力、高静摩擦与强 Pitch/Roll 姿态扶正约束，落地稳固且挖掉脚下方块会真实下落；
 * 保留全部上游可动炮塔/炮管 OBB（经由 [GunMountAssembly]），并为 `type_63` 挂载左右两个自研刚体车轮。
 */
internal class StaticTurretTreeRuntime(
    private val level: PhysicsLevel,
    private val host: PhysicsHost,
    private val vehicle: VehiclePhysicsSpec,
    private val turretSpec: StaticTurretSpec,
    private val hullShape: CollisionShape,
    turretShape: CollisionShape?,
    barrelShape: CollisionShape?,
) : VehicleTreeRuntime, TrackedDebugInspectable {

    private class TowedWheel(
        val station: WheelStationSpec,
        val linkIndex: Int,
        var spinRad: Float = 0f,
    )

    private val nominalStepSeconds = level.stepSeconds.toDouble()
    private val bindings = ArrayDeque<AutoCloseable>()
    private val gunAssembly: GunMountAssembly?
    private val towedWheels: List<TowedWheel>
    private val definition: MultiBodyDefinition
    private val baseInertia: Vector3d

    private lateinit var tree: MultiBody
    override lateinit var chassis: MultiBodyCollider
        private set
    private var space: MultiBodySpace? = null
    private var queries: MultiBodyQueries? = null
    private var gunMount: TurretArticulationController? = null
    private var rebuild: Subscription? = null
    private val colliders = ArrayList<MultiBodyCollider>(8)

    private var initialTerrainReady = false
    private var pendingGrounded = false
    private var supported = false
    private var aimYawRad = 0.0
    private var aimPitchRad = 0.0
    private var aimActive = false
    private var aimWorldDir: Vec3? = null
    private var aimStabilizer = StabilizerType.NONE
    private val stabilizerInput = TurretStabilizerInput()
    @Volatile internal var captureCollisionForDiagnostics = false
    @Volatile private var collisionDebug: TrackedCollisionDebug.Snapshot? = null
    private val collisionDebugEpoch = AtomicLong()

    private val tmpPos = Vector3f()
    private val tmpVel = Vector3f()
    private val tmpAngVel = Vector3f()
    private val tmpQuatJme = com.jme3.math.Quaternion()
    private val tmpQuat = Quaternionf()
    private val tmpLocalVel = org.joml.Vector3f()
    private val tmpLocalAng = org.joml.Vector3f()
    private val tmpFwd = org.joml.Vector3f()
    private val tmpRight = org.joml.Vector3f()
    private val tmpUp = org.joml.Vector3f()
    private val tmpForce = org.joml.Vector3f()
    private val tmpTorque = org.joml.Vector3f()

    init {
        val plan = vehicle.massPlan
        require(plan.valid) { "${vehicle.diagnosticName} static turret mass plan invalid: ${plan.problems}" }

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

        // 牵引火炮（如 type_63）的左右自研刚体车轮作为固定轴车轮链接挂载在底座上
        val builtWheels = ArrayList<TowedWheel>(turretSpec.towedWheels.size)
        if (turretSpec.towedWheels.isNotEmpty() && plan.wheelMassKg > 0f) {
            val eachWheelMass = (plan.wheelMassKg.toDouble() / turretSpec.towedWheels.size).coerceAtLeast(2.0)
            for (station in turretSpec.towedWheels) {
                val linkIdx = links.size
                val massProps = TrackedMassProperties.cylinder(
                    "towed_wheel_${station.side}_${station.index}",
                    eachWheelMass,
                    station.contactRadius,
                    station.halfWidth,
                    Vec3(1.0, 0.0, 0.0),
                )
                links.add(
                    MultiBodyDefinition.Link(
                        MultiBodyDefinition.Material(massProps.massKg, massProps.inertiaKgM2.toArticulation()),
                        MultiBodyDefinition.Joint.FIXED,
                        BASE,
                        Rotation3d.IDENTITY,
                        Vector3d(0.0, 1.0, 0.0),
                        station.center.toArticulation(),
                        Vector3d.ZERO,
                        true,
                    )
                )
                builtWheels += TowedWheel(station, linkIdx)
            }
        }
        towedWheels = builtWheels

        val baseMassKg = (plan.chassisMassKg.toDouble() - (gunAssembly?.hullBalanceMassKg ?: 0.0))
            .coerceAtLeast(20.0)
        val rawMat = linkMaterial(hullShape, baseMassKg.toFloat())
        baseInertia = AirVehicleTreeRuntime.clampPositiveInertia(
            rawMat.inertia(),
            baseMassKg,
            turretSpec.chassisHalfExtents,
        )
        definition = MultiBodyDefinition(MultiBodyDefinition.Material(baseMassKg, baseInertia), false, true, links)
    }

    override val hasRecoilSlide: Boolean get() = (gunAssembly?.recoilLink ?: -1) >= 0
    override val consumesImpulses: Boolean get() = queries != null
    override fun isSupported(): Boolean = supported

    override fun place(center: Vec3, state: RigidState, turretYaw: Float, barrelPitch: Float) {
        level.assertPhysicsThread()
        val current = level.physicsSpace() as MultiBodySpace
        check(!::tree.isInitialized) { "StaticTurretTreeRuntime cannot be placed twice" }

        tree = definition.create(0.05, 0.08)
        val rot = state.rotation
        val coords = DoubleArray(tree.countPositionVariables())
        aimYawRad = turretYaw.toDouble()
        aimPitchRad = barrelPitch.toDouble()
        gunAssembly?.let { assembly ->
            val mount = assembly.createController(turretYaw.toDouble(), barrelPitch.toDouble())
            if (assembly.turretLink in coords.indices) coords[assembly.turretLink] = mount.initialYawRad
            if (assembly.pitchLink in coords.indices) coords[assembly.pitchLink] = mount.initialPitchRad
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
        chassis.name = "sbw_turret_base"
        chassis.owner = host
        chassis.collisionGroup = CollisionGroups.CHASSIS
        chassis.setCollideWithGroups(TURRET_BODY_MASK)
        chassis.collideWithOwnerGroups = CollisionGroups.NONE
        chassis.friction = turretSpec.groundFriction
        chassis.restitution = 0.0f
        chassis.onResolvedContact { event ->
            val snap = event.snapshot
            if (snap.normalImpulse.isFinite() && snap.normalImpulse > 0f && snap.normal.y >= 0.35) {
                pendingGrounded = true
            }
        }
        colliders += chassis

        gunAssembly?.parts?.forEach { part ->
            val c = tree.getLink(part.link).addCollider(part.shape)
            c.name = part.name
            c.owner = host
            c.collisionGroup = CollisionGroups.CHASSIS
            c.setCollideWithGroups(TURRET_BODY_MASK)
            c.collideWithOwnerGroups = CollisionGroups.NONE
            c.friction = GunMountAssembly.GUN_COLLIDER_FRICTION
            c.restitution = GunMountAssembly.GUN_COLLIDER_RESTITUTION
            if (part.link == gunAssembly.turretLink) {
                // 迫击炮等底座驻锄盘挂在 turret 骨骼下，直接承载接地接触
                c.onResolvedContact { event ->
                    val snap = event.snapshot
                    if (snap.normalImpulse.isFinite() && snap.normalImpulse > 0f && snap.normal.y >= 0.35) {
                        pendingGrounded = true
                    }
                }
            }
            colliders += c
        }

        for (wheel in towedWheels) {
            val shape = WheeledTreeRuntime.crownedWheelShape(wheel.station.contactRadius, wheel.station.halfWidth, 12)
            val c = tree.getLink(wheel.linkIndex).addCollider(shape)
            c.name = "sbw_towed_wheel_${wheel.station.side.name.lowercase()}_${wheel.station.index}"
            c.owner = host
            c.collisionGroup = CollisionGroups.WHEEL
            c.setCollideWithGroups(TURRET_BODY_MASK)
            c.collideWithOwnerGroups = CollisionGroups.NONE
            c.friction = 0.55f
            c.restitution = 0.0f
            c.onResolvedContact { event ->
                val snap = event.snapshot
                if (snap.normalImpulse.isFinite() && snap.normalImpulse > 0f && snap.normal.y >= 0.35) {
                    pendingGrounded = true
                }
            }
            colliders += c
        }

        bind(current)
        rebuild = level.addPhysicsSpaceRebuildParticipant(
            beforeDestroy = ::releaseBindings,
            afterRebuild = { bind(it as MultiBodySpace) },
        )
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
        val worldDirChanged = active && worldAimDir != null &&
            (aimWorldDir == null || aimWorldDir!!.distanceToSqr(worldAimDir) > 1.0e-7)
        if (active != lastWakeAimActive || worldDirChanged ||
            (active && (!lastWakeAimYaw.isFinite() || abs(turretYawRad - lastWakeAimYaw) > 1.0e-4 ||
                !lastWakeAimPitch.isFinite() || abs(barrelPitchRad - lastWakeAimPitch) > 1.0e-4))
        ) {
            wakeRequested = true
            lastWakeAimYaw = turretYawRad
            lastWakeAimPitch = barrelPitchRad
            lastWakeAimActive = active
        }
        aimYawRad = turretYawRad
        aimPitchRad = barrelPitchRad
        aimActive = active
        aimWorldDir = worldAimDir
        aimStabilizer = stabilizerType
    }

    private var wakeRequested = true
    private var settledSteps = 0
    private var lastWakeAimYaw = Double.NaN
    private var lastWakeAimPitch = Double.NaN
    private var lastWakeAimActive = false
    private var lastStepSlept = false

    override fun applyImpulses(source: Queue<TreeImpulseEvent>) {
        val q = queries ?: return
        val activeSpace = space ?: return
        if (source.isNotEmpty()) {
            wakeRequested = true
            settledSteps = 0
            q.wakeUp()
        }
        TreeImpulses.applyQueued(source, activeSpace, tree, q, gunMount, baseInertia, rotation())
    }

    override fun prepare(input: DriveFrame): Boolean {
        level.assertPhysicsThread()
        val q = queries ?: return false
        val dt = level.substepStamp?.dtSeconds ?: nominalStepSeconds
        if (!dt.isFinite() || dt <= 0.0) return false

        val aimChanged = aimActive != lastWakeAimActive ||
            (aimActive && (!lastWakeAimYaw.isFinite() || abs(aimYawRad - lastWakeAimYaw) > 1.0e-4 ||
                !lastWakeAimPitch.isFinite() || abs(aimPitchRad - lastWakeAimPitch) > 1.0e-4))
        if (aimChanged) {
            wakeRequested = true
            settledSteps = 0
            lastWakeAimYaw = aimYawRad
            lastWakeAimPitch = aimPitchRad
            lastWakeAimActive = aimActive
        }
        if (q.isSleeping()) {
            val wantsWake = wakeRequested || input.awake || !supported || !initialTerrainReady
            if (!wantsWake) {
                lastStepSlept = true
                return true
            }
            q.wakeUp()
            settledSteps = 0
        }
        lastStepSlept = false
        wakeRequested = false

        chassis.getPhysicsLocation(tmpPos)
        tree.baseVelocity(tmpVel)

        if (!initialTerrainReady) {
            val ext = turretSpec.chassisHalfExtents
            val hx = max(ext.x, 0.5) + 0.5
            val hy = max(ext.y, 0.5) + 1.0
            val hz = max(ext.z, 0.5) + 0.5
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
        pendingGrounded = false

        chassis.getPhysicsRotation(tmpQuatJme)
        tree.baseAngularVelocity(tmpAngVel)
        tmpQuat.set(tmpQuatJme.x, tmpQuatJme.y, tmpQuatJme.z, tmpQuatJme.w).normalize()

        val invQ = Quaternionf(tmpQuat).conjugate()
        tmpLocalVel.set(tmpVel.x, tmpVel.y, tmpVel.z).rotate(invQ)
        tmpLocalAng.set(tmpAngVel.x, tmpAngVel.y, tmpAngVel.z).rotate(invQ)
        tmpFwd.set(0f, 0f, 1f).rotate(tmpQuat).normalize()
        tmpRight.set(-1f, 0f, 0f).rotate(tmpQuat).normalize()
        tmpUp.set(0f, 1f, 0f).rotate(tmpQuat).normalize()

        // 1. 强 Pitch/Roll 姿态扶正 + 水平防滑阻尼；固定底座落地稳停后停止每步施加微小扶正力矩，
        // 允许 Bullet 原生休眠接管，避免 10 款静态炮台常驻 6-DOF 空转。
        val pitchRad = atan2(tmpFwd.y.toDouble(), sqrt((tmpFwd.x * tmpFwd.x + tmpFwd.z * tmpFwd.z).toDouble()))
        val rollRad = atan2(-tmpRight.y.toDouble(), tmpUp.y.toDouble())
        val speedSq = tmpVel.lengthSquared().toDouble()
        val angSpeedSq = tmpAngVel.lengthSquared().toDouble()
        val uprightSettled = supported && speedSq < 9.0e-4 && angSpeedSq < 9.0e-4 &&
            abs(pitchRad) < 0.01 && abs(rollRad) < 0.01 && !aimActive
        if (uprightSettled) {
            settledSteps++
        } else {
            settledSteps = 0
        }

        val suppressIdleUpright = !turretSpec.towedTwoWheel && settledSteps >= 15
        if (!suppressIdleUpright) {
            // 右手系校验：+τ_x 压低车头、-τ_z 向左扶正右倾（均为负反馈）
            val alphaX = (pitchRad * turretSpec.uprightStiffness - tmpLocalAng.x * turretSpec.uprightDamping)
                .coerceIn(-25.0, 25.0)
            val alphaZ = (-rollRad * turretSpec.uprightStiffness - tmpLocalAng.z * turretSpec.uprightDamping)
                .coerceIn(-25.0, 25.0)
            val yawDamp = if (supported) turretSpec.yawDampingRate else 3.0
            val alphaY = (-tmpLocalAng.y * yawDamp).coerceIn(-18.0, 18.0)

            tmpTorque.set(
                (baseInertia.x() * alphaX).toFloat(),
                (baseInertia.y() * alphaY).toFloat(),
                (baseInertia.z() * alphaZ).toFloat(),
            ).rotate(tmpQuat)
            if (tmpTorque.isFinite) {
                tree.addBaseTorque(Vector3f(tmpTorque.x, tmpTorque.y, tmpTorque.z))
            }

            if (supported) {
                val mass = turretSpec.massKg
                val dampX = -tmpLocalVel.x * turretSpec.horizontalDampingRate
                val dampZ = -tmpLocalVel.z * (if (turretSpec.towedTwoWheel) turretSpec.horizontalDampingRate * 0.65 else turretSpec.horizontalDampingRate)
                tmpForce.set((mass * dampX).toFloat(), 0f, (mass * dampZ).toFloat()).rotate(tmpQuat)
                if (tmpForce.isFinite) {
                    tree.addBaseForce(Vector3f(tmpForce.x, tmpForce.y, tmpForce.z))
                }
            }
        }

        // 2. 更新牵引车轮滚动角（type_63 被推动时驱动模型轮子转动）
        if (towedWheels.isNotEmpty()) {
            val fwdSpeed = tmpLocalVel.z.toDouble()
            for (wheel in towedWheels) {
                val omega = fwdSpeed / wheel.station.contactRadius.coerceAtLeast(0.1)
                wheel.spinRad = ((wheel.spinRad + (omega * dt).toFloat()) % (2.0 * PI).toFloat())
            }
        }

        // 3. 炮塔/炮管伺服（使用单次 kinematics() 避免两次 JNI）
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

        return true
    }

    override fun afterSolve() {
        level.assertPhysicsThread()
        if (lastStepSlept && queries?.isSleeping() == true && supported) {
            return
        }
        supported = pendingGrounded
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
            ) { out, basePos, baseRot ->
                for (wheel in towedWheels) {
                    val collider = tree.getLink(wheel.linkIndex).collider ?: continue
                    TrackedCollisionDebug.appendLinkCylinder(
                        out = out,
                        linkLocation = collider.getPhysicsLocation(null),
                        linkRotation = collider.getPhysicsRotation(null),
                        halfWidth = wheel.station.halfWidth.toFloat(),
                        radius = wheel.station.contactRadius.toFloat(),
                        baseLocation = basePos,
                        baseRotation = baseRot,
                    )
                }
            }
        } else if (collisionDebug != null) {
            collisionDebug = null
        }
        return VehiclePhysicsRenderState(
            physicsFrame = frame,
            grounded = supported,
            wheels = towedWheels.map { wheel ->
                WheelRenderState(
                    index = wheel.station.index,
                    side = wheel.station.side,
                    spin = wheel.spinRad,
                    grounded = supported,
                    steerable = false,
                )
            },
        )
    }

    override fun terrainDebugMesh(): TrackedTerrainDebugMesh? = null
    override fun terrainDebugEpoch(): Long = 0L
    override fun terrainInstalledHash(): Long = 0L
    override fun terrainRampCount(): Int = 0
    override fun terrainReady(): Boolean = initialTerrainReady
    override fun collisionDebugSnapshot(): TrackedCollisionDebug.Snapshot? = collisionDebug
    override fun debugSupportSummary(): String =
        "turret=${turretSpec.vehicleId} grounded=$supported towed=${turretSpec.towedTwoWheel}"

    override fun close() {
        level.assertPhysicsThread()
        releaseBindings()
        space?.removeMultiBody(tree)
        space = null
        rebuild?.dispose()
        rebuild = null
        for (collider in colliders) {
            collider.owner = null
            BodyRuntime.remove(collider)
        }
        colliders.clear()
    }

    companion object {
        private const val BASE = TreeImpulses.BASE_LINK
        private val BASE_POINT = MultiBodyQueries.Point(BASE, Vector3d.ZERO)
        private const val TURRET_BODY_MASK = CollisionGroups.DRIVABLE or
            CollisionGroups.CHASSIS or
            CollisionGroups.PHYSICS_BODY or
            CollisionGroups.PAWN or
            CollisionGroups.WHEEL or
            CollisionGroups.TRACK_LINK
    }
}
