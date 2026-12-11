package dev.ilgax.crushmobile.domain.terminal

import dev.ilgax.crushmobile.api.model.ContentPart
import dev.ilgax.crushmobile.domain.connection.ConnectionDeps
import dev.ilgax.crushmobile.domain.connection.PasswordAnswer
import dev.ilgax.crushmobile.domain.connection.ServerConnection
import dev.ilgax.crushmobile.domain.connection.UserPrompter
import dev.ilgax.crushmobile.domain.profile.AppKey
import dev.ilgax.crushmobile.domain.profile.AuthKind
import dev.ilgax.crushmobile.domain.profile.ConnectionProfile
import dev.ilgax.crushmobile.domain.profile.SecretStore
import dev.ilgax.crushmobile.domain.profile.StoredPrivateKey
import dev.ilgax.crushmobile.domain.profile.TerminalSettings
import dev.ilgax.crushmobile.transport.InMemoryKnownHostsStore
import dev.ilgax.crushmobile.transport.SshIdentity
import dev.ilgax.crushmobile.transport.SshdHarness
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path

/**
 * The app's wiring of the terminal host (D66) through [ServerConnection]: a real sshd, a real `crush server` started over it
 * and a mock LLM. The setting decides whether the stream registers as a terminal host; the workspace session answers the
 * server's `terminal_call` events with the host's results.
 */
class TerminalWiringE2ETest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var sshd: SshdHarness? = null
    private var root: Path? = null
    private var llm: MockLlm? = null
    private var conn: ServerConnection? = null

    @AfterEach
    fun tearDown() {
        conn?.let { runBlocking { it.disconnect() } }
        root?.let { r -> runCatching { ProcessBuilder("pkill", "-f", r.toString()).start().waitFor() } }
        scope.cancel(); llm?.close(); sshd?.close(); root?.toFile()?.deleteRecursively()
    }

    private class Setting(initial: Boolean) : TerminalSettings {
        val flow = MutableStateFlow(initial)
        override val onDevice = flow
        override suspend fun setOnDevice(on: Boolean) { flow.value = on }
    }

    private fun connect(setting: TerminalSettings, script: (kotlinx.serialization.json.JsonObject, Int) -> MockLlm.Reply): Pair<ServerConnection, Path> {
        val bin = System.getenv("CRUSH_BIN")
        Assumptions.assumeTrue(!bin.isNullOrBlank() && Files.isExecutable(Path.of(bin)), "CRUSH_BIN not set or not executable")
        val s = SshdHarness.startOrSkip().also { sshd = it }
        val r = Files.createTempDirectory("tw").also { root = it }
        val home = Files.createDirectories(r.resolve("home"))
        val project = Files.createDirectories(r.resolve("proj"))
        Files.createDirectories(r.resolve("bin"))
        val copy = Files.copy(Path.of(bin!!), r.resolve("bin/crush")).also { it.toFile().setExecutable(true, false) }
        val m = MockLlm(script).also { llm = it }
        Files.createDirectories(home.resolve(".config/crush"))
        Files.writeString(
            home.resolve(".config/crush/crushrc"),
            """
            provider add mock --type completions --base-url "${m.baseUrl}" --api-key dummy
            model add mock/mock-model --name "Mock Model" --context-window 8000 --default-max-tokens 1000
            model large mock/mock-model
            model small mock/mock-model
            """.trimIndent() + "\n",
        )
        runCatching { ProcessBuilder("chmod", "-R", "a+rwX", r.toString()).start().waitFor() }
        val deps = ConnectionDeps(
            secrets = object : SecretStore {
                override suspend fun saveImportedKey(profileId: String, key: StoredPrivateKey) {}
                override suspend fun loadImportedKey(profileId: String): StoredPrivateKey? = null
                override suspend fun deleteImportedKey(profileId: String) {}
                override suspend fun savePassword(profileId: String, password: CharArray) {}
                override suspend fun loadPassword(profileId: String): CharArray? = null
                override suspend fun forgetPassword(profileId: String) {}
                override suspend fun profilesWithPassword() = emptySet<String>()
            },
            appKey = object : AppKey {
                override fun identity(): SshIdentity = s.identity()
                override fun publicKeyOpenSsh() = "x"
                override fun fingerprint() = "x"
                override fun regenerate() {}
            },
            knownHosts = InMemoryKnownHostsStore(),
            prompter = object : UserPrompter {
                override suspend fun confirmHostKey(profileName: String, host: String, port: Int, keyType: String, fingerprint: String) = true
                override suspend fun askPassword(profileName: String, host: String, user: String, retry: Boolean): PasswordAnswer? = null
            },
            serverEnv = mapOf(
                "HOME" to home.toString(), "XDG_CONFIG_HOME" to home.resolve(".config").toString(),
                "XDG_DATA_HOME" to home.resolve(".local/share").toString(), "CRUSH_DISABLE_METRICS" to "1", "DO_NOT_TRACK" to "1",
            ),
            terminalSettings = setting, terminalScreens = FakeScreens(),
        )
        val profile = ConnectionProfile(
            id = "p1", name = "test", host = "127.0.0.1", port = s.port, user = s.user, auth = AuthKind.AppKey,
            socketPath = r.resolve("run/crush.sock").toString(), crushCommand = copy.toString(),
        )
        val c = ServerConnection(profile, deps, scope).also { conn = it }
        runBlocking { c.connect() }
        return c to project
    }

    private fun toolResults(chat: dev.ilgax.crushmobile.domain.chat.ChatController) =
        chat.state.value.messages.flatMap { it.parts }.filterIsInstance<ContentPart.ToolResultPart>().map { it.value }

    @Test
    fun `the workspace answers the agent's terminal calls with the host's results`() = runBlocking<Unit> {
        val calls = listOf(
            """{"action":"start","command":"echo hi-from-pty; sleep 300","wait":false}""",
            """{"action":"read","wait_for":"hi-from-pty","wait_seconds":30}""",
            """{"action":"kill"}""",
        )
        val (c, project) = connect(Setting(true)) { _, i ->
            if (i < calls.size) MockLlm.Reply.ToolCall("terminal", calls[i], id = "call_$i") else MockLlm.Reply.Text("finished")
        }
        val ws = withTimeout(90_000) { c.openWorkspace(project.toString(), permissionMode = "yolo") }
        val host = ws.terminals!!
        val session = ws.createSession("terminal")
        val chat = ws.openChat(session.id)
        chat.send("run it")

        val end = System.currentTimeMillis() + 90_000
        while (toolResults(chat).size < 3 && System.currentTimeMillis() < end) Thread.sleep(100)
        val results = toolResults(chat)
        assertEquals(3, results.size, results.joinToString("\n---\n") { it.content })
        assertTrue(results.none { it.isError }, results.joinToString("\n---\n") { it.content })
        assertTrue("Terminal session 001 started" in results[0].content, results[0].content)
        assertTrue("\"hi-from-pty\" is on the screen." in results[1].content, results[1].content)
        assertTrue(results[2].content.startsWith("Session terminated."), results[2].content)
        assertTrue(host.sessions.value.single().exited)
        assertEquals(session.id, host.sessions.value.single().owner)
    }

    @Test
    fun `with the setting off there is no host and the agent is told the terminal is unavailable`() = runBlocking<Unit> {
        val (c, project) = connect(Setting(false)) { _, i ->
            if (i == 0) MockLlm.Reply.ToolCall("terminal", """{"action":"start","command":"echo no","wait":false}""", id = "call_x") else MockLlm.Reply.Text("ok")
        }
        val ws = withTimeout(90_000) { c.openWorkspace(project.toString(), permissionMode = "yolo") }
        assertNull(ws.terminals)
        val chat = ws.openChat(ws.createSession("terminal").id)
        chat.send("run it")
        val end = System.currentTimeMillis() + 60_000
        while (toolResults(chat).isEmpty() && System.currentTimeMillis() < end) Thread.sleep(100)
        val r = toolResults(chat).single()
        assertTrue(r.isError, r.content)
        assertTrue("terminal" in r.content, r.content)
    }
}
