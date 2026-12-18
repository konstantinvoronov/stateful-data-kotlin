// Copyright (c) 2025 Konstantin Voronov. Licensed under the MIT License.
package dev.konstantinvoronov.statefuldata

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Deferred
import kotlinx.datetime.Instant
import kotlinx.serialization.Serializable

/** The lifecycle of a payload [T] with a domain failure of type [E]. */
@Serializable(with = StatefulDataSerializer::class)
sealed class StatefulData<T, E : Any>(
    /** Order of this snapshot, or null when unspecified. */
    val sequence: Long?,
    /** Optional timestamp supplied by the caller for the current payload. */
    val updatedAt: Instant?,
) {
    companion object {}

    abstract val value: T?

    /**
     * Handles the current payload or a non-null previous payload. A current payload in
     * [Ready], [Dirty], or [Updating] can itself be null when [T] is nullable.
     */
    fun <R> either(onValue: (T) -> R, onNoValue: (E?) -> R): R = when (this) {
        is Ready -> onValue(value)
        is Dirty -> onValue(value)
        is Updating -> onValue(value)
        is Loading -> if (prev != null) onValue(prev) else onNoValue(null)
        is Failure -> if (prev != null) onValue(prev) else onNoValue(failure)
        is Uninitialized, is Empty -> onNoValue(null)
    }

    fun valueOrNull(): T? = value

    /** A load with no previous payload reuses its in-flight result. */
    fun deferredValueOrNull(): Deferred<T?> = when (this) {
        is Loading -> when {
            prev != null -> CompletableDeferred<T?>(prev)
            future != null -> future
            else -> CompletableDeferred<T?>(value = null)
        }
        else -> CompletableDeferred<T?>(value)
    }

    /** Start loading with the previous value and this snapshot's timestamp by default. */
    fun toLoading(
        future: Deferred<T>? = null,
        completer: CompletableDeferred<T>? = null,
        sequence: Long? = nextSequence(),
        updatedAt: Instant? = null,
    ): Loading<T, E> = Loading(this, future, completer, sequence, updatedAt ?: this.updatedAt)

    fun toUpdating(
        newValue: T,
        future: Deferred<T>? = null,
        completer: CompletableDeferred<T>? = null,
        sequence: Long? = nextSequence(),
        updatedAt: Instant? = null,
    ): Updating<T, E> = Updating(newValue, this, future, completer, sequence, updatedAt)

    fun toDirty(
        newValue: T,
        kind: DirtyKind = EditedDirty,
        dirtyAt: Instant? = null,
        sequence: Long? = nextSequence(),
        updatedAt: Instant? = null,
    ): Dirty<T, E> = Dirty(newValue, this, kind, dirtyAt, sequence, updatedAt)

    /** Record a failure with the previous value and this snapshot's timestamp by default. */
    fun toFailure(
        failure: E,
        sequence: Long? = nextSequence(),
        updatedAt: Instant? = null,
    ): Failure<T, E> = Failure(failure, this, sequence, updatedAt ?: this.updatedAt)

    /** Replace the payload with a ready value and optional caller-supplied timestamp. */
    fun toNewValue(
        newValue: T,
        sequence: Long? = nextSequence(),
        updatedAt: Instant? = null,
    ): Ready<T, E> = Ready(newValue, sequence, updatedAt)

    private fun nextSequence(): Long? = sequence?.let {
        check(it < Long.MAX_VALUE) { "Sequence cannot advance past Long.MAX_VALUE" }
        it + 1
    }
}

/** No load has been attempted. */
class Uninitialized<T, E : Any>(
    sequence: Long? = null,
    updatedAt: Instant? = null,
) : StatefulData<T, E>(sequence, updatedAt) {
    override val value: T? get() = null
}

/** A load is in progress. [prev] carries the best available previous payload. */
class Loading<T, E : Any>(
    previous: StatefulData<T, E>? = null,
    val future: Deferred<T>? = null,
    val completer: CompletableDeferred<T>? = null,
    sequence: Long? = null,
    updatedAt: Instant? = null,
) : StatefulData<T, E>(sequence, updatedAt) {
    val prev: T? = previous.previousValue()
    override val value: T? get() = prev
}

/** The resource is known to be empty. */
class Empty<T, E : Any>(
    sequence: Long? = null,
    updatedAt: Instant? = null,
) : StatefulData<T, E>(sequence, updatedAt) {
    override val value: T? get() = null
}

/** The current payload was loaded successfully. */
class Ready<T, E : Any>(
    override val value: T,
    sequence: Long? = null,
    updatedAt: Instant? = null,
) : StatefulData<T, E>(sequence, updatedAt)

/** The current payload is being sent to the backend. */
class Updating<T, E : Any>(
    override val value: T,
    previous: StatefulData<T, E>? = null,
    val future: Deferred<T>? = null,
    val completer: CompletableDeferred<T>? = null,
    sequence: Long? = null,
    updatedAt: Instant? = null,
) : StatefulData<T, E>(sequence, updatedAt) {
    val prev: T? = previous.previousValue()
}

/** An operation failed with a typed failure and possibly a retained payload. */
class Failure<T, E : Any>(
    val failure: E,
    previous: StatefulData<T, E>? = null,
    sequence: Long? = null,
    updatedAt: Instant? = null,
) : StatefulData<T, E>(sequence, updatedAt) {
    val prev: T? = previous.previousValue(fallingBackFromUpdate = false)
    override val value: T? get() = prev
}

/** The current payload is cached or has local edits. */
class Dirty<T, E : Any>(
    override val value: T,
    previous: StatefulData<T, E>? = null,
    val kind: DirtyKind = EditedDirty,
    val dirtyAt: Instant? = null,
    sequence: Long? = null,
    updatedAt: Instant? = null,
) : StatefulData<T, E>(sequence, updatedAt) {
    val prev: T? = previous.previousValue()
}

private fun <T, E : Any> StatefulData<T, E>?.previousValue(
    fallingBackFromUpdate: Boolean = true,
): T? = when (this) {
    is Dirty -> value ?: prev
    // Failure treats an explicit null update as absence instead of restoring prev.
    is Updating -> if (fallingBackFromUpdate) value ?: prev else value
    else -> this?.value
}
