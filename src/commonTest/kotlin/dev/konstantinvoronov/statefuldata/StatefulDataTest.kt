// Copyright (c) 2025 Konstantin Voronov. Licensed under the MIT License.
package dev.konstantinvoronov.statefuldata

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.datetime.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame

class StatefulDataTest {
    private enum class Problem { Offline }
    private object ConflictDirty : DirtyKind

    @Test
    fun loadingAndFailureInheritUpdatedAtAndAcceptExplicitOverrides() {
        val backendTime = Instant.parse("2025-12-02T00:00:00Z")
        val localTime = Instant.parse("2025-12-03T00:00:00Z")
        val ready = Ready<String, Problem>("saved", sequence = 1, updatedAt = backendTime)
        val cached = ready.toDirty("saved", CachedDirty, updatedAt = ready.updatedAt)
        val loading = cached.toLoading()
        val failure = loading.toFailure(Problem.Offline)
        val updating = failure.toUpdating("edited", updatedAt = localTime)

        assertEquals(backendTime, cached.updatedAt)
        assertEquals("saved", loading.prev)
        assertEquals(backendTime, loading.updatedAt)
        assertEquals(3L, loading.sequence)
        assertEquals(localTime, cached.toLoading(updatedAt = localTime).updatedAt)
        assertEquals(backendTime, cached.toLoading(updatedAt = null).updatedAt)
        assertEquals("saved", failure.prev)
        assertEquals(backendTime, failure.updatedAt)
        assertEquals(4L, failure.sequence)
        assertEquals(backendTime, loading.toFailure(Problem.Offline, updatedAt = null).updatedAt)
        assertEquals(localTime, loading.toFailure(Problem.Offline, updatedAt = localTime).updatedAt)
        assertEquals(localTime, updating.updatedAt)
        assertNull(ready.toDirty("saved", CachedDirty).updatedAt)
        assertNull(ready.toUpdating("edited").updatedAt)
        assertNull(Failure(Problem.Offline, previous = ready).updatedAt)
        assertNull(Loading(previous = ready).updatedAt)
        assertNull(Ready<String, Problem>("saved").toLoading().updatedAt)
        assertNull(Uninitialized<String, Problem>().toFailure(Problem.Offline).updatedAt)
    }

    @Test
    fun everyVariantCanCarryAnExplicitSequence() {
        val snapshots = listOf<StatefulData<String, Problem>>(
            Uninitialized(sequence = 0),
            Dirty("cached", kind = CachedDirty, sequence = 1),
            Loading(sequence = 2),
            Ready("fresh", sequence = 3),
            Updating("edited", sequence = 4),
            Failure(Problem.Offline, sequence = 5),
            Empty(sequence = 6),
        )

        assertEquals((0L..6L).toList(), snapshots.map { it.sequence })
    }

    @Test
    fun producersCanOrderCachedLoadingAndFreshSnapshots() {
        val cached: StatefulData<String, Problem> = Dirty(
            "cached",
            kind = CachedDirty,
            sequence = 10,
        )
        val loading = cached.toLoading()
        val fresh = loading.toNewValue("fresh")
        val edited = fresh.toDirty("edited")
        val updating = edited.toUpdating("sending")
        val failed = updating.toFailure(Problem.Offline)

        val outOfOrder = listOf(failed, fresh, cached, updating, loading, edited)
        assertEquals(
            listOf(cached, loading, fresh, edited, updating, failed),
            outOfOrder.sortedBy { it.sequence },
        )
        assertEquals("cached", loading.prev)
        assertEquals("fresh", edited.prev)
        assertEquals("sending", failed.prev)
        assertEquals((10L..15L).toList(), outOfOrder.map { it.sequence }.sortedBy { it })
    }

    @Test
    fun replacementValueUsesItsSuppliedTimestampAndSequenceOverride() {
        val originalTime = Instant.parse("2025-12-02T00:00:00Z")
        val replacementTime = Instant.parse("2025-12-03T00:00:00Z")
        val ready = Ready<String, Problem>("saved", sequence = 5, updatedAt = originalTime)
        val loading = ready.toLoading()

        assertNull(loading.toNewValue("fresh").updatedAt)
        val fresh = loading.toNewValue("fresh", sequence = 20, updatedAt = replacementTime)
        assertEquals("fresh", fresh.value)
        assertEquals(20L, fresh.sequence)
        assertEquals(replacementTime, fresh.updatedAt)
        assertEquals(originalTime, loading.updatedAt)
        assertNull(fresh.toLoading(sequence = null).sequence)
    }

    @Test
    fun sequenceAdvancementRejectsOverflow() {
        val ready = Ready<String, Problem>("saved", sequence = Long.MAX_VALUE)
        assertFailsWith<IllegalStateException> { ready.toLoading() }
    }

    @Test
    fun omittingTheSequenceLeavesTheNewSnapshotUnsequenced() {
        val ready = Ready<String, Problem>("saved", sequence = 42)
        val initial = Uninitialized<String, Problem>()
        val unsequenced = listOf(
            Uninitialized<String, Problem>(),
            Empty(),
            Ready("saved"),
            Loading(previous = ready),
            Dirty("edited", previous = ready),
            Updating("sending", previous = ready),
            Failure(Problem.Offline, previous = ready),
            initial.toLoading(),
            initial.toDirty("edited"),
            initial.toUpdating("sending"),
            initial.toFailure(Problem.Offline),
            initial.toNewValue("fresh"),
        )
        for (snapshot in unsequenced) {
            assertNull(snapshot.sequence)
        }
        assertEquals(42L, ready.sequence)
    }

    @Test
    fun eitherRoutesAllSevenVariantsAndKeepsTheTypedFailure() {
        val empty: StatefulData<String, Problem> = Empty()
        val initial: StatefulData<String, Problem> = Uninitialized()
        val ready: StatefulData<String, Problem> = Ready("saved")
        val dirty = ready.toDirty("edited")
        val updating = dirty.toUpdating("sending")
        val loading = updating.toLoading()
        val failure = loading.toFailure(Problem.Offline)
        val unavailable = initial.toFailure(Problem.Offline)

        for (state in listOf(initial, empty, initial.toLoading(), unavailable)) {
            assertNull(state.valueOrNull())
            assertEquals(
                if (state === unavailable) Problem.Offline else null,
                state.either({ error("Expected no value") }, { it }),
            )
        }

        for ((state, expected) in listOf(
            ready to "saved",
            dirty to "edited",
            updating to "sending",
            loading to "sending",
            failure to "sending",
        )) {
            assertEquals(expected, state.valueOrNull())
            assertEquals(expected, state.either({ it }, { error("Expected a value") }))
        }
        assertSame(Problem.Offline, failure.failure)
    }

    @Test
    fun cachedAndEditedValuesCarryProvenanceAndPreviousPayloads() {
        val dirtyAt = Instant.parse("2025-12-02T00:00:00Z")
        val ready: StatefulData<String, Problem> = Ready("saved")
        val cached = ready.toDirty("cached", CachedDirty, dirtyAt)
        val edited = cached.toDirty("edited")
        val validated = edited.toDirty("valid", ValidatedDirty)
        val conflict = validated.toDirty("conflict", ConflictDirty)
        val updating = conflict.toUpdating("sending")

        assertSame(CachedDirty, cached.kind)
        assertEquals(dirtyAt, cached.dirtyAt)
        assertEquals("saved", cached.prev)
        assertSame(EditedDirty, edited.kind)
        assertEquals("cached", edited.prev)
        assertSame(ValidatedDirty, validated.kind)
        assertSame(ConflictDirty, conflict.kind)
        assertEquals("conflict", updating.prev)
        assertEquals("sending", updating.toFailure(Problem.Offline).toLoading().prev)
    }

    @Test
    fun nullableCurrentPayloadsFollowTheDartTransitionRules() {
        val saved: StatefulData<String?, Problem> = Ready("saved")
        val readyNull: StatefulData<String?, Problem> = Ready(null)
        val dirtyNull = saved.toDirty(null)
        val updatingNull = saved.toUpdating(null)

        for (state in listOf(readyNull, dirtyNull, updatingNull)) {
            assertEquals("value branch", state.either(
                {
                    assertNull(it)
                    "value branch"
                },
                { error("Expected a current payload") },
            ))
        }
        assertNull(readyNull.toLoading().prev)
        assertEquals("saved", dirtyNull.toLoading().prev)
        assertEquals("saved", dirtyNull.toFailure(Problem.Offline).prev)
        assertEquals("saved", updatingNull.toLoading().prev)
        assertEquals("saved", updatingNull.toDirty("edited").prev)
        assertEquals("saved", updatingNull.toUpdating("retry").prev)
        assertNull(updatingNull.toFailure(Problem.Offline).prev)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun asyncLookupReusesUncachedLoadsAndReturnsCachedOrOptimisticValuesImmediately() {
        val pending = CompletableDeferred<String>()
        val initial: StatefulData<String, Problem> = Uninitialized()
        val loading = initial.toLoading(future = pending, completer = pending)
        assertSame(pending, loading.future)
        assertSame(pending, loading.completer)
        assertSame(pending, loading.deferredValueOrNull())

        val cached = initial.toDirty("cached", CachedDirty)
        val refresh = cached.toLoading(future = pending)
        val updating = cached.toUpdating("edited", future = pending, completer = pending)
        assertEquals("cached", refresh.deferredValueOrNull().getCompleted())
        assertEquals("edited", updating.deferredValueOrNull().getCompleted())
        assertSame(pending, updating.future)
        assertSame(pending, updating.completer)
        assertFalse(pending.isCompleted)

        pending.complete("fresh")
        assertEquals("fresh", loading.deferredValueOrNull().getCompleted())
        assertNull(initial.toLoading().deferredValueOrNull().getCompleted())
        assertNull(initial.toFailure(Problem.Offline).deferredValueOrNull().getCompleted())
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun asyncLookupPreservesTheFailureOfTheSharedLoad() {
        val pending = CompletableDeferred<String>()
        val loading = Loading<String, Problem>(future = pending)
        val exception = IllegalStateException("request failed")
        pending.completeExceptionally(exception)
        assertSame(exception, assertFailsWith<IllegalStateException> {
            loading.deferredValueOrNull().getCompleted()
        })
    }
}
