package com.atsuishio.superbwarfare.compat.clothconfig.client

import com.atsuishio.superbwarfare.compat.clothconfig.ClothConfigHelper.save
import com.atsuishio.superbwarfare.config.client.ControlConfig
import me.shedaniel.clothconfig2.api.ConfigBuilder
import me.shedaniel.clothconfig2.api.ConfigEntryBuilder
import net.minecraft.network.chat.Component

object ControlClothConfig {
    fun init(root: ConfigBuilder, entryBuilder: ConfigEntryBuilder) {
        val category = root.getOrCreateCategory(Component.translatable("config.superbwarfare.client.control"))

        category.addEntry(
            entryBuilder.startBooleanToggle(
                Component.translatable("config.superbwarfare.client.control.standard_aircraft_controls"),
                ControlConfig.STANDARD_AIRCRAFT_CONTROLS.get()
            ).setDefaultValue(false)
                .setSaveConsumer { ControlConfig.STANDARD_AIRCRAFT_CONTROLS.set(it) }
                .setTooltip(Component.translatable("config.superbwarfare.client.control.standard_aircraft_controls.des"))
                .build()
        )

        category.addEntry(
            entryBuilder.startBooleanToggle(
                Component.translatable("config.superbwarfare.client.control.nacelle_target_tracking"),
                ControlConfig.NACELLE_TARGET_TRACKING.get()
            ).setDefaultValue(false)
                .setSaveConsumer { ControlConfig.NACELLE_TARGET_TRACKING.set(it) }
                .setTooltip(Component.translatable("config.superbwarfare.client.control.nacelle_target_tracking.des"))
                .build()
        )

        category.addEntry(
            entryBuilder
                .startBooleanToggle(
                    Component.translatable("config.superbwarfare.client.control.invert_aircraft_control"),
                    ControlConfig.INVERT_AIRCRAFT_CONTROL.get()
                )
                .setDefaultValue(false)
                .setSaveConsumer { ControlConfig.INVERT_AIRCRAFT_CONTROL.set(it) }
                .setTooltip(Component.translatable("config.superbwarfare.client.control.invert_aircraft_control.des"))
                .build()
        )

        category.addEntry(
            entryBuilder
                .startBooleanToggle(
                    Component.translatable("config.superbwarfare.client.control.controllable_compat"),
                    ControlConfig.CONTROLLABLE_COMPAT.get()
                )
                .setDefaultValue(true)
                .setSaveConsumer { ControlConfig.CONTROLLABLE_COMPAT.set(it) }
                .setTooltip(Component.translatable("config.superbwarfare.client.control.controllable_compat.des"))
                .build()
        )

        category.addEntry(
            entryBuilder
                .startIntSlider(
                    Component.translatable("config.superbwarfare.client.control.mouse_sensitivity"),
                    ControlConfig.MOUSE_SENSITIVITY.get(),
                    10,
                    200
                )
                .setDefaultValue(100)
                .setSaveConsumer(save(ControlConfig.MOUSE_SENSITIVITY))
                .setTooltip(Component.translatable("config.superbwarfare.client.control.mouse_sensitivity.des")).build()
        )

        category.addEntry(
            entryBuilder
                .startBooleanToggle(
                    Component.translatable("config.superbwarfare.client.control.separate_vehicle_perspective"),
                    ControlConfig.SEPARATE_VEHICLE_PERSPECTIVE.get()
                )
                .setDefaultValue(true)
                .setSaveConsumer { ControlConfig.SEPARATE_VEHICLE_PERSPECTIVE.set(it) }
                .setTooltip(Component.translatable("config.superbwarfare.client.control.separate_vehicle_perspective.des"))
                .build()
        )
    }
}