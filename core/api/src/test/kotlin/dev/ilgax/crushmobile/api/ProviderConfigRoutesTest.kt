package dev.ilgax.crushmobile.api

import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.net.InetAddress
import java.net.InetSocketAddress

/** Request shapes of the config routes, as `internal/client/config.go` (v0.105.0) sends them. */
class ProviderConfigRoutesTest {
    private val seen = mutableListOf<Pair<String, String>>()
    private val server = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0).apply {
        createContext("/") { ex ->
            seen += ex.requestURI.path to ex.requestBody.readBytes().decodeToString()
            ex.sendResponseHeaders(200, -1)
            ex.close()
        }
        start()
    }
    private val api = CrushApi(OkHttpClient(), "http://127.0.0.1:${server.address.port}".toHttpUrl())

    @AfterEach fun stop() = server.stop(0)

    @Test
    fun `provider key carries kind oauth and the token as a json object`() = runBlocking {
        api.setProviderOAuthToken("w1", "hyper", buildJsonObject { put("access_token", "a"); put("refresh_token", "r") })
        val (path, body) = seen.single()
        assertEquals("/v1/workspaces/w1/config/provider-key", path)
        val o = CrushJson.parseToJsonElement(body).jsonObject
        assertEquals("0", o["scope"]!!.jsonPrimitive.content)
        assertEquals("hyper", o["provider_id"]!!.jsonPrimitive.content)
        assertEquals("oauth", o["kind"]!!.jsonPrimitive.content)
        assertEquals("r", o["api_key"]!!.jsonObject["refresh_token"]!!.jsonPrimitive.content)
    }

    @Test
    fun `preferred model and refresh oauth bodies`() = runBlocking {
        api.setPreferredModel("w1", "large", "hyper", "prism")
        api.refreshOAuthToken("w1", "hyper")
        assertEquals("/v1/workspaces/w1/config/model", seen[0].first)
        val m = CrushJson.parseToJsonElement(seen[0].second).jsonObject
        assertEquals("large", m["model_type"]!!.jsonPrimitive.content)
        assertEquals("prism", m["model"]!!.jsonObject["model"]!!.jsonPrimitive.content)
        assertEquals("hyper", m["model"]!!.jsonObject["provider"]!!.jsonPrimitive.content)
        assertEquals("/v1/workspaces/w1/config/refresh-oauth", seen[1].first)
        assertEquals("hyper", CrushJson.parseToJsonElement(seen[1].second).jsonObject["provider_id"]!!.jsonPrimitive.content)
    }

    @Test
    fun `config set and remove carry scope key and value`() = runBlocking {
        api.setConfigField("w1", 1, ConfigPath.bind("options.tui.*", "x"), kotlinx.serialization.json.JsonPrimitive(true))
        api.removeConfigField("w1", 0, "options.debug")
        assertEquals("/v1/workspaces/w1/config/set", seen[0].first)
        val set = CrushJson.parseToJsonElement(seen[0].second).jsonObject
        assertEquals("1", set["scope"]!!.jsonPrimitive.content)
        assertEquals("options.tui.x", set["key"]!!.jsonPrimitive.content)
        assertEquals("true", set["value"]!!.jsonPrimitive.content)
        assertEquals("/v1/workspaces/w1/config/remove", seen[1].first)
        assertEquals("options.debug", CrushJson.parseToJsonElement(seen[1].second).jsonObject["key"]!!.jsonPrimitive.content)
    }

    @Test
    fun `config path escapes map keys`() {
        assertEquals("providers.my\\.prov.base_url", ConfigPath.bind("providers.*.base_url", "my.prov"))
        assertEquals("mcp.a\\*b.args", ConfigPath.of("mcp", "a*b", "args"))
    }
}
