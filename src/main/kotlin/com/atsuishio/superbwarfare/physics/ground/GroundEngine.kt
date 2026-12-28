package com.atsuishio.superbwarfare.physics.ground

import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity
import com.atsuishio.superbwarfare.init.ModSounds
import com.atsuishio.superbwarfare.physics.VehiclePhysics
import com.atsuishio.superbwarfare.physics.VehiclePhysicsUnits
import com.atsuishio.superbwarfare.physics.wheeled.WheelChairControl
import com.atsuishio.superbwarfare.sound.SoundHandle
import com.atsuishio.superbwarfare.sound.SpatialSound
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import net.minecraft.resources.ResourceLocation
import net.minecraft.server.level.ServerPlayer
import net.minecraft.sounds.SoundEvent
import net.minecraft.sounds.SoundEvents
import net.minecraft.sounds.SoundSource
import kotlin.math.max
import kotlin.math.sqrt

/** Server-only, one instance per driven chassis. SpatialSound owns listener sync and Doppler. */
internal class GroundEngine(private val marine: Boolean = false) {
    var running = false
        private set
    private val meter = GroundEnergyMeter()
    private val startup = EngineStartupClock()
    private var audio: GroundEngineAudio? = null
    private var pushKeys: ChairPushKeys? = null

    fun tick(vehicle: VehicleEntity, drive: GroundDriveOutput?, chair: WheelChairControl?) {
        val storage = vehicle.hasEnergyStorage()
        if (!operable(vehicle) || drive?.flooded == true) return stop()
        val data = vehicle.computed()
        val info = data.engineInfo
        if (chair != null) tickWheelChair(vehicle, info, storage, chair)
        tickMotor(vehicle, drive?.engineLoad ?: 0.0, drive?.engineRev ?: 0.0)
    }

    fun tickMotor(vehicle: VehicleEntity, demand: Double, rpm: Double) {
        if (!operable(vehicle)) return stop()
        val data = vehicle.computed()
        val info = data.engineInfo
        val storage = vehicle.hasEnergyStorage()
        if (storage && vehicle.energy <= 0) return stopMotor()
        val coldStart = !running && !startup.active
        val startTicks = if (marine) info.number("EngineStartTicks", 0.0).toInt()
            else (info.number("EngineStartTicks", 38.0) - 10).toInt().coerceAtLeast(0)
        val load = if (running) demand else 0.0
        val rev = if (running) rpm else 0.0
        if (storage) {
            val full = info.number("EnergyCostRate", if (marine) 0.0 else 64.0)
            val idle = info.number("IdleEnergyCostRate", full * 0.08).coerceAtMost(full)
            val ignition = if (coldStart) info.number("EngineStartEnergy", full * 2.0) else 0.0
            // A trickle charger must be able to accumulate enough energy to restart.
            if (coldStart && vehicle.energy <= ignition + idle) return
            val cost = meter.charge(full, idle, ignition, load, rev)
            if (cost > 0) vehicle.consumeEnergy(cost)
            if (vehicle.energy <= 0) return stopMotor()
        }
        if (coldStart) {
            startup.begin(startTicks)
            audio?.cancel()
            audio = null
            val sound = data.engineSound
            val volume = info.number("EngineSoundVolume", 1.0).toFloat()
            if (sound.location != SoundEvents.EMPTY.location && volume > 0f) {
                audio = GroundEngineAudio(vehicle, info, sound, volume, startTicks, marine)
            }
        }
        // 启动计时结束前 running 保持 false，地面模块因此不会向驱动控制器给油门。
        if (startup.tick()) running = true
        audio?.update(load.toFloat(), rev.toFloat())
    }

    // Only the server tick applies impulses. Input packet refreshes must not repeat them.
    private fun tickWheelChair(vehicle: VehicleEntity, info: JsonObject, storage: Boolean, chair: WheelChairControl) {
        val driver = vehicle.getActiveDriver() as? ServerPlayer ?: return
        // Observe releases even under power. Running out of energy isn't a new key press.
        val keys = pushKeys ?: ChairPushKeys().also { pushKeys = it }
        val stroke = keys.sample(driver.id, vehicle.forwardInputDown, vehicle.backInputDown)
        if (storage && vehicle.energy <= 0) {
            if (stroke == 0 || !vehicle.onGround()) return
            val direction = vehicle.getViewVector(1f).multiply(1.0, 0.0, 1.0).normalize()
            val speed = stroke * 2.2
            VehiclePhysics.impulse(vehicle, direction.scale(speed * VehiclePhysicsUnits.massKg(vehicle.mass)))
            driver.level().playSound(null, driver.onPos, SoundEvents.BOAT_PADDLE_LAND, SoundSource.PLAYERS, 1f, 1f)
            driver.causeFoodExhaustion(0.03f)
            return
        }
        if (!vehicle.upInputDown || vehicle.jumpCoolDown > 0 || !vehicle.canGroundJump()) return
        val cost = info.number("JumpEnergyCost", 400.0).toInt()
        if (storage && vehicle.energy < cost) return
        val jump = vehicle.jumpLaunch(driver.yHeadRot.toDouble())
        if (!chair.requestJump(jump)) return
        if (storage) vehicle.consumeEnergy(cost)
        vehicle.jumpCoolDown = info.jumpCooldownTicks()
        driver.level().playSound(null, driver.onPos, ModSounds.WHEEL_CHAIR_JUMP.get(), SoundSource.PLAYERS, 1f, 1f)
    }

    fun stop() {
        pushKeys = null
        stopMotor()
    }

    private fun stopMotor() {
        if (!running && !startup.active) return
        running = false
        startup.cancel()
        audio?.shutdown()
    }

    private fun operable(vehicle: VehicleEntity) =
        !vehicle.isWreck && vehicle.health > 0f && !vehicle.mainEngineDamaged
}

internal class ChairPushKeys {
    private var driverId = -1
    private var forwardHeld = false
    private var backHeld = false

    fun sample(driver: Int, forward: Boolean, back: Boolean): Int {
        val stroke = when {
            forward == back -> 0
            forward && (driver != driverId || !forwardHeld) -> 1
            back && (driver != driverId || !backHeld) -> -1
            else -> 0
        }
        driverId = driver
        forwardHeld = forward
        backHeld = back
        return stroke
    }
}

/** FE per game tick. Carry fractional costs across stops instead of rounding each tick. */
internal class GroundEnergyMeter {
    private var fraction = 0.0

    fun charge(full: Double, idle: Double, ignition: Double, load: Double, rev: Double): Int {
        // Stalled climbs and pivot turns still consume energy at low speed.
        val total = fraction + ignition + idle + (full - idle) * load * (0.6 + 0.4 * rev)
        val whole = total.toInt()
        fraction = total % 1.0
        return whole
    }
}

internal fun JsonObject.canJump() = (get("CanJump") as? JsonPrimitive)?.booleanOrNull == true

internal fun JsonObject.jumpCooldownTicks() = number("JumpCoolDown", 3.0).toInt()

internal fun VehicleEntity.jumpLaunch(yaw: Double): net.minecraft.world.phys.Vec3 {
    val data = computed()
    val info = data.engineInfo
    return WheelChairControl.launch(info.jumpSpeed(data.physics.gravity), info.number("JumpHorizontalSpeed", 0.0),
        yaw, forwardInputDown.compareTo(backInputDown), leftInputDown.compareTo(rightInputDown))
}

internal fun JsonObject.jumpSpeed(gravity: Double): Double {
    val g = gravity.takeIf { it.isFinite() && it > .1 } ?: 9.81
    val legacy = number("JumpForce", .6) * VehiclePhysicsUnits.TICKS_PER_SECOND
    return sqrt(2.0 * g * number("JumpHeight", legacy * legacy / (2.0 * g)))
}

private fun JsonObject.number(key: String, default: Double) =
    (get(key) as? JsonPrimitive)?.doubleOrNull?.takeIf { it.isFinite() && it >= 0.0 }?.coerceAtMost(Int.MAX_VALUE.toDouble()) ?: default

/** Transitions are one-shots. Only the two continuous layers are mixed while driving. */
private class GroundEngineAudio(
    private val vehicle: VehicleEntity, info: JsonObject, private val loadSound: SoundEvent, private val gain: Float,
    private val startTicks: Int, private val marine: Boolean,
) {
    private fun JsonObject.clip(key: String, suffix: String): SoundEvent {
        val id = (get(key) as? JsonPrimitive)?.content?.let { ResourceLocation.tryParse(it) }
        if (marine && id == null) return SoundEvents.EMPTY
        return SoundEvent.createVariableRangeEvent(id ?: ResourceLocation.fromNamespaceAndPath("superbwarfare", "yx_100_engine_$suffix"))
    }

    private val start = GroundSound.START.resolve(info)
    private val stop = GroundSound.STOP.resolve(info)
    private val idleMix = GroundSound.IDLE.resolve(info)
    private val driveMix = GroundSound.RUN.resolve(info)

    private fun source(sound: SoundEvent, mix: GroundSound.Settings) = SpatialSound.follow(vehicle, sound)
        .source(vehicle.soundSource).range(mix.range).fade(1, 4)

    private fun oneShot(sound: SoundEvent, mix: GroundSound.Settings) =
        if (mix.volume == 0f || sound == SoundEvents.EMPTY) null else source(sound, mix).volume(gain * mix.volume).play()

    private val idleSound = info.clip("EngineIdleSound", "idle")
    private val stopSound = info.clip("EngineStopSound", "stop")
    private var transition = oneShot(info.clip("EngineStartSound", "start"), start)
    private var idle: SoundHandle? = null
    private var drive: SoundHandle? = null
    private var age = 0
    private var runningGain = 0f
    private var blend = 0f
    private var speed = 0f

    fun update(load: Float, rev: Float) {
        // Overlap the last 0.4 s of cranking, but respond immediately to an early pull-away.
        age++
        val target = max(load, rev * 0.55f)
        blend += (target - blend) * if (target > blend) 0.32f else 0.16f
        speed += (rev - speed) * 0.35f
        runningGain = max(runningGain, max(((age - startTicks + 8) / 8f).coerceIn(0f, 1f), blend))
        if (runningGain <= 0f) return
        if (age <= startTicks) transition?.volume(gain * start.volume * (1f - runningGain))
        idle = layer(idle, idleSound, idleMix, runningGain * sqrt(1f - blend), 1f + 0.08f * speed)
        drive = layer(drive, loadSound, driveMix, runningGain * sqrt(blend), 0.79f + 0.40f * speed + 0.12f * blend)
    }

    private fun layer(handle: SoundHandle?, sound: SoundEvent, mix: GroundSound.Settings, level: Float, pitch: Float): SoundHandle? {
        if (sound == SoundEvents.EMPTY || mix.volume == 0f || level < 0.01f) {
            handle?.stop()
            return null
        }
        val volume = gain * mix.volume * level
        if (handle == null) return source(sound, mix).volume(volume).pitch(pitch).loop().play()
        handle.mix(volume, pitch)
        return handle
    }

    fun cancel() {
        transition?.stop()
        idle?.stop()
        drive?.stop()
    }

    fun shutdown() {
        cancel()
        if (!vehicle.isRemoved) transition = oneShot(stopSound, stop)
    }
}
