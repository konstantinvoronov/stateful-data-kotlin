# StatefulData API reference

Import `dev.konstantinvoronov.statefuldata.*`. `StatefulData<T, E : Any>` wraps a payload of type `T` and uses `E` for domain failures. `T` can be nullable. See the [README](README.md) for lifecycle and concurrency examples.

## Lifecycle variants

| Variant | `value` | Other fields |
| --- | --- | --- |
| `Uninitialized<T, E>` | `null` | |
| `Loading<T, E>` | `prev` | `prev`, optional `future` and `completer` |
| `Empty<T, E>` | `null` | |
| `Ready<T, E>` | Current payload | |
| `Dirty<T, E>` | Current payload | `prev`, `kind`, optional `dirtyAt` |
| `Updating<T, E>` | Proposed payload | `prev`, optional `future` and `completer` |
| `Failure<T, E>` | `prev` | Typed `failure` and `prev` |

Every variant has optional `sequence: Long?` and `updatedAt: Instant?`. Constructors default both to null. Transition helpers advance a non-null sequence by one by default, and an explicit sequence overrides the default. `toLoading()` and `toFailure()` inherit the receiver’s `updatedAt` when the argument is omitted or null. A non-null argument overrides it. The helpers that take a new payload (`toNewValue`, `toUpdating`, and `toDirty`) default `updatedAt` to null. `dirtyAt` is specific to `Dirty`.

## Transitions

| Helper | Result |
| --- | --- |
| `toLoading()` | `Loading` with the best available previous value. |
| `toDirty(newValue)` | `Dirty` with a current value and `EditedDirty` by default. Pass `ValidatedDirty`, `CachedDirty`, or an app-defined `DirtyKind` as needed. |
| `toUpdating(newValue)` | `Updating` with the proposed value and previous context. |
| `toFailure(failure)` | `Failure` with the supplied error and previous context. |
| `toNewValue(newValue)` | `Ready` with the replacement value. |

```kotlin
val refreshing = snapshot.toLoading() // Inherits snapshot.updatedAt.
val alsoRefreshing = snapshot.toLoading(updatedAt = null) // Also inherits snapshot.updatedAt.
val failed = refreshing.toFailure(problem, updatedAt = null) // Inherits refreshing.updatedAt.
```

The previous-value rules follow the Dart library. A transition usually takes the source snapshot's current value. When the current value of `Dirty` is null, the transition tries its `prev`. A null `Updating` payload also falls back to `prev` for loading, dirty, and updating transitions. For a failed update, an explicit null attempted value leaves `Failure.prev` null.

## Reading values

- `valueOrNull()` returns the current or available previous value.
- `either(onValue, onNoValue)` calls `onValue` for `Ready`, `Dirty`, and `Updating`, including a current null when `T` is nullable. `Loading` and `Failure` take that same branch if they have a non-null `prev`. In the absence branch, a `Failure` passes its typed error and other variants pass null.
- `deferredValueOrNull()` returns a completed `Deferred` for an immediately available value. A `Loading` without a previous value reuses its `future` when provided. Other absent values produce a completed deferred containing null. To share a manually completed load, supply the same `CompletableDeferred` as `future` and `completer`. The caller owns its completion and cancellation.

## Presentation builders

`snapshot.statefulBuilder(shimmer, builder, failureBuilder, emptyBuilder)` returns the result of one callback. Each callback returns the same caller-selected type. The value callback receives `(value, inProgress, error)`.

| Snapshot | Callback |
| --- | --- |
| `Uninitialized` or `Loading` without `prev` | `shimmer()` |
| `Loading` with `prev` | `builder(prev, true, null)` |
| `Ready` or `Dirty` | `builder(value, false, null)` |
| `Updating` | `builder(value, true, null)` |
| `Failure` with `prev` | `builder(prev, false, failure)` |
| `Failure` without `prev` | `failureBuilder(failure)` |
| `Empty` | `emptyBuilder()` |

For a nullable payload type, a null current value in `Ready`, `Dirty`, or `Updating` still goes to `builder`. The `Flow<StatefulData<T, E>>.statefulBuilder(...)` overload returns one presentation per upstream snapshot. Supply the initial presentation at the UI layer if the source may take time to emit. Upstream exceptions propagate through collection. To render an error with the failure callbacks, emit a typed `Failure` snapshot.

## JSON snapshot persistence

Use `snapshot.encode()` and `StatefulData.decode<T, E>(text)`. Both accept an optional `Json` instance. Kotlin Serialization resolves the serializers for `T` and `E`. Use the static type `StatefulData<T, E>` when calling `Json.encodeToString` or `Json.decodeFromString` directly.

The versioned JSON object stores the variant, its current payload where applicable, its `prev` payload when present, and its other data fields. A current null payload and an absent previous payload remain distinct. `prev` is the previous payload held by the Dart model. It carries no snapshot history. Built-in dirty kinds have fixed tags. Custom kinds use a contextual serializer registered for `DirtyKind` in the supplied `Json` instance. Active futures and completers are runtime state, so restored loading and updating snapshots have null handles.

### Explicit serializers

If you migrate a caller that already supplies serializers, or call from a generic function where the types are not reified, use the generated `StatefulData.serializer(valueSerializer, errorSerializer)` with Kotlin Serialization directly.

```kotlin
val serializer = StatefulData.serializer(valueSerializer, errorSerializer)
val stored = json.encodeToString(serializer, snapshot)
val restored = json.decodeFromString(serializer, stored)
```

Use the same `Json` configuration for encoding and decoding, including any contextual `DirtyKind` serializer.
