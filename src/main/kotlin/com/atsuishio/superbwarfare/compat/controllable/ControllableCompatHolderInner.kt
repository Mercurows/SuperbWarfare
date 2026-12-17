package com.atsuishio.superbwarfare.compat.controllable

import com.atsuishio.superbwarfare.config.client.ControlConfig
import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity
import com.atsuishio.superbwarfare.event.ClientEventHandler
import com.atsuishio.superbwarfare.event.ClientMouseHandler
import com.atsuishio.superbwarfare.event.ManualAircraftControls
import com.mrcrayfish.controllable.Config
import com.mrcrayfish.controllable.Controllable
import com.mrcrayfish.controllable.client.binding.BindingContext
import com.mrcrayfish.controllable.client.binding.BindingRegistry
import com.mrcrayfish.controllable.client.binding.ButtonBinding
import com.mrcrayfish.controllable.client.binding.IBindingContext
import com.mrcrayfish.controllable.client.input.Buttons
import com.mrcrayfish.controllable.client.input.Controller
import com.mrcrayfish.controllable.event.ControllerEvents
import net.minecraft.client.Minecraft

object ControllableCompatHolderInner {
    private val inVehicle = object : IBindingContext {
        override fun isActive(): Boolean {
            val mc = Minecraft.getInstance()
            return mc.screen == null && mc.player?.vehicle is VehicleEntity
        }

        override fun conflicts(other: IBindingContext) = other === this
    }

    private fun binding(button: Int, action: String, context: IBindingContext = inVehicle) =
        ButtonBinding(button, "key.superbwarfare.$action", "key.categories.superbwarfare", context)

    private val bulletTerrain = binding(-1, "toggle_bullet_terrain", BindingContext.IN_GAME)
    private val vehicleSpace = binding(Buttons.A, "move_space")
    private val vehicleBrake = binding(Buttons.RIGHT_THUMB_STICK, "move_shift")
    private val vehicleBoost = binding(Buttons.LEFT_THUMB_STICK, "move_ctrl")
    private val vehicleDismount = binding(Buttons.B, "dismount")
    private val vehicleDecoy = binding(Buttons.X, "release_decoy")
    private val vehicleFreeCamera = binding(Buttons.DPAD_LEFT, "free_camera")
    private val vehiclePrevWeapon = binding(Buttons.LEFT_BUMPER, "vehicle_prev_weapon")
    private val vehicleNextWeapon = binding(Buttons.RIGHT_BUMPER, "vehicle_next_weapon")
    private val vehicleThermal = binding(-1, "active_thermal_imaging")
    private val flightCamera = binding(Buttons.RIGHT_THUMB_STICK, "flight_camera")
    private val flightFreelook = binding(Buttons.DPAD_DOWN, "flight_freelook")
    private val flightDecoy = binding(Buttons.DPAD_LEFT, "flight_decoy")
    private val flightBrake = binding(-1, "flight_brake")

    private fun manualFlight(): Boolean {
        val mc = Minecraft.getInstance()
        return mc.screen == null && mc.overlay == null && mc.isWindowActive &&
                ManualAircraftControls.controllerActive(mc.player)
    }

    fun registerClientBindings() {
        val registry = BindingRegistry.getInstance()
        registry.register(bulletTerrain)
        registry.register(vehicleSpace)
        registry.register(vehicleBrake)
        registry.register(vehicleBoost)
        registry.register(vehicleDismount)
        registry.register(vehicleDecoy)
        registry.register(vehicleFreeCamera)
        registry.register(vehiclePrevWeapon)
        registry.register(vehicleNextWeapon)
        registry.register(vehicleThermal)
        registry.register(flightCamera)
        registry.register(flightFreelook)
        registry.register(flightDecoy)
        registry.register(flightBrake)

        // 放行松开事件，避免上车前按住的按键一直处于按下状态。
        ControllerEvents.INPUT.register { _, mapped, _, pressed ->
            if (!pressed || !manualFlight()) return@register false
            val button = mapped.get()
            if (button < 0) return@register false
            when (button) {
                flightCamera.button -> {
                    ManualAircraftControls.toggleCamera()
                    true
                }

                flightFreelook.button, flightBrake.button, flightDecoy.button,
                vehicleBoost.button, vehicleSpace.button -> true

                else -> false
            }
        }
        ControllerEvents.UPDATE_CAMERA.register { yawSpeed, pitchSpeed ->
            if (!ControlConfig.CONTROLLABLE_COMPAT.get()) return@register false
            val mc = Minecraft.getInstance()
            if (mc.screen != null || mc.overlay != null || !mc.isWindowActive) return@register false
            val pilot = mc.player ?: return@register false
            val vehicle = pilot.vehicle as? VehicleEntity ?: return@register false

            val options = Config.CLIENT.client.options
            val delta = ControllableCompatHolder.computeControllerLookDelta(
                stickX = rightStickX(),
                stickY = rightStickY(),
                yawSpeed = yawSpeed.get(),
                pitchSpeed = pitchSpeed.get(),
                invertYaw = options.invertRotation.get(),
                invertPitch = options.invertLook.get(),
            )

            // 1. 任意载具自由视角（含第一人称/第三人称、地面与空中）：右摇杆直接驱动 freeCameraYaw/Pitch
            if (ClientEventHandler.isFreeCam(pilot)) {
                ClientMouseHandler.recordControllerFreeLook(delta[0], delta[1])
                return@register true
            }

            // 2. 第一人称 / 开镜 / 第三人称骨骼相机 / 无人机云台 / 吊舱炮塔直控：
            // 相机锁在炮塔骨骼上，右摇杆必须转入炮塔直控通道，同时阻止后台乱改 player.yRot/xRot。
            if (ClientMouseHandler.isDirectTurretControlActive(pilot)) {
                ClientMouseHandler.recordControllerDirectLook(delta[0], delta[1])
                return@register true
            }

            // 3. 空中载具手动飞行布局（非第一人称视线跟随 TOM-6）：右摇杆用于机身滚转与俯仰
            if (manualFlight()) {
                return@register !ManualAircraftControls.followsLook(vehicle)
            }

            false
        }
    }

    private fun controller(): Controller? = Controllable.getController()?.takeIf { it.isOpen }

    fun isControllerInUse() = controller() != null && Controllable.getInput()?.isControllerInUse == true

    fun leftStickX() = controller()?.getLThumbStickXValue() ?: 0f

    fun leftStickY() = controller()?.getLThumbStickYValue() ?: 0f

    fun rightStickX() = controller()?.getRThumbStickXValue() ?: 0f

    fun rightStickY() = controller()?.getRThumbStickYValue() ?: 0f

    fun rightTrigger() = controller()?.getRTriggerValue() ?: 0f

    fun leftTrigger() = controller()?.getLTriggerValue() ?: 0f

    private fun flightButtonDown(binding: ButtonBinding): Boolean {
        val pad = controller() ?: return false
        val button = binding.button
        return button >= 0 && pad.isButtonPressed(button)
    }

    fun bulletTerrainDown() = bulletTerrain.isButtonDown

    fun vehicleSpaceDown() = if (manualFlight()) flightButtonDown(vehicleSpace) else vehicleSpace.isButtonDown

    fun vehicleBrakeDown() = vehicleBrake.isButtonDown

    fun vehicleBoostDown() = if (manualFlight()) flightButtonDown(vehicleBoost) else vehicleBoost.isButtonDown

    fun vehicleDismountDown() = vehicleDismount.isButtonDown

    fun vehicleDecoyDown() = vehicleDecoy.isButtonDown

    fun vehicleFreeCameraDown() = vehicleFreeCamera.isButtonDown

    fun vehiclePrevWeaponDown() = vehiclePrevWeapon.isButtonDown

    fun vehicleNextWeaponDown() = vehicleNextWeapon.isButtonDown

    fun vehicleThermalDown() = vehicleThermal.isButtonDown

    fun flightFreelookDown() = flightButtonDown(flightFreelook)

    fun flightDecoyDown() = flightButtonDown(flightDecoy)

    fun flightBrakeDown() = flightButtonDown(flightBrake)
}
