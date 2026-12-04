package dev.ilgax.crushmobile.domain.connection

/** Folder paths on the server and the POSIX sh snippets that resolve, test and create them. */
public object FolderPaths {
    public fun isHomeRelative(path: String): Boolean = path == "~" || path.startsWith("~/")

    /** sh word for [path]: `~` forms become `"$HOME"` plus the quoted rest, anything else is quoted. */
    public fun word(path: String): String {
        if (!isHomeRelative(path)) return shellQuote(path)
        val rest = path.removePrefix("~").trimEnd('/')
        return "\"\$HOME\"" + if (rest.isEmpty()) "" else shellQuote(rest)
    }

    /** Prints the absolute path, a newline, and `1` when it is an existing directory else `0`. */
    public fun inspectScript(path: String): String = "p=${word(path)}; printf '%s\\n' \"\$p\"; if [ -d \"\$p\" ]; then echo 1; else echo 0; fi"

    /** Creates the folder (and parents). */
    public fun createScript(absolute: String): String = "mkdir -p ${shellQuote(absolute)}"
}
