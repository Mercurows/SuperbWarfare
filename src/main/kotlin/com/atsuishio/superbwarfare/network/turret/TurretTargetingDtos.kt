package com.atsuishio.superbwarfare.network.turret

import com.atsuishio.superbwarfare.api.targeting.ConditionField
import com.atsuishio.superbwarfare.api.targeting.ConditionFieldKind
import com.atsuishio.superbwarfare.api.targeting.TurretTargetConditionType
import net.minecraft.nbt.CompoundTag
import net.minecraft.network.FriendlyByteBuf
import java.util.*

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
    fun writeTo(buffer: FriendlyByteBuf) {
        buffer.writeUtf(this.name, MAX_TEXT)
        buffer.writeUtf(this.translationKey, MAX_TEXT)
        buffer.writeVarInt(this.kind.ordinal)
        buffer.writeDouble(this.minValue)
        buffer.writeDouble(this.maxValue)
        buffer.writeUtf(this.unitTranslationKey, MAX_TEXT)
        buffer.writeVarInt(this.options.size)
        this.options.forEach { buffer.writeUtf(it, MAX_TEXT) }
        buffer.writeDouble(this.defaultValue)
        buffer.writeDouble(this.defaultMaxValue)
    }

    companion object {
        const val MAX_TEXT = 256

        @JvmStatic
        fun readFrom(buffer: FriendlyByteBuf): ConditionFieldDto {
            val name = buffer.readUtf(MAX_TEXT)
            val translationKey = buffer.readUtf(MAX_TEXT)
            val kind = ConditionFieldKind.entries[buffer.readVarInt().coerceIn(0, ConditionFieldKind.entries.size - 1)]
            val minValue = buffer.readDouble()
            val maxValue = buffer.readDouble()
            val unit = buffer.readUtf(MAX_TEXT)
            val optionCount = buffer.readVarInt().coerceIn(0, MAX_OPTIONS)
            val options = ArrayList<String>(optionCount)
            repeat(optionCount) { options.add(buffer.readUtf(MAX_TEXT)) }
            val defaultValue = buffer.readDouble()
            val defaultMaxValue = buffer.readDouble()
            return ConditionFieldDto(
                name, translationKey, kind, minValue, maxValue, unit, options, defaultValue, defaultMaxValue
            )
        }

        @JvmStatic
        fun of(field: ConditionField): ConditionFieldDto = ConditionFieldDto(
            field.name, field.translationKey, field.kind, field.minValue, field.maxValue,
            field.unitTranslationKey, field.options, field.defaultValue, field.defaultMaxValue
        )

        private const val MAX_OPTIONS = 64
    }
}

class ConditionTypeDto(
    val id: String,
    val titleKey: String,
    val descriptionKey: String,
    val fields: List<ConditionFieldDto>,
) {
    fun writeTo(buffer: FriendlyByteBuf) {
        buffer.writeUtf(this.id, ConditionFieldDto.MAX_TEXT)
        buffer.writeUtf(this.titleKey, ConditionFieldDto.MAX_TEXT)
        buffer.writeUtf(this.descriptionKey, ConditionFieldDto.MAX_TEXT)
        buffer.writeVarInt(this.fields.size)
        this.fields.forEach { it.writeTo(buffer) }
    }

    companion object {
        @JvmStatic
        fun readFrom(buffer: FriendlyByteBuf): ConditionTypeDto {
            val id = buffer.readUtf(ConditionFieldDto.MAX_TEXT)
            val titleKey = buffer.readUtf(ConditionFieldDto.MAX_TEXT)
            val descriptionKey = buffer.readUtf(ConditionFieldDto.MAX_TEXT)
            val count = buffer.readVarInt().coerceIn(0, MAX_FIELDS)
            val fields = ArrayList<ConditionFieldDto>(count)
            repeat(count) { fields.add(ConditionFieldDto.readFrom(buffer)) }
            return ConditionTypeDto(id, titleKey, descriptionKey, fields)
        }

        @JvmStatic
        fun of(type: TurretTargetConditionType): ConditionTypeDto = ConditionTypeDto(
            type.id.toString(), type.titleKey, type.descriptionKey, type.fields.map { ConditionFieldDto.of(it) }
        )

        private const val MAX_FIELDS = 16
    }
}

class TurretSeekLimits(
    val minSeekRange: Double,
    val maxSeekRange: Double,
    val minPitch: Double,
    val maxPitch: Double,
    val minTargetSize: Double,
) {
    fun writeTo(buffer: FriendlyByteBuf) {
        buffer.writeDouble(this.minSeekRange)
        buffer.writeDouble(this.maxSeekRange)
        buffer.writeDouble(this.minPitch)
        buffer.writeDouble(this.maxPitch)
        buffer.writeDouble(this.minTargetSize)
    }

    companion object {
        @JvmStatic
        fun readFrom(buffer: FriendlyByteBuf): TurretSeekLimits = TurretSeekLimits(
            buffer.readDouble(), buffer.readDouble(), buffer.readDouble(), buffer.readDouble(), buffer.readDouble()
        )
    }
}

class TurretTargetingOpenData(
    val sessionId: UUID,
    val towerUUID: String,
    val towerName: String,
    val limits: TurretSeekLimits,
    val config: CompoundTag,
    val catalog: List<ConditionTypeDto>,
    val page: Int,
    val totalPages: Int,
) {
    fun writeTo(buffer: FriendlyByteBuf) {
        buffer.writeUUID(this.sessionId)
        buffer.writeUtf(this.towerUUID, ConditionFieldDto.MAX_TEXT)
        buffer.writeUtf(this.towerName, MAX_NAME)
        this.limits.writeTo(buffer)
        buffer.writeNbt(this.config)
        buffer.writeVarInt(this.catalog.size)
        this.catalog.forEach { it.writeTo(buffer) }
        buffer.writeVarInt(this.page)
        buffer.writeVarInt(this.totalPages)
    }

    companion object {
        const val MAX_NAME = 512

        @JvmStatic
        fun readFrom(buffer: FriendlyByteBuf): TurretTargetingOpenData {
            val sessionId = buffer.readUUID()
            val towerUUID = buffer.readUtf(ConditionFieldDto.MAX_TEXT)
            val towerName = buffer.readUtf(MAX_NAME)
            val limits = TurretSeekLimits.readFrom(buffer)
            val config = buffer.readNbt() ?: CompoundTag()
            val count = buffer.readVarInt().coerceIn(0, MAX_CATALOG)
            val catalog = ArrayList<ConditionTypeDto>(count)
            repeat(count) { catalog.add(ConditionTypeDto.readFrom(buffer)) }
            val page = buffer.readVarInt()
            val totalPages = buffer.readVarInt()
            return TurretTargetingOpenData(
                sessionId, towerUUID, towerName, limits, config, catalog, page, totalPages
            )
        }

        private const val MAX_CATALOG = 128
    }
}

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

class TurretTargetingResult(
    val sessionId: UUID,
    val requestId: Int,
    val status: TurretTargetingStatus,
    val snapshot: CompoundTag?,
    val fieldPath: String,
    val errorKey: String,
) {
    fun writeTo(buffer: FriendlyByteBuf) {
        buffer.writeUUID(this.sessionId)
        buffer.writeVarInt(this.requestId)
        buffer.writeVarInt(this.status.ordinal)
        buffer.writeBoolean(this.snapshot != null)
        this.snapshot?.let { buffer.writeNbt(it) }
        buffer.writeUtf(this.fieldPath, ConditionFieldDto.MAX_TEXT)
        buffer.writeUtf(this.errorKey, ConditionFieldDto.MAX_TEXT)
    }

    companion object {
        @JvmStatic
        fun readFrom(buffer: FriendlyByteBuf): TurretTargetingResult {
            val sessionId = buffer.readUUID()
            val requestId = buffer.readVarInt()
            val status = TurretTargetingStatus.byId(buffer.readVarInt())
            val hasSnapshot = buffer.readBoolean()
            val snapshot = if (hasSnapshot) buffer.readNbt() else null
            val fieldPath = buffer.readUtf(ConditionFieldDto.MAX_TEXT)
            val errorKey = buffer.readUtf(ConditionFieldDto.MAX_TEXT)
            return TurretTargetingResult(sessionId, requestId, status, snapshot, fieldPath, errorKey)
        }
    }
}
