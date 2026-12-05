package dev.ilgax.crushmobile.domain.workspace

import dev.ilgax.crushmobile.api.CrushApi
import dev.ilgax.crushmobile.api.WorkspaceConnection
import dev.ilgax.crushmobile.domain.chat.InputMode
import dev.ilgax.crushmobile.domain.chat.ModeRules
import dev.ilgax.crushmobile.domain.chat.ModeState
import dev.ilgax.crushmobile.domain.chat.PermissionMode
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.io.IOException

/** What a mode switch is asked for (D54): the TUI's Shift+Tab steps and its two palette toggles. */
public enum class ModeAction { Code, Plan, Yolo, Sysadmin }

/**
 * The modes of a workspace (D54), following `ui.go`: the permission mode is live from `permission_mode_changed`,
 * the input mode (coder or plan) is the workspace's main agent, which every client shares and which this class adopts
 * from `GET agent` (`followMainAgent`). A switch changes the mode only once the server accepted it.
 */
public class WorkspaceModes internal constructor(
    private val connection: WorkspaceConnection,
    private val api: CrushApi,
    /** True when `options.default_mode` is plan: the mode a session starts in. */
    private val defaultsToPlan: () -> Boolean,
) {
    private val _state = MutableStateFlow(ModeState())
    public val state: StateFlow<ModeState> = _state.asStateFlow()

    private var switching = false

    /** The TUI's `modeAdopted`: the plan mode came from another client, so a session change keeps it. */
    private var adopted = false

    internal fun setPermissionFromServer(wire: String?) { _state.update { it.copy(permission = PermissionMode.of(wire)) } }

    /** Adopts the main agent of another client; false when nothing changed (or a switch of ours is in flight). */
    public fun follow(agent: String?): Boolean {
        if (switching) return false
        val mode = InputMode.ofAgent(agent) ?: return false
        if (mode == _state.value.input) return false
        _state.update { it.copy(input = mode) }
        adopted = true
        return true
    }

    /** Reads the main agent from the server (`GET agent`) and adopts it. */
    public suspend fun refresh() {
        val agent = runCatching { connection.withWorkspace { api.getAgent(it) } }.getOrNull() ?: return
        follow(agent.mainAgent)
    }

    /** Switches the main agent, then rebuilds it (`setInputMode`). The mode changes only on success; throws [IOException] otherwise. */
    public suspend fun setInput(target: InputMode) {
        switching = true
        try {
            connection.withWorkspace {
                api.setMainAgent(it, target.agentId)
                api.updateAgent(it)
            }
            adopted = false
            _state.update { it.copy(input = target) }
        } finally {
            switching = false
        }
    }

    public suspend fun setPermission(mode: PermissionMode) {
        connection.withWorkspace { api.setPermissionMode(it, mode.wire) }
        _state.update { it.copy(permission = mode) }
    }

    /**
     * Runs a mode switch as the TUI does and returns the notice to show. Switching the input mode is refused while
     * [busy] (throws [IOException] with [ModeRules.BUSY]); the permission toggles are not.
     */
    public suspend fun apply(action: ModeAction, busy: Boolean): String {
        val s = _state.value
        fun guard() { if (busy || switching) throw IOException(ModeRules.BUSY) }
        when (action) {
            ModeAction.Plan -> {
                if (s.input == InputMode.Plan) return ModeRules.banner(s)
                guard()
                setInput(InputMode.Plan)
            }
            ModeAction.Code -> when {
                s.input == InputMode.Plan -> { guard(); setInput(InputMode.Code) }
                s.yoloActive -> setPermission(PermissionMode.Normal)
                else -> return ModeRules.CODE_BANNER
            }
            ModeAction.Yolo -> if (s.input == InputMode.Plan) {
                // YOLO only exists as YOLO coding: activating it leaves plan mode (`switchPlanToYolo`).
                guard()
                if (!s.yoloActive) setPermission(PermissionMode.Yolo)
                setInput(InputMode.Code)
            } else {
                val next = ModeRules.toggled(s.permission, PermissionMode.Yolo)
                setPermission(next)
                if (next == PermissionMode.Normal) return "Permission mode: normal"
            }
            ModeAction.Sysadmin -> {
                val next = ModeRules.toggled(s.permission, PermissionMode.Sysadmin)
                setPermission(next)
                if (next == PermissionMode.Normal) return "Permission mode: normal"
            }
        }
        return ModeRules.banner(_state.value)
    }

    /** The plan handoff's answer to "Ready to start coding?": sets yolo literally, then returns to the coder. */
    public suspend fun startCoding(yolo: Boolean) {
        if (_state.value.yoloActive != yolo) setPermission(if (yolo) PermissionMode.Yolo else PermissionMode.Normal)
        setInput(InputMode.Code)
    }

    /**
     * Plan mode belongs to the session it was enabled in (`resetPlanModeState`): on opening another session go back to
     * the default mode, unless the mode was adopted from another client or a run is active (the server refuses then).
     */
    public suspend fun resetForSession(busy: Boolean) {
        val target = if (defaultsToPlan()) InputMode.Plan else InputMode.Code
        if (_state.value.input == target || adopted || busy) return
        try { setInput(target) } catch (e: IOException) { /* the mode stays what the server has */ }
    }
}
