// Copyright (c) 2025 Konstantin Voronov. Licensed under the MIT License.
package dev.konstantinvoronov.statefuldata

import kotlinx.datetime.Instant
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/**
 * Persists a lifecycle snapshot with its current and previous payloads.
 * A restored [Loading] or [Updating] has no live future or completer.
 */
class StatefulDataJson<T, E : Any>(
    private val valueSerializer: KSerializer<T>,
    private val errorSerializer: KSerializer<E>,
    private val dirtyKindSerializer: KSerializer<DirtyKind>? = null,
    private val json: Json = Json,
) {
    fun encode(snapshot: StatefulData<T, E>): String {
        val document = buildJsonObject {
            put("version", 1)
            snapshot.sequence?.let { put("sequence", it) }
            snapshot.updatedAt?.let { put("updatedAt", it.toString()) }
            val state = when (snapshot) {
                is Uninitialized -> "uninitialized"
                is Empty -> "empty"
                is Ready -> {
                    putValue("value", snapshot.value)
                    "ready"
                }
                is Loading -> {
                    snapshot.prev?.let { putValue("prev", it) }
                    "loading"
                }
                is Updating -> {
                    putValue("value", snapshot.value)
                    snapshot.prev?.let { putValue("prev", it) }
                    "updating"
                }
                is Failure -> {
                    put("failure", json.encodeToJsonElement(errorSerializer, snapshot.failure))
                    snapshot.prev?.let { putValue("prev", it) }
                    "failure"
                }
                is Dirty -> {
                    putValue("value", snapshot.value)
                    snapshot.prev?.let { putValue("prev", it) }
                    put("kind", encodeKind(snapshot.kind))
                    snapshot.dirtyAt?.let { put("dirtyAt", it.toString()) }
                    "dirty"
                }
            }
            put("state", state)
        }
        return json.encodeToString(JsonObject.serializer(), document)
    }

    fun decode(encoded: String): StatefulData<T, E> {
        val document = json.decodeFromString(JsonObject.serializer(), encoded)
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
            "ready" -> Ready(document.decodeValue(), sequence, updatedAt)
            "loading" -> Loading(previous, sequence = sequence, updatedAt = updatedAt)
            "updating" -> Updating(document.decodeValue(), previous, sequence = sequence, updatedAt = updatedAt)
            "failure" -> Failure(
                json.decodeFromJsonElement(errorSerializer, document.required("failure")),
                previous,
                sequence,
                updatedAt,
            )
            "dirty" -> Dirty(
                document.decodeValue(),
                previous,
                decodeKind(document.required("kind")),
                document.instant("dirtyAt"),
                sequence,
                updatedAt,
            )
            else -> throw SerializationException("Unknown StatefulData state: $state")
        }
    }

    private fun JsonObjectBuilder.putValue(name: String, value: T) {
        put(name, json.encodeToJsonElement(valueSerializer, value))
    }

    private fun JsonObject.decodeValue(): T = json.decodeFromJsonElement(valueSerializer, required("value"))

    private fun encodeKind(kind: DirtyKind): JsonElement = when (kind) {
        EditedDirty -> JsonPrimitive("edited")
        ValidatedDirty -> JsonPrimitive("validated")
        CachedDirty -> JsonPrimitive("cached")
        else -> buildJsonObject {
            put("custom", json.encodeToJsonElement(customKindSerializer(), kind))
        }
    }

    private fun decodeKind(kind: JsonElement): DirtyKind = when (kind) {
        JsonPrimitive("edited") -> EditedDirty
        JsonPrimitive("validated") -> ValidatedDirty
        JsonPrimitive("cached") -> CachedDirty
        is JsonObject -> json.decodeFromJsonElement(customKindSerializer(), kind.required("custom"))
        else -> throw SerializationException("Unknown StatefulData dirty kind")
    }

    private fun customKindSerializer(): KSerializer<DirtyKind> =
        dirtyKindSerializer ?: throw SerializationException("Custom dirty kinds require a dirtyKindSerializer")

    private fun JsonObject.required(name: String): JsonElement =
        this[name] ?: throw SerializationException("Missing StatefulData field: $name")

    private fun JsonObject.instant(name: String): Instant? = this[name]?.let {
        Instant.parse(it.asString(name))
    }

    private fun JsonElement.asString(name: String): String =
        (this as? JsonPrimitive)?.takeIf { it.isString }?.content
            ?: throw SerializationException("Expected a string for $name")
}
