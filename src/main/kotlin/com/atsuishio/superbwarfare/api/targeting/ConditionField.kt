package com.atsuishio.superbwarfare.api.targeting

import kotlinx.serialization.Serializable
import org.jetbrains.annotations.ApiStatus

@ApiStatus.AvailableSince("0.8.10")
@Serializable
enum class ConditionFieldKind {
    BOOLEAN,
    INTEGER,
    NUMBER,
    NUMBER_RANGE,
    ENUM,
    ENTITY_TYPE_ID,
    ENTITY_TYPE_TAG,
}

@ApiStatus.AvailableSince("0.8.10")
class ConditionField private constructor(
    val name: String,
    val translationKey: String,
    val kind: ConditionFieldKind,
    val minValue: Double,
    val maxValue: Double,
    val unitTranslationKey: String,
    val options: List<String>,
    val defaultValue: Double,
    val defaultMaxValue: Double,
) {
    fun parameterNames(): List<String> = when (this.kind) {
        ConditionFieldKind.NUMBER_RANGE -> listOf(TargetParamNames.MIN, TargetParamNames.MAX)
        else -> listOf(this.name)
    }

    companion object {
        @JvmStatic
        fun flag(name: String, translationKey: String): ConditionField = ConditionField(
            name, translationKey, ConditionFieldKind.BOOLEAN, 0.0, 0.0, "", emptyList(), 0.0, 0.0
        )

        @JvmStatic
        @JvmOverloads
        fun integer(
            name: String,
            translationKey: String,
            minValue: Double,
            maxValue: Double,
            defaultValue: Double = 0.0,
            unitTranslationKey: String = "",
        ): ConditionField = ConditionField(
            name, translationKey, ConditionFieldKind.INTEGER,
            minValue, maxValue, unitTranslationKey, emptyList(), defaultValue, defaultValue
        )

        @JvmStatic
        @JvmOverloads
        fun number(
            name: String,
            translationKey: String,
            minValue: Double,
            maxValue: Double,
            defaultValue: Double = 0.0,
            unitTranslationKey: String = "",
        ): ConditionField = ConditionField(
            name, translationKey, ConditionFieldKind.NUMBER,
            minValue, maxValue, unitTranslationKey, emptyList(), defaultValue, defaultValue
        )

        @JvmStatic
        @JvmOverloads
        fun range(
            name: String,
            translationKey: String,
            minValue: Double,
            maxValue: Double,
            defaultMin: Double = minValue,
            defaultMax: Double = maxValue,
            unitTranslationKey: String = "",
        ): ConditionField = ConditionField(
            name, translationKey, ConditionFieldKind.NUMBER_RANGE,
            minValue, maxValue, unitTranslationKey, emptyList(), defaultMin, defaultMax
        )

        @JvmStatic
        fun enum(name: String, translationKey: String, options: List<String>, defaultValue: String): ConditionField =
            ConditionField(
                name, translationKey, ConditionFieldKind.ENUM,
                0.0, options.size.toDouble(), "", options,
                options.indexOf(defaultValue).coerceAtLeast(0).toDouble(), 0.0
            )

        @JvmStatic
        fun entityTypeId(name: String, translationKey: String): ConditionField = ConditionField(
            name, translationKey, ConditionFieldKind.ENTITY_TYPE_ID, 0.0, 0.0, "", emptyList(), 0.0, 0.0
        )

        @JvmStatic
        fun entityTypeTag(name: String, translationKey: String): ConditionField = ConditionField(
            name, translationKey, ConditionFieldKind.ENTITY_TYPE_TAG, 0.0, 0.0, "", emptyList(), 0.0, 0.0
        )
    }
}
