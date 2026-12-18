// Copyright (c) 2025 Konstantin Voronov. Licensed under the MIT License.
package dev.konstantinvoronov.statefuldata

import kotlinx.coroutines.CompletableDeferred
import kotlinx.datetime.Instant
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.nullable
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.SerializationException
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.Json
import kotlinx.serialization.modules.SerializersModule
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertSame

class StatefulDataSerializationTest {
    private val time = Instant.parse("2026-12-18T12:00:00Z")
    private object Conflict : DirtyKind

    @Test
    fun restoresEveryVariantWithItsPreviousPayloadAndMetadata() {
        val ready = Ready<String?, Int>("before", sequence = 4, updatedAt = time)
        val pending = CompletableDeferred<String?>()
        val states = listOf(
            Uninitialized<String?, Int>(),
            Empty(),
            ready,
            ready.toLoading(pending, pending, updatedAt = time),
            ready.toDirty("cached", CachedDirty, dirtyAt = time, updatedAt = time),
            ready.toUpdating("editing", pending, pending),
            ready.toFailure(503),
        )

        for (state in states) {
            val restored = StatefulData.decode<String?, Int>(state.encode())
            assertEquals(state.value, restored.value)
            assertEquals(state.sequence, restored.sequence)
            assertEquals(state.updatedAt, restored.updatedAt)

            when (state) {
                is Uninitialized -> assertIs<Uninitialized<String?, Int>>(restored)
                is Empty -> assertIs<Empty<String?, Int>>(restored)
                is Ready -> assertIs<Ready<String?, Int>>(restored)
                is Loading -> with(assertIs<Loading<String?, Int>>(restored)) {
                    assertEquals(state.prev, prev)
                    assertNull(future)
                    assertNull(completer)
                }
                is Dirty -> with(assertIs<Dirty<String?, Int>>(restored)) {
                    assertEquals(state.prev, prev)
                    assertEquals(state.dirtyAt, dirtyAt)
                    assertSame(state.kind, kind)
                }
                is Updating -> with(assertIs<Updating<String?, Int>>(restored)) {
                    assertEquals(state.prev, prev)
                    assertNull(future)
                    assertNull(completer)
                }
                is Failure -> with(assertIs<Failure<String?, Int>>(restored)) {
                    assertEquals(state.prev, prev)
                    assertEquals(state.failure, failure)
                }
            }
        }
    }

    @Test
    fun roundTripsExplicitNullValuesIndependentlyOfPrev() {
        val base = Ready<String?, Int>("before")
        val states = listOf(Ready<String?, Int>(null), base.toDirty(null), base.toUpdating(null))
        for (state in states) {
            val restored = StatefulData.decode<String?, Int>(state.encode())
            assertEquals("current null", restored.either(
                onValue = {
                    assertNull(it)
                    "current null"
                },
                onNoValue = { error("The current value is present and null") },
            ))
        }
        val dirty = assertIs<Dirty<String?, Int>>(StatefulData.decode<String?, Int>(states[1].encode()))
        assertEquals("before", dirty.prev)
        val failedUpdate = base.toUpdating(null).toFailure(503)
        assertNull(assertIs<Failure<String?, Int>>(StatefulData.decode<String?, Int>(failedUpdate.encode())).prev)
    }

    @Test
    fun restoresLegacyCustomDirtyKindWithExplicitSerializers() {
        val kinds = object : KSerializer<DirtyKind> {
            override val descriptor = PrimitiveSerialDescriptor("TestDirtyKind", PrimitiveKind.STRING)
            override fun serialize(encoder: Encoder, value: DirtyKind) {
                check(value === Conflict)
                encoder.encodeString("conflict")
            }

            override fun deserialize(decoder: Decoder): DirtyKind {
                check(decoder.decodeString() == "conflict")
                return Conflict
            }
        }
        val custom = Json { serializersModule = SerializersModule { contextual(DirtyKind::class, kinds) } }
        val legacy = """
            {"version":1,"sequence":8,"value":"edited","prev":"saved","kind":{"custom":"conflict"},"state":"dirty"}
        """.trimIndent()
        val serializer = StatefulData.serializer(String.serializer().nullable, Int.serializer())
        val dirty = assertIs<Dirty<String?, Int>>(custom.decodeFromString(serializer, legacy))

        assertEquals("edited", dirty.value)
        assertEquals("saved", dirty.prev)
        assertEquals(8L, dirty.sequence)
        assertSame(Conflict, dirty.kind)
        assertEquals(legacy, custom.encodeToString(serializer, dirty))
        assertEquals(legacy, dirty.encode(custom))
        assertSame(Conflict, assertIs<Dirty<String?, Int>>(StatefulData.decode<String?, Int>(legacy, custom)).kind)
        assertFailsWith<SerializationException> { dirty.encode() }
        assertFailsWith<SerializationException> { StatefulData.decode<String?, Int>(legacy) }
    }

    @Serializable
    private data class Profile(val name: String)

    @Test
    fun standardKotlinSerializationUsesTheSameVersionedFormat() {
        val legacy = """{"version":1,"sequence":8,"value":{"name":"Ada Lovelace"},"prev":{"name":"Ada"},"kind":"edited","state":"dirty"}"""
        val restored = Json.decodeFromString<StatefulData<Profile, Int>>(legacy)
        val dirty = assertIs<Dirty<Profile, Int>>(restored)
        assertEquals(Profile("Ada Lovelace"), dirty.value)
        assertEquals(Profile("Ada"), dirty.prev)
        assertEquals(legacy, dirty.encode())
        assertEquals(legacy, Json.encodeToString<StatefulData<Profile, Int>>(dirty))
    }

    @Test
    fun rejectsUnsupportedVersionsAndMissingCurrentPayload() {
        assertFailsWith<SerializationException> {
            StatefulData.decode<String?, Int>("""{"version":2,"state":"empty"}""")
        }
        assertFailsWith<SerializationException> {
            StatefulData.decode<String?, Int>("""{"version":1,"state":"ready"}""")
        }
    }
}
