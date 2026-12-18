// Copyright (c) 2025 Konstantin Voronov. Licensed under the MIT License.
package dev.konstantinvoronov.statefuldata

/** The reason a value differs from the last confirmed backend state. */
interface DirtyKind

/** A local edit awaiting validation or save. */
object EditedDirty : DirtyKind

/** A validated local edit awaiting save. */
object ValidatedDirty : DirtyKind

/** A cached value that may be stale. */
object CachedDirty : DirtyKind
