package com.atsuishio.superbwarfare.client.lighting

import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity
import com.atsuishio.superbwarfare.resource.vehicle.DefaultVehicleResource
import com.atsuishio.superbwarfare.resource.vehicle.VehicleLight.Trigger
import com.atsuishio.superbwarfare.script.VehicleScriptManager
import net.minecraft.util.Mth
import net.minecraft.world.phys.Vec3
import kotlin.math.sqrt

/** One instance per tracked vehicle. Script arguments contain only copies of primitive values. */
class VehicleLightController(val resource: DefaultVehicleResource) {
    private var previous: Vec3? = null
    private var yaw = 0f
    private var motion = 0
    private val strengths = FloatArray(resource.lights.size)

    fun strength(index: Int): Float = strengths[index]

    private fun isBraking(vehicle: VehicleEntity): Boolean {
        val brakeInput = if (vehicle.canGroundJump()) vehicle.downInputDown else vehicle.upInputDown
        if (brakeInput) return true

        // Ground drives brake before switching direction. Holding reverse alone isn't braking.
        val forward = vehicle.forwardInputDown
        val back = vehicle.backInputDown
        return forward != back && (motion > 0 && back || motion < 0 && forward) && vehicle.onGround()
    }

    fun tick(vehicle: VehicleEntity, antiFlash: Boolean) {
        val position = vehicle.position()
        val delta = previous?.let { position.subtract(it) }
            ?.takeIf { it.lengthSqr() <= 256.0 }
        val yawDelta = if (delta == null) 0f else Mth.wrapDegrees(vehicle.yRot - yaw)
        previous = position
        yaw = vehicle.yRot
        val forward = vehicle.getForwardDirection()
        val signedSpeed = if (delta == null) 0.0 else delta.x * forward.x + delta.z * forward.z
        motion = motionAt(motion, signedSpeed)
        val manual = vehicle.vehicleLightsOn
        val driver = vehicle.getActiveDriver() != null
        val left = driver && vehicle.leftInputDown
        val right = driver && vehicle.rightInputDown
        val time = vehicle.level().gameTime
        val lights = resource.lights
        val defaults = lights.associate { light ->
            light.id to when (light.trigger) {
                Trigger.MANUAL -> manual
                Trigger.REVERSE -> driver && motion < 0
                Trigger.BRAKE -> driver && isBraking(vehicle)
                Trigger.LEFT -> left && !right
                Trigger.RIGHT -> right && !left
                Trigger.ALWAYS -> true
                Trigger.SCRIPT -> false
            }
        }
        val script = resource.getScript()
        val overrides = if (script == null || !script.hasLightCallback()) emptyMap() else {
            val state = mapOf(
                "manualOn" to manual, "hasDriver" to driver,
                "forwardInput" to (driver && vehicle.forwardInputDown),
                "backInput" to (driver && vehicle.backInputDown),
                "leftInput" to left, "rightInput" to right,
                "turningLeft" to (left && !right), "turningRight" to (right && !left),
                "speed" to sqrt(delta?.horizontalDistanceSqr() ?: 0.0),
                "signedSpeed" to signedSpeed, "yawDelta" to yawDelta.toDouble(),
                "movingForward" to (motion > 0), "reversing" to (motion < 0),
                "gameTime" to time.toDouble()
            )
            VehicleScriptManager.invokeLights(script, resource.id, state, defaults)
        }
        lights.forEachIndexed { i, light ->
            val enabled = (overrides[light.id] ?: defaults.getValue(light.id)) && (!light.requireManual || manual)
            val target = if (enabled) light.intensity * (light.blink?.factor(time, antiFlash) ?: 1f) else 0f
            strengths[i] = if (antiFlash) {
                val step = light.intensity * 0.25f
                target.coerceIn(strengths[i] - step, strengths[i] + step)
            } else target
        }
    }

    companion object {
        @JvmStatic
        fun motionAt(previous: Int, speed: Double): Int = when {
            speed >= 0.03 -> 1
            speed <= -0.03 -> -1
            previous > 0 && speed > 0.01 -> 1
            previous < 0 && speed < -0.01 -> -1
            else -> 0
        }
    }
}
