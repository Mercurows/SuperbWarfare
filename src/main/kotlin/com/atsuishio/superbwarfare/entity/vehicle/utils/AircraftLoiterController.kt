package com.atsuishio.superbwarfare.entity.vehicle.utils

import com.atsuishio.superbwarfare.physics.air.*
import kotlin.math.*

/** 位置、速度、角度分别用 m、m/s、rad。航向为 Minecraft yaw，正俯仰压低机头。 */
object AircraftLoiterController {
    data class State(
        val x: Double, val y: Double, val z: Double,
        val vx: Double, val vy: Double, val vz: Double,
        val yaw: Double, val power: Double,
    )

    internal data class Config(
        val centerX: Double, val altitude: Double, val centerZ: Double, val radius: Double,
        val spec: AirPhysicsSpec, val massKg: Double, val gravity: Double, val throttle: AircraftThrottle,
        val gearDeploy: Double, val mainDamaged: Boolean, val subDamaged: Boolean,
    )

    internal data class Command(val pitch: Double, val bank: Double, val turnRate: Double, val power: Double)

    private fun wrap(angle: Double) = atan2(sin(angle), cos(angle))

    private fun stallSpeed(c: Config): Double {
        val aero = c.spec.aero
        return sqrt(c.massKg * c.gravity / (0.5 * 1.225 * aero.wingAreaM2 * aero.clMax))
    }

    /** 无驾驶员时平翼直飞。有乘客时锁定交接高度，空机沿约 3° 下滑道进场。 */
    internal fun unattended(s: State, c: Config, holdY: Double?, clearance: Double): Command {
        val aero = c.spec.aero
        val speed = hypot(s.vx, s.vz)
        val approach = holdY == null
        val targetSpeed = max(stallSpeed(c) * 1.4, aero.cruiseSpeedMps * (if (approach) 0.85 else 1.0))
            .coerceAtMost(aero.maxSpeedMps * 0.9)
        val climb = if (holdY != null) {
            ((holdY - s.y) * 0.32).coerceIn(-3.0, 3.0)
        } else {
            val sink = (targetSpeed * tan(Math.toRadians(3.0))).coerceIn(1.0, 2.2)
            -min(sink, 0.55 + 0.25 * clearance.coerceAtLeast(0.0))
        }
        val courseError = if (speed > 2.0) wrap(atan2(s.vx, s.vz) + s.yaw) else 0.0
        return trim(s, c, speed, targetSpeed, climb, 0.0, courseError.coerceIn(-0.3, 0.3),
            maxNoseDown = Math.toRadians(if (approach) 8.0 else 10.0))
    }

    internal fun step(s: State, c: Config, avoidance: AircraftTerrainAvoidance.Guidance?): Command {
        val aero = c.spec.aero
        val speed = hypot(s.vx, s.vz)
        val dx = s.x - c.centerX
        val dz = s.z - c.centerZ
        val distance = hypot(dx, dz)
        // 世界 +Y 左转，左舷朝圆心。沿径向误差连续修正切线，避免在 ±π 处插值反向。
        val heading = -s.yaw
        val course = if (speed > 2.0) atan2(s.vx, s.vz) else heading
        val radial = if (distance > 1e-3) atan2(dx, dz) else course
        val capture = max(35.0, speed * 3.0)
        val desired = radial + PI / 2.0 + atan2(distance - c.radius, capture)
        val bankLimit = Math.toRadians(min(35.0, aero.clampRollDeg.takeIf { it > 0.0 } ?: 35.0))
        val lateralLimit = c.gravity * tan(bankLimit)
        val targetSpeed = min(aero.cruiseSpeedMps, sqrt(c.radius * lateralLimit * 0.85))
            .coerceAtLeast(stallSpeed(c) * 1.35).coerceAtMost(aero.maxSpeedMps * 0.9)
        val authority = (speed / targetSpeed).coerceIn(0.0, 1.0)
        val feedForward = speed * sin(course - radial) / max(distance, c.radius * 0.5)
        val lateral = (speed * (feedForward + 0.55 * wrap(desired - course)))
            .coerceIn(-lateralLimit, lateralLimit) * authority * authority
        val bank = -atan2(lateral, c.gravity)
        val turnRate = lateral / max(5.0, speed) + 1.4 * wrap(course - heading).coerceIn(-0.35, 0.35)

        // 由所需升力反解配平迎角，坡度增加时补偿垂直升力损失。高度环给出目标升降速度。
        val targetY = max(c.altitude, avoidance?.clearanceAltitude ?: c.altitude)
        val climbLimit = targetSpeed * (if (targetY > c.altitude) 0.45 else 0.28)
        val climb = ((targetY - s.y) * 0.32).coerceIn(-0.22 * targetSpeed, climbLimit) * authority
        return trim(s, c, speed, targetSpeed, climb, bank, turnRate)
    }

    private fun trim(
        s: State, c: Config, speed: Double, targetSpeed: Double, climb: Double,
        bank: Double, turnRate: Double, maxNoseDown: Double = PI / 2.0,
    ): Command {
        val aero = c.spec.aero
        val weight = c.massKg * c.gravity
        val qArea = 0.5 * 1.225 * max(speed * speed, 1.0) * aero.wingAreaM2
        val cl = min(aero.clMax, weight / (qArea * cos(bank)))
        val alpha = 0.5 * asin((2.0 * (cl - aero.clZero) / aero.liftSlopePerRad).coerceIn(-1.0, 1.0))
        val incidence = Math.toRadians(3.8) * speed / (speed + 2.0)
        val path = atan2(climb + 0.55 * (climb - s.vy), max(speed, targetSpeed * 0.6))
        val pitchLimit = Math.toRadians(min(32.0, aero.clampPitchDeg.takeIf { it > 0.0 } ?: 32.0))
        val pitch = (incidence - alpha - path).coerceIn(-pitchLimit, min(pitchLimit, maxNoseDown))

        // 前馈抵消巡航阻力和爬升功率，再按实际速度修正。推力 = 油门 × 稳态转速。
        val gearCd = if (c.spec.hasGear) 0.026 * c.gearDeploy else 0.0
        val drag = qArea * (aero.cd0 + gearCd + aero.inducedDragFactor * cl * cl)
        val demand = (drag + weight * sin(path) + c.massKg * 0.42 * (targetSpeed - speed)) /
            aero.maxThrustN.coerceAtLeast(1.0)
        val engine = aero.aircraftPropulsion
        val idle = engine.idleRpm
        val targetPower = when {
            demand <= 0.0 -> 0.0
            demand <= 1.0 -> 2.0 * demand / (idle + sqrt(idle * idle + 4.0 * (1.0 - idle) * demand))
            else -> 1.0 + (demand - 1.0) / max(0.01, engine.boostThrust)
        }
        return Command(pitch, bank, turnRate, c.throttle.trackPower(s.power, targetPower))
    }
}
