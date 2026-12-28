package com.atsuishio.superbwarfare.event

import com.atsuishio.superbwarfare.compat.controllable.ControllableCompatHolder as Pad
import com.atsuishio.superbwarfare.config.client.ControlConfig
import com.atsuishio.superbwarfare.data.vehicle.subdata.EngineType
import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity
import com.atsuishio.superbwarfare.init.ModKeyMappings as Keys
import com.atsuishio.superbwarfare.network.message.send.AircraftAxes
import com.atsuishio.superbwarfare.network.message.send.VehicleMovementMessage
import com.atsuishio.superbwarfare.physics.VehiclePhysics
import com.atsuishio.superbwarfare.tools.localPlayer
import com.atsuishio.superbwarfare.tools.mc
import com.atsuishio.superbwarfare.tools.notInGame
import net.minecraft.client.CameraType
import net.minecraft.client.KeyMapping
import net.minecraft.world.entity.player.Player

/** The standard layout commands body axes even when the external camera keeps the horizon level. */
internal object ManualAircraftControls {
    internal fun useFlightAxes(standardLayout: Boolean, padEnabled: Boolean, padInUse: Boolean): Boolean =
        standardLayout || (padEnabled && padInUse)

    private fun pilotVehicle(player: Player?): VehicleEntity? {
        val vehicle = player?.vehicle as? VehicleEntity ?: return null
        if (vehicle.firstPassenger !== player || !vehicle.isAerialVehicle) return null
        if (vehicle.computed().engineType == EngineType.DRONE) return null
        return vehicle.takeIf { VehiclePhysics.managesAirRender(it) }
    }

    @JvmStatic
    fun controllerActive(player: Player?): Boolean =
        pilotVehicle(player) != null && ControlConfig.CONTROLLABLE_COMPAT.get() && Pad.isControllerInUse()

    @JvmStatic
    fun active(player: Player?): Boolean {
        if (pilotVehicle(player) == null) return false
        val enabled = ControlConfig.CONTROLLABLE_COMPAT.get()
        return useFlightAxes(ControlConfig.STANDARD_AIRCRAFT_CONTROLS.get(), enabled, enabled && Pad.isControllerInUse())
    }

    /** TOM-6 in the cockpit steers toward the player's look direction. */
    @JvmStatic
    fun followsLook(vehicle: VehicleEntity) = vehicle.computed().engineType == EngineType.TOM6 && mc.options.cameraType.isFirstPerson

    @JvmStatic
    fun toggleCamera() {
        mc.options.cameraType = if (mc.options.cameraType.isFirstPerson) CameraType.THIRD_PERSON_BACK else CameraType.FIRST_PERSON
    }

    @JvmStatic
    fun seatModifier(player: Player): KeyMapping = if (active(player)) Keys.FLIGHT_CHANGE_SEAT else Keys.CHANGE_SEAT

    fun decoyKey(): KeyMapping = if (active(localPlayer)) Keys.FLIGHT_DECOY else Keys.RELEASE_DECOY

    private val attitudeKeys by lazy {
        listOf(Keys.FLIGHT_ROLL_LEFT, Keys.FLIGHT_ROLL_RIGHT, Keys.FLIGHT_PITCH_UP,
            Keys.FLIGHT_PITCH_DOWN, Keys.FLIGHT_FREELOOK, Keys.FLIGHT_CAMERA)
    }

    fun handlesKey(key: Int, scanCode: Int) = attitudeKeys.any { it.matches(key, scanCode) }

    private var mouseVehicle: VehicleEntity? = null

    fun releaseControls() {
        mouseVehicle = null
        while (Keys.FLIGHT_CAMERA.consumeClick()) { /* discard clicks from outside the pilot seat */ }
    }

    private fun keyAxis(negative: KeyMapping, positive: KeyMapping): Double =
        positive.isDown.compareTo(negative.isDown).toDouble()

    data class Sample(val keys: Short, val axes: AircraftAxes)

    fun sample(vehicle: VehicleEntity, player: Player): Sample {
        val pad = ControlConfig.CONTROLLABLE_COMPAT.get() && Pad.isControllerInUse()
        while (Keys.FLIGHT_CAMERA.consumeClick()) {
            if (!notInGame) toggleCamera()
        }
        val cameraOnly = ClientEventHandler.isFreeCam(player) || ClientEventHandler.isNacelleCam(player)
        val followLook = followsLook(vehicle)
        val useMouse = !followLook && !pad && !cameraOnly && !notInGame && !vehicle.loiterControlsFlight
        val continuousMouse = useMouse && mouseVehicle === vehicle
        mouseVehicle = vehicle.takeIf { useMouse }
        if (notInGame) return Sample(0, AircraftAxes(0, 0, 0, followLook))

        val engineType = vehicle.computed().engineType
        val heli = engineType == EngineType.HELICOPTER || engineType == EngineType.FPV_DRONE
        val invert = ControlConfig.INVERT_AIRCRAFT_CONTROL.get()
        // ClientMouseHandler already applied per-model sensitivity, zoom and mouse pitch inversion.
        val mouseGain = ClientMouseHandler.manualMouseGain(heli) * AircraftAxes.pitchScale(heli)
        val roll = keyAxis(Keys.FLIGHT_ROLL_LEFT, Keys.FLIGHT_ROLL_RIGHT) +
            (if (continuousMouse) ClientMouseHandler.speedX * mouseGain else 0.0)
        val pitch = keyAxis(Keys.FLIGHT_PITCH_UP, Keys.FLIGHT_PITCH_DOWN) * (if (invert) -1 else 1) +
            (if (continuousMouse) ClientMouseHandler.speedY * mouseGain else 0.0)
        val yaw = keyAxis(Keys.MOVE_LEFT, Keys.MOVE_RIGHT)
        val throttle = keyAxis(Keys.MOVE_BACKWARD, Keys.MOVE_FORWARD)
        val boost = !heli && (Keys.FLIGHT_BOOST.isDown || (pad && Pad.vehicleBoostDown()))
        var buttons = 0
        if (boost) buttons = buttons or 256
        if (Keys.MOVE_SPACE.isDown || (pad && Pad.vehicleSpaceDown())) buttons = buttons or VehicleMovementMessage.ACTION_KEY
        if (Keys.FLIGHT_BRAKE.isDown || (pad && Pad.flightBrakeDown())) buttons = buttons or 32
        if (Keys.FLIGHT_DECOY.isDown || (pad && Pad.flightDecoyDown())) buttons = buttons or 64
        if (ClientEventHandler.holdFireVehicle) buttons = buttons or 128
        return mix(buttons, roll, pitch, yaw, throttle,
            if (pad) Pad.leftStickX() else 0f, if (pad) Pad.leftStickY() else 0f,
            if (pad) Pad.rightStickX() else 0f, if (pad) Pad.rightStickY() else 0f,
            invert, cameraOnly, followLook)
    }

    /** SDL Y increases toward the player. The physical pitch demand increases nose-down. */
    internal fun mix(buttons: Int, roll: Double, pitch: Double, yaw: Double, throttle: Double,
                     leftX: Float, leftY: Float, rightX: Float, rightY: Float,
                     invertPitch: Boolean, cameraOnly: Boolean, followLook: Boolean = false): Sample {
        fun stick(raw: Float) = Pad.shapeFlightAxis(raw, Pad.FLIGHT_AXIS_DEADZONE)
        val forward = throttle - stick(leftY)
        val boost = buttons and 256 != 0 && forward >= 0
        val power = AircraftAxes.encode(if (boost) 1.0 else forward)
        val rightStickLooks = cameraOnly || followLook
        val axes = AircraftAxes(
            AircraftAxes.encode(pitch + if (rightStickLooks) 0.0 else stick(rightY) * (if (invertPitch) 1 else -1)),
            AircraftAxes.encode(yaw + stick(leftX)), power, followLook,
        )
        val rollBits = VehicleMovementMessage.analogRollBits(roll + if (rightStickLooks) 0.0 else stick(rightX))
        val powerBits = when {
            power > 0 -> 4
            power < 0 -> 8
            else -> 0
        }
        val activeButtons = if (boost) buttons else buttons and 256.inv()
        return Sample((activeButtons or powerBits or rollBits).toShort(), axes)
    }
}
