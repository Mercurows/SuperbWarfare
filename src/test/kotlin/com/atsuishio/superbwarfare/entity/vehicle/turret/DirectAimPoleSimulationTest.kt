package com.atsuishio.superbwarfare.entity.vehicle.turret

import com.google.gson.JsonParser
import org.joml.Matrix3d
import org.joml.Matrix4d
import org.joml.Quaterniond
import org.joml.Vector3d
import java.io.File
import kotlin.math.abs

/** Standalone pure-JVM reproduction; also invoked by checkDirectAim through its existing main. */
fun main() = DirectAimPoleSimulationChecks.run()

internal object DirectAimPoleSimulationChecks {
    private fun near(expected: Float, actual: Float, label: String, epsilon: Float = 0.002f) {
        check(actual.isFinite() && abs(expected - actual) <= epsilon) { "$label: expected $expected, got $actual" }
    }

    private fun wrap(angle: Float): Float = ((angle + 180f) % 360f + 360f) % 360f - 180f

    private data class Config(val name: String, val yawSpeed: Float, val pitchSpeed: Float,
                              val limits: DirectAimMath.Limits, val stabilized: Boolean, val camera: Boolean)

    private fun config(name: String): Config {
        val data = JsonParser.parseString(File("src/main/resources/data/superbwarfare/sbw/vehicles/$name.json").readText()).asJsonObject
        val turret = data.getAsJsonArray("Turrets")[0].asJsonObject
        val speed = turret.getAsJsonArray("TurnSpeed")
        val pitch = turret.getAsJsonArray("BarrelPitchRange")
        val yaw = turret.getAsJsonArray("YawRange")
        // VehicleTurretRuntime: yawSpeed=turnSpeed.y; pitchSpeed=turnSpeed.x.
        // Data barrel elevation is the negative of runtime pitch.
        return Config(name, speed[1].asFloat, speed[0].asFloat,
            DirectAimMath.Limits(yaw?.get(0)?.asFloat ?: -10000f, yaw?.get(1)?.asFloat ?: 10000f,
                -pitch[1].asFloat, -pitch[0].asFloat),
            turret.get("Stabilized")?.asBoolean ?: true, name == "a_10a")
    }

    /** Mouse target -> actual helper IK -> inertial motor -> mechanical stop -> release-frame coast.
     * Motor approach/clamp reproduce VehicleEntity's private arithmetic, not an alternate aim solver.
     */
    private class Sim(val cfg: Config, initialYaw: Float, initialPitch: Float, initialMount: Matrix4d = Matrix4d(),
                      val cameraRollDegrees: Double = 0.0) {
        var yaw = initialYaw
        var pitch = initialPitch
        var yawVelocity = 0f
        var pitchVelocity = 0f
        var frame = Matrix4d(initialMount)
        var aim = DirectAimMath.aimRotation(frame, yaw, pitch)
        private var targetAngles = DirectAimMath.Angles(yaw, pitch)
        var lastTarget = targetAngles
            private set
        private var coast: DirectAimCoast? = null
        var ticks = 0
        private val yawAccel = maxOf(cfg.yawSpeed * 0.18f, 0.02f)
        private val pitchAccel = maxOf(cfg.pitchSpeed * 0.18f, 0.02f)

        private fun approach(current: Float, target: Float, accel: Float, speed: Float): Float =
            (if (current < target) minOf(current + accel, target) else maxOf(current - accel, target)).coerceIn(-speed, speed)

        private fun remaining(step: Float, distance: Float): Float = when {
            distance > 0f -> step.coerceIn(0f, distance)
            distance < 0f -> step.coerceIn(distance, 0f)
            else -> 0f
        }

        fun tick(mouseYaw: Float = 0f, mousePitch: Float = 0f, mount: Matrix4d = frame) {
            val oldYaw = yaw
            val oldPitch = pitch
            if (!cfg.stabilized) DirectAimMath.followMount(aim, frame, mount)
            val motion = if (cfg.stabilized) DirectAimMath.stabilize(frame, mount, yaw, pitch, yawVelocity, pitchVelocity)
                else DirectAimMath.Motion(DirectAimMath.Angles(yaw, pitch), yawVelocity, pitchVelocity)
            yaw = motion.angles.yaw
            pitch = motion.angles.pitch
            yawVelocity = motion.yawVelocity
            pitchVelocity = motion.pitchVelocity
            val stabilizedYaw = yaw
            val stabilizedPitch = pitch
            val input = mouseYaw != 0f || mousePitch != 0f
            if (input) coast = null
            // The screen axes belong to the ACTUAL camera joints, not the leading target Q.
            val camera = DirectAimMath.aimRotation(mount, yaw, pitch)
                .rotateZ(Math.toRadians(cameraRollDegrees))
            val up = if (cfg.camera) camera.transform(Vector3d(0.0, 1.0, 0.0))
                else Matrix4d(mount).transformDirection(Vector3d(0.0, 1.0, 0.0))
            val resolved = DirectAimMath.applyInput(aim, mount, DirectAimMath.Angles(yaw, pitch),
                mouseYaw, mousePitch, up, cfg.camera, cfg.limits,
                if (cfg.camera) camera.transform(Vector3d(1.0, 0.0, 0.0)) else null, targetAngles,
                maxCameraStep = Math.hypot(cfg.yawSpeed.toDouble(), cfg.pitchSpeed.toDouble()).toFloat())
            targetAngles = resolved.angles
            lastTarget = resolved.angles
            var target = resolved.angles
            if (!input && cfg.stabilized) {
                val easing = coast ?: DirectAimCoast(mount, yaw, pitch, yawVelocity, pitchVelocity).also { coast = it }
                val next = easing.step(mount, yaw, yawAccel, pitchAccel, pitch)
                target = DirectAimMath.Angles(next.yaw.coerceIn(cfg.limits.minYaw, cfg.limits.maxYaw),
                    next.pitch.coerceIn(cfg.limits.minPitch, cfg.limits.maxPitch))
                yawVelocity = next.yaw - yaw
                pitchVelocity = next.pitch - pitch
            } else {
                yawVelocity = approach(yawVelocity, (target.yaw - yaw).coerceIn(-cfg.yawSpeed, cfg.yawSpeed), yawAccel, cfg.yawSpeed)
                pitchVelocity = approach(pitchVelocity, (target.pitch - pitch).coerceIn(-cfg.pitchSpeed, cfg.pitchSpeed), pitchAccel, cfg.pitchSpeed)
            }
            yawVelocity = remaining(yawVelocity, target.yaw - yaw)
            pitchVelocity = remaining(pitchVelocity, target.pitch - pitch)
            yaw += yawVelocity
            pitch += pitchVelocity
            val slew = DirectAimMath.limitSlew(oldYaw, oldPitch, yaw, pitch, cfg.yawSpeed, cfg.pitchSpeed, continuousYaw = true)
            yaw = slew.yaw.coerceIn(cfg.limits.minYaw, cfg.limits.maxYaw)
            pitch = slew.pitch.coerceIn(cfg.limits.minPitch, cfg.limits.maxPitch)
            yawVelocity = remaining(yawVelocity, yaw - stabilizedYaw)
            pitchVelocity = remaining(pitchVelocity, pitch - stabilizedPitch)
            yawVelocity = DirectAimMath.stopAtLimits(yaw, yawVelocity, cfg.limits.minYaw, cfg.limits.maxYaw)
            pitchVelocity = DirectAimMath.stopAtLimits(pitch, pitchVelocity, cfg.limits.minPitch, cfg.limits.maxPitch)
            coast?.accept(mount, yaw, pitch)
            if (!input || resolved.clamped) {
                aim = DirectAimMath.aimRotation(mount, yaw, pitch)
                targetAngles = DirectAimMath.Angles(yaw, pitch)
            }
            frame = Matrix4d(mount)
            check(yaw.isFinite() && pitch.isFinite())
            check(yaw in cfg.limits.minYaw..cfg.limits.maxYaw && pitch in cfg.limits.minPitch..cfg.limits.maxPitch)
            check(abs(wrap(yaw - oldYaw)) <= cfg.yawSpeed + 0.002f) { "${cfg.name}: motor yaw budget exceeded" }
            check(abs(pitch - oldPitch) <= cfg.pitchSpeed + 0.002f) { "${cfg.name}: motor pitch budget exceeded" }
            ticks++
        }
    }

    private fun oldPrincipal(yaw: Float, pitch: Float): DirectAimMath.Angles {
        val y = Math.toRadians(yaw.toDouble())
        val p = Math.toRadians(pitch.toDouble())
        val direction = Vector3d(Math.sin(y) * Math.cos(p), -Math.sin(p), Math.cos(y) * Math.cos(p))
        val horizontal = Math.hypot(direction.x, direction.z)
        return DirectAimMath.Angles(if (horizontal > 1e-4) wrap(Math.toDegrees(Math.atan2(direction.x, direction.z)).toFloat()) else yaw,
            Math.toDegrees(Math.atan2(-direction.y, horizontal)).toFloat())
    }

    private fun legacyCounterexample() {
        val old = oldPrincipal(0f, -89f)
        val predicted = oldPrincipal(0f, -92f)
        val oldYawVelocity = wrap(predicted.yaw - old.yaw)
        val oldPitchVelocity = predicted.pitch - old.pitch
        near(-180f, oldYawVelocity, "old HPJ artificial yaw velocity")
        near(1f, oldPitchVelocity, "old HPJ reversed pitch velocity")
        val fixed = DirectAimMath.stabilize(Matrix4d(), Matrix4d(), 0f, -89f, 0f, -3f)
        near(0f, fixed.yawVelocity, "new HPJ no artificial yaw")
        near(-3f, fixed.pitchVelocity, "new HPJ pitch direction retained")
        // Old actual mechanical stop (-90,-4) also predicts a spurious half-turn and +4 pitch.
        val stopped = oldPrincipal(0f, -90f)
        val pastStop = oldPrincipal(0f, -94f)
        val yawAfterDecay = DirectAimMath.moveTowardZero(wrap(pastStop.yaw - stopped.yaw), 15f * 0.18f)
        val pitchAfterDecay = DirectAimMath.moveTowardZero(pastStop.pitch - stopped.pitch, 20f * 0.18f)
        val oldMotor = DirectAimMath.limitSlew(0f, -90f, yawAfterDecay, -90f + pitchAfterDecay, 15f, 20f)
        near(-15f, oldMotor.yaw, "old HPJ first release motor yaw")
        near(-89.6f, oldMotor.pitch, "old HPJ first release pitch rebound")
        println("Legacy reproduction: HPJ (-89,-3) => yawVel=$oldYawVelocity pitchVel=$oldPitchVelocity; " +
            "stop (-90,-4) release => yaw=${oldMotor.yaw} pitch=${oldMotor.pitch}. New transport: yawVel=${fixed.yawVelocity}, pitchVel=${fixed.pitchVelocity}.")
    }

    private fun continuousInverseKinematics() {
        for (sign in listOf(-1f, 1f)) {
            var previous = DirectAimMath.Angles(37f, sign * 88f)
            for (step in 0..80) {
                val pitch = sign * (88f + step * 0.05f)
                val aim = DirectAimMath.aimRotation(Matrix4d(), 37f, pitch)
                val next = DirectAimMath.localAngles(aim, Matrix4d(), previous.yaw, previous.pitch)
                near(37f, next.yaw, "quaternion IK pole yaw")
                near(pitch, next.pitch, "quaternion IK continuous branch")
                val rebased = DirectAimMath.rebase(Matrix4d(), Matrix4d(), 37f, pitch, previous.yaw, previous.pitch)
                near(37f, rebased.yaw, "rebase pole yaw")
                near(pitch, rebased.pitch, "rebase pole pitch")
                previous = next
            }
        }
        // Probe BOTH sides inside the pole cone. Double quaternion construction matters:
        // 90 +/- 1e-6 degrees would round to exactly 90 in the Float joint API.
        for (sign in listOf(-1.0, 1.0)) for (roll in listOf(0.0, -90.0, 90.0, 180.0)) {
            val mount = Matrix4d().rotateY(0.3).rotateZ(Math.toRadians(roll))
            var previous = DirectAimMath.Angles(37f, (sign * 89.9999).toFloat())
            for (offset in listOf(-0.0001, -0.000001, 0.0, 0.000001, 0.0001)) {
                val pitch = sign * (90.0 + offset)
                val aim = Quaterniond().setFromUnnormalized(Matrix3d(mount)).normalize()
                    .rotateY(Math.toRadians(37.0)).rotateX(Math.toRadians(pitch))
                val next = DirectAimMath.localAngles(aim, mount, previous.yaw, previous.pitch)
                near(37f, next.yaw, "cone signed heading sign=$sign offset=$offset roll=$roll", 0.00002f)
                near(pitch.toFloat(), next.pitch, "cone signed pitch sign=$sign offset=$offset roll=$roll", 0.00002f)
                val rebased = DirectAimMath.rebase(mount, mount, 37f, pitch.toFloat(), previous.yaw, previous.pitch)
                near(37f, rebased.yaw, "cone rebase heading", 0.00002f)
                near(pitch.toFloat(), rebased.pitch, "cone rebase signed pitch", 0.00002f)
                previous = next
            }
        }
        var reference = DirectAimMath.Angles(0f, 89.99999f)
        for (step in 1..720) {
            val yaw = step * 3f
            val aim = DirectAimMath.aimRotation(Matrix4d(), yaw, 89.99999f)
            reference = DirectAimMath.localAngles(aim, Matrix4d(), yaw, reference.pitch)
            near(yaw, reference.yaw, "multi-period near-pole yaw", 0.02f)
            near(89.99999f, reference.pitch, "multi-period near-pole pitch")
        }
    }

    private fun transportedVelocityAtPole() {
        for (pitchSign in listOf(-1f, 1f)) for (rollSign in listOf(-1.0, 1.0)) {
            val previous = Matrix4d()
            val current = Matrix4d().rotateZ(Math.toRadians(rollSign * 0.5))
            val pitch = pitchSign * 89.99f
            val pitchVelocity = pitchSign * 8f
            val moved = DirectAimMath.stabilize(previous, current, 0f, pitch, 0f, pitchVelocity)
            check(moved.pitchVelocity * pitchSign >= -0.0001f) {
                "Mount roll reversed pole pitch inertia: $moved"
            }
            check(Math.hypot(moved.yawVelocity.toDouble(), moved.pitchVelocity.toDouble()) <= 8.0001) {
                "Mount roll amplified pure pitch angular velocity: $moved"
            }
            // Independent vector transport oracle: old world angular velocity, projected onto
            // the two orthogonal CURRENT motor axes; no finite-difference inverse Jacobian.
            for (yawVelocity in listOf(0f, 2f, -2f)) {
                val result = DirectAimMath.stabilize(previous, current, 0f, pitch, yawVelocity, pitchVelocity)
                val omega = Vector3d(pitchVelocity.toDouble(), yawVelocity.toDouble(), 0.0)
                val yawAxis = current.transformDirection(Vector3d(0.0, 1.0, 0.0)).normalize()
                val pitchAxis = Matrix4d(current).rotateY(Math.toRadians(result.angles.yaw.toDouble()))
                    .transformDirection(Vector3d(1.0, 0.0, 0.0)).normalize()
                near(omega.dot(yawAxis).toFloat(), result.yawVelocity, "transported yaw angular velocity")
                near(omega.dot(pitchAxis).toFloat(), result.pitchVelocity, "transported pitch angular velocity")
                check(Math.hypot(result.yawVelocity.toDouble(), result.pitchVelocity.toDouble()) <= omega.length() + 0.0001) {
                    "Motor-axis projection created angular speed: $result"
                }
            }
        }
    }

    /** Aligned camera input means joint angle increments, not constant world-ray arc length.
     * A world-ray IK silently multiplies horizontal gain by 1/cos(pitch); finite/slew
     * checks and alternating 1e-5-degree noise cannot detect realistic .02/.1/.5 inputs.
     */
    private fun cameraJointInputGain(cfg: Config): Int {
        check(cfg.camera && !cfg.stabilized)
        val pitches = listOf(0f, 30f, 60f, 80f, 85f, 89f, 89.9f, 89.99f, 90f)
        var ticks = 0
        // Print the entire before/after curve before the first quantitative assertion fails.
        val gains = pitches.map { pitch ->
            val sim = Sim(cfg, 17f, pitch)
            sim.tick(mouseYaw = 0.1f)
            ticks += sim.ticks
            "p=$pitch gain=${(sim.lastTarget.yaw - 17f) / -0.1f}"
        }
        println("A10 aligned-camera yaw input=.1 deg, joint gain: ${gains.joinToString("; ")}")
        for (pitch in pitches) for (magnitude in listOf(0.02f, 0.1f, 0.5f)) {
            for (yawInput in listOf(-magnitude, magnitude)) for (pitchInput in listOf(0f, 0.5f, 1f, 3f)) {
                val sim = Sim(cfg, 17f, pitch)
                sim.tick(yawInput, pitchInput)
                val context = "A10 aligned p=$pitch mouse=($yawInput,$pitchInput)"
                near(17f - yawInput, sim.lastTarget.yaw, "$context target yaw gain must be 1", 0.0002f)
                near((pitch + pitchInput).coerceIn(cfg.limits.minPitch, cfg.limits.maxPitch),
                    sim.lastTarget.pitch, "$context target pitch gain must be 1", 0.0002f)
                // These inputs are below the real acceleration/speed budgets: the motor
                // must track them without using its 20-degree cap to conceal gain growth.
                near(17f - yawInput, sim.yaw, "$context actual motor yaw gain", 0.0002f)
                ticks += sim.ticks
            }
        }
        for (pitch in pitches) for (pitchInput in listOf(0.5f, 1f, 3f)) {
            val sim = Sim(cfg, -23f, pitch)
            sim.tick(mousePitch = pitchInput)
            near(-23f, sim.lastTarget.yaw, "A10 pure pitch must not add heading at p=$pitch", 0.0002f)
            ticks += sim.ticks
        }
        // Genuine continuous approach to the stop with simultaneous nonzero horizontal
        // and vertical mouse motion, then horizontal tracking AT the pole and release.
        for (yawInput in listOf(0.02f, 0.1f, 0.5f)) for (pitchInput in listOf(0.5f, 1f, 3f)) {
            val sim = Sim(cfg, 17f, 60f)
            var reachedPole = false
            repeat(100) {
                val previousYaw = sim.yaw
                val previousPitch = sim.pitch
                sim.tick(yawInput, pitchInput)
                near(previousYaw - yawInput, sim.lastTarget.yaw, "A10 approach target horizontal gain", 0.0002f)
                near(previousYaw - yawInput, sim.yaw, "A10 approach actual horizontal gain", 0.0002f)
                near(minOf(previousPitch + pitchInput, cfg.limits.maxPitch), sim.pitch,
                    "A10 approach vertical gain", 0.0002f)
                if (sim.pitch == cfg.limits.maxPitch) reachedPole = true
            }
            check(reachedPole) { "A10 gain loop did not hit physical +90 stop" }
            val releaseYaw = sim.yaw
            repeat(20) {
                sim.tick()
                near(releaseYaw, sim.yaw, "A10 release cannot add horizontal acceleration", 0.0002f)
                near(90f, sim.pitch, "A10 gain loop release cannot rebound", 0.0002f)
            }
            repeat(8) {
                val previousYaw = sim.yaw
                sim.tick(-yawInput, -pitchInput)
                near(previousYaw + yawInput, sim.yaw, "A10 reverse horizontal gain", 0.0002f)
            }
            check(sim.pitch < 89f) { "A10 combined-input reverse cannot leave pole" }
            ticks += sim.ticks
        }
        // A fixed screen roll may mix the two commands, but its orthonormal mapping
        // must not create extra angular gain, even with a rolled vehicle attachment.
        val mount = Matrix4d().rotateY(0.4).rotateX(-0.2).rotateZ(1.1)
        for (roll in listOf(-180.0, -90.0, -37.0, 37.0, 90.0, 180.0)) for (pitch in pitches) {
            val yawInput = 0.5f
            val pitchInput = 1f
            val sim = Sim(cfg, 17f, pitch, mount, roll)
            sim.tick(yawInput, pitchInput)
            val angle = Math.toRadians(roll)
            val yawDelta = (-yawInput * Math.cos(angle) + pitchInput * Math.sin(angle)).toFloat()
            val pitchDelta = (yawInput * Math.sin(angle) + pitchInput * Math.cos(angle)).toFloat()
            near(17f + yawDelta, sim.lastTarget.yaw, "A10 screen roll=$roll yaw mixing p=$pitch", 0.0002f)
            near((pitch + pitchDelta).coerceIn(cfg.limits.minPitch, cfg.limits.maxPitch), sim.lastTarget.pitch,
                "A10 screen roll=$roll pitch mixing p=$pitch", 0.0002f)
            val outputNorm = Math.hypot((sim.lastTarget.yaw - 17f).toDouble(), (sim.lastTarget.pitch - pitch).toDouble())
            check(outputNorm <= Math.hypot(yawInput.toDouble(), pitchInput.toDouble()) + 0.0002) {
                "A10 screen roll=$roll amplified input norm at p=$pitch: $outputNorm"
            }
            ticks += sim.ticks
        }
        println("A10 bounded screen-to-joint gain checks passed ($ticks mouse/motor/release ticks).")
        return ticks
    }

    private fun cameraFrameBoundaryChecks(cfg: Config) {
        val mount = Matrix4d().rotateY(0.4).rotateX(-0.2).rotateZ(1.1)
        val actual = DirectAimMath.Angles(17f, 89f)
        val target = DirectAimMath.Angles(137f, 89f) // Leading target is NOT the camera frame.
        val camera = DirectAimMath.aimRotation(mount, actual.yaw, actual.pitch)
        val up = camera.transform(Vector3d(0.0, 1.0, 0.0))
        val right = camera.transform(Vector3d(1.0, 0.0, 0.0))
        val rights: List<Vector3d?> = listOf(null, Vector3d(), Vector3d(up),
            Vector3d(right).mul(1.0001).add(Vector3d(up).mul(0.0001)),
            Vector3d(right).mul(3.0).add(Vector3d(up).mul(7.0)))
        for ((index, suppliedRight) in rights.withIndex()) {
            val aim = DirectAimMath.aimRotation(mount, target.yaw, target.pitch)
            val result = DirectAimMath.applyInput(aim, mount, actual, -0.5f, 0.2f, up,
                true, cfg.limits, suppliedRight, target)
            near(137.5f, result.angles.yaw, "A10 actual-frame right fallback #$index yaw", 0.0002f)
            near(89.2f, result.angles.pitch, "A10 actual-frame right fallback #$index pitch", 0.0002f)
            check(Math.hypot((result.angles.yaw - target.yaw).toDouble(),
                (result.angles.pitch - target.pitch).toDouble()) <= Math.hypot(0.5, 0.2) + 0.0002)
        }
        // A render camera genuinely one tick behind: body yaw/roll and BOTH actual
        // joints change. This is not the simpler fixed camera-roll-only scenario.
        fun body(tick: Int) = Matrix4d().rotateY(tick * 0.01).rotateZ(Math.sin(tick * 0.1) * 0.04)
        fun joints(tick: Int) = DirectAimMath.Angles(5f + tick * 0.35f,
            (89.0 + Math.sin(tick * 0.2) * 0.15).toFloat())
        var previousMount = body(0)
        var leading = DirectAimMath.Angles(125f, 88.5f)
        val aim = DirectAimMath.aimRotation(previousMount, leading.yaw, leading.pitch)
        for (tick in 1..24) {
            val currentMount = body(tick)
            val current = joints(tick)
            val previous = joints(tick - 1)
            val laggedCamera = DirectAimMath.aimRotation(previousMount, previous.yaw, previous.pitch)
            val screenUp = laggedCamera.transform(Vector3d(0.0, 1.0, 0.0))
            val screenRight = laggedCamera.transform(Vector3d(1.0, 0.0, 0.0))
            DirectAimMath.followMount(aim, previousMount, currentMount)
            val before = DirectAimMath.localAngles(aim, currentMount, leading.yaw, leading.pitch)
            val actualFrame = DirectAimMath.aimRotation(currentMount, current.yaw, current.pitch)
            val actualUp = actualFrame.transform(Vector3d(0.0, 1.0, 0.0))
            val actualRight = actualFrame.transform(Vector3d(1.0, 0.0, 0.0))
            val command = Vector3d(screenRight).mul(0.01).add(Vector3d(screenUp).mul(0.05))
            val result = DirectAimMath.applyInput(aim, currentMount, current, -0.05f, 0.01f,
                screenUp, true, cfg.limits, screenRight, leading)
            near(before.yaw + command.dot(actualUp).toFloat(), result.angles.yaw,
                "A10 lagged-camera projected yaw", 0.0002f)
            near(before.pitch + command.dot(actualRight).toFloat(), result.angles.pitch,
                "A10 lagged-camera projected pitch", 0.0002f)
            check(Math.hypot((result.angles.yaw - before.yaw).toDouble(),
                (result.angles.pitch - before.pitch).toDouble()) <= Math.hypot(0.05, 0.01) + 0.0002) {
                "A10 lagged render camera amplified command at tick=$tick"
            }
            leading = result.angles
            val idle = DirectAimMath.applyInput(aim, currentMount, current, 0f, 0f,
                screenUp, true, cfg.limits, screenRight, leading)
            near(leading.yaw, idle.angles.yaw, "A10 lagged camera cannot self-excite yaw", 0.0002f)
            near(leading.pitch, idle.angles.pitch, "A10 lagged camera cannot self-excite pitch", 0.0002f)
            leading = idle.angles
            previousMount = currentMount
        }
        // Screen mixing can produce >180 degrees of continuous joint yaw even when
        // EACH input component is only 179. The cap must not wrap that delta first,
        // and pitch-only input must also trigger it when screen roll maps it to yaw.
        for (direction in listOf(-1f, 1f)) for (pitchOnly in listOf(false, true)) {
            val current = DirectAimMath.Angles(17f, 40f)
            val before = DirectAimMath.Angles(current.yaw + if (pitchOnly) direction * 40f else 0f, 40f)
            val screen = DirectAimMath.aimRotation(mount, current.yaw, current.pitch)
                .rotateZ(Math.toRadians(if (pitchOnly) 90.0 else 45.0))
            val targetAim = DirectAimMath.aimRotation(mount, before.yaw, before.pitch)
            val mouseYaw = if (pitchOnly) 0f else -direction * 179f
            val mousePitch = direction * 179f
            val result = DirectAimMath.applyInput(targetAim, mount, current, mouseYaw, mousePitch,
                screen.transform(Vector3d(0.0, 1.0, 0.0)), true, cfg.limits,
                screen.transform(Vector3d(1.0, 0.0, 0.0)), before)
            near(current.yaw + direction * 179f, result.angles.yaw,
                "A10 mixed continuous yaw lead cap pitchOnly=$pitchOnly direction=$direction", 0.0002f)
            near(40f, result.angles.pitch, "A10 lead cap preserves orthogonal pitch", 0.0002f)
            check(!result.clamped) { "Lead budget is not a hard mechanical clamp" }
            check(Math.hypot((result.angles.yaw - before.yaw).toDouble(),
                (result.angles.pitch - before.pitch).toDouble()) <=
                Math.hypot(mouseYaw.toDouble(), mousePitch.toDouble()) + 0.0002)
        }
        println("A10 camera boundary checks passed: missing/skew right, >90 target lag, lagged render frame and mixed continuous lead caps.")
    }

    private fun cameraLagHighInputFeedback(cfg: Config) {
        val budget = Math.hypot(cfg.yawSpeed.toDouble(), cfg.pitchSpeed.toDouble()).toFloat()
        val mount = Matrix4d().rotateY(0.3).rotateZ(0.2)
        var actual = DirectAimMath.Angles(0.1f, 90f)
        var cameraPrevious = DirectAimMath.Angles(0f, 90f)
        var previousDelta = 0.1f
        val initialYaw = actual.yaw
        // p=90 with one-frame yaw lag is a feedback loop, even when each isolated
        // projection is norm-bounded. At 179 deg/input its uncapped gain is >3;
        // the real dual-motor budget reduces it below .5 and the disturbance decays.
        repeat(40) { tick ->
            val camera = DirectAimMath.aimRotation(mount, cameraPrevious.yaw, cameraPrevious.pitch)
            val aim = DirectAimMath.aimRotation(mount, actual.yaw, actual.pitch)
            val result = DirectAimMath.applyInput(aim, mount, actual, 0f, 179f,
                camera.transform(Vector3d(0.0, 1.0, 0.0)), true, cfg.limits,
                camera.transform(Vector3d(1.0, 0.0, 0.0)), actual, maxCameraStep = budget)
            val delta = result.angles.yaw - actual.yaw
            check(abs(delta) <= abs(previousDelta) * 0.51f + 0.00002f) {
                "A10 high pure-pitch input self-excited lagged yaw at tick=$tick: previous=$previousDelta delta=$delta"
            }
            if (tick == 0) {
                val expected = budget * Math.sin(Math.toRadians(0.1)).toFloat()
                near(expected, delta, "A10 budgeted first lag feedback step", 0.00002f)
            }
            check(abs(result.angles.yaw - initialYaw) < 0.11f) { "A10 historical yaw disturbance accumulated" }
            near(90f, result.angles.pitch, "A10 high-input lag loop pitch stop")
            cameraPrevious = actual
            actual = result.angles
            previousDelta = delta
        }
        val settledYaw = actual.yaw
        for (pitchInput in listOf(0f, -179f, 0f)) repeat(10) {
            val camera = DirectAimMath.aimRotation(mount, cameraPrevious.yaw, cameraPrevious.pitch)
            val aim = DirectAimMath.aimRotation(mount, actual.yaw, actual.pitch)
            val result = DirectAimMath.applyInput(aim, mount, actual, 0f, pitchInput,
                camera.transform(Vector3d(0.0, 1.0, 0.0)), true, cfg.limits,
                camera.transform(Vector3d(1.0, 0.0, 0.0)), actual, maxCameraStep = budget)
            near(settledYaw, result.angles.yaw, "A10 lag loop release/reverse cannot restart yaw", 0.00002f)
            cameraPrevious = actual
            actual = result.angles
        }
        check(actual.pitch < 89f) { "A10 budgeted reverse could not leave pole" }
        // Independent oracle for the norm clamp: scale the SCREEN command before
        // projecting, rather than clipping yaw and pitch separately after mixing.
        val current = DirectAimMath.Angles(17f, 40f)
        val actualFrame = DirectAimMath.aimRotation(mount, current.yaw, current.pitch)
        val screen = Quaterniond(actualFrame).rotateZ(Math.toRadians(37.0))
        val up = screen.transform(Vector3d(0.0, 1.0, 0.0))
        val right = screen.transform(Vector3d(1.0, 0.0, 0.0))
        val command = Vector3d(right).mul(179.0).add(Vector3d(up).mul(179.0))
            .mul(budget / Math.hypot(179.0, 179.0))
        val aim = Quaterniond(actualFrame)
        val result = DirectAimMath.applyInput(aim, mount, current, -179f, 179f, up,
            true, cfg.limits, right, current, maxCameraStep = budget)
        near(current.yaw + command.dot(actualFrame.transform(Vector3d(0.0, 1.0, 0.0))).toFloat(),
            result.angles.yaw, "A10 budgeted mixed yaw projection", 0.0002f)
        near(current.pitch + command.dot(actualFrame.transform(Vector3d(1.0, 0.0, 0.0))).toFloat(),
            result.angles.pitch, "A10 budgeted mixed pitch projection", 0.0002f)
        near(budget, Math.hypot((result.angles.yaw - current.yaw).toDouble(),
            (result.angles.pitch - current.pitch).toDouble()).toFloat(), "A10 combined physical input budget", 0.0002f)
        println("A10 high-input one-frame camera feedback decayed: initialYaw=$initialYaw settledYaw=$settledYaw budget=$budget.")
    }

    fun run() {
        val hpj = config("hpj_11")
        val a10 = config("a_10a")
        near(-90f, hpj.limits.minPitch, "actual HPJ pole")
        near(90f, a10.limits.maxPitch, "actual A10 pole")
        check(hpj.stabilized && !a10.stabilized)
        val gainTicks = cameraJointInputGain(a10)
        cameraFrameBoundaryChecks(a10)
        cameraLagHighInputFeedback(a10)
        legacyCounterexample()
        continuousInverseKinematics()
        transportedVelocityAtPole()
        var totalTicks = gainTicks
        // A target farther than 90 degrees ahead of the actual motor needs its OWN branch
        // reference. Using actual joints here previously changed (120,-89) into (-60,-90).
        for (firstMouse in listOf(-120f, -20f)) {
            val leading = Sim(hpj, 0f, -89f)
            leading.tick(mouseYaw = firstMouse)
            near(-firstMouse, leading.lastTarget.yaw, "large initial near-pole mouse target")
            near(-89f, leading.lastTarget.pitch, "large yaw preserves target pitch")
            var sawLargeLead = leading.lastTarget.yaw - leading.yaw > 90f
            repeat(24) {
                val oldYaw = leading.yaw
                leading.tick(mouseYaw = -20f)
                check(leading.lastTarget.yaw >= oldYaw) { "Leading target reversed yaw: ${leading.lastTarget}" }
                near(-89f, leading.lastTarget.pitch, "leading yaw must not flip pitch branch")
                near(-89f, leading.pitch, "leading yaw must not pitch into stop")
                check(leading.yaw >= oldYaw) { "Mouse motor reversed while target leads >90 degrees" }
                if (leading.lastTarget.yaw - leading.yaw > 90f) sawLargeLead = true
            }
            check(sawLargeLead) { "Did not exercise a >90-degree target lead" }
            repeat(30) { leading.tick() }
            totalTicks += leading.ticks
        }
        for (cfg in listOf(hpj, a10)) {
            val sign = if (cfg === hpj) -1f else 1f
            val pole = sign * 90f
            val sim = Sim(cfg, 0f, pole - sign)
            // Strong stationary reproduction: continued vertical mouse pressure cannot create yaw.
            repeat(40) { sim.tick(mousePitch = sign * 3f); near(0f, sim.yaw, "${cfg.name} pitch-only yaw") }
            near(pole, sim.pitch, "${cfg.name} reaches physical stop")
            repeat(30) {
                sim.tick()
                near(0f, sim.yaw, "${cfg.name} release cannot half-turn")
                near(pole, sim.pitch, "${cfg.name} release cannot rebound")
                near(0f, sim.pitchVelocity, "${cfg.name} blocked pitch inertia")
            }
            repeat(8) { sim.tick(mousePitch = -sign * 2f) }
            check((sim.pitch - pole) * -sign > 1f) { "${cfg.name} reverse mouse cannot leave pole" }
            repeat(20) { sim.tick() }
            totalTicks += sim.ticks
            val stopped = Sim(cfg, 0f, pole)
            stopped.pitchVelocity = sign * 4f // Exact reported release state, even before stop cleanup.
            repeat(20) {
                stopped.tick()
                near(0f, stopped.yaw, "${cfg.name} seeded stop velocity cannot inject yaw")
                near(pole, stopped.pitch, "${cfg.name} seeded stop velocity cannot rebound")
            }
            totalTicks += stopped.ticks

            // At exactly vertical, yaw must retain its orientation frame for later pitch recovery.
            val turnAtPole = Sim(cfg, 0f, pole)
            repeat(30) { turnAtPole.tick(mouseYaw = 2f) }
            check(abs(turnAtPole.yaw) > 10f) { "${cfg.name} yaw at pole was discarded" }
            val poleYaw = turnAtPole.yaw
            repeat(12) { turnAtPole.tick(mousePitch = -sign * 1f) }
            check(abs(wrap(turnAtPole.yaw - poleYaw)) < 10f) { "${cfg.name} pitch after pole yaw flips half-turn" }
            check((turnAtPole.pitch - pole) * -sign > 1f)
            totalTicks += turnAtPole.ticks

            // Tiny horizontal mouse noise while pushing the pole must not turn into a 180-degree branch jump.
            val noisy = Sim(cfg, 0f, pole - sign * 0.1f)
            repeat(100) { tick -> noisy.tick(if (tick % 2 == 0) 1e-5f else -1e-5f, sign * 0.25f) }
            check(abs(noisy.yaw) < 1f) { "${cfg.name} tiny horizontal noise became yaw=${noisy.yaw}" }
            near(pole, noisy.pitch, "${cfg.name} noisy pole")
            repeat(30) { noisy.tick() }
            check(abs(noisy.yaw) < 1f)
            totalTicks += noisy.ticks

            // Actual upside-down / sideways mounts, not just a small sinusoidal roll.
            for (roll in listOf(-180.0, -90.0, 90.0, 180.0)) {
                val mount = Matrix4d().rotateY(0.3).rotateX(0.2).rotateZ(Math.toRadians(roll))
                val rolled = Sim(cfg, 17f, pole - sign * 3f, mount)
                repeat(40) {
                    rolled.tick(mousePitch = sign * 3f, mount = mount)
                    near(17f, rolled.yaw, "${cfg.name} roll=$roll pure-pitch heading")
                }
                near(pole, rolled.pitch, "${cfg.name} roll=$roll reaches pole")
                repeat(20) {
                    rolled.tick(mount = mount)
                    near(17f, rolled.yaw, "${cfg.name} roll=$roll release yaw")
                    near(pole, rolled.pitch, "${cfg.name} roll=$roll release no rebound")
                }
                repeat(8) { rolled.tick(mousePitch = -sign * 2f, mount = mount) }
                near(17f, rolled.yaw, "${cfg.name} roll=$roll reverse yaw")
                check((rolled.pitch - pole) * -sign > 1f) { "${cfg.name} roll=$roll cannot reverse off stop" }
                totalTicks += rolled.ticks
            }
            // Both configurations are exercised with static, turning and rolling attachment frames.
            for (moving in listOf(false, true)) {
                val dynamic = Sim(cfg, 12f, sign * 35f)
                var hitPole = false
                repeat(180) { tick ->
                    val mount = if (moving) Matrix4d().rotateY(tick * 0.004)
                        .rotateX(Math.sin(tick * 0.04) * 0.04).rotateZ(Math.sin(tick * 0.06) * 0.12) else Matrix4d()
                    when {
                        tick < 50 -> dynamic.tick(0.3f, sign * 2f, mount)
                        tick < 100 -> dynamic.tick(mount = mount)
                        tick < 140 -> dynamic.tick(-0.2f, -sign * 0.4f, mount)
                        else -> dynamic.tick(mount = mount)
                    }
                    if (abs(dynamic.pitch - pole) < 0.002f) hitPole = true
                }
                check(hitPole) { "${cfg.name} moving=$moving simulation did not reach physical pole" }
                totalTicks += dynamic.ticks
            }
            // Explicit quaternion mount-following vs world stabilization, without motor approximation.
            val previous = Matrix4d().rotateY(0.2).rotateZ(0.3)
            val current = Matrix4d().rotateY(-0.4).rotateX(0.2).rotateZ(-0.5)
            val aim = DirectAimMath.aimRotation(previous, 18f, sign * 70f)
            DirectAimMath.followMount(aim, previous, current)
            val local = DirectAimMath.localAngles(aim, current, 18f, sign * 70f)
            near(18f, local.yaw, "${cfg.name} non-stabilized mount follow yaw")
            near(sign * 70f, local.pitch, "${cfg.name} non-stabilized mount follow pitch")
        }
        // Continuous joints must survive several complete yaw periods through real mouse + motor calls.
        val revolutions = Sim(hpj, 0f, -20f)
        repeat(480) { revolutions.tick(mouseYaw = -3f) }
        check(revolutions.yaw > 1400f) { "Mouse yaw lost complete periods: ${revolutions.yaw}" }
        near(-20f, revolutions.pitch, "multiple yaw periods do not change pitch")
        repeat(30) { revolutions.tick() }
        check(revolutions.yaw > 1400f)
        totalTicks += revolutions.ticks
        // One axis at its mechanical stop must not erase the other motor's inertia.
        near(0f, DirectAimMath.stopAtLimits(-90f, -4f, -90f, 32.5f), "outward velocity removed")
        near(4f, DirectAimMath.stopAtLimits(-90f, 4f, -90f, 32.5f), "inward recovery preserved")
        val coast = DirectAimCoast(Matrix4d(), 0f, -90f, 2f, -4f)
        val first = coast.step(Matrix4d(), 0f, 0.2f, 0.2f, -90f)
        coast.accept(Matrix4d(), first.yaw, -90f)
        val next = coast.step(Matrix4d(), first.yaw, 0.2f, 0.2f, -90f)
        near(-90f, next.pitch, "coast blocked pitch stays at pole")
        check(next.yaw > first.yaw + 1f) { "pitch stop erased unblocked yaw inertia" }
        println("Direct aim pole simulation passed: actual HPJ/A10 configs, $totalTicks mouse/motor/coast ticks, " +
            "both poles, reverse recovery, pole yaw, tiny noise, rotating/rolling mounts and continuous multi-period IK.")
    }
}
