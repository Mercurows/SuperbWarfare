package com.atsuishio.superbwarfare.config.client

import com.atsuishio.superbwarfare.config.buildClientConfig

object ControlConfig {

    @JvmField
    val INVERT_AIRCRAFT_CONTROL = buildClientConfig {
        push("control")

        comment("Set true to invert aircraft control")
        comment("是否反转飞行器俯仰操控")
        define("invert_aircraft_control", false)
    }

    @JvmField
    val INVERT_TRACKED_STEERING = buildClientConfig {
        comment("Invert tracked vehicle steering in reverse to match wheeled vehicles")
        comment("是否反转履带式载具的倒车转向，使其与轮式载具一致")
        define("invert_tracked_steering", true)
    }

    @JvmField
    val STANDARD_AIRCRAFT_CONTROLS = buildClientConfig {
        comment("Standard aircraft controls. Disable to use the original SBW layout.")
        comment("标准航空驾驶布局。关闭后使用原 SBW 布局。")
        define("standard_aircraft_controls", false)
    }

    @JvmField
    val NACELLE_TARGET_TRACKING = buildClientConfig {
        comment("Keep the targeting pod camera on the target while holding the vehicle lock key")
        comment("瞄准时按住载具锁定键，让吊舱视角持续跟踪目标")
        define("nacelle_target_tracking", false)
    }

    @JvmField
    val CONTROLLABLE_COMPAT = buildClientConfig {
        comment("Let a connected game controller (Controllable) drive vehicles and fire weapons")
        comment("是否允许手柄（Controllable）操控载具与开火")
        define("controllable_compat", true)
    }

    @JvmField
    val MOUSE_SENSITIVITY = buildClientConfig {
        comment("Sensitivity of mouse")
        comment("鼠标灵敏度")
        defineInRange("mouse_sensitivity", 100, 10, 200)
    }

    @JvmField
    val AIRCRAFT_CAMERA_ROLL_1P = buildClientConfig {
        comment("Follow aircraft roll in first-person cockpit view")
        comment("第一人称座舱视角默认跟随飞行器滚转")
        define("aircraft_camera_roll_1p", true)
    }

    @JvmField
    val AIRCRAFT_CAMERA_ROLL_3P = buildClientConfig {
        comment("Follow aircraft roll in third-person aircraft camera instead of keeping the horizon level")
        comment("第三人称航空视角是否跟随飞行器滚转（关闭时保持地平线水平防眩晕）")
        define("aircraft_camera_roll_3p", true)
    }

    @JvmField
    val SEPARATE_VEHICLE_PERSPECTIVE = buildClientConfig {
        comment("Remember separate camera perspectives on foot and in Superb Warfare vehicles")
        comment("分别记忆步行和乘坐本模组载具时的视角")
        define("separate_vehicle_perspective", true).also { pop() }
    }
}
