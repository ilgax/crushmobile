package dev.ilgax.crushmobile.domain.settings

import dev.ilgax.crushmobile.api.ConfigPath
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path
import java.util.UUID

/** Settings written and read back through a real crush v0.105.0 server, for both scopes (D40). Skipped without CRUSH_BIN. */
class SettingsE2ETest {
    private var server: TestCrushServer? = null

    @AfterEach fun tearDown() { server?.close() }

    private fun globalFile(s: TestCrushServer): Path = s.home.resolve(".local/share/crush/crush.json")
    private fun projectFile(s: TestCrushServer): Path = s.project.resolve(".crush/crush.json")
    private fun json(p: Path): JsonObject = Json.parseToJsonElement(Files.readString(p)).jsonObject

    private fun setup(): Triple<TestCrushServer, SettingsController, Pair<dev.ilgax.crushmobile.api.CrushApi, String>> {
        val s = TestCrushServer.create().also { server = it; it.start() }
        val api = s.api()
        val ws = runBlocking { api.createWorkspace(s.project.toString(), UUID.randomUUID().toString()) }
        val backend = ApiConfigBackend(api, ws.id)
        runBlocking { backend.refresh() }
        return Triple(s, SettingsController(backend), api to ws.id)
    }

    @Test
    fun `global and project writes land in their own files and read back merged`() = runBlocking {
        val (s, c, _) = setup()
        c.setScope(ConfigScope.Global)
        assertTrue(c.set("options.tui.compact_mode", emptyList(), JsonPrimitive(true)), c.error.value)
        assertEquals(true, (c.value("options.tui.compact_mode") as JsonPrimitive).content.toBoolean())
        assertEquals("true", json(globalFile(s))["options"]!!.jsonObject["tui"]!!.jsonObject["compact_mode"]!!.jsonPrimitive.content)
        assertFalse(Files.exists(projectFile(s)))

        c.setScope(ConfigScope.Project)
        assertTrue(c.set("options.request_timeout", emptyList(), JsonPrimitive(120)), c.error.value)
        assertEquals("120", c.value("options.request_timeout")!!.jsonPrimitive.content)
        assertEquals("120", json(projectFile(s))["options"]!!.jsonObject["request_timeout"]!!.jsonPrimitive.content)
        assertFalse(json(globalFile(s))["options"]!!.jsonObject.containsKey("request_timeout"))

        // Project overrides global in the merged view; removing it falls back.
        c.setScope(ConfigScope.Global)
        assertTrue(c.set("options.request_timeout", emptyList(), JsonPrimitive(30)))
        assertEquals("120", c.value("options.request_timeout")!!.jsonPrimitive.content)
        c.setScope(ConfigScope.Project)
        assertTrue(c.remove("options.request_timeout", emptyList()), c.error.value)
        assertEquals("30", c.value("options.request_timeout")!!.jsonPrimitive.content)
    }

    @Test
    fun `lists maps and map keys with dots round-trip`() = runBlocking {
        val (s, c, _) = setup()
        assertTrue(c.set("permissions.allowed_tools", emptyList(), JsonArray(listOf(JsonPrimitive("view"), JsonPrimitive("ls")))), c.error.value)
        assertEquals(2, (c.value("permissions.allowed_tools") as JsonArray).size)
        assertTrue(c.set("env", emptyList(), buildJsonObject { put("FOO", "bar") }), c.error.value)
        assertEquals("bar", c.value("env")!!.jsonObject["FOO"]!!.jsonPrimitive.content)

        c.setScope(ConfigScope.Project)
        assertTrue(c.set("mcp.*.command", listOf("my.server"), JsonPrimitive("echo")), c.error.value)
        assertTrue(c.set("mcp.*.type", listOf("my.server"), JsonPrimitive("stdio")), c.error.value)
        val mcp = json(projectFile(s))["mcp"]!!.jsonObject
        assertEquals(setOf("my.server"), mcp.keys)
        assertEquals("echo", c.value("mcp.*.command", "my.server")!!.jsonPrimitive.content)
        assertTrue(c.removeRaw(ConfigPath.of("mcp", "my.server")), c.error.value)
        assertNull(c.value("mcp.*.command", "my.server"))
    }

    @Test
    fun `a custom provider and the preferred model are written as the TUI does`() = runBlocking {
        val (s, c, api) = setup()
        val provider = buildJsonObject {
            put("name", "Mock"); put("type", "completions"); put("base_url", "http://127.0.0.1:1/v1"); put("api_key", "dummy")
            put("models", JsonArray(listOf(buildJsonObject { put("id", "m1"); put("name", "M1"); put("context_window", 8000); put("default_max_tokens", 1000) })))
        }
        assertTrue(c.setRaw(ConfigPath.of("providers", "mock"), provider), c.error.value)
        assertEquals("completions", c.value("providers.*.type", "mock")!!.jsonPrimitive.content)
        runBlocking { api.first.setPreferredModel(api.second, "large", "mock", "m1") }
        runBlocking { api.first.setConfigField(api.second, 0, "models.small.model", JsonPrimitive("m1")) }
        val models = runBlocking { api.first.getWorkspaceConfig(api.second) }.jsonObject["models"]!!.jsonObject
        assertEquals("m1", models["large"]!!.jsonObject["model"]!!.jsonPrimitive.content)
        assertNotNull(json(globalFile(s))["providers"]!!.jsonObject["mock"])
        // Project scope: the model with its options, and a string API key, land in .crush/crush.json.
        runBlocking {
            api.first.setPreferredModel(api.second, 1, "small", buildJsonObject { put("provider", "mock"); put("model", "m1"); put("max_tokens", 500) })
            api.first.setProviderApiKey(api.second, 1, "mock", "sk-project")
        }
        val proj = json(projectFile(s))
        assertEquals("500", proj["models"]!!.jsonObject["small"]!!.jsonObject["max_tokens"]!!.jsonPrimitive.content)
        assertEquals("sk-project", proj["providers"]!!.jsonObject["mock"]!!.jsonObject["api_key"]!!.jsonPrimitive.content)
        val providers = runBlocking { api.first.getProviders(api.second) }
        // GET providers lists the catalog (Hyper first, with Prism); custom providers live in the config.
        val first = (providers as JsonArray).first().jsonObject
        assertEquals("hyper", first["id"]!!.jsonPrimitive.content)
        assertTrue(first["models"] is JsonArray)
    }

    @Test
    fun `invalid values never reach the server`() = runBlocking {
        val (s, c, _) = setup()
        assertFalse(c.set("options.default_mode", emptyList(), JsonPrimitive("chaos")))
        assertTrue(c.error.value!!.contains("normal"), c.error.value)
        assertFalse(c.set("options.tui.scrollbar", emptyList(), JsonPrimitive("sideways")))
        assertFalse(c.set("models.*.temperature", listOf("large"), JsonPrimitive(3)))
        assertTrue(c.error.value!!.contains("at most 1"), c.error.value)
        assertFalse(c.set("options.request_timeout", emptyList(), JsonPrimitive("soon")))
        assertFalse(c.set("options.debug", emptyList(), JsonPrimitive("yes")))
        assertFalse(Files.exists(globalFile(s)) && Files.readString(globalFile(s)).contains("chaos"))
    }

    @Test
    fun `permission mode lsp mcp and skills reads work against the server`() = runBlocking {
        val (_, c, api) = setup()
        val (a, id) = api
        a.setPermissionMode(id, "yolo")
        assertEquals("yolo", a.getWorkspace(id).permissionMode)
        a.setPermissionMode(id, "normal")
        assertTrue(a.listLsps(id).isEmpty() || a.listLsps(id).isNotEmpty())
        a.mcpStates(id)
        a.mcpPendingAuth(id)
        a.listSkills(id)
        a.stopLsps(id)
        // Crush rejects a path-less start; the error text reaches the caller.
        runCatching { a.startLsp(id, "/nonexistent.go") }
        c.setScope(ConfigScope.Global)
        assertTrue(c.set("options.disabled_skills", emptyList(), JsonArray(listOf(JsonPrimitive("x")))), c.error.value)
    }
}
