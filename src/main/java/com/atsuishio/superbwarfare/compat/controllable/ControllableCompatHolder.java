package com.atsuishio.superbwarfare.compat.controllable;

import net.minecraftforge.fml.ModList;

/**
 * Controllable（手柄映射模组）的可选兼容入口。
 *
 * <p>手柄的左摇杆与扳机不会走 {@link net.minecraft.client.KeyMapping}：
 * Controllable 只把摇杆写进 {@code LocalPlayer.input}，并且它自己的按键绑定也只能绑按钮、
 * 绑不了轴。所以载具方向键（{@code ModKeyMappings.MOVE_*}，靠轮询 {@code isDown}）
 * 与开火（监听原生鼠标／键盘事件）都收不到手柄输入。这里直接对接 Controllable 的控制器 API，
 * 把手柄折算成同一套输入。
 *
 * <p>本类不引用任何 Controllable 类型，只有 {@link ControllableCompatHolderInner} 才会，
 * 并且所有入口都先经 {@link ModList#isLoaded(String)} 判断，所以未安装该 mod 的整合包
 * 不会解析到缺失的类。
 */
public final class ControllableCompatHolder {

    public static final String MOD_ID = "controllable";

    /**
     * 摇杆推过这个量才当作按下。Controllable 已经按它自己的 {@code thumbstickDeadZone}
     * 把死区内的值归零并重新映射到 0..1，所以这里再取一个偏大的阈值，避免轻碰就满油门。
     */
    public static final float STICK_THRESHOLD = 0.35F;

    /** 飞行模拟轴附加轻死区（过滤摇杆回中微漂移）。 */
    public static final float FLIGHT_AXIS_DEADZONE = 0.08F;

    /** 扳机拉过这个量才当作按下（Controllable 同样已处理扳机死区）。 */
    public static final float TRIGGER_THRESHOLD = 0.5F;

    private ControllableCompatHolder() {
    }

    public static boolean isLoaded() {
        return ModList.get().isLoaded(MOD_ID);
    }

    /**
     * 手柄是否正在被使用：没安装、没连接，或者玩家最近（约 5 秒）在用键鼠时都是 false。
     */
    public static boolean isControllerInUse() {
        return isLoaded() && ControllableCompatHolderInner.isControllerInUse();
    }

    /** 左摇杆 X，右为正。无手柄时返回 0。 */
    public static float leftStickX() {
        return isLoaded() ? ControllableCompatHolderInner.leftStickX() : 0F;
    }

    /** 左摇杆 Y，前为负（SDL 约定）。无手柄时返回 0。 */
    public static float leftStickY() {
        return isLoaded() ? ControllableCompatHolderInner.leftStickY() : 0F;
    }

    /** 右摇杆 X，右为正。无手柄时返回 0。 */
    public static float rightStickX() {
        return isLoaded() ? ControllableCompatHolderInner.rightStickX() : 0F;
    }

    /** 右摇杆 Y，前为负（SDL 约定）。无手柄时返回 0。 */
    public static float rightStickY() {
        return isLoaded() ? ControllableCompatHolderInner.rightStickY() : 0F;
    }

    /** 右扳机，0..1。无手柄时返回 0。 */
    public static float rightTrigger() {
        return isLoaded() ? ControllableCompatHolderInner.rightTrigger() : 0F;
    }

    /** 左扳机，0..1。无手柄时返回 0。 */
    public static float leftTrigger() {
        return isLoaded() ? ControllableCompatHolderInner.leftTrigger() : 0F;
    }

    /**
     * 飞行摇杆非线性响应曲线（无 Minecraft 依赖，便于单元测试）：
     * 过滤微死区后重映射到 [-1, 1]，使用 0.35*|x| + 0.65*x² 兼顾微调精度与满杆机动。
     */
    public static double shapeFlightAxis(float raw, float deadZone) {
        if (!Float.isFinite(raw)) return 0.0;
        double clamped = Math.max(-1.0, Math.min(1.0, raw));
        double dz = Math.max(0.0, Math.min(0.95, deadZone));
        double mag = Math.abs(clamped);
        if (mag <= dz) return 0.0;
        double norm = (mag - dz) / (1.0 - dz);
        double curved = 0.35 * norm + 0.65 * norm * norm;
        return Math.copySign(curved, clamped);
    }

    /**
     * 计算手柄折算的载具输入位掩码（纯函数，便于单元测试）：
     * <ul>
     *   <li>布局 A 空中载具（直升机 / 固定翼 / 第三人称 TOM-6）：左摇杆上下控油门/总距（W/S），右摇杆左右控滚转（A/D，自由视角或吊舱时不触发滚转）。</li>
     *   <li>地面载具 / 无人机：左摇杆上下控前进/倒车（W/S），左摇杆左右控转向（A/D）。</li>
     *   <li>第一人称 TOM-6：仅左摇杆上下控油门（W/S），方向由右摇杆视线追踪控制。</li>
     * </ul>
     */
    public static int computeVehicleInputBits(
            float leftStickX,
            float leftStickY,
            float rightStickX,
            boolean airFlightLayoutA,
            boolean tomFirstPersonLook,
            boolean cameraOnlyRightStick,
            boolean spaceDown,
            boolean brakeDown,
            boolean decoyDown,
            boolean boostDown
    ) {
        int bits = 0;
        if (!tomFirstPersonLook) {
            float lateral = airFlightLayoutA ? (cameraOnlyRightStick ? 0F : rightStickX) : leftStickX;
            if (lateral <= -STICK_THRESHOLD) {
                bits |= 0b000000001;
            } else if (lateral >= STICK_THRESHOLD) {
                bits |= 0b000000010;
            }
        }
        if (leftStickY <= -STICK_THRESHOLD) {
            bits |= 0b000000100;
        } else if (leftStickY >= STICK_THRESHOLD) {
            bits |= 0b000001000;
        }
        if (spaceDown) {
            bits |= 0b000010000;
        }
        if (brakeDown) {
            bits |= 0b000100000;
        }
        if (decoyDown) {
            bits |= 0b001000000;
        }
        if (boostDown) {
            bits |= 0b100000000;
        }
        return bits;
    }

    /**
     * 布局 A 飞行摇杆到 `MouseMoveMessage(speedX, speedY)` 的映射（纯函数）：
     * 左摇杆左右 -> 方向舵/尾桨偏航 (`speedX`)；右摇杆上下 -> 俯仰 (`speedY`)，遵循反转开关。
     */
    public static double[] computeAirStickMouseSpeed(
            float leftStickX,
            float rightStickY,
            boolean isHelicopter,
            boolean invertY
    ) {
        double yawGain = isHelicopter ? 1.7 : 2.4;
        double pitchGain = isHelicopter ? 1.7 : 2.2;
        double yaw = shapeFlightAxis(leftStickX, FLIGHT_AXIS_DEADZONE) * yawGain;
        double pitch = (invertY ? -1.0 : 1.0) * shapeFlightAxis(rightStickY, FLIGHT_AXIS_DEADZONE) * pitchGain;
        return new double[]{yaw, pitch};
    }

    /**
     * 把载具与地形线框按键登记进 Controllable 自己的按键列表。
     *
     * 只改 Minecraft {@code KeyMapping} 不会出现在手柄绑定界面里。
     */
    public static void registerClientBindings() {
        if (isLoaded()) {
            ControllableCompatHolderInner.registerClientBindings();
        }
    }

    /** 手柄绑定的地形线框按钮是否按住。未安装 Controllable 时为 false。 */
    public static boolean bulletTerrainDown() {
        return isLoaded() && ControllableCompatHolderInner.bulletTerrainDown();
    }

    /** 悬停开关 / 收放起落架 / 手刹 / 投瓜。 */
    public static boolean vehicleSpaceDown() {
        return isLoaded() && ControllableCompatHolderInner.vehicleSpaceDown();
    }

    /** 固定翼减速板 / 机轮刹车。 */
    public static boolean vehicleBrakeDown() {
        return isLoaded() && ControllableCompatHolderInner.vehicleBrakeDown();
    }

    /** 加力 / 冲刺。 */
    public static boolean vehicleBoostDown() {
        return isLoaded() && ControllableCompatHolderInner.vehicleBoostDown();
    }

    /** 离开载具 / 空中双击或长按弹射。 */
    public static boolean vehicleDismountDown() {
        return isLoaded() && ControllableCompatHolderInner.vehicleDismountDown();
    }

    /** 释放热诱弹 / 烟幕弹。 */
    public static boolean vehicleDecoyDown() {
        return isLoaded() && ControllableCompatHolderInner.vehicleDecoyDown();
    }

    /** 按住载具自由视角。 */
    public static boolean vehicleFreeCameraDown() {
        return isLoaded() && ControllableCompatHolderInner.vehicleFreeCameraDown();
    }

    public static boolean flightFreelookDown() {
        return isLoaded() && ControllableCompatHolderInner.flightFreelookDown();
    }

    public static boolean flightBrakeDown() {
        return isLoaded() && ControllableCompatHolderInner.flightBrakeDown();
    }

    public static boolean flightDecoyDown() {
        return isLoaded() && ControllableCompatHolderInner.flightDecoyDown();
    }

    /** 载具上一武器。 */
    public static boolean vehiclePrevWeaponDown() {
        return isLoaded() && ControllableCompatHolderInner.vehiclePrevWeaponDown();
    }

    /** 载具下一武器。 */
    public static boolean vehicleNextWeaponDown() {
        return isLoaded() && ControllableCompatHolderInner.vehicleNextWeaponDown();
    }

    /** 载具热成像开关。 */
    public static boolean vehicleThermalDown() {
        return isLoaded() && ControllableCompatHolderInner.vehicleThermalDown();
    }
}
