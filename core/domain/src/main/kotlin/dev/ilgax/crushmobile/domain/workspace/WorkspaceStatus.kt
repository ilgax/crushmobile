package dev.ilgax.crushmobile.domain.workspace

import dev.ilgax.crushmobile.api.EventAction
import dev.ilgax.crushmobile.api.model.LSPClientInfo
import dev.ilgax.crushmobile.api.model.LSPDiagnosticCounts
import dev.ilgax.crushmobile.api.model.LSPEvent
import dev.ilgax.crushmobile.api.model.MCPClientInfo
import dev.ilgax.crushmobile.api.model.MCPEvent
import dev.ilgax.crushmobile.api.model.MCPEventTypeValues
import dev.ilgax.crushmobile.api.model.SkillInfo
import dev.ilgax.crushmobile.api.model.SkillState
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** `lsp.ServerState` (`internal/lsp/client.go`), in wire order. */
public enum class LspState {
    Unstarted, Starting, Ready, Error, Stopped, Disabled, Unknown;

    public companion object {
        /** The wire form is the integer; a name is accepted too. */
        public fun parse(e: JsonElement?): LspState {
            val p = e as? JsonPrimitive ?: return Unknown
            p.contentOrNull?.toIntOrNull()?.let { return entries.getOrNull(it)?.takeIf { s -> s != Unknown } ?: Unknown }
            return entries.firstOrNull { it.name.equals(p.contentOrNull, ignoreCase = true) } ?: Unknown
        }
    }
}

/** One language server of the sidebar: its state and diagnostics (`lsp.go` lspList). */
public data class LspStatus(
    val name: String,
    val state: LspState,
    val error: String? = null,
    /** All diagnostics, as the states list reports them (what the TUI header counts). */
    val diagnosticCount: Long = 0L,
    /** By severity, from `lsps/{lsp}/diagnostic-counts`; null until fetched. */
    val counts: LSPDiagnosticCounts? = null,
)

/** One skill of the sidebar (`skills.go`): its name, and whether discovery failed on it. */
public data class SkillStatus(val name: String, val failed: Boolean = false)

/** What the details drawer shows about the workspace, kept live from events and refetched as the TUI does. */
public data class WorkspaceStatus(
    val lsps: List<LspStatus> = emptyList(),
    val mcps: List<MCPClientInfo> = emptyList(),
    val skills: List<SkillStatus> = emptyList(),
    /** The checked-out branch; empty when unknown, not a repository or detached. */
    val gitBranch: String = "",
) {
    /** The red number of the header (`lspErrorCount`): the diagnostics of every server. */
    val lspErrorCount: Long get() = lsps.sumOf { it.diagnosticCount }
}

/** Pure folds of the LSP, MCP and skills events into the status; unit-tested without a server. */
public object StatusReducer {
    public fun lsps(info: Map<String, LSPClientInfo>, counts: Map<String, LSPDiagnosticCounts>): List<LspStatus> =
        info.map { (key, i) ->
            val name = i.name.ifBlank { key }
            LspStatus(name, LspState.parse(i.state), i.error?.takeIf { it.isNotBlank() }, i.diagnosticCount ?: 0L, counts[name])
        }.sortedBy { it.name }

    /** An `lsp_event`: the server's new state and diagnostic total at once; a deleted one disappears. Severity counts are kept until refetched. */
    public fun applyLsp(cur: List<LspStatus>, action: EventAction, e: LSPEvent): List<LspStatus> {
        if (e.name.isBlank()) return cur
        if (action == EventAction.Deleted) return cur.filter { it.name != e.name }
        val prev = cur.firstOrNull { it.name == e.name }
        val next = LspStatus(
            e.name,
            if (e.state != null) LspState.parse(e.state) else prev?.state ?: LspState.Unknown,
            e.error?.takeIf { it.isNotBlank() },
            e.diagnosticCount ?: prev?.diagnosticCount ?: 0L,
            prev?.counts,
        )
        return (cur.filter { it.name != e.name } + next).sortedBy { it.name }
    }

    public fun mcps(states: Map<String, MCPClientInfo>): List<MCPClientInfo> =
        states.map { (key, i) -> if (i.name.isBlank()) i.copy(name = key) else i }.sortedBy { it.name }

    /** An `mcp_event`. Channel pushes carry no status; list-changed events refresh the counts of a known server. */
    public fun applyMcp(cur: List<MCPClientInfo>, action: EventAction, e: MCPEvent): List<MCPClientInfo> {
        if (e.name.isBlank() || e.type == MCPEventTypeValues.MCP_EVENT_CHANNEL_MESSAGE) return cur
        if (action == EventAction.Deleted) return cur.filter { it.name != e.name }
        val prev = cur.firstOrNull { it.name == e.name }
        val next = (prev ?: MCPClientInfo(name = e.name)).copy(
            state = e.state.ifBlank { prev?.state.orEmpty() },
            error = e.error?.takeIf { it.isNotBlank() },
            toolCount = e.toolCount ?: prev?.toolCount,
            promptCount = e.promptCount ?: prev?.promptCount,
            resourceCount = e.resourceCount ?: prev?.resourceCount,
        )
        return (cur.filter { it.name != e.name } + next).sortedBy { it.name }
    }

    /**
     * The sidebar's skills: those Crush has loaded (`skills`), plus the ones whose discovery failed, which only the
     * `skills_event` knows (`skills.StateError` = 1); a failed one is named by its name, else its folder.
     */
    public fun skills(loaded: List<SkillInfo>, states: List<SkillState>): List<SkillStatus> {
        val out = LinkedHashMap<String, SkillStatus>()
        loaded.sortedBy { it.name }.forEach { s -> val n = s.name.ifBlank { s.id }; if (n.isNotBlank()) out.putIfAbsent(n, SkillStatus(n)) }
        for (s in states.sortedBy { it.path }) {
            val n = s.name.ifBlank { s.path.trimEnd('/').substringBeforeLast('/', "").substringAfterLast('/') }
            if (n.isBlank()) continue
            if (s.state == SKILL_STATE_ERROR) out[n] = SkillStatus(n, failed = true) else out.putIfAbsent(n, SkillStatus(n))
        }
        return out.values.toList()
    }

    private const val SKILL_STATE_ERROR = 1L
}

/** The TUI's git branch poll (`ui.go`): every 5 s, every 30 s while the app is in the background. */
public object GitBranchPoll {
    public const val FOCUSED_MS: Long = 5_000L
    public const val BLURRED_MS: Long = 30_000L
    public fun delayMs(focused: Boolean): Long = if (focused) FOCUSED_MS else BLURRED_MS
}
