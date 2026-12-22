// Copyright (c) 2025 Konstantin Voronov. Licensed under the MIT License.
package dev.konstantinvoronov.statefuldata

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

/**
 * Builds a presentation from the lifecycle snapshot using the same callback mapping
 * as Flutter's StatefulDataBuilder. A retained payload can be displayed with
 * progress or a typed error.
 */
fun <T, E : Any, R> StatefulData<T, E>.statefulBuilder(
    shimmer: () -> R,
    builder: (value: T, inProgress: Boolean, error: E?) -> R,
    failureBuilder: (error: E) -> R,
    emptyBuilder: () -> R,
): R = when (this) {
    is Uninitialized -> shimmer()
    is Loading -> when (val previous = prev) {
        null -> shimmer()
        else -> builder(previous, true, null)
    }
    is Ready -> builder(value, false, null)
    is Dirty -> builder(value, false, null)
    is Updating -> builder(value, true, null)
    is Failure -> when (val previous = prev) {
        null -> failureBuilder(failure)
        else -> builder(previous, false, failure)
    }
    is Empty -> emptyBuilder()
}

/** Builds a presentation for each incoming snapshot. The UI owns its initial presentation. */
fun <T, E : Any, R> Flow<StatefulData<T, E>>.statefulBuilder(
    shimmer: () -> R,
    builder: (value: T, inProgress: Boolean, error: E?) -> R,
    failureBuilder: (error: E) -> R,
    emptyBuilder: () -> R,
): Flow<R> = map { snapshot ->
    snapshot.statefulBuilder(shimmer, builder, failureBuilder, emptyBuilder)
}
