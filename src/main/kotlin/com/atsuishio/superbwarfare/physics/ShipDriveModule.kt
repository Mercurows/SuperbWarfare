package com.atsuishio.superbwarfare.physics

import cn.solarmoon.spark_core.physics.PhysicsHost
import cn.solarmoon.spark_core.physics.body.onPrePhysicsTick
import cn.solarmoon.spark_core.physics.level.PhysicsLevel
import cn.solarmoon.spark_core.util.Subscription
import com.atsuishio.superbwarfare.compat.movingplatform.MovingPlatformCompat
import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity
import com.atsuishio.superbwarfare.physics.water.FluidSampleBuffer
import com.atsuishio.superbwarfare.physics.water.SparkFluidSampler
import com.jme3.bullet.objects.PhysicsRigidBody
import com.jme3.math.Quaternion
import com.jme3.math.Vector3f
import com.simsilica.mathd.Vec3d
import net.minecraft.server.level.ServerLevel
import net.minecraft.world.phys.Vec3
import org.joml.Quaternionf
import kotlin.math.*

/**
 * 船舰水动力与原生 Spark 浮力子系统模块（挂载在 [VehicleBody] 车体根刚体上）。
 *
 * 在 60 Hz 物理步内直接调用 [SparkFluidSampler] 查询 Spark Core 不可变 `SectionFluidIndex`，
 * 实现 5 点龙骨分布式阿基米德浮力、垂向过阻尼、龙骨抗侧滑、高速滑行抬头、过弯自然内倾、
 * 倒扣自扶正，以及水上低摩擦防粘岸与陆地搁浅高摩擦休眠。
 */
internal class ShipDriveModule(
    val plan: NativeShipPlan,
) : NativeAssemblyModule {

    @Volatile
    private var requestedThrottle: Double = 0.0

    @Volatile
    private var requestedSteer: Double = 0.0

    @Volatile
    private var requestedSprint: Boolean = false

    @Volatile
    private var driverSeated: Boolean = false

    @Volatile
    private var enginePowered: Boolean = false

    @Volatile
    private var mainEngineDamaged: Boolean = false

    @Volatile
    private var wrecked: Boolean = false

    @Volatile
    private var debugDriveActive: Boolean = false

    @Volatile
    private var debugDriveUntilTick: Long = Long.MIN_VALUE

    @Volatile
    var latestRenderState: VehiclePhysicsRenderState = VehiclePhysicsRenderState()
        private set

    @Volatile
    private var latestInWater: Boolean = false

    @Volatile
    private var latestSubmergedPoints: Int = 0

    @Volatile
    private var latestWetRatio: Double = 0.0

    @Volatile
    private var latestThrottleSmoothed: Double = 0.0

    @Volatile
    private var latestSteerSmoothed: Double = 0.0

    @Volatile
    private var latestPropPhaseRad: Double = 0.0

    // 物理线程独占状态与零分配 scratch
    private val sampleBuffer = FluidSampleBuffer(NativeShipPlan.BUOYANCY_POINT_COUNT + 1)
    private var throttleSmoothed: Double = 0.0
    private var steerSmoothed: Double = 0.0
    private var propPhaseRad: Double = 0.0
    private var inWater: Boolean = false
    private var submergedCount: Int = 0
    private var wetRatio: Double = 0.0

    private val tmpPosDp = Vec3d()
    private val tmpQuatJme = Quaternion()
    private val tmpQuat = Quaternionf()
    private val tmpInvQuat = Quaternionf()
    private val tmpVel = Vector3f()
    private val tmpAngVel = Vector3f()
    private val tmpDryRate = Vec3d()
    private val tmpInvInertia = Vector3f()
    private val tmpLocalPt = org.joml.Vector3f()
    private val tmpR = org.joml.Vector3f()
    private val tmpLocalVel = org.joml.Vector3f()
    private val tmpLocalAng = org.joml.Vector3f()
    private val tmpFwd = org.joml.Vector3f()
    private val tmpRight = org.joml.Vector3f()
    private val tmpUp = org.joml.Vector3f()
    private val tmpForce = org.joml.Vector3f()
    private val tmpTorque = org.joml.Vector3f()
    private val tmpExtra = org.joml.Vector3f()
    private val tmpJmeForce = Vector3f()
    private val tmpJmeTorque = Vector3f()

    override val extraBodyCount: Int get() = 0
    override val extraJointCount: Int get() = 0

    override fun terrainPadXZ(): Double = 1.0
    override fun terrainPadY(): Double = 1.5

    override fun constructOnServerThread(
        tag: String,
        host: PhysicsHost,
        hull: PhysicsRigidBody,
        hullPlan: NativeHullPlan,
        initialRootPosition: Vec3,
        initialRootRotation: Quaternionf,
    ): ModuleParts = ModuleParts(emptyList(), emptyList())

    override fun onAttachedOnPhysicsThread(
        physics: PhysicsLevel,
        hull: PhysicsRigidBody,
        hullPlan: NativeHullPlan,
        stepSecondsProvider: () -> Float,
        wakeAll: () -> Unit,
    ): List<Subscription> {
        val sub = hull.onPrePhysicsTick {
            val dt = stepSecondsProvider().toDouble()
            if (dt.isFinite() && dt > 0.0) {
                stepHydrodynamics(physics, hull, dt, wakeAll)
            }
        }
        return listOf(sub)
    }

    override fun onServerTick(entity: VehicleEntity, level: ServerLevel) {
        val hasDriver = entity.getActiveDriver() != null
        val isWreck = entity.isWreck
        val hasEnergy = entity.maxEnergy <= 0 || entity.energy > 0
        driverSeated = hasDriver
        wrecked = isWreck
        mainEngineDamaged = entity.mainEngineDamaged

        if (debugDriveActive && level.gameTime >= debugDriveUntilTick) {
            debugDriveActive = false
            requestedThrottle = 0.0
            requestedSteer = 0.0
            requestedSprint = false
        }

        val activeControl = debugDriveActive || (hasDriver && !isWreck)
        enginePowered = activeControl && (debugDriveActive || hasEnergy)
        if (!activeControl) {
            requestedThrottle = 0.0
            requestedSteer = 0.0
            requestedSprint = false
        }

        // 将平滑油门、舵角与螺旋桨相角回写到实体字段，保持引擎声效、耗能与客户端舵/方向盘动画同步。
        val thr = latestThrottleSmoothed.toFloat()
        entity.power = if (abs(thr) < 1.0e-3f) 0f else thr
        entity.rudderRot = (-latestSteerSmoothed * MAX_RUDDER_RAD).toFloat()
        entity.propellerRot = latestPropPhaseRad.toFloat()

        if (!debugDriveActive && hasDriver && !isWreck && plan.energyCostRate > 0.0) {
            val energyCost = (plan.energyCostRate * abs(thr)).toInt()
            if (energyCost > 0) {
                entity.consumeEnergy(energyCost)
            }
        }
    }

    override fun onPostPhysicsStep(
        hull: PhysicsRigidBody,
        hullPlan: NativeHullPlan,
        frame: Long,
        wakeAll: () -> Unit,
    ): Boolean {
        hull.getLinearVelocity(tmpVel)
        val speedMps = sqrt((tmpVel.x * tmpVel.x + tmpVel.y * tmpVel.y + tmpVel.z * tmpVel.z).toDouble()).toFloat()
        latestInWater = inWater
        latestSubmergedPoints = submergedCount
        latestWetRatio = wetRatio
        latestThrottleSmoothed = throttleSmoothed
        latestSteerSmoothed = steerSmoothed
        latestPropPhaseRad = propPhaseRad

        val airMirror = AirRenderState(
            rotorPhaseRad = propPhaseRad.toFloat(),
            rotorRpm = abs(throttleSmoothed).toFloat(),
            powerDisplay = throttleSmoothed.toFloat(),
            // 复用 flapRudder 通道把舵角（度）随 VehiclePhysicsStateMessage 同步给客户端渲染器。
            flapRudder = Math.toDegrees(-steerSmoothed * MAX_RUDDER_RAD).toFloat(),
            airspeedMps = speedMps,
        )
        latestRenderState = VehiclePhysicsRenderState(
            physicsFrame = frame,
            grounded = inWater || MovingPlatformCompat.grounded(hull, false),
            air = airMirror,
        )
        return inWater
    }

    override fun onCloseOnServerThread(entity: VehicleEntity?) {
        requestedThrottle = 0.0
        requestedSteer = 0.0
        requestedSprint = false
        debugDriveActive = false
        entity?.power = 0f
    }

    override fun onDetachedOnPhysicsThread() {
        inWater = false
        submergedCount = 0
        wetRatio = 0.0
        throttleSmoothed = 0.0
        steerSmoothed = 0.0
    }

    override fun diagnosticStatusSuffix(): String =
        "(ship:inWater=$latestInWater,sub=$latestSubmergedPoints/${NativeShipPlan.BUOYANCY_POINT_COUNT}," +
            "wet=${"%.2f".format(latestWetRatio)},thr=${"%.2f".format(latestThrottleSmoothed)}," +
            "steer=${"%.2f".format(latestSteerSmoothed)})"

    override fun describeAttachLog(): String =
        "ship(hullMassKg=${"%.3f".format(plan.hullMassKg)},draftM=${"%.3f".format(plan.designDraftM)}," +
            "maxFwdMps=${"%.1f".format(plan.maxForwardSpeedMps)},points=${plan.buoyancyPointsComLocal.size})"

    fun setDriverInput(session: VehicleBody, throttle: Double, steer: Double, sprint: Boolean) {
        if (debugDriveActive) return
        val clampedThrottle = throttle.coerceIn(-1.0, 1.0)
        val clampedSteer = steer.coerceIn(-1.0, 1.0)
        val changed = abs(clampedThrottle - requestedThrottle) > 1.0e-3 ||
            abs(clampedSteer - requestedSteer) > 1.0e-3 ||
            sprint != requestedSprint
        requestedThrottle = clampedThrottle
        requestedSteer = clampedSteer
        requestedSprint = sprint
        if (changed && (abs(clampedThrottle) > 1.0e-3 || abs(clampedSteer) > 1.0e-3)) {
            wakeAssembly(session)
        }
    }

    fun debugDrive(
        session: VehicleBody,
        level: ServerLevel,
        throttle: Double,
        steer: Double,
        sprint: Boolean,
        durationTicks: Int,
    ): Boolean {
        val clampedTicks = durationTicks.coerceIn(1, 20 * 60)
        requestedThrottle = throttle.coerceIn(-1.0, 1.0)
        requestedSteer = steer.coerceIn(-1.0, 1.0)
        requestedSprint = sprint
        debugDriveUntilTick = level.gameTime + clampedTicks
        debugDriveActive = true
        enginePowered = true
        wakeAssembly(session)
        return true
    }

    private fun wakeAssembly(session: VehicleBody) {
        session.submitPhysics("wake ship assembly") { _, _ ->
            session.wakeAllBodiesOnPhysicsThread()
        }
    }

    /** 60 Hz 物理线程水动力主循环。 */
    private fun stepHydrodynamics(
        physics: PhysicsLevel,
        hull: PhysicsRigidBody,
        dt: Double,
        wakeAll: () -> Unit,
    ) {
        hull.getPhysicsLocationDp(tmpPosDp)
        hull.getPhysicsRotation(tmpQuatJme)
        tmpQuat.set(tmpQuatJme.x, tmpQuatJme.y, tmpQuatJme.z, tmpQuatJme.w).normalize()

        val points = plan.buoyancyPointsComLocal
        val pointCount = points.size
        for (i in 0 until pointCount) {
            val lp = points[i]
            tmpLocalPt.set(lp.x.toFloat(), lp.y.toFloat(), lp.z.toFloat())
            tmpR.set(tmpLocalPt).rotate(tmpQuat)
            sampleBuffer.setPoint(
                i,
                tmpPosDp.x + tmpR.x.toDouble(),
                tmpPosDp.y + tmpR.y.toDouble(),
                tmpPosDp.z + tmpR.z.toDouble(),
            )
        }
        // 第 6 个探针放在船体 COM 偏下方，用于倒扣在水面且龙骨 5 点暂时悬空时触发托浮与自扶正。
        val capsizeProbeY = tmpPosDp.y - plan.hullHalfExtents.y * 0.35
        sampleBuffer.setPoint(pointCount, tmpPosDp.x, capsizeProbeY, tmpPosDp.z)

        val hits = SparkFluidSampler.sampleBatch(physics, sampleBuffer, pointCount + 1)

        // 干燥陆地且无输入时保持原生休眠，绝不无故唤醒刚体。
        val hasInput = enginePowered && (abs(requestedThrottle) > 1.0e-3 || abs(requestedSteer) > 1.0e-3)
        if (hits == 0 && !inWater && !hull.isActive && !hasInput) {
            throttleSmoothed = 0.0
            steerSmoothed = 0.0
            return
        }

        hull.getLinearVelocity(tmpVel)
        hull.getAngularVelocity(tmpAngVel)
        tmpInvQuat.set(tmpQuat).conjugate()
        tmpLocalVel.set(tmpVel.x, tmpVel.y, tmpVel.z).rotate(tmpInvQuat)
        tmpFwd.set(0f, 0f, 1f).rotate(tmpQuat).normalize()
        tmpRight.set(-1f, 0f, 0f).rotate(tmpQuat).normalize()
        tmpUp.set(0f, 1f, 0f).rotate(tmpQuat).normalize()

        val mass = plan.totalMassKg.toDouble()
        val weightN = mass * plan.gravityMps2
        val pointWeightN = weightN / pointCount.toDouble()
        val pointMassKg = mass / pointCount.toDouble()
        val draft = plan.designDraftM
        val buoyancyMult = if (wrecked) WRECK_BUOYANCY_MULT else 1.0

        tmpForce.set(0f, 0f, 0f)
        tmpTorque.set(0f, 0f, 0f)

        // 1. 5 点分布式阿基米德浮力与垂向过阻尼
        var subCount = 0
        var totalSubFraction = 0.0
        for (i in 0 until pointCount) {
            if (sampleBuffer.fluidIds[i] < 0) continue
            val surfaceY = sampleBuffer.surfaceY[i].toDouble()
            val densityScale = sampleBuffer.densityScale[i].toDouble()
            if (!surfaceY.isFinite() || densityScale <= 0.0) continue

            val lp = points[i]
            tmpLocalPt.set(lp.x.toFloat(), lp.y.toFloat(), lp.z.toFloat())
            tmpR.set(tmpLocalPt).rotate(tmpQuat)
            val worldY = tmpPosDp.y + tmpR.y.toDouble()
            val depth = surfaceY - worldY
            if (depth <= 0.0) continue

            subCount++
            val frac = (depth / draft).coerceIn(0.0, MAX_SUBMERSION_RATIO)
            totalSubFraction += frac.coerceAtMost(1.0)
            // 采样点世界垂向速度 = v_y + (ω × r)_y = v_y + ω_z * r_x - ω_x * r_z
            val ptVy = tmpVel.y.toDouble() +
                (tmpAngVel.z.toDouble() * tmpR.x.toDouble() - tmpAngVel.x.toDouble() * tmpR.z.toDouble())
            val fy = (pointWeightN * frac * densityScale * buoyancyMult - pointMassKg * VERTICAL_DAMPING_PER_S * ptVy)
                .coerceIn(-weightN * 0.8, weightN * 1.4)
            tmpForce.y += fy.toFloat()
            // r × (0, fy, 0) = (-r_z * fy, 0, +r_x * fy)
            tmpTorque.x += (-tmpR.z * fy).toFloat()
            tmpTorque.z += (tmpR.x * fy).toFloat()
        }

        // 倒扣在水面且龙骨 5 点全部悬空时，由第 6 探针提供兜底托浮并开启自扶正通道。
        val capsizedOnWater = subCount == 0 && sampleBuffer.fluidIds[pointCount] >= 0
        if (capsizedOnWater) {
            val surfaceY = sampleBuffer.surfaceY[pointCount].toDouble()
            val densityScale = sampleBuffer.densityScale[pointCount].toDouble()
            val comDepth = (surfaceY - capsizeProbeY).coerceIn(0.0, draft * 2.0)
            val frac = (comDepth / draft).coerceIn(0.0, 2.0)
            val fy = (weightN * frac * densityScale * buoyancyMult - mass * 3.2 * tmpVel.y.toDouble())
                .coerceIn(-weightN * 0.8, weightN * 1.6)
            tmpForce.y += fy.toFloat()
            totalSubFraction = (frac * pointCount.toDouble() * 0.6).coerceIn(0.0, pointCount.toDouble())
        }

        submergedCount = subCount
        wetRatio = (totalSubFraction / pointCount.toDouble()).coerceIn(0.0, 1.0)
        inWater = subCount > 0 || capsizedOnWater

        // Hydrodynamics uses world motion. Dry damping must not fight a rotating deck.
        if (inWater) {
            tmpLocalAng.set(tmpAngVel.x, tmpAngVel.y, tmpAngVel.z)
        } else {
            val rate = MovingPlatformCompat.relativeAngular(hull, tmpDryRate)
            tmpLocalAng.set(rate.x.toFloat(), rate.y.toFloat(), rate.z.toFloat())
        }
        tmpLocalAng.rotate(tmpInvQuat)

        val desiredFriction = if (inWater) plan.waterFriction else plan.landFriction
        if (hull.friction != desiredFriction) {
            hull.friction = desiredFriction
        }
        if (inWater || hasInput) {
            if (!hull.isActive) wakeAll()
        }

        // 2. 船体主惯量（优先取 Bullet 实际复合体惯量，退化时回退盒子惯量）
        hull.getInverseInertiaLocal(tmpInvInertia)
        val ext = plan.hullHalfExtents
        val fallbackIx = (mass * (ext.y * ext.y + ext.z * ext.z) / 3.0).coerceAtLeast(1.0)
        val fallbackIy = (mass * (ext.x * ext.x + ext.z * ext.z) / 3.0).coerceAtLeast(1.0)
        val fallbackIz = (mass * (ext.x * ext.x + ext.y * ext.y) / 3.0).coerceAtLeast(1.0)
        val ix = if (tmpInvInertia.x > 1.0e-6f) 1.0 / tmpInvInertia.x.toDouble() else fallbackIx
        val iy = if (tmpInvInertia.y > 1.0e-6f) 1.0 / tmpInvInertia.y.toDouble() else fallbackIy
        val iz = if (tmpInvInertia.z > 1.0e-6f) 1.0 / tmpInvInertia.z.toDouble() else fallbackIz

        // 3. 推进、龙骨抗侧滑、滑行抬头与过弯自然内倾
        val uprightEnough = tmpUp.y >= 0.35f
        val canDrive = inWater && uprightEnough && !wrecked && enginePowered && (driverSeated || debugDriveActive)
        val targetThrottle = if (canDrive) requestedThrottle.coerceIn(-1.0, 1.0) else 0.0
        val targetSteer = if (canDrive) requestedSteer.coerceIn(-1.0, 1.0) else 0.0
        throttleSmoothed += (targetThrottle - throttleSmoothed) * (1.0 - exp(-THROTTLE_RESPONSE_PER_S * dt))
        steerSmoothed += (targetSteer - steerSmoothed) * (1.0 - exp(-STEER_RESPONSE_PER_S * dt))

        if (inWater) {
            val dmgMul = if (mainEngineDamaged) 0.72 else 1.0
            val sprintMul = if (requestedSprint && throttleSmoothed > 0.0) 1.3 else 1.0
            val maxSpeed = if (throttleSmoothed >= 0.0) {
                plan.maxForwardSpeedMps * sprintMul * dmgMul
            } else {
                plan.maxBackwardSpeedMps * dmgMul
            }
            val targetFwd = throttleSmoothed * maxSpeed

            val vxLocal = tmpLocalVel.x.toDouble()
            val vzLocal = tmpLocalVel.z.toDouble()
            val waterGrip = 0.35 + 0.65 * wetRatio
            val fwdAccel = ((targetFwd - vzLocal) * 2.2 * waterGrip).coerceIn(-28.0, 32.0)
            // 龙骨强横向阻尼，转弯干净利落不侧滑漂移。
            val latAccel = (-vxLocal * 4.5 * waterGrip).coerceIn(-35.0, 35.0)

            tmpExtra.set((mass * latAccel).toFloat(), 0f, (mass * fwdAccel).toFloat()).rotate(tmpQuat)
            tmpForce.add(tmpExtra)

            val pitchUpRad = atan2(tmpFwd.y.toDouble(), hypot(tmpFwd.x.toDouble(), tmpFwd.z.toDouble()))
            val rollRightRad = atan2(-tmpRight.y.toDouble(), tmpUp.y.toDouble())
            val speedRatio = (abs(vzLocal) / plan.maxForwardSpeedMps.coerceAtLeast(4.0)).coerceIn(0.0, 1.2)

            val desiredPitchUpRad = if (!wrecked && uprightEnough && vzLocal > 0.5) {
                Math.toRadians((6.5 * plan.bodyPitchRate * speedRatio).coerceIn(0.0, 11.0))
            } else {
                0.0
            }
            // 右手系 +Z 向前、+X 向左：左转（steer > 0）向弯心左侧微倾（rollRightRad < 0），右转（steer < 0）向右侧微倾（rollRightRad > 0）。
            val desiredRollRightRad = if (!wrecked && uprightEnough) {
                Math.toRadians((-steerSmoothed * 7.5 * plan.bodyRollRate * speedRatio).coerceIn(-12.0, 12.0))
            } else {
                0.0
            }

            val steerAuthority = (0.35 + 0.65 * speedRatio).coerceIn(0.35, 1.1)
            val reverseSign = if (vzLocal < -1.0 && throttleSmoothed < 0.0) -1.0 else 1.0
            // 右手系 +Y 向上：左转（steer > 0）对应正偏航角速度 +ω_y。
            val targetWy = if (uprightEnough) {
                steerSmoothed * plan.maxYawRateRadPerS * steerAuthority * reverseSign
            } else {
                0.0
            }

            // 右手系力矩校验：
            // +τ_x 低头，故船头偏高（pitchUpRad > desired）时施加 +α_x 压低，抬头需求施加 -α_x 抬首。
            // +τ_z 右倾，故船身偏右（rollRightRad > desired）时施加 -α_z 向左扶正。
            val alphaX = if (!wrecked) {
                ((pitchUpRad - desiredPitchUpRad) * 9.5 - tmpLocalAng.x * 5.5).coerceIn(-12.0, 12.0)
            } else {
                (-tmpLocalAng.x * 3.0).coerceIn(-8.0, 8.0)
            }
            val alphaZ = if (!wrecked) {
                (-(rollRightRad - desiredRollRightRad) * 14.0 - tmpLocalAng.z * 6.5).coerceIn(-16.0, 16.0)
            } else {
                (-tmpLocalAng.z * 3.0).coerceIn(-8.0, 8.0)
            }
            val alphaY = ((targetWy - tmpLocalAng.y) * 5.5).coerceIn(-8.0, 8.0)

            tmpExtra.set(
                (ix * alphaX).toFloat(),
                (iy * alphaY).toFloat(),
                (iz * alphaZ).toFloat(),
            ).rotate(tmpQuat)
            tmpTorque.add(tmpExtra)
        } else if (tmpLocalAng.lengthSquared() > 1.0e-3f) {
            // 离水空中/陆地搁浅时仅在存在明显角速度时给温和阻尼，静止搁浅后不再施力以保证正常休眠。
            tmpExtra.set(
                (ix * (-tmpLocalAng.x * 1.6)).toFloat(),
                (iy * (-tmpLocalAng.y * 1.8)).toFloat(),
                (iz * (-tmpLocalAng.z * 1.6)).toFloat(),
            ).rotate(tmpQuat)
            tmpTorque.add(tmpExtra)
        }

        if (tmpForce.lengthSquared() > 0f && tmpForce.isFinite) {
            tmpJmeForce.set(tmpForce.x, tmpForce.y, tmpForce.z)
            hull.applyCentralForce(tmpJmeForce)
        }
        if (tmpTorque.lengthSquared() > 0f && tmpTorque.isFinite) {
            tmpJmeTorque.set(tmpTorque.x, tmpTorque.y, tmpTorque.z)
            hull.applyTorque(tmpJmeTorque)
        }

        // 单调累积螺旋桨相位，避免客户端按 partialTick 插值 propellerRotO → propellerRot 时跨 2π 倒转一帧。
        propPhaseRad += (0.2 + abs(throttleSmoothed) * 18.0) * dt
        if (propPhaseRad > 1.0e5 * PI) propPhaseRad %= (2.0 * PI)
    }

    companion object {
        private const val WRECK_BUOYANCY_MULT: Double = 0.25
        private const val MAX_SUBMERSION_RATIO: Double = 2.6
        private const val VERTICAL_DAMPING_PER_S: Double = 3.4
        private const val THROTTLE_RESPONSE_PER_S: Double = 3.2
        private const val STEER_RESPONSE_PER_S: Double = 5.0
        private const val MAX_RUDDER_RAD: Double = 0.50
    }
}
