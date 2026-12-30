package com.mythos.library.core.network

import kotlinx.serialization.KSerializer
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.nullable
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonDecoder
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.JsonTransformingSerializer
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull

/**
 * PHP's `json_encode([])` emits `[]` for empty associative arrays, and MySQL often
 * returns booleans as `0`/`1` or numeric fields as strings. These serializers make
 * Mythos DTO deserialization resilient to all PHP/MySQL JSON representations.
 */

object FlexibleBooleanSerializer : KSerializer<Boolean> {
    private val TRUTHY_STRINGS = setOf("1", "true", "yes")

    override val descriptor: SerialDescriptor =
        PrimitiveSerialDescriptor("FlexibleBoolean", PrimitiveKind.BOOLEAN)

    fun parse(element: JsonElement?): Boolean {
        val primitive = element as? JsonPrimitive ?: return false
        primitive.booleanOrNull?.let { return it }
        primitive.intOrNull?.let { return it != 0 }
        return primitive.contentOrNull?.trim()?.lowercase() in TRUTHY_STRINGS
    }

    override fun serialize(encoder: Encoder, value: Boolean) {
        encoder.encodeBoolean(value)
    }

    override fun deserialize(decoder: Decoder): Boolean {
        if (decoder !is JsonDecoder) return decoder.decodeBoolean()
        return parse(decoder.decodeJsonElement())
    }
}

object FlexibleNullableBooleanSerializer : KSerializer<Boolean?> {
    private val delegate: KSerializer<Boolean?> = Boolean.serializer().nullable
    override val descriptor: SerialDescriptor = delegate.descriptor

    override fun serialize(
        encoder: Encoder,
        value: Boolean?,
    ) {
        delegate.serialize(encoder, value)
    }

    override fun deserialize(decoder: Decoder): Boolean? {
        if (decoder !is JsonDecoder) return delegate.deserialize(decoder)
        val element = decoder.decodeJsonElement()
        if (element is JsonNull) return null
        return FlexibleBooleanSerializer.parse(element)
    }
}

object FlexibleNullableDoubleSerializer : KSerializer<Double?> {
    private val delegate: KSerializer<Double?> = Double.serializer().nullable
    override val descriptor: SerialDescriptor = delegate.descriptor

    override fun serialize(encoder: Encoder, value: Double?) {
        delegate.serialize(encoder, value)
    }

    override fun deserialize(decoder: Decoder): Double? {
        if (decoder !is JsonDecoder) return delegate.deserialize(decoder)
        val element = decoder.decodeJsonElement()
        if (element is JsonNull) return null
        val primitive = element as? JsonPrimitive ?: return null
        return primitive.doubleOrNull
            ?: primitive.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }?.toDoubleOrNull()
    }
}

object FlexibleNullableIntSerializer : KSerializer<Int?> {
    private val delegate: KSerializer<Int?> = Int.serializer().nullable
    override val descriptor: SerialDescriptor = delegate.descriptor

    override fun serialize(encoder: Encoder, value: Int?) {
        delegate.serialize(encoder, value)
    }

    override fun deserialize(decoder: Decoder): Int? {
        if (decoder !is JsonDecoder) return delegate.deserialize(decoder)
        val element = decoder.decodeJsonElement()
        if (element is JsonNull) return null
        val primitive = element as? JsonPrimitive ?: return null
        return primitive.intOrNull
            ?: primitive.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }?.toIntOrNull()
    }
}

object PhpNullableJsonObjectSerializer : KSerializer<JsonObject?> {
    private val delegate: KSerializer<JsonObject?> = JsonObject.serializer().nullable
    override val descriptor: SerialDescriptor = delegate.descriptor

    override fun serialize(encoder: Encoder, value: JsonObject?) {
        delegate.serialize(encoder, value)
    }

    override fun deserialize(decoder: Decoder): JsonObject? {
        if (decoder !is JsonDecoder) return delegate.deserialize(decoder)
        val element = decoder.decodeJsonElement()
        return when (element) {
            is JsonObject -> element
            is JsonPrimitive -> {
                val raw = element.contentOrNull?.trim().orEmpty()
                if (raw.startsWith("{")) {
                    runCatching { decoder.json.parseToJsonElement(raw) as? JsonObject }.getOrNull()
                } else {
                    null
                }
            }
            else -> null // JsonNull, PHP empty array [], etc.
        }
    }
}

object ProgressByFormatMapSerializer :
    JsonTransformingSerializer<Map<String, ReadingProgressDto>>(
        MapSerializer(String.serializer(), ReadingProgressDto.serializer()),
    ) {
    override fun transformDeserialize(element: JsonElement): JsonElement = when (element) {
        is JsonObject -> JsonObject(
            element.mapNotNull { (key, value) ->
                val obj = value as? JsonObject ?: return@mapNotNull null
                key to obj
            }.toMap(),
        )
        is JsonArray -> JsonObject(
            element.mapIndexedNotNull { idx, item ->
                val obj = item as? JsonObject ?: return@mapIndexedNotNull null
                val fmt = (obj["format"] as? JsonPrimitive)
                    ?.contentOrNull
                    ?.trim()
                    ?.takeIf { it.isNotEmpty() }
                    ?: idx.toString()
                fmt to obj
            }.toMap(),
        )
        else -> JsonObject(emptyMap())
    }
}

object PhpStringMapSerializer :
    JsonTransformingSerializer<Map<String, String>>(
        MapSerializer(String.serializer(), String.serializer()),
    ) {
    override fun transformDeserialize(element: JsonElement): JsonElement = when (element) {
        is JsonObject -> JsonObject(
            element.mapNotNull { (key, value) ->
                val primitive = value as? JsonPrimitive ?: return@mapNotNull null
                if (primitive is JsonNull) return@mapNotNull null
                key to JsonPrimitive(primitive.content)
            }.toMap(),
        )
        else -> JsonObject(emptyMap())
    }
}

object FlexibleJsonElementListSerializer :
    JsonTransformingSerializer<List<JsonElement>>(
        ListSerializer(JsonElement.serializer()),
    ) {
    override fun transformDeserialize(element: JsonElement): JsonElement = when (element) {
        is JsonArray -> element
        is JsonObject -> JsonArray(element.values.toList())
        else -> JsonArray(emptyList())
    }
}

open class PhpObjectSerializer<T : Any>(
    serializer: KSerializer<T>,
) : JsonTransformingSerializer<T>(serializer) {
    override fun transformDeserialize(element: JsonElement): JsonElement =
        if (element is JsonObject) element else JsonObject(emptyMap())
}

open class PhpNullableObjectSerializer<T : Any>(
    private val itemSerializer: KSerializer<T>,
) : KSerializer<T?> {
    private val delegate: KSerializer<T?> = itemSerializer.nullable
    override val descriptor: SerialDescriptor = delegate.descriptor

    override fun serialize(encoder: Encoder, value: T?) {
        delegate.serialize(encoder, value)
    }

    override fun deserialize(decoder: Decoder): T? {
        if (decoder !is JsonDecoder) return delegate.deserialize(decoder)
        val element = decoder.decodeJsonElement()
        if (element !is JsonObject || element.isEmpty()) return null
        return decoder.json.decodeFromJsonElement(itemSerializer, element)
    }
}

object PhpSyncAnnotationsSerializer : PhpObjectSerializer<SyncAnnotationsDto>(SyncAnnotationsDto.serializer())

object PhpStorageSummarySerializer : PhpObjectSerializer<StorageSummaryDto>(StorageSummaryDto.serializer())

object PhpNullableReadingProgressSerializer : PhpNullableObjectSerializer<ReadingProgressDto>(ReadingProgressDto.serializer())

object PhpNullableAnnotationItemSerializer : PhpNullableObjectSerializer<AnnotationItemDto>(AnnotationItemDto.serializer())
