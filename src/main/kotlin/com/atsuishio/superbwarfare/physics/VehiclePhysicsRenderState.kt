package com.atsuishio.superbwarfare.physics

import com.atsuishio.superbwarfare.physics.tracked.TrackedRenderState
import kotlin.math.PI

/**
 * 空中载具物理渲染与航电状态投影，由服务端 60 Hz 物理步发布，客户端用于驱动模型骨骼、HUD 与音效。
 */
@kotlinx.serialization.Serializable
data class AirRenderState(
    /** 主旋翼/螺旋桨连续累计弧度相位。 */
    val rotorPhaseRad: Float = 0f,
    /** 归一化旋翼/发动机转速 [0, 1]（驱动螺旋桨/桨盘视觉速度与引擎音效音量）。 */
    val rotorRpm: Float = 0f,
    /** 兼容原版 HUD 动力条显示的油门/总距值（直升机 [0, 0.12]，固定翼 [-0.2, 3.0]）。 */
    val powerDisplay: Float = 0f,
    /** 指令起落架是否收起（true = 收起）。 */
    val gearUpCommanded: Boolean = false,
    /** 起落架展开度 [0, 1]（1 = 完全放下，0 = 完全收起；对应实体 synchedGearRot = 1 - gearDeploy）。 */
    val gearDeploy: Float = 1f,
    /** 直升机自动悬停开关状态。 */
    val hoverEngaged: Boolean = false,
    /** 物理飞控反算出的左/右副翼、左/右升降舵、方向舵与减速板角度（度）。 */
    val flapAileronL: Float = 0f,
    val flapAileronR: Float = 0f,
    val flapElevatorL: Float = 0f,
    val flapElevatorR: Float = 0f,
    val flapRudder: Float = 0f,
    val airbrakeDeg: Float = 0f,
    /** 真实空速（m/s）、当前迎角（度）与失速告警标志。 */
    val airspeedMps: Float = 0f,
    val aoaDeg: Float = 0f,
    val stalling: Boolean = false,
    /** 每个起落架缓冲支柱当前压缩量（米），供视觉减震扩展读取。 */
    val gearCompressions: List<Float> = emptyList(),
) {
    fun finite(): Boolean =
        listOf(
            rotorPhaseRad, rotorRpm, powerDisplay, gearDeploy,
            flapAileronL, flapAileronR, flapElevatorL, flapElevatorR, flapRudder, airbrakeDeg,
            airspeedMps, aoaDeg,
        ).all(Float::isFinite) && gearCompressions.all(Float::isFinite)

    fun interpolate(target: AirRenderState, alpha: Float): AirRenderState {
        val t = alpha.coerceIn(0f, 1f)
        val turn = (2.0 * PI).toFloat()
        val rawPhaseDelta = ((target.rotorPhaseRad - rotorPhaseRad) % turn + turn) % turn
        val shortestPhaseDelta = if (rawPhaseDelta > PI.toFloat()) rawPhaseDelta - turn else rawPhaseDelta
        val compressions = if (gearCompressions.size == target.gearCompressions.size) {
            target.gearCompressions.mapIndexed { idx, next ->
                val prev = gearCompressions[idx]
                prev + (next - prev) * t
            }
        } else {
            target.gearCompressions
        }
        return target.copy(
            rotorPhaseRad = rotorPhaseRad + shortestPhaseDelta * t,
            rotorRpm = rotorRpm + (target.rotorRpm - rotorRpm) * t,
            powerDisplay = powerDisplay + (target.powerDisplay - powerDisplay) * t,
            gearDeploy = gearDeploy + (target.gearDeploy - gearDeploy) * t,
            flapAileronL = flapAileronL + (target.flapAileronL - flapAileronL) * t,
            flapAileronR = flapAileronR + (target.flapAileronR - flapAileronR) * t,
            flapElevatorL = flapElevatorL + (target.flapElevatorL - flapElevatorL) * t,
            flapElevatorR = flapElevatorR + (target.flapElevatorR - flapElevatorR) * t,
            flapRudder = flapRudder + (target.flapRudder - flapRudder) * t,
            airbrakeDeg = airbrakeDeg + (target.airbrakeDeg - airbrakeDeg) * t,
            airspeedMps = airspeedMps + (target.airspeedMps - airspeedMps) * t,
            aoaDeg = aoaDeg + (target.aoaDeg - aoaDeg) * t,
            gearCompressions = compressions,
        )
    }
}

/**
 * Solved gun-mount joints. Angles are relative to the parent link in radians (positive pitch
 * lowers the muzzle); recoil is rearward travel in metres with its rate in m/s.
 */
@kotlinx.serialization.Serializable
data class ArticulationRenderState(
    val turretYawRad: Float = 0f,
    val barrelPitchRad: Float = 0f,
    val barrelRecoilM: Float = 0f,
    val barrelRecoilVelMps: Float = 0f,
    /** Model bone that follows the recoil slide. */
    val recoilBone: String = "barrel_action",
    /** `+1` or `-1`: the way a blocked turret cannot turn, in the sign of [turretYawRad]; else `0`. */
    val turretBlockedDirection: Int = 0,
    /** As [turretBlockedDirection], for [barrelPitchRad]. */
    val barrelBlockedDirection: Int = 0,
) {
    fun finite(): Boolean =
        listOf(turretYawRad, barrelPitchRad, barrelRecoilM, barrelRecoilVelMps).all(Float::isFinite)

    fun interpolate(target: ArticulationRenderState, alpha: Float): ArticulationRenderState {
        val turn = (Math.PI * 2.0).toFloat()
        var yawDelta = (target.turretYawRad - turretYawRad) % turn
        if (yawDelta > turn / 2f) yawDelta -= turn
        if (yawDelta < -turn / 2f) yawDelta += turn
        return target.copy(
            turretYawRad = turretYawRad + yawDelta * alpha,
            barrelPitchRad = barrelPitchRad + (target.barrelPitchRad - barrelPitchRad) * alpha,
            barrelRecoilM = barrelRecoilM + (target.barrelRecoilM - barrelRecoilM) * alpha,
            barrelRecoilVelMps = barrelRecoilVelMps + (target.barrelRecoilVelMps - barrelRecoilVelMps) * alpha,
        )
    }
}

/** Immutable render-side projection of Spark's chassis support state. */
data class VehiclePhysicsRenderState(
    val physicsFrame: Long = 0L,
    val leftTravel: Float = 0f,
    val rightTravel: Float = 0f,
    val leftForce: Float = 0f,
    val rightForce: Float = 0f,
    /** Track animation phase in the vehicle's existing model-space units. */
    val leftTrackPhase: Float = 0f,
    val rightTrackPhase: Float = 0f,
    /** WHEEL independent projections; TRACK wheels share their side's height. */
    val wheels: List<WheelRenderState> = emptyList(),
    val grounded: Boolean = false,
    /** Per-wheel tracked snapshot. Null for vehicles that are not on the tracked runtime. */
    val tracked: TrackedRenderState? = null,
    /** Solved turret, barrel and recoil joints; null when the vehicle has no multibody gun mount. */
    val articulation: ArticulationRenderState? = null,
    /** Solved air vehicle telemetry and control surfaces; null for ground vehicles. */
    val air: AirRenderState? = null,
    /** 地面载具通用变速箱当前挡位（>0 前进挡，0 空挡，<0 倒挡）。 */
    val gear: Int = 0,
    /** 地面载具发动机当前转速（RPM）。 */
    val engineRpm: Float = 0f,
) {
    fun finite(): Boolean = listOf(leftTravel, rightTravel, leftForce, rightForce,
        leftTrackPhase, rightTrackPhase, engineRpm).all(Float::isFinite) && wheels.all { it.finite() } &&
        (tracked?.finite() != false) && (articulation?.finite() != false) && (air?.finite() != false)

    /** Interpolates immutable server projections on the client render thread. */
    fun interpolate(target: VehiclePhysicsRenderState, alpha: Float, trackCycle: Float = 100f): VehiclePhysicsRenderState {
        val t = alpha.coerceIn(0f, 1f)
        val previous = wheels.associateBy { it.index to it.side }
        val next = target.wheels.associateBy { it.index to it.side }
        val interpolated = next.map { (key, value) ->
            val old = previous[key] ?: value
            WheelRenderState(
                index = value.index,
                side = value.side,
                suspensionTravel = old.suspensionTravel + (value.suspensionTravel - old.suspensionTravel) * t,
                steeringAngle = old.steeringAngle + (value.steeringAngle - old.steeringAngle) * t,
                spin = interpolateAngle(old.spin, value.spin, t),
                grounded = if (t < .5f) old.grounded else value.grounded,
                steerable = value.steerable,
            )
        }
        return copy(
            physicsFrame = target.physicsFrame,
            leftTravel = leftTravel + (target.leftTravel - leftTravel) * t,
            rightTravel = rightTravel + (target.rightTravel - rightTravel) * t,
            leftForce = leftForce + (target.leftForce - leftForce) * t,
            rightForce = rightForce + (target.rightForce - rightForce) * t,
            leftTrackPhase = interpolatePhase(leftTrackPhase, target.leftTrackPhase, t, trackCycle),
            rightTrackPhase = interpolatePhase(rightTrackPhase, target.rightTrackPhase, t, trackCycle),
            wheels = interpolated,
            grounded = if (t < .5f) grounded else target.grounded,
            articulation = interpolateArticulation(articulation, target.articulation, t),
            tracked = when {
                tracked == null -> target.tracked
                target.tracked == null -> tracked
                else -> tracked.interpolate(target.tracked, t)
            },
            air = when {
                air == null -> target.air
                target.air == null -> air
                else -> air.interpolate(target.air, t)
            },
            gear = if (t < .5f) gear else target.gear,
            engineRpm = engineRpm + (target.engineRpm - engineRpm) * t,
        )
    }

    companion object {
        /** Gun mount between two states; a side without one takes the other's. */
        fun interpolateArticulation(
            from: ArticulationRenderState?,
            to: ArticulationRenderState?,
            alpha: Float,
        ): ArticulationRenderState? = when {
            from == null -> to
            to == null -> from
            else -> from.interpolate(to, alpha.coerceIn(0f, 1f))
        }

        private fun interpolateAngle(from: Float, to: Float, alpha: Float): Float {
            val delta = ((to - from + Math.PI.toFloat()) % (Math.PI.toFloat() * 2f) +
                Math.PI.toFloat() * 2f) % (Math.PI.toFloat() * 2f) - Math.PI.toFloat()
            return from + delta * alpha
        }

        private fun interpolatePhase(from: Float, to: Float, alpha: Float, cycle: Float): Float =
            from + (((to - from + cycle * .5f) % cycle + cycle) % cycle - cycle * .5f) * alpha
    }
}
