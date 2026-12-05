package dev.ilgax.crushmobile.domain.chat

import dev.ilgax.crushmobile.api.model.File

/** A file the session changed: its first and latest tracked content and the change between them (D53). */
public data class ChangedFile(
    val path: String,
    val diff: Diff,
    val updatedAt: Long,
) {
    val additions: Int get() = diff.additions
    val removals: Int get() = diff.removals
}

/** Port of the TUI's `loadSessionFiles` and `fileChangeCount`: first against latest version per path, newest first, unchanged files left out. */
public object SessionFiles {
    public fun changed(versions: List<File>): List<ChangedFile> =
        versions.groupBy { it.path }.mapNotNull { (path, vs) ->
            val first = vs.minByOrNull { it.version } ?: return@mapNotNull null
            val last = vs.maxByOrNull { it.version } ?: return@mapNotNull null
            val diff = DiffEngine.diff(first.content, last.content)
            if (diff.additions == 0 && diff.removals == 0) null else ChangedFile(path, diff, last.updatedAt)
        }.sortedByDescending { it.updatedAt }

    /** The path relative to [root] when it lies below it, as the TUI shows paths. */
    public fun pretty(path: String, root: String?): String {
        if (root.isNullOrBlank()) return path
        val r = root.trimEnd('/') + "/"
        return if (path.startsWith(r)) path.removePrefix(r) else path
    }
}
