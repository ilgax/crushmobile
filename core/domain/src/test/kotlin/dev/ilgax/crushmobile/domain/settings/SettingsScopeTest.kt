package dev.ilgax.crushmobile.domain.settings

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

/** D43: lists come from the selected scope's own file; the origin of a value is the file that sets it. */
class SettingsScopeTest {
    private fun obj(s: String) = Json.parseToJsonElement(s) as JsonObject

    private class Backend(merged: JsonElement) : ConfigBackend {
        override val config: StateFlow<JsonElement?> = MutableStateFlow(merged)
        override suspend fun set(scope: ConfigScope, key: String, value: JsonElement) {}
        override suspend fun remove(scope: ConfigScope, key: String) {}
        override suspend fun refresh() {}
    }

    private class Files(val global: JsonObject, val project: JsonObject) : ConfigFileSource {
        override suspend fun read(scope: ConfigScope) = if (scope == ConfigScope.Global) global else project
    }

    private fun controller(): SettingsController {
        val global = obj("""{"options":{"debug":true,"disabled_tools":["ls"]},"hooks":{"PreToolUse":[{"command":"g"}]}}""")
        val project = obj("""{"options":{"disabled_tools":["bash"],"tui":{"compact_mode":true}}}""")
        val merged = obj("""{"options":{"debug":true,"disabled_tools":["ls","bash"],"tui":{"compact_mode":true}},"hooks":{"PreToolUse":[{"command":"g"}]}}""")
        return SettingsController(Backend(merged), Files(global, project)).also { runBlocking { it.reloadScopes() } }
    }

    @Test
    fun `the origin is the project file when it sets the value, else the global one, else none`() {
        val c = controller()
        assertEquals(ConfigScope.Global, c.origin("options.debug"))
        assertEquals(ConfigScope.Project, c.origin("options.tui.compact_mode"))
        assertEquals(ConfigScope.Project, c.origin("options.disabled_tools"))
        assertNull(c.origin("options.disable_metrics"))
    }

    @Test
    fun `a list is shown and edited from the selected scope's own file only`() {
        val c = controller()
        c.setScope(ConfigScope.Global)
        assertEquals("""["ls"]""", c.ownValue("options.disabled_tools").toString())
        c.setScope(ConfigScope.Project)
        assertEquals("""["bash"]""", c.ownValue("options.disabled_tools").toString())
        assertEquals("""["ls","bash"]""", c.value("options.disabled_tools").toString())
        assertNull(c.ownValue("hooks.PreToolUse"), "the global hook is not copied into the project")
        assertEquals(JsonPrimitive(true), c.scopeValue(ConfigScope.Global, "options.debug"))
    }

    @Test
    fun `without a file source the merged value is used`() {
        val c = SettingsController(Backend(obj("""{"options":{"debug":true}}""")))
        runBlocking { c.reloadScopes() }
        assertEquals(JsonPrimitive(true), c.ownValue("options.debug"))
        assertNull(c.origin("options.debug"))
    }
}
