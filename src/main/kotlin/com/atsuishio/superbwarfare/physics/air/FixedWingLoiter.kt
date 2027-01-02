package com.atsuishio.superbwarfare.physics.air

import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity
import com.atsuishio.superbwarfare.entity.vehicle.utils.AircraftLoiterController
import com.atsuishio.superbwarfare.entity.vehicle.utils.AircraftLoiterController.Config
import com.atsuishio.superbwarfare.entity.vehicle.utils.AircraftLoiterController.State
import com.atsuishio.superbwarfare.entity.vehicle.utils.AircraftTerrainAvoidance
import com.atsuishio.superbwarfare.entity.vehicle.utils.AircraftTerrainScanner.terrainAvoidanceGuidance
import com.atsuishio.superbwarfare.physics.NativeAirPlan
import com.atsuishio.superbwarfare.physics.VehiclePhysics
import org.joml.Vector3f
import kotlin.math.atan2

/** 仅服务端 tick 读取实体。预判使用独立求解器，不修改飞机、引擎能耗或物理线程的状态。 */
internal class FixedWingLoiter(private val plan: NativeAirPlan) {
    private val forecast = FixedWingDynamics(plan.airSpec)
    private val ctx = AirStepContext()
    private val out = AirWrenchOutput()
    private val forward = Vector3f()

    private fun yaw(): Double {
        ctx.worldRotation.transformPositiveZ(forward)
        return atan2(-forward.x.toDouble(), forward.z.toDouble())
    }

    fun update(
        vehicle: VehicleEntity, power: Double, rpm: Float, gear: Double,
        holdY: Double?, clearance: Double,
    ): AircraftLoiterController.Command {
        val params = vehicle.loiterParams
        val config = Config(
            params.x.toDouble(), params.y.toDouble(), params.z.toDouble(), params.w.toDouble().coerceAtLeast(15.0),
            plan.airSpec, plan.totalMassKg.toDouble(), vehicle.computed().physics.gravity.coerceAtLeast(1.0),
            checkNotNull(plan.aircraftThrottle), gear, vehicle.mainEngineDamaged, vehicle.subEngineDamaged,
        )
        ctx.worldRotation.set(vehicle.getCurrentBodyRotation())
        val velocity = VehiclePhysics.worldVelocityMps(vehicle)
        val state = State(vehicle.x, vehicle.y, vehicle.z, velocity.x, velocity.y, velocity.z, yaw(), power)
        if (!vehicle.loiterActive) return AircraftLoiterController.unattended(state, config, holdY, clearance)
        val avoidance = vehicle.terrainAvoidanceGuidance(state, config) { sample, guidance ->
            if (sample === state) {
                forecast.reset()
                forecast.restoreRotor(rpm, 0f)
                ctx.massKg = config.massKg
                ctx.gravity = config.gravity
                ctx.gearDeploy = gear
                ctx.inertiaLocal.set(1f)
                ctx.worldVelocity.set(velocity.x.toFloat(), velocity.y.toFloat(), velocity.z.toFloat())
                val omega = VehiclePhysics.currentAngularVelocity(vehicle)
                if (omega == null) ctx.worldAngularVelocity.zero()
                else ctx.worldAngularVelocity.set(omega.x.toFloat(), omega.y.toFloat(), omega.z.toFloat())
                ctx.input.engineActive = true
                ctx.input.mainEngineDamaged = config.mainDamaged
                ctx.input.subEngineDamaged = config.subDamaged
                ctx.input.engineOutput = vehicle.engineOutput()
            }
            predict(sample, config, guidance)
        }
        return AircraftLoiterController.step(state, config, avoidance)
    }

    private fun predict(s: State, config: Config, guidance: AircraftTerrainAvoidance.Guidance?): State {
        val command = AircraftLoiterController.step(s, config, guidance)
        ctx.input.loiter = command
        ctx.input.powerNormalized = command.power
        val q = ctx.worldRotation
        val v = ctx.worldVelocity
        val omega = ctx.worldAngularVelocity
        // 单位惯量下求解器直接输出角加速度。每个预测 tick 积分三个 60 Hz 子步。
        val dt = ctx.dtSeconds.toFloat()
        repeat(3) {
            q.transformInverse(v, ctx.localVelocity)
            q.transformInverse(omega, ctx.localAngularVelocity)
            forecast.step(ctx, out)
            v.fma(dt / ctx.massKg.toFloat(), out.forceWorld)
            v.y -= dt * ctx.gravity.toFloat()
            omega.fma(dt, out.torqueWorld)
            q.integrate(dt, omega.x, omega.y, omega.z).normalize()
        }
        return State(s.x + v.x * 0.05, s.y + v.y * 0.05, s.z + v.z * 0.05,
            v.x.toDouble(), v.y.toDouble(), v.z.toDouble(), yaw(), command.power)
    }
}
