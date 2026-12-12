package dev.ilgax.crushmobile.domain.workspace

import dev.ilgax.crushmobile.api.model.MCPClientInfo
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull

/** Which store a toggle writes (D75): this repository's override (the TUI's Local) or the config flag (Global). */
public enum class ToggleScope { Local, Global }

/** The repository-scoped override sets of `mcp/disabled`, `mcp/enabled`, `skills/disabled`, `skills/enabled`. */
public data class RepoOverrides(
    val mcpDisabled: Set<String> = emptySet(),
    val mcpEnabled: Set<String> = emptySet(),
    val skillsDisabled: Set<String> = emptySet(),
    val skillsEnabled: Set<String> = emptySet(),
) {
    /** What the server stores for a local MCP toggle (`session.SetMCPServerDisabled`): enabling always records an enabled override. */
    public fun withMcp(name: String, disabled: Boolean): RepoOverrides =
        if (disabled) copy(mcpDisabled = mcpDisabled + name, mcpEnabled = mcpEnabled - name)
        else copy(mcpDisabled = mcpDisabled - name, mcpEnabled = mcpEnabled + name)

    /** What the server stores for a local skill toggle (`session.SetSkillDisabled`): an enabled override only for a config-disabled skill. */
    public fun withSkill(name: String, disabled: Boolean, configDisabled: Boolean): RepoOverrides =
        if (disabled) copy(skillsDisabled = skillsDisabled + name, skillsEnabled = skillsEnabled - name)
        else copy(
            skillsDisabled = skillsDisabled - name,
            skillsEnabled = if (configDisabled) skillsEnabled + name else skillsEnabled - name,
        )
}

/** One MCP server of a toggle list. */
public data class McpToggleRow(val name: String, val info: MCPClientInfo, val configDisabled: Boolean, val localDisabled: Boolean) {
    /** What the list shows for [scope] (TUI `itemStatus`): the scope's own off switch wins over the live state. */
    public fun status(scope: ToggleScope): String = when {
        scope == ToggleScope.Global && configDisabled -> "disabled"
        scope == ToggleScope.Global && localDisabled -> "enabled" // the live connection follows the repo override
        scope == ToggleScope.Local && localDisabled -> "disabled"
        else -> info.state
    }

    /** The switch position for [scope]. */
    public fun on(scope: ToggleScope): Boolean = !if (scope == ToggleScope.Global) configDisabled else localDisabled
}

/** One skill of a toggle list; [failed] when discovery failed on it. */
public data class SkillToggleRow(val name: String, val configDisabled: Boolean, val localDisabled: Boolean, val failed: Boolean = false) {
    public fun on(scope: ToggleScope): Boolean = !if (scope == ToggleScope.Global) configDisabled else localDisabled
}

/**
 * The TUI's repository-scoped toggles (`dialog/mcp_toggles.go`, `dialog/skills_toggles.go`, `model/skills.go`), without UI.
 * Local writes the repository's override; Global writes the config flag. Effective local state:
 * `disabled override || (config disabled && no enabled override)`.
 */
public object RepoToggles {
    public fun localDisabled(name: String, configDisabled: Boolean, disabled: Set<String>, enabled: Set<String>): Boolean =
        name in disabled || (configDisabled && name !in enabled)

    /** Config `mcp.<name>.disabled` per configured server. */
    public fun configMcp(config: JsonElement?): Map<String, Boolean> =
        ((config as? JsonObject)?.get("mcp") as? JsonObject).orEmpty().mapValues { (_, v) ->
            ((v as? JsonObject)?.get("disabled") as? JsonPrimitive)?.booleanOrNull == true
        }

    /** Config `options.disabled_skills`. */
    public fun configDisabledSkills(config: JsonElement?): Set<String> =
        (((config as? JsonObject)?.get("options") as? JsonObject)?.get("disabled_skills") as? JsonArray)
            .orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull }.toSet()

    /** Every configured server (config) and every one with a live state, by name. A configured one with no state reads "disabled". */
    public fun mcpRows(config: JsonElement?, states: List<MCPClientInfo>, o: RepoOverrides): List<McpToggleRow> {
        val cfg = configMcp(config)
        val byName = states.associateBy { it.name }
        return (cfg.keys + byName.keys).toSortedSet().map { n ->
            val configDisabled = cfg[n] == true
            McpToggleRow(
                n, byName[n] ?: MCPClientInfo(name = n, state = "disabled"), configDisabled,
                localDisabled(n, configDisabled, o.mcpDisabled, o.mcpEnabled),
            )
        }
    }

    /** The discovered skills, the config's disabled ones and every override name, so any of them can be turned back on (`skillsTogglesList`). */
    public fun skillRows(config: JsonElement?, discovered: List<SkillStatus>, o: RepoOverrides): List<SkillToggleRow> {
        val cfg = configDisabledSkills(config)
        val failed = discovered.filter { it.failed }.map { it.name }.toSet()
        val names = discovered.map { it.name } + cfg + o.skillsDisabled + o.skillsEnabled
        return names.filter { it.isNotBlank() }.toSortedSet().map { n ->
            SkillToggleRow(n, n in cfg, localDisabled(n, n in cfg, o.skillsDisabled, o.skillsEnabled), n in failed)
        }
    }
}
