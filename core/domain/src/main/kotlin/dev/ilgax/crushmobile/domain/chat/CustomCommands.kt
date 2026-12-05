package dev.ilgax.crushmobile.domain.chat

/** Where a custom command file was found, in the order Crush loads them (`commands.buildCommandSources`). */
public enum class CommandSource(public val prefix: String) {
    /** `$XDG_CONFIG_HOME/crush/commands`, else `$HOME/.config/crush/commands`. */
    UserConfig("user:"),

    /** `$HOME/.crush/commands`. */
    UserHome("user:"),

    /** `<data_dir>/commands` of the project. */
    Project("project:"),
}

/** One markdown file found under a command directory; [relPath] uses `/` and is relative to that directory. */
public class CommandFile(public val source: CommandSource, public val relPath: String, public val content: String)

/** Reads the command directories on the machine that runs Crush (D55), read-only over the connection's SSH, as D43 does for configs. */
public fun interface CommandFileSource {
    public suspend fun read(): List<CommandFile>
}

/** A user or project command: a markdown file whose `$NAME` placeholders are filled from a form. */
public data class CustomCommand(
    /** `user:name`, `project:name` or with `:` for subfolders (`user:team:review`): the id and the label (`buildCommandID`). */
    val id: String,
    val content: String,
    /** The distinct `$NAME` placeholders in order of appearance; all are required (`extractArgNames`). */
    val arguments: List<String>,
)

/** Crush's rules for custom markdown commands (`internal/commands/commands.go`, `ui.go` substituteArgs), pure so they are unit-tested. */
public object CustomCommands {
    /** `namedArgPattern`: a dollar sign, one capital letter, then capitals, digits and underscores. */
    private val NAMED_ARG = Regex("""\$([A-Z][A-Z0-9_]*)""")

    /** Parses [files] into commands, keeping Crush's order: the sources in load order, files in directory walk order. */
    public fun parse(files: List<CommandFile>): List<CustomCommand> =
        files.filter { isMarkdown(it.relPath) }
            .sortedWith(compareBy<CommandFile> { it.source.ordinal }.then(WALK_ORDER))
            .map { CustomCommand(commandId(it.source, it.relPath), it.content, argNames(it.content)) }

    /** `isMarkdownFile`: the name ends in `.md`, in any case. */
    public fun isMarkdown(path: String): Boolean = path.substringAfterLast('/').lowercase().endsWith(".md")

    /** `buildCommandID`: the prefix, then the path parts joined with `:`, the last one without its extension (`filepath.Ext`: from the last dot). */
    public fun commandId(source: CommandSource, relPath: String): String {
        val parts = relPath.split('/').toMutableList()
        val last = parts.last()
        val dot = last.lastIndexOf('.')
        if (dot >= 0) parts[parts.lastIndex] = last.substring(0, dot)
        return source.prefix + parts.joinToString(":")
    }

    /** `extractArgNames`: each distinct placeholder name, in order. */
    public fun argNames(content: String): List<String> = NAMED_ARG.findAll(content).map { it.groupValues[1] }.distinct().toList()

    /**
     * `substituteArgs`: every `$NAME` is replaced by its value. Go walks a map in random order, so a name that begins
     * another one (`$FOO`, `$FOOBAR`) is replaced unpredictably there; longest names first gives the intended result.
     */
    public fun expand(content: String, args: Map<String, String>): String =
        args.entries.sortedByDescending { it.key.length }.fold(content) { acc, (k, v) -> acc.replace("$$k", v) }

    /** What is sent when the command is run: the file as is when it has no placeholders, otherwise filled from [args]. */
    public fun render(cmd: CustomCommand, args: Map<String, String>): String =
        if (cmd.arguments.isEmpty()) cmd.content else expand(cmd.content, args)

    /** `filepath.WalkDir` order: lexical by name within each directory, directories walked in place; so compare path parts one by one. */
    private val WALK_ORDER = Comparator<CommandFile> { a, b ->
        val x = a.relPath.split('/'); val y = b.relPath.split('/')
        var i = 0
        var r = 0
        while (r == 0 && i < x.size && i < y.size) { r = x[i].compareTo(y[i]); i++ }
        if (r != 0) r else x.size - y.size
    }
}
