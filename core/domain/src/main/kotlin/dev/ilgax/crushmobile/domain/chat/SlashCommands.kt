package dev.ilgax.crushmobile.domain.chat

import dev.ilgax.crushmobile.api.model.MCPPrompt
import dev.ilgax.crushmobile.api.model.SkillInfo

/** The command palette entries the app already has an equivalent for (`dialog/commands.go`), run by the app as its own UI does. */
public enum class BuiltinCommand { NewSession, SwitchModel, Summarize, ToggleThinking, TogglePlan, ToggleYolo, ToggleSysadmin, Initialize }

/** One entry of the list that `/` opens at the start of an empty composer (D54). */
public sealed interface SlashCommand {
    public val title: String
    public val subtitle: String?

    /** The palette's tab: System, User (custom commands, then skills) or MCP. */
    public val group: String

    /** A palette command; [title] follows the TUI ("Toggle Yolo Mode"). */
    public data class Builtin(val kind: BuiltinCommand, override val title: String, override val subtitle: String? = null) : SlashCommand {
        override val group: String get() = SYSTEM
    }

    /** A user or project markdown command (D55); [title] is its id, such as `user:review` or `project:team:deploy`. */
    public data class Custom(val command: CustomCommand) : SlashCommand {
        override val title: String get() = command.id
        override val subtitle: String? get() = null
        override val group: String get() = USER
    }

    /** A user-invocable skill: picking it attaches the skill's body (`attachSkill`). */
    public data class Skill(val info: SkillInfo) : SlashCommand {
        override val title: String get() = info.label.ifBlank { "user:" + info.name }
        override val subtitle: String? get() = info.description.takeIf { it.isNotBlank() }
        override val group: String get() = USER
    }

    /** A prompt an MCP server offers; one with arguments opens a form first (`dialog/arguments.go`). */
    public data class Mcp(val prompt: MCPPrompt) : SlashCommand {
        override val title: String get() = prompt.promptId
        override val subtitle: String? get() = listOfNotNull(prompt.clientId.takeIf { it.isNotBlank() }, prompt.description?.takeIf { it.isNotBlank() }).joinToString(" · ").ifBlank { null }
        override val group: String get() = MCP
    }

    public companion object {
        public const val SYSTEM: String = "System"
        public const val USER: String = "User"
        public const val MCP: String = "MCP"
    }
}

/** Builds and filters the slash list. Pure, so it is unit-tested. */
public object SlashCatalog {
    /** What the model allows, for the thinking toggle: null hides it (the TUI shows it only for models that think without effort levels). */
    public data class Thinking(val on: Boolean)

    public fun build(
        skills: List<SkillInfo>, prompts: List<MCPPrompt>, thinking: Thinking?, hasSession: Boolean, modes: ModeState,
        custom: List<CustomCommand> = emptyList(),
    ): List<SlashCommand> = buildList {
        add(SlashCommand.Builtin(BuiltinCommand.NewSession, "New Session"))
        add(SlashCommand.Builtin(BuiltinCommand.SwitchModel, "Switch Model"))
        if (hasSession) add(SlashCommand.Builtin(BuiltinCommand.Summarize, "Summarize Session"))
        if (thinking != null) add(SlashCommand.Builtin(BuiltinCommand.ToggleThinking, (if (thinking.on) "Disable" else "Enable") + " Thinking Mode"))
        add(SlashCommand.Builtin(BuiltinCommand.TogglePlan, if (modes.input == InputMode.Plan) "Leave Plan Mode" else "Plan Mode", "Plan with Crush before generating any code"))
        add(SlashCommand.Builtin(BuiltinCommand.ToggleYolo, "Toggle Yolo Mode"))
        add(SlashCommand.Builtin(BuiltinCommand.ToggleSysadmin, "Toggle Sysadmin Mode"))
        add(SlashCommand.Builtin(BuiltinCommand.Initialize, "Initialize Project"))
        custom.forEach { add(SlashCommand.Custom(it)) }
        skills.filter { it.userInvocable }.forEach { add(SlashCommand.Skill(it)) }
        prompts.forEach { add(SlashCommand.Mcp(it)) }
    }

    /**
     * The filter text when [composer] is a slash command being typed: it starts with `/` and has no whitespace yet
     * (so `/` alone is an empty filter). Null for any other text, which keeps the list closed.
     */
    public fun query(composer: String): String? =
        if (composer.startsWith("/") && composer.none { it.isWhitespace() }) composer.substring(1) else null

    public fun filter(items: List<SlashCommand>, query: String): List<SlashCommand> = Fuzzy.filter(items, query) { it.title }
}

/** The wording of the TUI's update toast (`ui.go`, `UpdateAvailableMsg`). */
public object UpdateNotice {
    public fun text(update: dev.ilgax.crushmobile.api.model.UpdateAvailable): String =
        if (update.isDevelopment) "This is a development version of Crush. The latest version is v${update.latestVersion}."
        else "Crush update available: v${update.currentVersion} → v${update.latestVersion}."
}
