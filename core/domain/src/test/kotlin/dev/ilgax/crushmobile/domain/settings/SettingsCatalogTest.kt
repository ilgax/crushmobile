package dev.ilgax.crushmobile.domain.settings

import dev.ilgax.crushmobile.api.CrushVersion
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** D39: the app covers every setting of Crush's config schema, and the generated descriptor is the schema. */
class SettingsCatalogTest {
    private val schema: JsonObject = Json.parseToJsonElement(
        javaClass.getResourceAsStream("/crush-config-schema.json")!!.readBytes().decodeToString(),
    ).jsonObject
    private val defs = schema["\$defs"]!!.jsonObject

    private fun resolve(s: JsonElement): JsonObject {
        var o = s.jsonObject
        while (o["\$ref"] != null) {
            val target = defs[(o["\$ref"] as JsonPrimitive).content.substringAfterLast('/')]!!.jsonObject
            o = JsonObject(target + o.filterKeys { it != "\$ref" })
        }
        return o
    }

    /** The same leaf rule as tools/schemagen/gen.py, written independently. */
    private fun leaves(s: JsonElement, path: List<String>, out: MutableList<String>) {
        val o = resolve(s)
        val props = o["properties"] as? JsonObject
        if (props != null) { props.forEach { (k, v) -> leaves(v, path + k, out) }; return }
        val ap = o["additionalProperties"] as? JsonObject
        if ((o["type"] as? JsonPrimitive)?.content == "object" && ap != null) {
            val r = resolve(ap)
            val hasProps = r["properties"] != null
            val arrOfObjects = (r["type"] as? JsonPrimitive)?.content == "array" && r["items"]?.let { resolve(it)["properties"] } != null
            val mapOfObjects = (r["type"] as? JsonPrimitive)?.content == "object" &&
                (r["additionalProperties"] as? JsonObject)?.let { resolve(it)["properties"] } != null
            if (hasProps || arrOfObjects || mapOfObjects) { leaves(ap, path + "*", out); return }
        }
        if ((o["type"] as? JsonPrimitive)?.content == "array") {
            val items = o["items"]?.let { resolve(it) }
            if (items?.get("properties") != null) { leaves(items, path + "[]", out); return }
        }
        out += path.joinToString(".")
    }

    private val schemaPaths: List<String> = mutableListOf<String>().also { leaves(defs["Config"]!!, emptyList(), it) }

    @Test
    fun `generated descriptor is the committed schema`() {
        assertEquals(schemaPaths, ConfigSchema.fields.map { it.path })
        assertEquals(
            "v${CrushVersion.VERSION}", ConfigSchema.VERSION,
            "ConfigSchema.kt and the schema fixture were generated from another Crush tag than the pin; regenerate with tools/schemagen/gen.py",
        )
    }

    @Test
    fun `every schema path has a settings screen`() {
        val missing = ConfigSchema.fields.map { it.path }.filter { it !in SettingsCatalog.covered }
        assertTrue(missing.isEmpty(), "schema paths without a UI entry: $missing")
    }

    @Test
    fun `screens list only real schema paths, each once`() {
        val all = SettingsCatalog.screens.flatMap { sc -> sc.settings.map { it.path } }
        val unknown = all.filter { ConfigSchema.field(it) == null }
        assertTrue(unknown.isEmpty(), "paths not in the schema: $unknown")
        val dupes = all.groupingBy { it }.eachCount().filterValues { it > 1 }.keys
        assertTrue(dupes.isEmpty(), "paths listed twice: $dupes")
        assertEquals(setOf("\$schema"), SettingsCatalog.implicit.keys)
    }

    @Test
    fun `search finds settings by label and schema description`() {
        assertTrue(SettingsCatalog.search("theme").any { it.second.path == "options.tui.active_theme" })
        assertTrue(SettingsCatalog.search("co-authored").isNotEmpty())
        assertTrue(SettingsCatalog.search("   ").isEmpty())
    }

    @Test
    fun `up-front settings are exactly the D42 list`() {
        val upFront = SettingsCatalog.screens.associate { it.id to SettingsCatalog.primary(it).map { s -> s.path }.toSet() }.filterValues { it.isNotEmpty() }
        assertEquals(
            mapOf(
                "models" to setOf("models.*.provider", "models.*.model", "models.*.reasoning_effort"),
                "provider" to setOf("providers.*.api_key"),
                "permissions" to setOf(
                    "options.default_mode", "permissions.allowed_tools", "permissions.allowed_commands", "permissions.blocked_commands",
                ),
                "general" to setOf(
                    "options.context_paths", "options.global_context_paths", "options.disable_auto_summarize", "options.notifications",
                    "options.attribution.trailer_style", "options.attribution.co_authored_by", "options.attribution.generated_with",
                ),
                "tui" to setOf("options.tui.active_theme"),
            ),
            upFront,
        )
        // MCP and skills show only loaded servers and skills up front: no schema path is primary there.
        assertTrue(SettingsCatalog.inArea(SettingsArea.McpSkills).all { SettingsCatalog.primary(it).isEmpty() })
        assertEquals(Control.Inverted, SettingsCatalog.general.settings.first { it.path == "options.disable_auto_summarize" }.control)
    }
}
