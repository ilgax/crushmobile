package dev.ilgax.crushmobile.domain.terminal

import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/*
 * The wire shapes of Crush's terminal tool (internal/agent/tools/terminal.go at v1.0.0, D66). The agent half of the tool
 * (validation, block list, permission prompts) runs inside `crush server`; what reaches the app is a call with an op and
 * the tool's own parameters as JSON.
 */

/** The ops of a terminal call: the tool's actions, plus [INSPECT] (internal to the tool) and [CANCEL] (withdraws a call). */
public object TerminalOp {
    public const val START: String = "start"
    public const val READ: String = "read"
    public const val WRITE: String = "write"
    public const val PASTE: String = "paste"
    public const val KILL: String = "kill"
    public const val HANDOVER: String = "handover"
    public const val TAKE: String = "take"

    /** Describes a session the agent wants to type into or take, so the permission prompt can name it. */
    public const val INSPECT: String = "inspect"

    /** `terminal.OpCancel`: withdraws the in-flight call with the same id; it expects no result. */
    public const val CANCEL: String = "cancel"
}

/** `tools.TerminalParams`. */
@Serializable
public data class TerminalParams(
    val action: String = "",
    val command: String = "",
    @SerialName("working_dir") val workingDir: String = "",
    val description: String = "",
    val wait: Boolean? = null,
    val text: String = "",
    val keys: List<String> = emptyList(),
    @SerialName("settle_ms") val settleMs: Int = 0,
    @SerialName("include_scrollback") val includeScrollback: Boolean = false,
    @SerialName("wait_seconds") val waitSeconds: Int = 0,
    @SerialName("wait_for") val waitFor: String = "",
    val mouse: TerminalMouse? = null,
    @SerialName("session_id") val sessionId: String = "",
)

/** `tools.TerminalMouse`: coordinates are 1-based, as the cursor position a read reports. */
@Serializable
public data class TerminalMouse(
    val action: String = "",
    val button: String = "",
    val x: Int = 0,
    val y: Int = 0,
)

/**
 * `tools.TerminalResponseMetadata`, the JSON the tool result carries. `omitempty` fields are left out when empty,
 * false or 0, exactly as Go does; `action` and `session_id` are always there.
 */
@OptIn(ExperimentalSerializationApi::class)
@Serializable
public data class TerminalResponseMetadata(
    @EncodeDefault val action: String = "",
    @EncodeDefault @SerialName("session_id") val sessionId: String = "",
    val command: String = "",
    @SerialName("working_dir") val workingDir: String = "",
    val exited: Boolean = false,
    @SerialName("exit_code") val exitCode: Int = 0,
    /** The user holds the keyboard, so the agent must take it before typing. */
    @SerialName("user_controlled") val userControlled: Boolean = false,
) {
    public fun toJson(): String = META_JSON.encodeToString(serializer(), this)

    public companion object {
        private val META_JSON = Json { encodeDefaults = false; ignoreUnknownKeys = true }

        public fun parse(json: String?): TerminalResponseMetadata? =
            json?.takeIf { it.isNotBlank() }?.let { runCatching { META_JSON.decodeFromString(serializer(), it) }.getOrNull() }
    }
}

/**
 * `tools.TerminalPermissionsParams`, the `params` of the permission request the terminal tool raises
 * (start: the command; write and paste: the input; take: the command being taken).
 */
public data class TerminalPermission(val description: String, val command: String, val workingDir: String) {
    public companion object {
        public fun parse(params: JsonElement?): TerminalPermission? {
            val o = params as? JsonObject ?: return null
            fun s(k: String) = (o[k] as? JsonPrimitive)?.contentOrNull.orEmpty()
            val p = TerminalPermission(s("description"), s("command"), s("working_dir"))
            return p.takeIf { it.command.isNotEmpty() || it.description.isNotEmpty() || it.workingDir.isNotEmpty() }
        }
    }
}

/** What a terminal call answers with (`terminal.Result`). */
public data class TerminalCallResult(val content: String, val metadata: String? = null, val isError: Boolean = false)

/** The tool-call card's one-line header detail (`terminalActionDetail` of the TUI). */
public object TerminalCardText {
    /** "run <command>", "read screen", "send "..."" ... for the action a call did. */
    public fun detail(meta: TerminalResponseMetadata?, params: TerminalParams?): String {
        val p = params ?: TerminalParams()
        return when (meta?.action ?: p.action) {
            TerminalOp.START -> "run ${p.command}"
            TerminalOp.READ ->
                if (meta?.exited == true) (if (meta.exitCode != 0) "exited with code ${meta.exitCode}" else "exited") else "read screen"
            TerminalOp.WRITE, TerminalOp.PASTE ->
                "send " + (if (p.keys.isNotEmpty()) p.keys.joinToString(", ") else quoteKeystrokes(p.text))
            TerminalOp.KILL -> "terminate session"
            TerminalOp.HANDOVER -> if (p.description.isNotEmpty()) "hand to user: ${p.description}" else "hand to user"
            TerminalOp.TAKE -> "take the keyboard"
            else -> ""
        }
    }

    private val LENIENT = Json { ignoreUnknownKeys = true; isLenient = true }

    /** [detail] for a tool call as the chat stores it: the call's input and result metadata as JSON. */
    public fun detail(params: JsonElement?, meta: JsonElement?): String = detail(
        meta?.let { TerminalResponseMetadata.parse(it.toString()) },
        params?.let { runCatching { LENIENT.decodeFromJsonElement(TerminalParams.serializer(), it) }.getOrNull() },
    )

    /** `Start`, `Write` ...: an action name for a header. */
    public fun actionLabel(action: String): String = if (action.isEmpty()) "Terminal" else action.replaceFirstChar { it.uppercase() }

    /** Control characters made readable for the transcript (`quoteKeystrokes`). */
    public fun quoteKeystrokes(text: String): String {
        val q = text.replace("\r", "\\r").replace("\n", "\\n").replace("\t", "\\t").replace("\u001b", "\\e").replace("\u0003", "^C")
        return "\"" + q.ifEmpty { "(empty)" } + "\""
    }

    /** Whether a result's text is shown under the collapsed header; read and write return the screen the panel shows live. */
    public fun showsBody(action: String): Boolean = action !in setOf(TerminalOp.READ, TerminalOp.WRITE, TerminalOp.PASTE, TerminalOp.TAKE)
}
