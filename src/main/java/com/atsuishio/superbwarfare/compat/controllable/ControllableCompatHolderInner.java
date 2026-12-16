package com.atsuishio.superbwarfare.compat.controllable;

import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity;
import com.atsuishio.superbwarfare.config.client.ControlConfig;
import com.atsuishio.superbwarfare.event.ManualAircraftControls;
import com.mrcrayfish.controllable.Controllable;
import com.mrcrayfish.controllable.event.ControllerEvents;
import com.mrcrayfish.controllable.client.ControllerInput;
import com.mrcrayfish.controllable.client.binding.BindingContext;
import com.mrcrayfish.controllable.client.binding.BindingRegistry;
import com.mrcrayfish.controllable.client.binding.ButtonBinding;
import com.mrcrayfish.controllable.client.binding.IBindingContext;
import com.mrcrayfish.controllable.client.input.Buttons;
import com.mrcrayfish.controllable.client.input.Controller;
import net.minecraft.client.Minecraft;

/**
 * 真正接触 Controllable 类型的实现。
 *
 * <p>只有 {@link ControllableCompatHolder} 确认该 mod 已加载后才会加载本类，
 * 因此这里可以安全地直接引用它的类型。
 */
public final class ControllableCompatHolderInner {

    private static final String CATEGORY = "key.categories.superbwarfare";

    /**
     * 载具专属上下文：仅在游戏内且玩家乘坐 {@link VehicleEntity} 时生效，
     * 不与 Controllable 原生 {@link BindingContext#IN_GAME} 步战按键产生冲突标记。
     */
    private static final IBindingContext IN_VEHICLE = new IBindingContext() {
        @Override
        public boolean isActive() {
            Minecraft mc = Minecraft.getInstance();
            return mc.screen == null && mc.player != null && mc.player.getVehicle() instanceof VehicleEntity;
        }

        @Override
        public boolean conflicts(IBindingContext other) {
            return other == this;
        }
    };

    /**
     * Unbound until the player assigns a controller button. {@code -1} is
     * Controllable's empty button, so the row is visible and does not steal
     * an existing gamepad button.
     */
    private static final ButtonBinding BULLET_TERRAIN = new ButtonBinding(
            -1,
            "key.superbwarfare.toggle_bullet_terrain",
            CATEGORY,
            BindingContext.IN_GAME
    );

    private static final ButtonBinding VEHICLE_SPACE = new ButtonBinding(
            Buttons.A,
            "key.superbwarfare.move_space",
            CATEGORY,
            IN_VEHICLE
    );

    private static final ButtonBinding VEHICLE_BRAKE = new ButtonBinding(
            Buttons.RIGHT_THUMB_STICK,
            "key.superbwarfare.move_shift",
            CATEGORY,
            IN_VEHICLE
    );

    private static final ButtonBinding VEHICLE_BOOST = new ButtonBinding(
            Buttons.LEFT_THUMB_STICK,
            "key.superbwarfare.move_ctrl",
            CATEGORY,
            IN_VEHICLE
    );

    private static final ButtonBinding VEHICLE_DISMOUNT = new ButtonBinding(
            Buttons.B,
            "key.superbwarfare.dismount",
            CATEGORY,
            IN_VEHICLE
    );

    private static final ButtonBinding VEHICLE_DECOY = new ButtonBinding(
            Buttons.X,
            "key.superbwarfare.release_decoy",
            CATEGORY,
            IN_VEHICLE
    );

    private static final ButtonBinding VEHICLE_FREE_CAMERA = new ButtonBinding(
            Buttons.DPAD_LEFT,
            "key.superbwarfare.free_camera",
            CATEGORY,
            IN_VEHICLE
    );

    private static final ButtonBinding VEHICLE_PREV_WEAPON = new ButtonBinding(
            Buttons.LEFT_BUMPER,
            "key.superbwarfare.vehicle_prev_weapon",
            CATEGORY,
            IN_VEHICLE
    );

    private static final ButtonBinding VEHICLE_NEXT_WEAPON = new ButtonBinding(
            Buttons.RIGHT_BUMPER,
            "key.superbwarfare.vehicle_next_weapon",
            CATEGORY,
            IN_VEHICLE
    );

    private static final ButtonBinding VEHICLE_THERMAL = new ButtonBinding(
            -1,
            "key.superbwarfare.active_thermal_imaging",
            CATEGORY,
            IN_VEHICLE
    );

    private static final ButtonBinding FLIGHT_CAMERA = flightBinding(Buttons.RIGHT_THUMB_STICK, "camera");
    private static final ButtonBinding FLIGHT_FREELOOK = flightBinding(Buttons.DPAD_DOWN, "freelook");
    private static final ButtonBinding FLIGHT_DECOY = flightBinding(Buttons.DPAD_LEFT, "decoy");
    private static final ButtonBinding FLIGHT_BRAKE = flightBinding(-1, "brake");

    private static ButtonBinding flightBinding(int button, String action) {
        return new ButtonBinding(button, "key.superbwarfare.flight_" + action, CATEGORY, IN_VEHICLE);
    }

    private static boolean manualFlight() {
        Minecraft mc = Minecraft.getInstance();
        return mc.screen == null && mc.getOverlay() == null && mc.isWindowActive() &&
                ManualAircraftControls.controllerActive(mc.player);
    }

    private static boolean flightButtonDown(ButtonBinding binding) {
        Controller pad = controller();
        int button = binding.getButton();
        return pad != null && button >= 0 && pad.isButtonPressed(button);
    }

    public static boolean flightFreelookDown() {
        return flightButtonDown(FLIGHT_FREELOOK);
    }

    public static boolean flightBrakeDown() {
        return flightButtonDown(FLIGHT_BRAKE);
    }

    public static boolean flightDecoyDown() {
        return flightButtonDown(FLIGHT_DECOY);
    }

    private ControllableCompatHolderInner() {
    }

    public static void registerClientBindings() {
        BindingRegistry registry = BindingRegistry.getInstance();
        registry.register(BULLET_TERRAIN);
        registry.register(VEHICLE_SPACE);
        registry.register(VEHICLE_BRAKE);
        registry.register(VEHICLE_BOOST);
        registry.register(VEHICLE_DISMOUNT);
        registry.register(VEHICLE_DECOY);
        registry.register(VEHICLE_FREE_CAMERA);
        registry.register(VEHICLE_PREV_WEAPON);
        registry.register(VEHICLE_NEXT_WEAPON);
        registry.register(VEHICLE_THERMAL);
        registry.register(FLIGHT_CAMERA);
        registry.register(FLIGHT_FREELOOK);
        registry.register(FLIGHT_DECOY);
        registry.register(FLIGHT_BRAKE);

        // Consume pilot button presses before Controllable dispatches sneak, drop, jump or perspective.
        // Releases still reach its registry so entering the seat with a button held cannot stick a key.
        ControllerEvents.INPUT.register((pad, mapped, original, pressed) -> {
            if (!pressed || !manualFlight()) return false;
            int button = mapped.get();
            if (button < 0) return false;
            if (button == FLIGHT_CAMERA.getButton()) {
                ManualAircraftControls.toggleCamera();
                return true;
            }
            return (button == FLIGHT_FREELOOK.getButton()
                    || button == FLIGHT_BRAKE.getButton() || button == FLIGHT_DECOY.getButton()
                    || button == VEHICLE_BOOST.getButton() || button == VEHICLE_SPACE.getButton());
        });
        ControllerEvents.UPDATE_CAMERA.register((x, y) -> {
            if (!manualFlight()) return false;
            var pilot = Minecraft.getInstance().player;
            var aircraft = (VehicleEntity) pilot.getVehicle();
            return !ManualAircraftControls.followsLook(aircraft) ||
                    com.atsuishio.superbwarfare.event.ClientEventHandler.isFreeCam(pilot);
        });
    }

    public static boolean bulletTerrainDown() {
        return BULLET_TERRAIN.isButtonDown();
    }

    public static boolean vehicleSpaceDown() {
        return manualFlight() ? flightButtonDown(VEHICLE_SPACE) : VEHICLE_SPACE.isButtonDown();
    }

    public static boolean vehicleBrakeDown() {
        return VEHICLE_BRAKE.isButtonDown();
    }

    public static boolean vehicleBoostDown() {
        return manualFlight() ? flightButtonDown(VEHICLE_BOOST) : VEHICLE_BOOST.isButtonDown();
    }

    public static boolean vehicleDismountDown() {
        return VEHICLE_DISMOUNT.isButtonDown();
    }

    public static boolean vehicleDecoyDown() {
        return VEHICLE_DECOY.isButtonDown();
    }

    public static boolean vehicleFreeCameraDown() {
        return VEHICLE_FREE_CAMERA.isButtonDown();
    }

    public static boolean vehiclePrevWeaponDown() {
        return VEHICLE_PREV_WEAPON.isButtonDown();
    }

    public static boolean vehicleNextWeaponDown() {
        return VEHICLE_NEXT_WEAPON.isButtonDown();
    }

    public static boolean vehicleThermalDown() {
        return VEHICLE_THERMAL.isButtonDown();
    }

    private static Controller controller() {
        Controller controller = Controllable.getController();
        return controller != null && controller.isOpen() ? controller : null;
    }

    public static boolean isControllerInUse() {
        Controller controller = controller();
        if (controller == null) return false;
        ControllerInput input = Controllable.getInput();
        return input != null && input.isControllerInUse();
    }

    public static float leftStickX() {
        Controller controller = controller();
        return controller == null ? 0F : controller.getLThumbStickXValue();
    }

    public static float leftStickY() {
        Controller controller = controller();
        return controller == null ? 0F : controller.getLThumbStickYValue();
    }

    public static float rightStickX() {
        Controller controller = controller();
        return controller == null ? 0F : controller.getRThumbStickXValue();
    }

    public static float rightStickY() {
        Controller controller = controller();
        return controller == null ? 0F : controller.getRThumbStickYValue();
    }

    public static float rightTrigger() {
        Controller controller = controller();
        return controller == null ? 0F : controller.getRTriggerValue();
    }

    public static float leftTrigger() {
        Controller controller = controller();
        return controller == null ? 0F : controller.getLTriggerValue();
    }
}
