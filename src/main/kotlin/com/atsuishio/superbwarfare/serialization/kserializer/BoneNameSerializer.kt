package com.atsuishio.superbwarfare.serialization.kserializer

import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerializationException
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.JsonDecoder
import kotlinx.serialization.json.JsonPrimitive

/** A bone name is a JSON string, never a coordinate, number or boolean coerced to text. */
object BoneNameSerializer : KSerializer<String> {
    override val descriptor = PrimitiveSerialDescriptor("BoneName", PrimitiveKind.STRING)

    override fun deserialize(decoder: Decoder): String {
        if (decoder !is JsonDecoder) return decoder.decodeString()
        val value = decoder.decodeJsonElement() as? JsonPrimitive
        if (value == null || !value.isString) {
            throw SerializationException("Expected a bone-name string, not coordinates or another JSON value")
        }
        return value.content
    }

    override fun serialize(encoder: Encoder, value: String) = encoder.encodeString(value)
}
