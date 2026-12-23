package com.atsuishio.superbwarfare.network.turret

import com.atsuishio.superbwarfare.api.targeting.ConditionField
import com.atsuishio.superbwarfare.api.targeting.ConditionFieldKind
import com.atsuishio.superbwarfare.api.targeting.TurretTargetConditionType
import com.atsuishio.superbwarfare.serialization.kserializer.SerializedTag
import com.atsuishio.superbwarfare.serialization.kserializer.SerializedUUID
import kotlinx.serialization.Serializable

private const val MAX_TEXT = 256

@Serializable
class ConditionFieldDto(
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
    init {
        require(name.length <= MAX_TEXT && translationKey.length <= MAX_TEXT && unitTranslationKey.length <= MAX_TEXT)
        require(options.size <= 64 && options.all { it.length <= MAX_TEXT })
    }

    companion object {
        @JvmStatic
        fun of(field: ConditionField): ConditionFieldDto = ConditionFieldDto(
            field.name, field.translationKey, field.kind, field.minValue, field.maxValue,
            field.unitTranslationKey, field.options, field.defaultValue, field.defaultMaxValue
        )
    }
}

@Serializable
class ConditionTypeDto(
    val id: String,
    val titleKey: String,
    val descriptionKey: String,
    val fields: List<ConditionFieldDto>,
) {
    init {
        require(id.length <= MAX_TEXT && titleKey.length <= MAX_TEXT && descriptionKey.length <= MAX_TEXT)
        require(fields.size <= 16)
    }

    companion object {
        @JvmStatic
        fun of(type: TurretTargetConditionType): ConditionTypeDto = ConditionTypeDto(
            type.id.toString(), type.titleKey, type.descriptionKey, type.fields.map { ConditionFieldDto.of(it) }
        )
    }
}

@Serializable
class TurretSeekLimits(
    val minSeekRange: Double,
    val maxSeekRange: Double,
    val minPitch: Double,
    val maxPitch: Double,
    val minTargetSize: Double,
)

@Serializable
class TurretTargetingOpenData(
    val sessionId: SerializedUUID,
    val towerUUID: String,
    val towerName: String,
    val limits: TurretSeekLimits,
    val config: SerializedTag,
    val catalog: List<ConditionTypeDto>,
    val page: Int,
    val totalPages: Int,
) {
    init {
        require(towerUUID.length <= MAX_TEXT && towerName.length <= 512)
    }
}

@Serializable
enum class TurretTargetingStatus {
    SUCCESS,
    INVALID_FIELD,
    SESSION_EXPIRED,
    NOT_PERMITTED,
    CONFIG_UNAVAILABLE,
    ;

    companion object {
        @JvmStatic
        fun byId(id: Int): TurretTargetingStatus =
            entries[id.coerceIn(0, entries.size - 1)]
    }
}

@Serializable
class TurretTargetingResult(
    val sessionId: SerializedUUID,
    val requestId: Int,
    val status: TurretTargetingStatus,
    val snapshot: SerializedTag?,
    val fieldPath: String,
    val errorKey: String,
) {
    init {
        require(fieldPath.length <= MAX_TEXT && errorKey.length <= MAX_TEXT)
    }
}
