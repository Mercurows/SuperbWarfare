package com.atsuishio.superbwarfare.api.targeting

import com.atsuishio.superbwarfare.serialization.NbtRawTagDecoder
import com.atsuishio.superbwarfare.serialization.NbtRawTagEncoder
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerializationException
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.descriptors.buildClassSerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import net.minecraft.nbt.*
import org.jetbrains.annotations.ApiStatus

@ApiStatus.AvailableSince("0.8.10")
object TargetParamNames {
    const val MIN: String = "Min"
    const val MAX: String = "Max"
    const val ENTITY_TYPE: String = "EntityType"
    const val ENTITY_TAG: String = "EntityTag"
}

@ApiStatus.AvailableSince("0.8.10")
sealed interface RuleParamValue {
    data class Flag(val value: Boolean) : RuleParamValue

    data class Integer(val value: Int) : RuleParamValue

    data class Decimal(val value: Double) : RuleParamValue

    data class Text(val value: String) : RuleParamValue
}

@kotlinx.serialization.Serializable(with = TargetRuleParamsSerializer::class)
@ApiStatus.AvailableSince("0.8.10")
class TargetRuleParams private constructor(private val values: Map<String, RuleParamValue>) {

    fun isEmpty(): Boolean = this.values.isEmpty()

    fun names(): Set<String> = this.values.keys

    fun entries(): Set<Map.Entry<String, RuleParamValue>> = this.values.entries

    fun value(name: String): RuleParamValue? = this.values[name]

    fun text(name: String): String? = (this.values[name] as? RuleParamValue.Text)?.value

    fun flag(name: String): Boolean? = (this.values[name] as? RuleParamValue.Flag)?.value

    fun number(name: String): Double? = when (val value = this.values[name]) {
        is RuleParamValue.Decimal -> value.value
        is RuleParamValue.Integer -> value.value.toDouble()
        else -> null
    }

    fun integer(name: String): Int? = when (val value = this.values[name]) {
        is RuleParamValue.Integer -> value.value
        is RuleParamValue.Decimal -> value.value.toInt()
        else -> null
    }

    fun with(name: String, value: RuleParamValue): TargetRuleParams =
        TargetRuleParams(LinkedHashMap(this.values).apply { put(name, value) })

    fun toCompoundTag(): CompoundTag {
        val tag = CompoundTag()
        for ((name, value) in this.values) {
            tag.put(
                name, when (value) {
                    is RuleParamValue.Flag -> ByteTag.valueOf(value.value)
                    is RuleParamValue.Integer -> IntTag.valueOf(value.value)
                    is RuleParamValue.Decimal -> DoubleTag.valueOf(value.value)
                    is RuleParamValue.Text -> StringTag.valueOf(value.value)
                }
            )
        }
        return tag
    }

    override fun equals(other: Any?): Boolean = other is TargetRuleParams && other.values == this.values

    override fun hashCode(): Int = this.values.hashCode()

    override fun toString(): String = this.values.toString()

    companion object {
        @JvmStatic
        fun empty(): TargetRuleParams = TargetRuleParams(emptyMap())

        @JvmStatic
        fun of(values: Map<String, RuleParamValue>): TargetRuleParams = TargetRuleParams(LinkedHashMap(values))

        @JvmStatic
        fun of(vararg values: Pair<String, RuleParamValue>): TargetRuleParams =
            TargetRuleParams(linkedMapOf(*values))

        @JvmStatic
        fun flag(name: String, value: Boolean): TargetRuleParams = of(name to RuleParamValue.Flag(value))

        @JvmStatic
        fun number(name: String, value: Double): TargetRuleParams = of(name to RuleParamValue.Decimal(value))

        @JvmStatic
        fun text(name: String, value: String): TargetRuleParams = of(name to RuleParamValue.Text(value))

        @JvmStatic
        fun range(min: Double, max: Double): TargetRuleParams = of(
            TargetParamNames.MIN to RuleParamValue.Decimal(min),
            TargetParamNames.MAX to RuleParamValue.Decimal(max),
        )

        @JvmStatic
        fun fromCompoundTag(tag: CompoundTag): TargetRuleParams {
            val values = LinkedHashMap<String, RuleParamValue>()
            for (name in tag.allKeys) {
                values[name] = when (val value = tag.get(name)) {
                    is ByteTag -> RuleParamValue.Flag(value.asByte.toInt() != 0)
                    is IntTag -> RuleParamValue.Integer(value.asInt)
                    is DoubleTag -> RuleParamValue.Decimal(value.asDouble)
                    is FloatTag -> RuleParamValue.Decimal(value.asDouble)
                    is StringTag -> RuleParamValue.Text(value.asString)
                    else -> throw SerializationException("Unsupported targeting parameter type at '$name'")
                }
            }
            return TargetRuleParams(values)
        }
    }
}

@ApiStatus.AvailableSince("0.8.10")
object TargetRuleParamsSerializer : KSerializer<TargetRuleParams> {
    override val descriptor: SerialDescriptor = buildClassSerialDescriptor("superbwarfare:target_rule_params")

    override fun serialize(encoder: Encoder, value: TargetRuleParams) {
        val tag = value.toCompoundTag()
        val raw = encoder as? NbtRawTagEncoder
        if (raw != null) {
            raw.writeRawTag(tag)
            return
        }
        encoder.encodeString(tag.toString())
    }

    override fun deserialize(decoder: Decoder): TargetRuleParams {
        val raw = decoder as? NbtRawTagDecoder
        if (raw != null) {
            val tag = raw.readRawTag() as? CompoundTag ?: return TargetRuleParams.empty()
            return TargetRuleParams.fromCompoundTag(tag)
        }
        val text = decoder.decodeString()
        if (text.isBlank()) return TargetRuleParams.empty()
        val tag = TagParser.parseTag(text) ?: throw SerializationException("Targeting parameters are not a compound")
        return TargetRuleParams.fromCompoundTag(tag)
    }
}
