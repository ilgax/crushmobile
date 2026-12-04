package dev.ilgax.crushmobile.api

import kotlinx.serialization.json.jsonObject
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * Every route CrushApi uses must exist in the server's own OpenAPI document
 * (v0.105.0). That document omits the `/v1` prefix and uses `{param}` paths.
 */
class OpenApiRouteCoverageTest {
    private val spec = CrushJson.parseToJsonElement(
        javaClass.getResourceAsStream("/openapi-v0.105.0.json")!!.readBytes().decodeToString(),
    ).jsonObject
    private val paths = spec["paths"]!!.jsonObject

    @Test
    fun `all routes exist in openapi spec`() {
        val missing = Route.entries.filter { r ->
            val item = paths[r.template.removePrefix("/v1")]?.jsonObject
            item == null || item[r.method.lowercase()] == null
        }
        assertTrue(missing.isEmpty(), "routes missing from openapi-v0.105.0.json: $missing")
    }

    @Test
    fun `route templates all carry the v1 prefix`() {
        assertTrue(Route.entries.all { it.template.startsWith("/v1/") })
    }
}
