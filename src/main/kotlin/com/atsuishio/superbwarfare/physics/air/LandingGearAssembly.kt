package com.atsuishio.superbwarfare.physics.air

import com.atsuishio.superbwarfare.physics.DeckMotion
import cn.solarmoon.spark_core.physics.PhysicsHost
import cn.solarmoon.spark_core.physics.articulation.MultiBodyAttachment
import cn.solarmoon.spark_core.physics.articulation.MultiBodyDefinition
import cn.solarmoon.spark_core.physics.articulation.MultiBodyQueries
import cn.solarmoon.spark_core.physics.articulation.Rotation3d
import cn.solarmoon.spark_core.physics.articulation.Vector3d
import cn.solarmoon.spark_core.physics.body.BodyRuntime
import cn.solarmoon.spark_core.physics.body.CollisionGroups
import cn.solarmoon.spark_core.physics.body.PhysicsBodyEvent
import cn.solarmoon.spark_core.physics.body.collideWithOwnerGroups
import cn.solarmoon.spark_core.physics.body.name
import cn.solarmoon.spark_core.physics.body.onBodyEvent
import cn.solarmoon.spark_core.physics.body.onCollideProcessed
import cn.solarmoon.spark_core.physics.body.onResolvedContact
import cn.solarmoon.spark_core.physics.body.owner
import cn.solarmoon.spark_core.physics.level.PhysicsLevel
import com.atsuishio.superbwarfare.data.vehicle.subdata.WheelSide
import com.atsuishio.superbwarfare.physics.VehicleMassPlan
import com.atsuishio.superbwarfare.physics.WheelRenderState
import com.atsuishio.superbwarfare.physics.tracked.ServoGains
import com.atsuishio.superbwarfare.physics.tracked.TrackedMassProperties
import com.atsuishio.superbwarfare.physics.tracked.TreeImpulses
import com.atsuishio.superbwarfare.physics.tracked.toArticulation
import com.atsuishio.superbwarfare.physics.tracked.toMinecraft
import com.atsuishio.superbwarfare.physics.wheeled.WheelPlanPoint
import com.atsuishio.superbwarfare.physics.wheeled.WheeledTreeRuntime
import com.atsuishio.superbwarfare.physics.wheeled.staticWheelLoads
import com.jme3.bullet.MultiBody
import com.jme3.bullet.MultiBodySpace
import com.jme3.bullet.collision.ManifoldPoints
import com.jme3.bullet.collision.PhysicsCollisionObject
import com.jme3.bullet.objects.MultiBodyCollider
import net.minecraft.world.phys.Vec3
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt
import com.atsuishio.superbwarfare.physics.tracked.TrackedCollisionDebug

/**
 * 空中载具全三构型起落架与滑撬地面接触组件：
 *
 * - [LandingGearLayout.RETRACTABLE_WHEEL] 与 [LandingGearLayout.FIXED_WHEEL]：
 *   为每个轮站创建 `prismatic` 油气减震缓冲支柱（+ 可选 `revolute` 前/尾轮转向节），并挂载
 *   与地面车相同的冠面轮几何（[WheeledTreeRuntime.crownedWheelShape]）；通过非对称压缩/回弹阻尼、
 *   高压缩行程末端刚度增硬（防粗暴接地触底）和随起落架收起联动切换 `collideWithGroups`
 *   来实现真实的起降滑跑与机腹迫降无缝交接。
 * - [LandingGearLayout.SKID]（如 AH-6）：由机身底座上的双滑撬接触体直接接地，并在接触处理阶段赋予
 *   低切向摩擦与零恢复系数，消除刚性弹跳。
 */
internal class LandingGearAssembly(
    private val nominalStepSeconds: Double,
    private val host: PhysicsHost?,
    private val spec: AirPhysicsSpec,
    private val massPlan: VehicleMassPlan,
    private val gravity: Double,
) {
    private class GearContact {
        var impulseNs = 0.0
        var normalX = 0.0
        var normalY = 0.0
        var normalZ = 0.0
        var deckImpulse = 0.0
        var weightedVelocity = Vec3.ZERO

        fun add(normal: Vec3, impulse: Double, deckVelocity: Vec3? = null) {
            if (deckVelocity != null) {
                deckImpulse += impulse
                weightedVelocity = weightedVelocity.add(deckVelocity.scale(impulse))
            }
            impulseNs += impulse
            normalX += normal.x * impulse
            normalY += normal.y * impulse
            normalZ += normal.z * impulse
        }

        fun take(other: GearContact) {
            deckImpulse = other.deckImpulse
            weightedVelocity = other.weightedVelocity
            impulseNs = other.impulseNs
            normalX = other.normalX
            normalY = other.normalY
            normalZ = other.normalZ
            other.clear()
        }

        fun normal(): Vec3? {
            if (impulseNs <= 0.0) return null
            val len = sqrt(normalX * normalX + normalY * normalY + normalZ * normalZ)
            if (len < 1.0e-8) return null
            return Vec3(normalX / len, normalY / len, normalZ / len)
        }

        fun clear() {
            deckImpulse = 0.0
            weightedVelocity = Vec3.ZERO
            impulseNs = 0.0
            normalX = 0.0
            normalY = 0.0
            normalZ = 0.0
        }
    }

    private class GearWheel(
        val station: GearStationSpec,
        val suspensionLink: Int,
        val wheelLink: Int,
        val massKg: Double,
    ) {
        var staticLoadN = 0.0
        var baseStiffnessNPerM = 0.0
        var baseCompDampingNsPerM = 0.0
        var baseReboundDampingNsPerM = 0.0
        var maxForceN = 0.0
        var steerGains: ServoGains? = null
        var oleoRow: MultiBodyAttachment? = null
        var steerRow: MultiBodyAttachment? = null
        var driveRow: MultiBodyAttachment? = null
        var lateralRow: MultiBodyAttachment? = null
        var collider: MultiBodyCollider? = null
        var steerTargetRad = 0.0
        var spinRad = 0.0
        var surfaceSpeedMps = 0.0
        var compressionM = 0.0
        val pending = GearContact()
        val contact = GearContact()
    }

    private val wheels = ArrayList<GearWheel>(spec.gearStations.size)
    private val skidPending = GearContact()
    private val skidContact = GearContact()

    private val colliders = ArrayList<MultiBodyCollider>(spec.gearStations.size)
    internal val wheelColliders: List<MultiBodyCollider> get() = colliders
    private val wheelByColliderId = HashMap<Long, GearWheel>(spec.gearStations.size)
    private var skidChassisId: Long = 0L

    var gearUpCommanded: Boolean = false
        private set
    var gearDeploy: Double = 1.0
        private set
    var supported: Boolean = false
        private set
    var weightOnWheelsRatio: Double = 0.0
        private set
    var maxGearLoadImpulseNs: Double = 0.0
        private set

    fun hasWheelLinks(): Boolean = spec.gearStations.isNotEmpty() && massPlan.wheelMassKg > 0f

    fun appendLinks(
        links: MutableList<MultiBodyDefinition.Link>,
        parentLink: Int,
        bodyLocalCenter: Vec3,
    ) {
        if (!hasWheelLinks()) return
        val stations = spec.gearStations
        val perWheelMass = massPlan.wheelMassKg.toDouble() / stations.size
        for (station in stations) {
            val carrierMass = if (station.steerable) perWheelMass * KNUCKLE_MASS_SHARE else perWheelMass
            val suspLink = links.size
            links.add(
                makeWheelLink(
                    station,
                    carrierMass,
                    MultiBodyDefinition.Joint.PRISMATIC,
                    parentLink,
                    station.hubPositionInCom,
                ),
            )
            val rollLink = if (station.steerable) {
                links.add(
                    makeWheelLink(
                        station,
                        perWheelMass - carrierMass,
                        MultiBodyDefinition.Joint.REVOLUTE,
                        suspLink,
                        Vec3.ZERO,
                    ),
                )
                suspLink + 1
            } else {
                suspLink
            }
            wheels += GearWheel(station, suspLink, rollLink, perWheelMass)
        }

        // 计算静重分配（在 COM 局部水平面分配重力负荷）
        val planPoints = stations.map { WheelPlanPoint(it.hubPositionInCom.x, it.hubPositionInCom.z) }
        val totalWeightN = massPlan.totalMassKg.toDouble() * gravity
        val loads = staticWheelLoads(planPoints, totalWeightN, 0.0, 0.0)
        for (i in wheels.indices) {
            wheels[i].staticLoadN = loads[i].coerceAtLeast(totalWeightN * 0.08)
        }
    }

    private fun makeWheelLink(
        station: GearStationSpec,
        massKg: Double,
        joint: MultiBodyDefinition.Joint,
        parent: Int,
        pivot: Vec3,
    ): MultiBodyDefinition.Link {
        val inertia = TrackedMassProperties.cylinder(
            "air_gear_${station.index}",
            massKg,
            station.radius,
            station.halfWidth,
            Vec3(1.0, 0.0, 0.0),
        )
        return MultiBodyDefinition.Link(
            MultiBodyDefinition.Material(inertia.massKg, inertia.inertiaKgM2.toArticulation()),
            joint,
            parent,
            Rotation3d.IDENTITY,
            Vector3d(0.0, 1.0, 0.0),
            pivot.toArticulation(),
            Vector3d.ZERO,
            true,
        )
    }

    fun attachColliders(tree: MultiBody, chassis: MultiBodyCollider) {
        skidChassisId = if (spec.gearLayout == LandingGearLayout.SKID) chassis.nativeId() else 0L
        // 若为滑撬型（或辅助滑撬碰撞回调），在机身碰撞体低摩擦处接管滑撬着陆特征
        if (spec.gearLayout == LandingGearLayout.SKID) {
            chassis.onBodyEvent<PhysicsBodyEvent.ConceivedContact> { event ->
                prepareSkidContact(event.other, event.selfPoint.nativePointId())
            }
            chassis.onCollideProcessed { event ->
                prepareSkidContact(event.other, event.selfPoint.nativePointId())
            }
            chassis.onResolvedContact { event ->
                handleResolvedContact(chassis, event.snapshot.normal, event.snapshot.normalImpulse.toDouble())
            }
        }

        for (wheel in wheels) {
            val st = wheel.station
            val shape = WheeledTreeRuntime.crownedWheelShape(st.radius, st.halfWidth, COLLIDER_SIDES)
            val collider = tree.getLink(wheel.wheelLink).addCollider(shape)
            collider.name = "sbw_air_gear_${st.index}"
            collider.collisionGroup = CollisionGroups.WHEEL
            collider.setCollideWithGroups(GEAR_COLLIDE_MASK)
            collider.collideWithOwnerGroups = CollisionGroups.NONE
            collider.friction = 0f
            collider.restitution = 0f
            if (host != null) collider.owner = host
            colliders += collider
            wheel.collider = collider
            wheelByColliderId[collider.nativeId()] = wheel

            collider.onBodyEvent<PhysicsBodyEvent.ConceivedContact> { event ->
                prepareWheelContact(event.selfPoint.nativePointId())
            }
            collider.onCollideProcessed { event ->
                prepareWheelContact(event.selfPoint.nativePointId())
            }
            collider.onResolvedContact { event ->
                val contact = event.snapshot
                handleResolvedContact(collider, contact.normal, contact.normalImpulse.toDouble(),
                    DeckMotion.sample(event.other)?.velocityAt(contact.point))
            }
        }
    }

    /** 供原生无 Level 的 60 Hz 多体测试钩子复用的求解前接触属性入口。 */
    internal fun handlePreSolverContact(
        bodyA: PhysicsCollisionObject,
        bodyB: PhysicsCollisionObject,
        pointId: Long,
    ) {
        val idA = bodyA.nativeId()
        val idB = bodyB.nativeId()
        if (wheelByColliderId.containsKey(idA) || wheelByColliderId.containsKey(idB)) {
            prepareWheelContact(pointId)
            return
        }
        if (skidChassisId != 0L && (idA == skidChassisId || idB == skidChassisId)) {
            val other = if (idA == skidChassisId) bodyB else bodyA
            prepareSkidContact(other, pointId)
        }
    }

    /** 统一处理轮子与滑撬的地面法向支撑冲量累计。 */
    internal fun handleResolvedContact(
        collider: PhysicsCollisionObject,
        normal: Vec3,
        normalImpulse: Double,
        deckVelocity: Vec3? = null,
    ) {
        if (!normalImpulse.isFinite() || normalImpulse <= 0.0 || normal.y < SUPPORT_NORMAL_Y) return
        val nativeId = collider.nativeId()
        val wheel = wheelByColliderId[nativeId]
        if (wheel != null) {
            wheel.pending.add(normal, normalImpulse, deckVelocity)
        } else if (skidChassisId != 0L && nativeId == skidChassisId) {
            skidPending.add(normal, normalImpulse)
        }
    }

    private fun prepareSkidContact(other: PhysicsCollisionObject, pointId: Long) {
        if (DeckMotion.isHull(other)) return // DeckMotion owns hull pairs, even on anchored carriers.
        if (other.collisionGroup and CollisionGroups.DRIVABLE == 0 && !other.isStatic) return
        ManifoldPoints.setCombinedRestitution(pointId, 0f)
        // 仅在正立轻贴着地（滑撬区）施加顺滑摩擦力；翻滚砸地仍保留普通摩擦
        ManifoldPoints.setCombinedFriction(pointId, SKID_TERRAIN_FRICTION)
    }

    private fun prepareWheelContact(pointId: Long) {
        ManifoldPoints.setCombinedFriction(pointId, 0f)
        ManifoldPoints.setCombinedRestitution(pointId, 0f)
    }

    fun bind(space: MultiBodySpace, tree: MultiBody, bindings: ArrayDeque<AutoCloseable>) {
        val omega = 2.0 * PI * spec.aero.oleoFrequencyHz.coerceIn(1.2, 5.0)
        val sagM = gravity / (omega * omega)
        val compRatio = spec.aero.oleoDampingCompression.coerceIn(0.2, 1.0)
        val rebRatio = spec.aero.oleoDampingRebound.coerceIn(0.4, 2.0)

        for (wheel in wheels) {
            val st = wheel.station
            val k = wheel.staticLoadN / sagM
            val cornerMass = wheel.staticLoadN / gravity
            val critC = 2.0 * sqrt(k * cornerMass)
            wheel.baseStiffnessNPerM = k
            wheel.baseCompDampingNsPerM = compRatio * critC
            wheel.baseReboundDampingNsPerM = rebRatio * critC
            wheel.maxForceN = max(wheel.staticLoadN * 6.0, massPlan.totalMassKg * gravity * 2.5)

            val upperLimit = st.travelUp + if (spec.hasGear) GEAR_RETRACT_EXTRA_STROKE_M else 0.0
            bindings.addLast(
                MultiBodyAttachment.prismaticLimit(
                    space,
                    tree,
                    wheel.suspensionLink,
                    -st.travelDown,
                    upperLimit,
                    wheel.maxForceN * nominalStepSeconds,
                ),
            )
            wheel.oleoRow = MultiBodyAttachment.weightedRow(space, tree).also { bindings.addLast(it) }

            if (st.steerable) {
                val inertiaY = TrackedMassProperties.cylinder(
                    "air_steer_${st.index}",
                    wheel.massKg * (1.0 - KNUCKLE_MASS_SHARE),
                    st.radius,
                    st.halfWidth,
                    Vec3(1.0, 0.0, 0.0),
                ).inertiaKgM2.y
                wheel.steerGains = ServoGains.of(inertiaY, STEER_BANDWIDTH_HZ, 1.0)
                val maxSteer = if (st.role == GearWheelRole.TAIL) TAIL_MAX_STEER_RAD else NOSE_MAX_STEER_RAD
                bindings.addLast(
                    MultiBodyAttachment.jointLimit(
                        space,
                        tree,
                        wheel.wheelLink,
                        -maxSteer - 0.05,
                        maxSteer + 0.05,
                        wheel.staticLoadN * st.radius * 6.0 * nominalStepSeconds,
                    ),
                )
                wheel.steerRow = MultiBodyAttachment.weightedRow(space, tree).also { bindings.addLast(it) }
            }

            wheel.driveRow = MultiBodyAttachment.weightedRow(space, tree).also { bindings.addLast(it) }
            wheel.lateralRow = MultiBodyAttachment.weightedRow(space, tree).also { bindings.addLast(it) }
        }
    }

    fun unbind() {
        for (wheel in wheels) {
            wheel.oleoRow = null
            wheel.steerRow = null
            wheel.driveRow = null
            wheel.lateralRow = null
            wheel.pending.clear()
            wheel.contact.clear()
        }
        skidPending.clear()
        skidContact.clear()
    }

    fun prepare(
        query: MultiBodyQueries,
        positions: DoubleArray,
        velocities: DoubleArray,
        dt: Double,
        forwardSpeedMps: Double,
        steeringInput: Double,
        brakeInput: Boolean,
        requestedGearUp: Boolean,
    ) {
        prepare(
            kin = query.kinematics(),
            positions = positions,
            velocities = velocities,
            dt = dt,
            forwardSpeedMps = forwardSpeedMps,
            steeringInput = steeringInput,
            brakeInput = brakeInput,
            requestedGearUp = requestedGearUp,
        )
    }

    fun prepare(
        kin: MultiBodyQueries.TreeKinematics,
        positions: DoubleArray,
        velocities: DoubleArray,
        dt: Double,
        forwardSpeedMps: Double,
        steeringInput: Double,
        brakeInput: Boolean,
        requestedGearUp: Boolean,
    ) {
        if (spec.hasGear) {
            // 若主承重接地禁止地面误收起落架（带 WOW 保护）
            val allowRetract = !supported || !requestedGearUp
            val effectiveCommand = if (allowRetract) requestedGearUp else false
            gearUpCommanded = effectiveCommand
            val targetDeploy = if (effectiveCommand) 0.0 else 1.0
            val maxStep = spec.gearRetractRatePerS * dt
            gearDeploy = (gearDeploy + (targetDeploy - gearDeploy).coerceIn(-maxStep, maxStep)).coerceIn(0.0, 1.0)
        } else {
            gearUpCommanded = false
            gearDeploy = 1.0
        }

        val gearsActive = gearDeploy >= 0.35
        val targetMask = if (gearsActive) GEAR_COLLIDE_MASK else CollisionGroups.NONE

        val sagM = gravity / ((2.0 * PI * spec.aero.oleoFrequencyHz.coerceIn(1.2, 5.0)).let { it * it })

        for (wheel in wheels) {
            val collider = wheel.collider
            if (collider != null && collider.collideWithGroups != targetMask) {
                collider.setCollideWithGroups(targetMask)
            }

            val q = positions[wheel.suspensionLink]
            val qDot = velocities[wheel.suspensionLink]
            wheel.compressionM = q

            val oleoRow = wheel.oleoRow
            if (oleoRow != null) {
                if (gearDeploy >= 0.85) {
                    // 油气减震：平衡点在 -sagM（保证地面静止时 q ≈ 0 恰托起静态重量）；
                    // 压缩阶段阻尼较小以柔和吸收垂向触地冲量，回弹阶段高阻尼抑制二次弹跳，
                    // 后半段压缩刚度二次增硬以防止重着陆触底砸穿机身。
                    val strokeRatio = (q / wheel.station.travelUp.coerceAtLeast(0.05)).coerceIn(0.0, 1.0)
                    val progressiveK = wheel.baseStiffnessNPerM * (1.0 + 1.8 * strokeRatio * strokeRatio)
                    val damping = if (qDot >= 0.0) wheel.baseCompDampingNsPerM else wheel.baseReboundDampingNsPerM
                    val impulseLimit = wheel.maxForceN * dt
                    oleoRow.updateJointRow(
                        intArrayOf(wheel.suspensionLink),
                        UNIT_WEIGHT,
                        q - (-sagM),
                        progressiveK,
                        damping,
                        -impulseLimit,
                        impulseLimit,
                        0.0,
                    )
                } else {
                    // 收起/展开途中：支柱关节作为位置伺服向收缩位平滑回抽并让出机腹净空
                    val retractedPos = wheel.station.travelUp + GEAR_RETRACT_EXTRA_STROKE_M * (1.0 - gearDeploy)
                    val retractLimit = wheel.staticLoadN * 2.5 * dt
                    oleoRow.updateJointRow(
                        intArrayOf(wheel.suspensionLink),
                        UNIT_WEIGHT,
                        q - retractedPos,
                        wheel.baseStiffnessNPerM * 1.4,
                        wheel.baseReboundDampingNsPerM * 1.5,
                        -retractLimit,
                        retractLimit,
                        0.0,
                    )
                }
            }

            // 前轮/尾轮速度衰减转向（滑跑高速稳方向，低速大舵转向）
            val steerRow = wheel.steerRow
            val gains = wheel.steerGains
            if (steerRow != null && gains != null) {
                val maxSteer = if (wheel.station.role == GearWheelRole.TAIL) TAIL_MAX_STEER_RAD else NOSE_MAX_STEER_RAD
                val speedGain = 1.0 / (1.0 + (abs(forwardSpeedMps) / 14.0).let { it * it })
                val steerSign = if (wheel.station.role == GearWheelRole.TAIL) -1.0 else 1.0
                val goal = if (gearsActive) {
                    (-steeringInput * steerSign * maxSteer * speedGain).coerceIn(-maxSteer, maxSteer)
                } else {
                    0.0
                }
                val rate = 3.5
                wheel.steerTargetRad += (goal - wheel.steerTargetRad).coerceIn(-rate * dt, rate * dt)
                val steerLimit = wheel.staticLoadN * wheel.station.radius * 5.0 * dt
                steerRow.updateJointRow(
                    intArrayOf(wheel.wheelLink),
                    UNIT_WEIGHT,
                    positions[wheel.wheelLink] - wheel.steerTargetRad,
                    gains.stiffness,
                    gains.damping,
                    -steerLimit,
                    steerLimit,
                    0.0,
                )
            }

            prepareTyreRows(kin, wheel, dt, gearsActive, brakeInput)
        }
    }

    private fun prepareTyreRows(
        kin: MultiBodyQueries.TreeKinematics,
        wheel: GearWheel,
        dt: Double,
        gearsActive: Boolean,
        brakeInput: Boolean,
    ) {
        val driveRow = wheel.driveRow ?: return
        val lateralRow = wheel.lateralRow ?: return
        if (!gearsActive) {
            driveRow.deactivateRow()
            lateralRow.deactivateRow()
            return
        }
        val normal = wheel.contact.normal()
        val heading = kin.direction(wheel.wheelLink, FORWARD).toMinecraft()
        val along = normal?.let { heading.subtract(it.scale(heading.dot(it))) }
        if (normal == null || along == null || along.lengthSqr() < 1.0e-6) {
            driveRow.deactivateRow()
            lateralRow.deactivateRow()
            return
        }
        val tangent = along.normalize()
        val across = normal.cross(tangent).normalize()
        val offset = normal.scale(-wheel.station.radius)
        val local = Vector3d(
            offset.dot(kin.direction(wheel.wheelLink, AXLE).toMinecraft()),
            offset.dot(kin.direction(wheel.wheelLink, UP).toMinecraft()),
            offset.dot(heading),
        )
        val contactState = kin.point(wheel.wheelLink, local)
        val at = contactState.position()
        // Suspension rows have world-space targets. Each wheel follows its own patch of
        // deck, so the front and rear axles produce a yaw couple during a carrier turn.
        val load = wheel.contact.impulseNs
        val share = wheel.contact.deckImpulse / load
        val surface = wheel.contact.weightedVelocity.scale(1.0 / load)
        val speed = contactState.velocity().toMinecraft().subtract(surface).dot(tangent)
        wheel.surfaceSpeedMps = speed

        val loadN = load / dt
        val cornerMass = loadN / gravity
        val linkIds = intArrayOf(wheel.suspensionLink)
        val point = doubleArrayOf(at.x(), at.y(), at.z())

        // 纵向轮胎行：机轮无驱动（由螺旋桨/喷气推力带动），主轮在按刹车时触发渐进刹车，其余仅有极小滚动阻尼
        val brakeImpulse = if (brakeInput && wheel.station.braked) {
            DeckMotion.grip(0.78, share) * load
        } else {
            0.015 * load
        }
        val targetLongSpeed = surface.dot(tangent) + if (brakeInput && wheel.station.braked) {
            val decel = 14.0
            when {
                abs(speed) <= decel * dt -> 0.0
                speed > 0.0 -> speed - decel * dt
                else -> speed + decel * dt
            }
        } else {
            0.0
        }
        val parkedRest = brakeInput && abs(speed) < 0.15
        if (!parkedRest && brakeInput && wheel.station.braked && cornerMass > 0.0) {
            driveRow.updatePointRow(
                linkIds,
                point,
                UNIT_WEIGHT,
                tangent.toArticulation(),
                0.0,
                0.0,
                (cornerMass / dt) * 0.85,
                -brakeImpulse,
                brakeImpulse,
                targetLongSpeed,
            )
        } else {
            driveRow.updatePointRow(
                linkIds,
                point,
                UNIT_WEIGHT,
                tangent.toArticulation(),
                0.0,
                0.0,
                0.0,
                -brakeImpulse,
                brakeImpulse,
                targetLongSpeed,
            )
        }

        // 侧向抓地行：防止侧滑飘移并允许滑跑偏转时的稳健滑移曲线
        val latLimit = DeckMotion.grip(1.05, share) * load
        val latDamping = if (!parkedRest && cornerMass > 0.0) (cornerMass / dt) * 0.72 else 0.0
        lateralRow.updatePointRow(
            linkIds,
            point,
            UNIT_WEIGHT,
            across.toArticulation(),
            0.0,
            0.0,
            latDamping,
            -latLimit,
            latLimit,
            surface.dot(across),
        )
    }

    fun afterSolve(dt: Double, query: MultiBodyQueries?) {
        var totalLoadImpulse = 0.0
        var onGround = false
        for (wheel in wheels) {
            wheel.contact.take(wheel.pending)
            if (wheel.contact.impulseNs > 0.0) {
                totalLoadImpulse += wheel.contact.impulseNs
                if ((wheel.contact.normal()?.y ?: 0.0) >= SUPPORT_NORMAL_Y) onGround = true
            }
        }
        skidContact.take(skidPending)
        if (skidContact.impulseNs > 0.0) {
            totalLoadImpulse += skidContact.impulseNs
            if ((skidContact.normal()?.y ?: 0.0) >= SUPPORT_NORMAL_Y) onGround = true
        }
        maxGearLoadImpulseNs = totalLoadImpulse
        val fullWeightImpulse = massPlan.totalMassKg.toDouble() * gravity * dt
        weightOnWheelsRatio = if (fullWeightImpulse > 1.0) {
            (totalLoadImpulse / fullWeightImpulse).coerceIn(0.0, 2.5)
        } else {
            0.0
        }
        supported = onGround

        if (query != null && wheels.isNotEmpty()) {
            val positions = query.jointPositions()
            for (wheel in wheels) {
                wheel.compressionM = positions[wheel.suspensionLink]
            }
        }
    }

    fun captureWheelStates(dt: Double): List<WheelRenderState> {
        if (wheels.isEmpty()) return emptyList()
        return wheels.map { wheel ->
            val grounded = wheel.contact.impulseNs > 0.0
            if (!grounded) wheel.surfaceSpeedMps *= AIRBORNE_SPIN_DECAY
            val spinDelta = wheel.surfaceSpeedMps / wheel.station.radius * dt
            wheel.spinRad = ((wheel.spinRad + spinDelta + PI) % (2.0 * PI) + 2.0 * PI) % (2.0 * PI) - PI
            WheelRenderState(
                index = wheel.station.index,
                side = if (wheel.station.hubPositionInCom.x >= 0.0) WheelSide.LEFT else WheelSide.RIGHT,
                suspensionTravel = wheel.compressionM.toFloat(),
                steeringAngle = if (wheel.station.steerable) wheel.steerTargetRad.toFloat() else 0f,
                spin = wheel.spinRad.toFloat(),
                grounded = grounded,
                steerable = wheel.station.steerable,
            )
        }
    }

    fun gearCompressions(): List<Float> = wheels.map { it.compressionM.toFloat() }

    /**
     * 将当前处于激活碰撞状态的起落架轮圆柱（不含已收起禁用的轮子）追加到 F6 调试线框缓冲。
     */
    fun appendDebugWheels(
        out: ArrayList<Float>,
        basePos: com.jme3.math.Vector3f,
        baseRot: com.jme3.math.Quaternion,
    ) {
        for (wheel in wheels) {
            val collider = wheel.collider ?: continue
            if (collider.collideWithGroups == CollisionGroups.NONE) continue
            TrackedCollisionDebug.appendLinkCylinder(
                out = out,
                linkLocation = collider.getPhysicsLocation(null),
                linkRotation = collider.getPhysicsRotation(null),
                halfWidth = wheel.station.halfWidth.toFloat(),
                radius = wheel.station.radius.toFloat(),
                baseLocation = basePos,
                baseRotation = baseRot,
            )
        }
    }

    fun closeColliders() {
        for (collider in colliders) {
            collider.owner = null
            BodyRuntime.remove(collider)
        }
        colliders.clear()
        wheelByColliderId.clear()
        skidChassisId = 0L
    }

    fun debugSummary(): String = when (spec.gearLayout) {
        LandingGearLayout.SKID -> "skid supported=$supported wow=${"%.2f".format(weightOnWheelsRatio)}"
        else -> "gear=${wheels.count { it.contact.impulseNs > 0.0 }}/${wheels.size} deploy=${"%.2f".format(gearDeploy)} wow=${"%.2f".format(weightOnWheelsRatio)}"
    }

    private companion object {
        const val COLLIDER_SIDES = 24
        const val KNUCKLE_MASS_SHARE = 0.25
        const val SUPPORT_NORMAL_Y = 0.45
        const val STEER_BANDWIDTH_HZ = 6.0
        const val NOSE_MAX_STEER_RAD = 0.55
        const val TAIL_MAX_STEER_RAD = 0.35
        const val GEAR_RETRACT_EXTRA_STROKE_M = 0.25
        const val AIRBORNE_SPIN_DECAY = 0.985
        const val SKID_TERRAIN_FRICTION = 0.22f
        const val GEAR_COLLIDE_MASK = CollisionGroups.DRIVABLE or CollisionGroups.CHASSIS or CollisionGroups.PHYSICS_BODY
        val UNIT_WEIGHT = doubleArrayOf(1.0)
        val AXLE = Vector3d(1.0, 0.0, 0.0)
        val UP = Vector3d(0.0, 1.0, 0.0)
        val FORWARD = Vector3d(0.0, 0.0, 1.0)
    }
}
