package com.atsuishio.superbwarfare.physics

import cn.solarmoon.spark_core.physics.PhysicsHost
import cn.solarmoon.spark_core.physics.body.onPrePhysicsTick
import cn.solarmoon.spark_core.physics.level.PhysicsLevel
import cn.solarmoon.spark_core.util.Subscription
import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity
import com.atsuishio.superbwarfare.physics.water.FluidSampleBuffer
import com.atsuishio.superbwarfare.physics.water.SparkFluidSampler
import com.jme3.bullet.objects.PhysicsRigidBody
import com.jme3.math.Quaternion
import com.jme3.math.Vector3f
import com.simsilica.mathd.Vec3d
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonPrimitive
import net.minecraft.server.level.ServerLevel
import net.minecraft.world.phys.Vec3
import org.joml.Matrix3d
import org.joml.Quaternionf
import org.joml.Vector3d
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * 两栖地面载具（`EngineInfo.Buoyancy > 0` 的轮式与履带车，如 `bmp_2`、`bradley`、`lav_150`、`lav_25`、`lav_ad`）
 * 的纯值浮水与水动力计划（全部采样点位于 Bullet 车体 COM 局部坐标系）。
 */
internal data class NativeAmphibiousPlan(
    val vehicleId: String,
    val totalMassKg: Float,
    val gravityMps2: Double,
    val tracked: Boolean,
    /** 5 个局部浮力采样点（相对车体 COM）：中心 + 左前 + 右前 + 左后 + 右后。 */
    val buoyancyPointsComLocal: List<Vector3d>,
    val hullHalfExtents: Vector3d,
    /** 静水平衡吃水深度（m）：5 点浸没至此深度时总静浮力等于整车重力。 */
    val designDraftM: Double,
    val maxForwardSpeedMps: Double,
    val maxBackwardSpeedMps: Double,
    val maxYawRateRadPerS: Double,
) {
    companion object {
        const val BUOYANCY_POINT_COUNT: Int = 5

        /**
         * 当 JSON `EngineInfo.Buoyancy > 1e-4` 时，依据车体 OBB 与轮组/履带下包络自动推导两栖计划；
         * 非两栖车返回 `null`。
         */
        fun build(
            vehicleId: String,
            engineInfoJson: JsonObject,
            hull: NativeHullPlan,
            totalMassKg: Float,
            tracked: Boolean,
            wheelBottomCentersRoot: List<Pair<Vector3d, Double>>,
            gravityMps2: Double = ShipPhysicsPolicy.DEFAULT_GRAVITY_MPS2,
        ): NativeAmphibiousPlan? {
            fun num(key: String, default: Double): Double =
                engineInfoJson[key]?.jsonPrimitive?.doubleOrNull?.takeIf { it.isFinite() } ?: default

            val buoyancy = num("Buoyancy", 0.0)
            if (buoyancy <= 1.0e-4 || !totalMassKg.isFinite() || totalMassKg <= 0f) return null

            var minX = Double.POSITIVE_INFINITY
            var maxX = Double.NEGATIVE_INFINITY
            var minY = Double.POSITIVE_INFINITY
            var maxY = Double.NEGATIVE_INFINITY
            var minZ = Double.POSITIVE_INFINITY
            var maxZ = Double.NEGATIVE_INFINITY
            val rotMat = Matrix3d()
            val corner = Vector3d()
            val com = hull.massCenter

            for (box in hull.boxes) {
                rotMat.set(box.rotation)
                val cx = box.center.x - com.x
                val cy = box.center.y - com.y
                val cz = box.center.z - com.z
                val hx = box.halfExtents.x
                val hy = box.halfExtents.y
                val hz = box.halfExtents.z
                for (sx in -1..1 step 2) {
                    for (sy in -1..1 step 2) {
                        for (sz in -1..1 step 2) {
                            corner.set(sx * hx, sy * hy, sz * hz).mul(rotMat)
                            val px = cx + corner.x
                            val py = cy + corner.y
                            val pz = cz + corner.z
                            if (px < minX) minX = px
                            if (px > maxX) maxX = px
                            if (py < minY) minY = py
                            if (py > maxY) maxY = py
                            if (pz < minZ) minZ = pz
                            if (pz > maxZ) maxZ = pz
                        }
                    }
                }
            }

            // 合并轮/履带外缘包络，使两栖浮筒基准贴合真实车底与轮距。
            for ((hubRoot, radiusM) in wheelBottomCentersRoot) {
                val wx = hubRoot.x - com.x
                val wy = hubRoot.y - com.y
                val wz = hubRoot.z - com.z
                if (wx < minX) minX = wx
                if (wx > maxX) maxX = wx
                if (wy - radiusM < minY) minY = wy - radiusM
                if (wz - radiusM < minZ) minZ = wz - radiusM
                if (wz + radiusM > maxZ) maxZ = wz + radiusM
            }

            if (!minX.isFinite() || !maxX.isFinite() || !minY.isFinite() || !maxY.isFinite() ||
                !minZ.isFinite() || !maxZ.isFinite()
            ) {
                return null
            }

            val centerX = 0.5 * (minX + maxX)
            val centerZ = 0.5 * (minZ + maxZ)
            val halfSpanX = max(0.40, 0.5 * (maxX - minX))
            val halfSpanZ = max(0.45, 0.5 * (maxZ - minZ))
            val hullHeight = (maxY - minY).coerceIn(0.6, 3.2)

            // 浮筒平面布置在车底装甲/下轮缘略上方，5 点对称覆盖重心与四隅，提供自然纵横静稳性。
            val keelY = minY + min(0.16, hullHeight * 0.10)
            val bx = halfSpanX * 0.85
            val bzFront = centerZ + halfSpanZ * 0.78
            val bzRear = centerZ - halfSpanZ * 0.78
            val points = listOf(
                Vector3d(centerX, keelY, centerZ),
                Vector3d(centerX + bx, keelY, bzFront),
                Vector3d(centerX - bx, keelY, bzFront),
                Vector3d(centerX + bx, keelY, bzRear),
                Vector3d(centerX - bx, keelY, bzRear),
            )

            // 写实装甲两栖吃水线：浸没轮/履带与下车体（约 46% 车高），车体上部与炮塔稳稳露出水面。
            val isLight = buoyancy < 0.03
            val designDraft = if (isLight) {
                (hullHeight * 0.36).coerceIn(0.22, 0.55)
            } else {
                (hullHeight * 0.46).coerceIn(0.48, 1.15)
            }
            val maxFwdRate = num("MaxForwardSpeedRate", 0.85)
            val maxBackRate = abs(num("MaxBackwardSpeedRate", 0.55))
            val waterFwd = if (isLight) {
                (4.2 * maxFwdRate.coerceIn(0.3, 2.0)).coerceIn(2.5, 6.0)
            } else {
                (8.2 * maxFwdRate.coerceIn(0.3, 2.0)).coerceIn(4.8, 9.5)
            }
            val waterBack = if (isLight) {
                (2.8 * maxBackRate.coerceIn(0.2, 1.5)).coerceIn(1.5, 4.0)
            } else {
                (6.8 * maxBackRate.coerceIn(0.2, 1.5)).coerceIn(3.2, 5.8)
            }
            val waterYawDegPerS = when {
                isLight -> 75.0
                tracked -> 52.0
                else -> 44.0
            }

            return NativeAmphibiousPlan(
                vehicleId = vehicleId,
                totalMassKg = totalMassKg,
                gravityMps2 = gravityMps2,
                tracked = tracked,
                buoyancyPointsComLocal = points,
                hullHalfExtents = Vector3d(
                    max(abs(minX), abs(maxX)).coerceAtLeast(0.40),
                    max(abs(minY), abs(maxY)).coerceAtLeast(0.30),
                    max(abs(minZ), abs(maxZ)).coerceAtLeast(0.45),
                ),
                designDraftM = designDraft,
                maxForwardSpeedMps = waterFwd,
                maxBackwardSpeedMps = waterBack,
                maxYawRateRadPerS = Math.toRadians(waterYawDegPerS),
            )
        }
    }
}

/**
 * 两栖地面载具的原生 Spark 浮力与水动力附加模块（与 [WheeledDriveModule]/[TrackedDriveModule] 组合挂载）。
 *
 * - 干燥陆地无水时 O(1) 早退，不唤醒车体也不干扰原生休眠；
 * - 深水浮游时提供 5 点分布式阿基米德浮力、水上前进/倒车、转向（履带支持零速原地转向）及纵横稳性；
 * - 浅滩或河岸触地时自动退让给轮/履带地面抓地驱动、保留浮力减重并放松俯仰回正，确保顺滑爬上河岸。
 */
internal class AmphibiousBuoyancyModule(
    val plan: NativeAmphibiousPlan,
    private val groundDrive: GroundDriveModule,
) : NativeAssemblyModule {

    @Volatile
    private var wrecked: Boolean = false

    @Volatile
    private var mainEngineDamaged: Boolean = false

    @Volatile
    var latestInWater: Boolean = false
        private set

    @Volatile
    private var latestSubmergedPoints: Int = 0

    @Volatile
    private var latestWetRatio: Double = 0.0

    // 物理线程独占状态与零分配 scratch
    private val sampleBuffer = FluidSampleBuffer(NativeAmphibiousPlan.BUOYANCY_POINT_COUNT)
    private var throttleSmoothed: Double = 0.0
    private var steerSmoothed: Double = 0.0
    private var inWater: Boolean = false
    private var submergedCount: Int = 0
    private var wetRatio: Double = 0.0

    private val tmpPosDp = Vec3d()
    private val tmpQuatJme = Quaternion()
    private val tmpQuat = Quaternionf()
    private val tmpInvQuat = Quaternionf()
    private val tmpVel = Vector3f()
    private val tmpAngVel = Vector3f()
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
                stepAmphibious(physics, hull, dt, wakeAll)
            }
        }
        return listOf(sub)
    }

    override fun onServerTick(entity: VehicleEntity, level: ServerLevel) {
        wrecked = entity.isWreck
        mainEngineDamaged = entity.mainEngineDamaged
    }

    override fun onPostPhysicsStep(
        hull: PhysicsRigidBody,
        hullPlan: NativeHullPlan,
        frame: Long,
        wakeAll: () -> Unit,
    ): Boolean {
        latestInWater = inWater
        latestSubmergedPoints = submergedCount
        latestWetRatio = wetRatio
        return inWater
    }

    override fun onDetachedOnPhysicsThread() {
        inWater = false
        submergedCount = 0
        wetRatio = 0.0
        throttleSmoothed = 0.0
        steerSmoothed = 0.0
    }

    override fun diagnosticStatusSuffix(): String =
        if (latestInWater) {
            "(amphib:inWater=true,sub=$latestSubmergedPoints/${NativeAmphibiousPlan.BUOYANCY_POINT_COUNT}," +
                "wet=${"%.2f".format(latestWetRatio)})"
        } else {
            ""
        }

    override fun describeAttachLog(): String =
        "amphib(draftM=${"%.2f".format(plan.designDraftM)},waterFwdMps=${"%.1f".format(plan.maxForwardSpeedMps)})"

    private fun stepAmphibious(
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

        val hits = SparkFluidSampler.sampleBatch(physics, sampleBuffer, pointCount)
        if (hits == 0) {
            inWater = false
            submergedCount = 0
            wetRatio = 0.0
            val decay = exp(-4.0 * dt)
            throttleSmoothed *= decay
            steerSmoothed *= decay
            return
        }

        if (!hull.isActive) wakeAll()

        hull.getLinearVelocity(tmpVel)
        hull.getAngularVelocity(tmpAngVel)
        tmpInvQuat.set(tmpQuat).conjugate()
        tmpLocalVel.set(tmpVel.x, tmpVel.y, tmpVel.z).rotate(tmpInvQuat)
        tmpLocalAng.set(tmpAngVel.x, tmpAngVel.y, tmpAngVel.z).rotate(tmpInvQuat)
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
            val ptVy = tmpVel.y.toDouble() +
                (tmpAngVel.z.toDouble() * tmpR.x.toDouble() - tmpAngVel.x.toDouble() * tmpR.z.toDouble())
            val fy = (pointWeightN * frac * densityScale * buoyancyMult - pointMassKg * VERTICAL_WATER_DAMPING * ptVy)
                .coerceIn(-weightN * 0.85, weightN * 1.55)
            tmpForce.y += fy.toFloat()
            tmpTorque.x += (-tmpR.z * fy).toFloat()
            tmpTorque.z += (tmpR.x * fy).toFloat()
        }

        submergedCount = subCount
        val wet = (totalSubFraction / pointCount.toDouble()).coerceIn(0.0, 1.0)
        wetRatio = wet
        inWater = subCount > 0
        if (!inWater) {
            val decay = exp(-4.0 * dt)
            throttleSmoothed *= decay
            steerSmoothed *= decay
            return
        }

        val overturned = tmpUp.y < 0.25f
        val groundSupported = groundDrive.isGroundSupported
        val canDrive = groundDrive.isEnginePowered && !wrecked && !overturned
        val targetThrottle = if (canDrive) groundDrive.currentThrottleInput.coerceIn(-1.0, 1.0) else 0.0
        val targetSteer = if (canDrive) groundDrive.currentSteerInput.coerceIn(-1.0, 1.0) else 0.0
        throttleSmoothed += (targetThrottle - throttleSmoothed) * (1.0 - exp(-3.5 * dt))
        steerSmoothed += (targetSteer - steerSmoothed) * (1.0 - exp(-5.0 * dt))

        val vxLocal = tmpLocalVel.x.toDouble()
        val vzLocal = tmpLocalVel.z.toDouble()
        val dmgMul = if (mainEngineDamaged) 0.72 else 1.0
        val maxWaterSpeed = if (throttleSmoothed >= 0.0) {
            plan.maxForwardSpeedMps * dmgMul
        } else {
            plan.maxBackwardSpeedMps * dmgMul
        }
        val targetFwd = throttleSmoothed * maxWaterSpeed
        val waterGrip = 0.30 + 0.70 * wet

        // 浅滩/河岸触地时退让给轮/履带地面抓地驱动，绝不对爬岸载具施加逆向水刹；深水时闭环浮游推进。
        val fwdAccel = if (groundSupported) {
            val assist = when {
                canDrive && targetFwd > 0.2 && vzLocal < targetFwd ->
                    ((targetFwd - vzLocal) * 1.15 * waterGrip).coerceIn(0.0, 6.5)
                canDrive && targetFwd < -0.2 && vzLocal > targetFwd ->
                    ((targetFwd - vzLocal) * 1.15 * waterGrip).coerceIn(-5.0, 0.0)
                else -> 0.0
            }
            val wadingDrag = (-vzLocal * 0.45 * wet).coerceIn(-6.0, 6.0)
            assist + wadingDrag
        } else {
            ((targetFwd - vzLocal) * 2.1 * waterGrip).coerceIn(-14.0, 16.0)
        }

        val latGain = if (groundSupported) 1.6 else 3.8
        val latAccel = (-vxLocal * latGain * waterGrip).coerceIn(-18.0, 18.0)

        tmpExtra.set((mass * latAccel).toFloat(), 0f, (mass * fwdAccel).toFloat()).rotate(tmpQuat)
        tmpForce.add(tmpExtra)

        hull.getInverseInertiaLocal(tmpInvInertia)
        val ext = plan.hullHalfExtents
        val fallbackIx = (mass * (ext.y * ext.y + ext.z * ext.z) / 3.0).coerceAtLeast(1.0)
        val fallbackIy = (mass * (ext.x * ext.x + ext.z * ext.z) / 3.0).coerceAtLeast(1.0)
        val fallbackIz = (mass * (ext.x * ext.x + ext.y * ext.y) / 3.0).coerceAtLeast(1.0)
        val ix = if (tmpInvInertia.x > 1.0e-6f) 1.0 / tmpInvInertia.x.toDouble() else fallbackIx
        val iy = if (tmpInvInertia.y > 1.0e-6f) 1.0 / tmpInvInertia.y.toDouble() else fallbackIy
        val iz = if (tmpInvInertia.z > 1.0e-6f) 1.0 / tmpInvInertia.z.toDouble() else fallbackIz

        val pitchUpRad = atan2(tmpFwd.y.toDouble(), hypot(tmpFwd.x.toDouble(), tmpFwd.z.toDouble()))
        val rollRightRad = atan2(-tmpRight.y.toDouble(), tmpUp.y.toDouble())
        val speedRatio = (abs(vzLocal) / plan.maxForwardSpeedMps.coerceAtLeast(3.0)).coerceIn(0.0, 1.2)

        val alphaY = if (groundSupported) {
            (-tmpLocalAng.y.toDouble() * 1.4 * wet).coerceIn(-4.0, 4.0)
        } else {
            val steerAuthority = if (plan.tracked) {
                0.88 + 0.12 * speedRatio
            } else {
                0.62 + 0.38 * speedRatio
            }
            val reverseSign = if (vzLocal < -0.8 && throttleSmoothed < -0.05) -1.0 else 1.0
            // 右手系 +Y 向上：左转（steer > 0）对应正偏航角速度 +ω_y。
            val targetWy = steerSmoothed * plan.maxYawRateRadPerS * steerAuthority * reverseSign
            ((targetWy - tmpLocalAng.y.toDouble()) * 4.8 * waterGrip).coerceIn(-6.5, 6.5)
        }

        val attitudeScale = if (groundSupported) 0.25 else 1.0
        val desiredPitchUpRad = if (!groundSupported && !wrecked && vzLocal > 0.5) {
            Math.toRadians((3.5 * speedRatio).coerceIn(0.0, 5.0))
        } else {
            0.0
        }
        val alphaX = if (!wrecked && !overturned) {
            ((pitchUpRad - desiredPitchUpRad) * PITCH_ATTITUDE_STIFFNESS * attitudeScale -
                tmpLocalAng.x.toDouble() * PITCH_ATTITUDE_DAMPING * waterGrip)
                .coerceIn(-7.0, 7.0)
        } else {
            (-tmpLocalAng.x.toDouble() * 2.2 * waterGrip).coerceIn(-5.0, 5.0)
        }
        val alphaZ = if (!wrecked && !overturned) {
            (-rollRightRad * ROLL_ATTITUDE_STIFFNESS * attitudeScale -
                tmpLocalAng.z.toDouble() * ROLL_ATTITUDE_DAMPING * waterGrip)
                .coerceIn(-10.0, 10.0)
        } else {
            (-tmpLocalAng.z.toDouble() * 2.2 * waterGrip).coerceIn(-5.0, 5.0)
        }

        tmpExtra.set(
            (ix * alphaX).toFloat(),
            (iy * alphaY).toFloat(),
            (iz * alphaZ).toFloat(),
        ).rotate(tmpQuat)
        tmpTorque.add(tmpExtra)

        if (tmpForce.lengthSquared() > 0f && tmpForce.isFinite) {
            tmpJmeForce.set(tmpForce.x, tmpForce.y, tmpForce.z)
            hull.applyCentralForce(tmpJmeForce)
        }
        if (tmpTorque.lengthSquared() > 0f && tmpTorque.isFinite) {
            tmpJmeTorque.set(tmpTorque.x, tmpTorque.y, tmpTorque.z)
            hull.applyTorque(tmpJmeTorque)
        }
    }

    companion object {
        private const val WRECK_BUOYANCY_MULT: Double = 0.25
        private const val MAX_SUBMERSION_RATIO: Double = 2.6
        private const val VERTICAL_WATER_DAMPING: Double = 2.0
        private const val PITCH_ATTITUDE_STIFFNESS: Double = 14.0
        private const val PITCH_ATTITUDE_DAMPING: Double = 1.6
        private const val ROLL_ATTITUDE_STIFFNESS: Double = 17.0
        private const val ROLL_ATTITUDE_DAMPING: Double = 2.0
    }
}
