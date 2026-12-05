package dev.ilgax.crushmobile.domain.chat

/** Crush's permission modes (`permission.PermissionMode`): ordinary prompts, yolo, or sysadmin (also allows blocked commands). */
public enum class PermissionMode(public val wire: String) {
    Normal("normal"), Yolo("yolo"), Sysadmin("sysadmin");

    public companion object {
        public fun of(wire: String?): PermissionMode = entries.firstOrNull { it.wire == wire } ?: Normal
    }
}

/** The main agent the composer talks to: the coder, or the planning agent (the TUI's plan mode). */
public enum class InputMode(public val agentId: String) {
    Code("coder"), Plan("plan");

    public companion object {
        /** The mode of a main agent name, or null for an unknown or empty one (an older server). */
        public fun ofAgent(id: String?): InputMode? = entries.firstOrNull { it.agentId == id }
    }
}

/** The badge the TUI shows next to its help line (`status.go` modeBadge). */
public enum class ModeBadge(public val label: String) { Plan("PLAN MODE"), Yolo("YOLO MODE"), Sysadmin("SYSADMIN MODE") }

/** What the composer is in: the input mode and the permission mode, which is orthogonal to it. */
public data class ModeState(val input: InputMode = InputMode.Code, val permission: PermissionMode = PermissionMode.Normal) {
    /** Planning wins over yolo, which can be carried into plan mode; no badge in plain coding. */
    public val badge: ModeBadge?
        get() = when {
            input == InputMode.Plan -> ModeBadge.Plan
            permission == PermissionMode.Sysadmin -> ModeBadge.Sysadmin
            permission == PermissionMode.Yolo -> ModeBadge.Yolo
            else -> null
        }

    /** The TUI's `yoloActive`: yolo, or a sysadmin session, which keeps its rung. */
    public val yoloActive: Boolean get() = permission != PermissionMode.Normal
}

/** The mode rules of the TUI (`ui.go`, `common.go`), pure so they are unit-tested. */
public object ModeRules {
    public const val BUSY: String = "Agent is busy, please wait before switching input mode..."
    public const val PLAN_BANNER: String = "Plan with Crush before generating any code."
    public const val YOLO_BANNER: String = "System level commands stay blocked. The rest run unprompted."
    public const val SYSADMIN_BANNER: String = "All commands are unblocked. Use wisely."
    public const val CODE_BANNER: String = "Back to coding. Tools that need permission ask first."
    public const val PLAN_READY_MARKER: String = "<!-- CRUSH_PLAN_READY -->"

    /** The hidden message sent after a plan is accepted. */
    public const val IMPLEMENT_PLAN: String = "Implement the plan."

    /** The banner shown after landing in [s] (`applyModeSwitch`). */
    public fun banner(s: ModeState): String = when {
        s.input == InputMode.Plan -> PLAN_BANNER
        s.permission == PermissionMode.Sysadmin -> SYSADMIN_BANNER
        s.permission == PermissionMode.Yolo -> YOLO_BANNER
        else -> CODE_BANNER
    }

    /** The TUI's `PlanReadyMarkerPresent`: the marker alone on a line, optionally in inline-code backticks and with spaces. */
    public fun planReady(text: String?): Boolean {
        if (text == null || !text.contains(PLAN_READY_MARKER)) return false
        return text.split("\n").any { it.trim().trim('`').trim() == PLAN_READY_MARKER }
    }

    /** The permission mode after toggling [target]: [target] unless it is already active, then normal. */
    public fun toggled(current: PermissionMode, target: PermissionMode): PermissionMode =
        if (current == target) PermissionMode.Normal else target
}
