# StatefulData

A standalone Kotlin Multiplatform port of Konstantin Voronov’s [stateful_data 1.0.7](https://github.com/konstantinvoronov/stateful_data) for modeling a payload’s lifecycle. The core lives in `commonMain` and builds for JVM and iOS. Android apps can use the JVM artifact. See [LICENSE](LICENSE) for the upstream MIT terms.

## Installation

Add the dependency to `commonMain` in a Kotlin Multiplatform project or to the dependencies block in a JVM or Android project. Resolve it from Maven Central.

```kotlin
implementation("io.github.konstantinvoronov:stateful-data:0.2.0")
```

The JVM artifact targets Java 17 for JVM and Android consumers. It also includes the Kotlin/Native variants for iOS devices and simulators.

## Lifecycle in action

```kotlin
import dev.konstantinvoronov.statefuldata.*
import kotlinx.datetime.Instant

enum class UserError { Offline }

val saved: StatefulData<String, UserError> = Ready(
    "Ada",
    sequence = 40,
    updatedAt = Instant.parse("2025-12-02T09:00:00Z"),
)
val cached = saved.toDirty("Ada", kind = CachedDirty, updatedAt = saved.updatedAt)
val refreshing = cached.toLoading()
val fresh = refreshing.toNewValue(
    "Ada Lovelace",
    updatedAt = Instant.parse("2025-12-02T10:00:00Z"),
)
// cached.sequence == 41L, refreshing.sequence == 42L, fresh.sequence == 43L
```

## Core states

| State | When to use it |
| --- | --- |
| `Uninitialized` | The first load has yet to start. |
| `Loading` | A read is in progress. `prev` can keep existing data visible during a refresh. |
| `Empty` | A completed read found no data. |
| `Ready` | The current payload is available. |
| `Dirty` | The payload is a local edit or comes from a cache. |
| `Updating` | A write is in progress. Show the proposed value and keep `prev` if needed. |
| `Failure` | An operation failed. The typed error and the previous payload are both accessible. |

Use an exhaustive `when` when each state needs different treatment, or `either` when you only need to know whether there is a payload. See the [API reference](API.md) for nullable payloads, previous-value selection, and shared in-flight loads.

## Local edits, validation, and saves

`EditedDirty` is the default for an unsaved edit. Use `ValidatedDirty` after local validation and `CachedDirty` for a value read from storage. Apps can implement `DirtyKind` for additional reasons such as a conflict.

```kotlin
val edited = fresh.toDirty("Ada Byron")
val validated = edited.toDirty(edited.value, kind = ValidatedDirty)
val saving = validated.toUpdating(validated.value)
val savedByServer = saving.toNewValue("Ada Byron") // Use the server's accepted value.
val failedSave = saving.toFailure(UserError.Offline) // Alternative when the write fails.
```

A failed save can still display the attempted value. If your app rolls back instead, keep the last confirmed snapshot in the controller and choose it explicitly.

## Sequence and update time

- `sequence: Long?` orders snapshots. Constructors default to null. Each transition, including `toNewValue`, advances a non-null sequence by one and leaves an unsequenced snapshot unsequenced. Pass `sequence` explicitly to override that default. Producers coordinate concurrent emissions and handle stale or duplicate results.
- `updatedAt: kotlinx.datetime.Instant?` can come from the backend or describe an update in the app. `toLoading()` and `toFailure()` inherit the receiver’s timestamp when the argument is omitted or null. Pass a non-null timestamp to override it. Constructors and the helpers that take a new payload (`toNewValue`, `toUpdating`, and `toDirty`) default to null. `dirtyAt` describes when a value became dirty.

`toNewValue` returns a `Ready` snapshot with the replacement payload. In the example, the cached and loading snapshots reuse the original payload’s update time and the fresh snapshot takes the time supplied with the replacement.

## How to use it across layers

### Repository

Translate storage and transport outcomes into app types. If the repository returns lifecycle values directly, use `Dirty(kind = CachedDirty)` for a cache hit, `Ready` for confirmed data, `Empty` for a confirmed absence, and `Failure` for a typed error. The producer that owns the stream assigns its sequence. In the example below that producer is the controller, and the repository supplies the payload and any backend timestamp.

### Controller

Keep one current snapshot per resource. Seed its sequence to enable ordering, then derive each transition from the latest snapshot. If several coroutines can write, protect the read, transition, and publication with the same `Mutex`.

The example shows two patterns with one controller. `rename` serializes local edits with the latest snapshot. `refresh` records the sequence of its loading snapshot, fetches outside the mutex, and checks that sequence again before committing either success or failure.

```kotlin
import dev.konstantinvoronov.statefuldata.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.datetime.Instant

data class User(val name: String)
data class FetchedUser(val user: User, val updatedAt: Instant?)
enum class ProfileError { Offline }
typealias ProfileState = StatefulData<User, ProfileError>

class OfflineException : Exception()

fun interface UserRepository {
    suspend fun fetch(): FetchedUser
}

class ProfileController(private val repository: UserRepository) {
    private val mutex = Mutex()
    private val current = MutableStateFlow<ProfileState>(Uninitialized(sequence = 0))
    val state = current.asStateFlow()

    suspend fun rename(name: String) = mutex.withLock {
        val snapshot = current.value
        val user = snapshot.valueOrNull() ?: return@withLock
        current.value = snapshot.toDirty(user.copy(name = name))
    }

    suspend fun refresh() {
        val loading = mutex.withLock {
            val snapshot = current.value
            snapshot.toLoading()
                .also { current.value = it }
        }

        try {
            val fetched = repository.fetch()
            mutex.withLock {
                if (current.value.sequence == loading.sequence) {
                    current.value = loading.toNewValue(fetched.user, updatedAt = fetched.updatedAt)
                }
            }
        } catch (_: OfflineException) {
            mutex.withLock {
                if (current.value.sequence == loading.sequence) {
                    current.value = loading.toFailure(ProfileError.Offline)
                }
            }
        }
    }
}
```

- **Serialize edits.** Locking only the assignment would let two writers derive the same next sequence from the same old snapshot. The lock covers the full read and write.
- **Discard an outdated result.** If read A publishes loading at sequence 1 and read B publishes loading at sequence 2, A's result is dropped. B's result can publish at sequence 3 if nothing else changed. A local rename also invalidates an in-flight refresh under this policy. If a result may still apply after intervening edits, use a separate request token and define how to merge the result.
- **Keep sequence comparisons local.** Compare snapshots from the same producer and resource. Keep sequence overrides out of this controller, since its equality check assumes a sequence is never reused. `StateFlow` gives observers the latest state and can skip intermediate snapshots for slow collectors.

### UI

Let the screen decide how to present each lifecycle state. A loading snapshot with a previous user can show that user with a refresh indicator. A failure with a previous user can show the data and an error together. Use `either` for views that only need a value or a fallback.

```kotlin
fun profileTitle(state: ProfileState): String = state.either(
    onValue = { it.name },
    onNoValue = { error -> if (error == ProfileError.Offline) "Offline" else "Profile" },
)
```

## Store and restore a snapshot

When upgrading from 0.1.2, replace calls to `StatefulDataJson` with the extensions below or the explicit serializer API. Saved JSON from 0.1.2 works with either approach.

Use `encode()` and `StatefulData.decode<T, E>()` with types supported by Kotlin Serialization. The round trip restores the exact variant and its fields, including the previous payload in `prev`, the failure, the dirty reason, and sequence and timestamps.

```kotlin
import dev.konstantinvoronov.statefuldata.*

fun main() {
    val state = Ready<String, Int>("Ada", sequence = 7).toDirty("Ada Lovelace")
    val stored = state.encode() // Write the string to your storage.
    val restored = StatefulData.decode<String, Int>(stored)

    check(restored is Dirty)
    check(restored.value == "Ada Lovelace")
    check(restored.prev == "Ada")
    check(restored.sequence == 8L)
}
```

If you already supply payload and error serializers, see the [explicit serializer example](API.md#explicit-serializers).

For custom dirty kinds, register a contextual serializer for `DirtyKind` in a `Json` instance and pass it to both functions. A restored `Loading` or `Updating` has null `future` and `completer`. If a request was in progress when the snapshot was saved, the app decides whether to restart it.

## Build and test

Install JDK 17 for the JVM toolchain, then run `./gradlew jvmTest`. Gradle itself can run on a newer supported JDK. On Apple silicon with Xcode, run `./gradlew iosSimulatorArm64Test` to execute the same common tests on the iOS simulator.

## Local publication

Run `./gradlew publishToMavenLocal -PreleaseVersion=<version>` on a Mac to install the JVM and iOS artifacts locally. Replace `<version>` with the version you want to test. The coordinates are `io.github.konstantinvoronov:stateful-data:<version>`. Use `-PreleaseGroup=<group>` to select a different publisher namespace.
