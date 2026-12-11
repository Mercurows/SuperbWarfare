package com.atsuishio.superbwarfare.api.targeting

import net.minecraft.network.chat.Component
import net.minecraft.resources.ResourceLocation
import net.minecraftforge.eventbus.api.Event
import net.minecraftforge.fml.event.IModBusEvent
import org.jetbrains.annotations.ApiStatus
import java.util.function.Function

@ApiStatus.AvailableSince("0.8.10")
class TurretTargetConditionType @JvmOverloads constructor(
    @JvmField val id: ResourceLocation,
    @JvmField val titleKey: String,
    @JvmField val descriptionKey: String,
    @JvmField val fields: List<ConditionField>,
    @JvmField val compiler: Function<TargetRuleParams, TurretTargetPredicate>,
    @JvmField val provider: String = "",
) {
    fun compile(params: TargetRuleParams): TurretTargetPredicate = this.compiler.apply(params)

    fun title(): Component = Component.translatable(this.titleKey)

    fun description(): Component = Component.translatable(this.descriptionKey)

    companion object {
        @JvmStatic
        @JvmOverloads
        fun of(
            id: String,
            titleKey: String,
            descriptionKey: String,
            fields: List<ConditionField>,
            compiler: Function<TargetRuleParams, TurretTargetPredicate>,
            provider: String = "",
        ): TurretTargetConditionType = TurretTargetConditionType(
            ResourceLocation(id), titleKey, descriptionKey, fields, compiler, provider
        )
    }
}

@ApiStatus.AvailableSince("0.8.10")
class RegisterTurretTargetConditionEvent : Event(), IModBusEvent {
    private val registrations = mutableListOf<TurretTargetConditionType>()

    val registered: List<TurretTargetConditionType> get() = this.registrations.toList()

    fun register(type: TurretTargetConditionType) {
        this.registrations.add(type)
    }

    fun register(vararg types: TurretTargetConditionType) {
        types.forEach { this.registrations.add(it) }
    }
}
