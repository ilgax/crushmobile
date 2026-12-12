package dev.ilgax.crushmobile.domain.workspace

import dev.ilgax.crushmobile.api.model.MCPClientInfo
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class RepoTogglesTest {
    private val config = Json.parseToJsonElement(
        """{"mcp":{"on":{"type":"stdio"},"off":{"disabled":true},"local":{}},"options":{"disabled_skills":["gone","hidden"]}}""",
    )

    @Test
    fun `a config-disabled server stays disabled locally unless enabled for the repository`() {
        assertEquals(true, RepoToggles.localDisabled("s", true, emptySet(), emptySet()))
        assertEquals(false, RepoToggles.localDisabled("s", true, emptySet(), setOf("s")))
        assertEquals(true, RepoToggles.localDisabled("s", false, setOf("s"), emptySet()))
        assertEquals(false, RepoToggles.localDisabled("s", false, emptySet(), emptySet()))
    }

    @Test
    fun `mcp rows list configured and live servers, local and global disagreeing`() {
        val states = listOf(MCPClientInfo(name = "on", state = "connected"), MCPClientInfo(name = "extra", state = "error"))
        val o = RepoOverrides(mcpDisabled = setOf("on"), mcpEnabled = setOf("off"))
        val rows = RepoToggles.mcpRows(config, states, o).associateBy { it.name }
        assertEquals(listOf("extra", "local", "off", "on"), RepoToggles.mcpRows(config, states, o).map { it.name })
        // Disabled here, enabled in the config: Local reads disabled, Global enabled (the live connection follows the repo).
        with(rows.getValue("on")) {
            assertEquals("disabled", status(ToggleScope.Local)); assertEquals("enabled", status(ToggleScope.Global))
            assertEquals(false, on(ToggleScope.Local)); assertEquals(true, on(ToggleScope.Global))
        }
        // Disabled in the config, enabled here: Local follows the live state (none yet: "disabled" stands in), Global reads disabled.
        with(rows.getValue("off")) {
            assertEquals(false, localDisabled); assertEquals("disabled", status(ToggleScope.Global)); assertEquals(true, on(ToggleScope.Local))
        }
        assertEquals("error", rows.getValue("extra").status(ToggleScope.Local))
        assertEquals("disabled", rows.getValue("local").info.state)
    }

    @Test
    fun `local mcp toggles record what the server stores`() {
        val off = RepoOverrides().withMcp("a", true)
        assertEquals(RepoOverrides(mcpDisabled = setOf("a")), off)
        // Enabling always records an enabled override, config-disabled or not.
        assertEquals(RepoOverrides(mcpEnabled = setOf("a")), off.withMcp("a", false))
    }

    @Test
    fun `local skill toggles record an enabled override only for a config-disabled skill`() {
        val off = RepoOverrides().withSkill("a", true, configDisabled = false)
        assertEquals(RepoOverrides(skillsDisabled = setOf("a")), off)
        assertEquals(RepoOverrides(), off.withSkill("a", false, configDisabled = false))
        assertEquals(RepoOverrides(skillsEnabled = setOf("g")), RepoOverrides().withSkill("g", false, configDisabled = true))
        assertEquals(RepoOverrides(skillsDisabled = setOf("g")), RepoOverrides(skillsEnabled = setOf("g")).withSkill("g", true, true))
    }

    @Test
    fun `skill rows include config-disabled and override names so they can be turned back on`() {
        val discovered = listOf(SkillStatus("a"), SkillStatus("hidden"), SkillStatus("bad", failed = true))
        val o = RepoOverrides(skillsDisabled = setOf("a", "orphan"), skillsEnabled = setOf("gone"))
        val rows = RepoToggles.skillRows(config, discovered, o).associateBy { it.name }
        assertEquals(listOf("a", "bad", "gone", "hidden", "orphan"), rows.keys.toList())
        assertEquals(true, rows.getValue("a").localDisabled)
        assertEquals(false, rows.getValue("a").configDisabled)
        assertEquals(false, rows.getValue("gone").localDisabled) // config-disabled but enabled here
        assertEquals(true, rows.getValue("gone").configDisabled)
        assertEquals(true, rows.getValue("hidden").localDisabled)
        assertEquals(true, rows.getValue("bad").failed)
        assertEquals(false, rows.getValue("gone").on(ToggleScope.Global))
        assertEquals(true, rows.getValue("gone").on(ToggleScope.Local))
    }

    @Test
    fun `config readers tolerate a missing config`() {
        assertEquals(emptyMap<String, Boolean>(), RepoToggles.configMcp(null))
        assertEquals(emptySet<String>(), RepoToggles.configDisabledSkills(Json.parseToJsonElement("{}").jsonObject))
    }
}
