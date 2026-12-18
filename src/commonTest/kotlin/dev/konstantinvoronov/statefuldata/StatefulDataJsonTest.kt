// Copyright (c) 2025 Konstantin Voronov. Licensed under the MIT License.
package dev.konstantinvoronov.statefuldata

import kotlinx.coroutines.CompletableDeferred
import kotlinx.datetime.Instant
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerializationException
import kotlinx.serialization.builtins.nullable
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertSame

class StatefulDataJsonTest {
    private val codec = StatefulDataJson(String.serializer().nullable, Int.serializer())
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
            val restored = codec.decode(codec.encode(state))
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
            val restored = codec.decode(codec.encode(state))
            assertEquals("current null", restored.either(
                onValue = {
                    assertNull(it)
                    "current null"
                },
                onNoValue = { error("The current value is present and null") },
            ))
        }
        val dirty = assertIs<Dirty<String?, Int>>(codec.decode(codec.encode(states[1])))
        assertEquals("before", dirty.prev)
        val failedUpdate = base.toUpdating(null).toFailure(503)
        assertNull(assertIs<Failure<String?, Int>>(codec.decode(codec.encode(failedUpdate))).prev)
    }

    @Test
    fun customDirtyKindsRequireAnExplicitSerializer() {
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
        val custom = StatefulDataJson(String.serializer().nullable, Int.serializer(), kinds)
        val dirty = Dirty<String?, Int>("saved", kind = Conflict)
        val encoded = custom.encode(dirty)
        assertSame(Conflict, assertIs<Dirty<String?, Int>>(custom.decode(encoded)).kind)
        assertFailsWith<SerializationException> { codec.encode(dirty) }
        assertFailsWith<SerializationException> { codec.decode(encoded) }
    }

    @Test
    fun rejectsUnsupportedVersionsAndMissingCurrentPayload() {
        assertFailsWith<SerializationException> {
            codec.decode("""{"version":2,"state":"empty"}""")
        }
        assertFailsWith<SerializationException> {
            codec.decode("""{"version":1,"state":"ready"}""")
        }
    }
}
