// Copyright (c) 2025 Konstantin Voronov. Licensed under the MIT License.
package dev.konstantinvoronov.statefuldata

import kotlinx.datetime.Instant
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerializationException
import kotlinx.serialization.descriptors.buildClassSerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonDecoder
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonEncoder
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/** Encode the snapshot as JSON, excluding live futures and completers. */
inline fun <reified T, reified E : Any> StatefulData<T, E>.encode(json: Json = Json): String =
    json.encodeToString<StatefulData<T, E>>(this)

/** Restore a snapshot from the versioned StatefulData JSON format. */
inline fun <reified T, reified E : Any> StatefulData.Companion.decode(
    encoded: String,
    json: Json = Json,
): StatefulData<T, E> = json.decodeFromString(encoded)

internal class StatefulDataSerializer<T, E : Any>(
    private val valueSerializer: KSerializer<T>,
    private val errorSerializer: KSerializer<E>,
) : KSerializer<StatefulData<T, E>> {
    override val descriptor = buildClassSerialDescriptor("dev.konstantinvoronov.statefuldata.StatefulData")

    override fun serialize(encoder: Encoder, value: StatefulData<T, E>) {
        val output = encoder as? JsonEncoder ?: throw SerializationException("StatefulData requires JSON")
        val json = output.json
        val snapshot = value
        val document = buildJsonObject {
            put("version", 1)
            snapshot.sequence?.let { put("sequence", it) }
            snapshot.updatedAt?.let { put("updatedAt", it.toString()) }
            val state = when (snapshot) {
                is Uninitialized -> "uninitialized"
                is Empty -> "empty"
                is Ready -> {
                    put("value", json.encodeToJsonElement(valueSerializer, snapshot.value))
                    "ready"
                }
                is Loading -> {
                    snapshot.prev?.let { put("prev", json.encodeToJsonElement(valueSerializer, it)) }
                    "loading"
                }
                is Updating -> {
                    put("value", json.encodeToJsonElement(valueSerializer, snapshot.value))
                    snapshot.prev?.let { put("prev", json.encodeToJsonElement(valueSerializer, it)) }
                    "updating"
                }
                is Failure -> {
                    put("failure", json.encodeToJsonElement(errorSerializer, snapshot.failure))
                    snapshot.prev?.let { put("prev", json.encodeToJsonElement(valueSerializer, it)) }
                    "failure"
                }
                is Dirty -> {
                    put("value", json.encodeToJsonElement(valueSerializer, snapshot.value))
                    snapshot.prev?.let { put("prev", json.encodeToJsonElement(valueSerializer, it)) }
                    put("kind", encodeKind(json, snapshot.kind))
                    snapshot.dirtyAt?.let { put("dirtyAt", it.toString()) }
                    "dirty"
                }
            }
            put("state", state)
        }
        output.encodeJsonElement(document)
    }

    override fun deserialize(decoder: Decoder): StatefulData<T, E> {
        val input = decoder as? JsonDecoder ?: throw SerializationException("StatefulData requires JSON")
        val json = input.json
        val document = input.decodeJsonElement() as? JsonObject
            ?: throw SerializationException("Expected a StatefulData JSON object")
        if (document["version"] != JsonPrimitive(1)) {
            throw SerializationException("Unsupported StatefulData JSON version")
        }
        val sequence = document["sequence"]?.let {
            (it as? JsonPrimitive)?.takeUnless { primitive -> primitive.isString }?.longOrNull
                ?: throw SerializationException("Expected an integer sequence")
        }
        val updatedAt = document.instant("updatedAt")
        val previous = document["prev"]?.let { json.decodeFromJsonElement(valueSerializer, it) }
            ?.let { Ready<T, E>(it) }
        return when (val state = document.required("state").asString("state")) {
            "uninitialized" -> Uninitialized(sequence, updatedAt)
            "empty" -> Empty(sequence, updatedAt)
            "ready" -> Ready(document.decodeValue(json), sequence, updatedAt)
            "loading" -> Loading(previous, sequence = sequence, updatedAt = updatedAt)
            "updating" -> Updating(document.decodeValue(json), previous, sequence = sequence, updatedAt = updatedAt)
            "failure" -> Failure(
                json.decodeFromJsonElement(errorSerializer, document.required("failure")),
                previous,
                sequence,
                updatedAt,
            )
            "dirty" -> Dirty(
                document.decodeValue(json),
                previous,
                decodeKind(json, document.required("kind")),
                document.instant("dirtyAt"),
                sequence,
                updatedAt,
            )
            else -> throw SerializationException("Unknown StatefulData state: $state")
        }
    }

    private fun JsonObject.decodeValue(json: Json): T =
        json.decodeFromJsonElement(valueSerializer, required("value"))

    private fun encodeKind(json: Json, kind: DirtyKind): JsonElement = when (kind) {
        EditedDirty -> JsonPrimitive("edited")
        ValidatedDirty -> JsonPrimitive("validated")
        CachedDirty -> JsonPrimitive("cached")
        else -> buildJsonObject {
            put("custom", json.encodeToJsonElement(customKindSerializer(json), kind))
        }
    }

    private fun decodeKind(json: Json, kind: JsonElement): DirtyKind = when (kind) {
        JsonPrimitive("edited") -> EditedDirty
        JsonPrimitive("validated") -> ValidatedDirty
        JsonPrimitive("cached") -> CachedDirty
        is JsonObject -> json.decodeFromJsonElement(customKindSerializer(json), kind.required("custom"))
        else -> throw SerializationException("Unknown StatefulData dirty kind")
    }

    @OptIn(ExperimentalSerializationApi::class)
    private fun customKindSerializer(json: Json): KSerializer<DirtyKind> =
        json.serializersModule.getContextual(DirtyKind::class)
            ?: throw SerializationException("Register a contextual DirtyKind serializer for custom dirty kinds")

    private fun JsonObject.required(name: String): JsonElement =
        this[name] ?: throw SerializationException("Missing StatefulData field: $name")

    private fun JsonObject.instant(name: String): Instant? = this[name]?.let {
        Instant.parse(it.asString(name))
    }

    private fun JsonElement.asString(name: String): String =
        (this as? JsonPrimitive)?.takeIf { it.isString }?.content
            ?: throw SerializationException("Expected a string for $name")
}
