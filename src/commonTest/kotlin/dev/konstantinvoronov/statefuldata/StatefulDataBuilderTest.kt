// Copyright (c) 2025 Konstantin Voronov. Licensed under the MIT License.
package dev.konstantinvoronov.statefuldata

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class StatefulDataBuilderTest {
    private val ready = Ready<String, String>("cached")

    @Test
    fun routesEveryVariantAndPassesProgressAndErrorsAlongsideTheValue() {
        val expected = listOf(
            Uninitialized<String, String>() to "loading",
            Loading<String, String>() to "loading",
            ready.toLoading() to "cached,true,null",
            ready to "cached,false,null",
            ready.toDirty("edited") to "edited,false,null",
            ready.toUpdating("pending") to "pending,true,null",
            ready.toFailure("offline") to "cached,false,offline",
            Failure<String, String>("offline") to "failure:offline",
            Empty<String, String>() to "empty",
        )
        for ((snapshot, presentation) in expected) {
            assertEquals(presentation, snapshot.statefulBuilder(
                shimmer = { "loading" },
                builder = { value, inProgress, error -> "$value,$inProgress,$error" },
                failureBuilder = { "failure:$it" },
                emptyBuilder = { "empty" },
            ))
        }
    }

    @Test
    fun acceptsNullablePayloadsAndNullablePresentationResults() {
        val readyNull = Ready<String?, String>(null)
        val rendered = readyNull.statefulBuilder(
            shimmer = { error("Unexpected shimmer") },
            builder = { value, _, _ -> value },
            failureBuilder = { error("Unexpected failure") },
            emptyBuilder = { error("Unexpected empty") },
        )
        assertNull(rendered)

        val loading = ready.toLoading().statefulBuilder(
            shimmer = { error("Unexpected shimmer") },
            builder = { _, _, _ -> null },
            failureBuilder = { error("Unexpected failure") },
            emptyBuilder = { error("Unexpected empty") },
        )
        assertNull(loading)
    }

    @Test
    fun flowEmitsOnlyPresentationsForActualSnapshots() = runTest {
        val presentations = flowOf(ready, Uninitialized<String, String>(), ready.toFailure("offline"))
            .statefulBuilder(
                shimmer = { "loading" },
                builder = { value, _, error -> "$value:$error" },
                failureBuilder = { "failure:$it" },
                emptyBuilder = { "empty" },
            )
            .toList()

        assertEquals(listOf("cached:null", "loading", "cached:offline"), presentations)
    }

    @Test
    fun flowSubscribesToAHotSourceBeforeWaitingForTheFirstSnapshot() = runTest {
        val snapshots = MutableSharedFlow<StatefulData<String, String>>()
        val firstPresentation = async(start = CoroutineStart.UNDISPATCHED) {
            // An intermediate Flow operator can hide the original SharedFlow.
            snapshots.map { it }.statefulBuilder(
                shimmer = { "loading" },
                builder = { value, _, _ -> value },
                failureBuilder = { "failure" },
                emptyBuilder = { "empty" },
            ).first()
        }

        assertEquals(1, snapshots.subscriptionCount.value)
        snapshots.emit(ready)
        assertEquals("cached", firstPresentation.await())
    }
}
