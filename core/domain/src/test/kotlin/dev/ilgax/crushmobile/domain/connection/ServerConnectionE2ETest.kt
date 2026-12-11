package dev.ilgax.crushmobile.domain.connection

import dev.ilgax.crushmobile.api.CrushVersion
import dev.ilgax.crushmobile.api.model.Workspace
import dev.ilgax.crushmobile.domain.chat.CustomCommands
import dev.ilgax.crushmobile.domain.profile.AppKey
import dev.ilgax.crushmobile.domain.profile.AuthKind
import dev.ilgax.crushmobile.domain.profile.ConnectionProfile
import dev.ilgax.crushmobile.domain.profile.SecretStore
import dev.ilgax.crushmobile.domain.profile.StoredPrivateKey
import dev.ilgax.crushmobile.domain.settings.ConfigScope
import dev.ilgax.crushmobile.theme.CrushThemes
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import dev.ilgax.crushmobile.transport.FileKeyIdentity
import dev.ilgax.crushmobile.transport.InMemoryKnownHostsStore
import dev.ilgax.crushmobile.transport.PasswordMode
import dev.ilgax.crushmobile.transport.SshIdentity
import dev.ilgax.crushmobile.transport.SshdHarness
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CopyOnWriteArrayList

/**
 * The remote flow end to end (R-A, D28): a real sshd, a real `crush server` that the connection
 * starts over SSH itself, TOFU, password prompts. Needs CRUSH_BIN and sshd, else skipped.
 */
class ServerConnectionE2ETest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var sshd: SshdHarness? = null
    private var root: Path? = null
    private val conns = mutableListOf<ServerConnection>()

    @AfterEach
    fun tearDown() {
        conns.forEach { runBlocking { it.disconnect() } }
        // the server we started is detached on purpose: stop it
        root?.let { r -> runCatching { ProcessBuilder("pkill", "-f", r.toString()).start().waitFor() } }
        scope.cancel(); sshd?.close(); root?.toFile()?.deleteRecursively()
    }

    private class FakeSecrets : SecretStore {
        val passwords = HashMap<String, CharArray>()
        override suspend fun saveImportedKey(profileId: String, key: StoredPrivateKey) {}
        override suspend fun loadImportedKey(profileId: String): StoredPrivateKey? = null
        override suspend fun deleteImportedKey(profileId: String) {}
        override suspend fun savePassword(profileId: String, password: CharArray) { passwords[profileId] = password.copyOf() }
        override suspend fun loadPassword(profileId: String) = passwords[profileId]?.copyOf()
        override suspend fun forgetPassword(profileId: String) { passwords.remove(profileId) }
        override suspend fun profilesWithPassword() = passwords.keys.toSet()
    }

    private class Prompter(var trust: Boolean = true, var password: String? = null, var remember: Boolean = false) : UserPrompter {
        val hostPrompts = CopyOnWriteArrayList<String>()
        val passwordPrompts = CopyOnWriteArrayList<Boolean>()
        override suspend fun confirmHostKey(profileName: String, host: String, port: Int, keyType: String, fingerprint: String): Boolean {
            hostPrompts += fingerprint; return trust
        }
        override suspend fun askPassword(profileName: String, host: String, user: String, retry: Boolean): PasswordAnswer? {
            passwordPrompts += retry
            return password?.let { PasswordAnswer(it.toCharArray(), remember) }
        }
    }

    private class Env(val sshd: SshdHarness, val root: Path, val crushBin: String) {
        val home: Path = root.resolve("home")
        val project: Path = root.resolve("proj")
        val socket: Path = root.resolve("run/crush.sock")
    }

    private fun env(passwords: PasswordMode = PasswordMode.None): Env {
        val bin = System.getenv("CRUSH_BIN")
        Assumptions.assumeTrue(!bin.isNullOrBlank() && Files.isExecutable(Path.of(bin)), "CRUSH_BIN not set or not executable")
        val s = SshdHarness.startOrSkip(passwords).also { sshd = it }
        val r = Files.createTempDirectory("sc").also { root = it }
        Files.createDirectories(r.resolve("home")); Files.createDirectories(r.resolve("proj")); Files.createDirectories(r.resolve("bin"))
        // a copy the password test user can execute (the original may sit in a private directory)
        val copy = Files.copy(Path.of(bin!!), r.resolve("bin/crush"))
        copy.toFile().setExecutable(true, false)
        // sshd may run the session as another user (password tests): everything must be reachable
        runCatching { ProcessBuilder("chmod", "-R", "a+rwX", r.toString()).start().waitFor() }
        return Env(s, r, copy.toString())
    }

    private fun deps(e: Env, prompter: UserPrompter, secrets: SecretStore = FakeSecrets(), known: InMemoryKnownHostsStore = InMemoryKnownHostsStore()) =
        ConnectionDeps(
            secrets = secrets,
            appKey = object : AppKey {
                override fun identity(): SshIdentity = e.sshd.identity()
                override fun publicKeyOpenSsh() = "x"
                override fun fingerprint() = "x"
                override fun regenerate() {}
            },
            knownHosts = known, prompter = prompter,
            serverEnv = mapOf(
                "HOME" to e.home.toString(), "XDG_CONFIG_HOME" to e.home.resolve(".config").toString(),
                "XDG_DATA_HOME" to e.home.resolve(".local/share").toString(), "CRUSH_DISABLE_METRICS" to "1", "DO_NOT_TRACK" to "1",
            ),
        )

    private fun profile(e: Env, auth: AuthKind = AuthKind.AppKey, user: String = e.sshd.user) = ConnectionProfile(
        id = "p1", name = "test", host = "127.0.0.1", port = e.sshd.port, user = user, auth = auth,
        socketPath = e.socket.toString(), crushCommand = e.crushBin,
    )

    private fun connection(p: ConnectionProfile, d: ConnectionDeps) = ServerConnection(p, d, scope).also { conns += it }

    @Test
    fun `restart crush stops the server, starts a new one and the workspace can be reopened (D45)`() = runBlocking<Unit> {
        val e = env()
        val c = connection(profile(e), deps(e, Prompter()))
        c.connect()
        val ws = withTimeout(60_000) { c.openWorkspace(e.project.toString()) }
        val before = pidOf(e)
        assertNotNull(before)
        assertEquals(listOf(ws.path), c.openPaths())

        val paths = withTimeout(60_000) { c.restartServer() }
        assertEquals(listOf(ws.path), paths)
        assertTrue(c.openPaths().isEmpty(), "the old workspaces are closed")
        assertInstanceOf(ConnectionState.Connected::class.java, c.state.value)
        val after = pidOf(e)
        assertNotNull(after)
        assertTrue(before != after, "a new server process is running ($before -> $after)")
        assertEquals(1, pidsOf(e).size, "no stray server is left")

        val again = withTimeout(60_000) { c.openWorkspace(paths.single()) }
        assertNotNull(again.workspace.value)
    }

    @Test
    fun `the global config path comes from the server's own environment (D43)`() = runBlocking<Unit> {
        val e = env()
        val c = connection(profile(e), deps(e, Prompter()))
        c.connect()
        val loc = CrushServerLauncher(c.transport, e.socket.toString(), e.crushBin, emptyMap()).globalConfigLocation(c.socketPath!!)
        assertEquals(e.home.resolve(".local/share/crush/crush.json").toString(), loc.path)
        assertTrue(loc.fromServer)
    }

    @Test
    fun `each scope's own file is read over ssh and the origin of a value is known (D43)`() = runBlocking<Unit> {
        val e = env()
        val c = connection(profile(e), deps(e, Prompter()))
        c.connect()
        val ws = withTimeout(60_000) { c.openWorkspace(e.project.toString()) }
        val st = ws.settings
        // nothing written yet: both files are missing, which reads as empty
        st.reloadScopes()
        assertTrue(st.scopeConfigs.value.values.all { it.isEmpty() })

        st.setScope(ConfigScope.Global)
        assertTrue(st.setRaw("options.debug", JsonPrimitive(true)))
        st.setScope(ConfigScope.Project)
        assertTrue(st.setRaw("options.tui.compact_mode", JsonPrimitive(true)))

        val global = st.scopeConfigs.value.getValue(ConfigScope.Global)
        val project = st.scopeConfigs.value.getValue(ConfigScope.Project)
        assertEquals(JsonPrimitive(true), (global["options"] as JsonObject)["debug"])
        assertNull((global["options"] as JsonObject)["tui"], "the global file holds only its own entries")
        assertNull((project["options"] as JsonObject)["debug"], "the project file holds only its own entries")
        assertEquals(ConfigScope.Global, st.origin("options.debug"))
        assertEquals(ConfigScope.Project, st.origin("options.tui.compact_mode"))
        assertNull(st.origin("options.disable_metrics"))
        assertTrue(Files.exists(e.home.resolve(".local/share/crush/crush.json")), "the global file is where it was resolved")
        assertTrue(st.globalVerified)
    }

    @Test
    fun `custom markdown commands are read over ssh from the user and project directories and expanded (D55)`() = runBlocking<Unit> {
        val e = env()
        fun put(path: Path, text: String) { Files.createDirectories(path.parent); Files.writeString(path, text) }
        put(e.home.resolve(".config/crush/commands/greet.md"), "Hello \$NAME from \$PLACE, \$NAME!")
        put(e.home.resolve(".config/crush/commands/team/review.md"), "Review the diff.")
        put(e.home.resolve(".crush/commands/notes.txt"), "not markdown")
        put(e.home.resolve(".crush/commands/home.md"), "Home command")
        put(e.project.resolve(".crush/commands/deploy/prod.md"), "Deploy \$ENV")
        runCatching { ProcessBuilder("chmod", "-R", "a+rwX", e.root.toString()).start().waitFor() }
        val c = connection(profile(e), deps(e, Prompter()))
        c.connect()
        val ws = withTimeout(60_000) { c.openWorkspace(e.project.toString()) }
        val cmds = ws.customCommands()
        assertEquals(listOf("user:greet", "user:team:review", "user:home", "project:deploy:prod"), cmds.map { it.id })
        val greet = cmds.first()
        assertEquals(listOf("NAME", "PLACE"), greet.arguments)
        assertEquals("Hello Ada from Mars, Ada!", CustomCommands.render(greet, mapOf("NAME" to "Ada", "PLACE" to "Mars")))
        assertEquals("Review the diff.", CustomCommands.render(cmds[1], emptyMap()))
        assertEquals("Deploy staging", CustomCommands.render(cmds.last(), mapOf("ENV" to "staging")))
    }

    private fun pidsOf(e: Env): List<String> =
        ProcessBuilder("pgrep", "-f", "server --host unix://${e.socket}").start().inputStream.bufferedReader().readLines().filter { it.isNotBlank() }

    private fun pidOf(e: Env): String? = pidsOf(e).firstOrNull()

    @Test
    fun `starts crush over ssh, opens a workspace and chats state is reachable`() = runBlocking<Unit> {
        val e = env()
        val prompter = Prompter()
        val c = connection(profile(e), deps(e, prompter))
        c.connect()
        val st = c.state.value as ConnectionState.Connected
        assertEquals("v${CrushVersion.VERSION}", st.version?.version)
        assertNull(st.versionWarning)
        assertTrue(Files.exists(e.socket), "server socket was created")
        assertEquals(1, prompter.hostPrompts.size, "unknown host key is asked once")

        val ws = withTimeout(60_000) { c.openWorkspace(e.project.toString()) }
        assertNotNull(ws.workspace.value)
        // No provider configured: the agent cannot be built, and that is reported rather than thrown.
        assertNotNull(withTimeout(10_000) { ws.agentError.value ?: run { ws.retryAgentInit(); ws.agentError.value } })
        // theme: no config set, so the default palette
        assertEquals(CrushThemes.CHARMTONE_PANTHER, ws.palette(ws.config.value))
        val s = ws.createSession("hello")
        assertTrue(ws.sessions.value.any { it.id == s.id })
        val chat = ws.openChat(s.id)
        assertTrue(chat.state.value.loaded)
        ws.deleteSession(s.id)
        ws.close()
    }

    @Test
    fun `a new session exists on the server only after the first send (D71)`() = runBlocking<Unit> {
        val e = env()
        val c = connection(profile(e), deps(e, Prompter()))
        c.connect()
        val ws = withTimeout(60_000) { c.openWorkspace(e.project.toString()) }
        ws.refreshSessions()
        val before = ws.sessions.value.map { it.id }.toSet()
        val landing = ws.openNewChat()
        assertNull(landing.sessionId.value)
        assertTrue(landing.state.value.loaded, "the landing state is shown at once")
        ws.refreshSessions()
        assertEquals(before, ws.sessions.value.map { it.id }.toSet(), "opening the landing state makes no session")
        landing.send("hello")
        val id = withTimeout(30_000) { landing.sessionId.filterNotNull().first() }
        ws.refreshSessions()
        assertEquals(before + id, ws.sessions.value.map { it.id }.toSet())
        assertEquals("New Session", ws.sessions.value.single { it.id == id }.title)
        assertEquals(id, landing.state.value.sessionId)
        ws.close()
    }

    @Test
    fun `reuses a running server and reconnects`() = runBlocking<Unit> {
        val e = env()
        val known = InMemoryKnownHostsStore()
        val c1 = connection(profile(e), deps(e, Prompter(), known = known))
        c1.connect()
        val pid1 = Files.readAllBytes(e.socket.resolveSibling("server.log")).size // log exists = we started it
        c1.disconnect()
        val prompter2 = Prompter(trust = false) // host is known now: must not prompt
        val c2 = connection(profile(e), deps(e, prompter2, known = known))
        c2.connect()
        assertTrue(c2.state.value is ConnectionState.Connected)
        assertTrue(prompter2.hostPrompts.isEmpty())
        assertTrue(pid1 >= 0)
    }

    @Test
    fun `declining the host key fails closed`() = runBlocking<Unit> {
        val e = env()
        val c = connection(profile(e), deps(e, Prompter(trust = false)))
        val ex = assertThrows<ConnectionFailureException> { c.connect() }
        assertInstanceOf(ConnectionFailure.HostKeyRejected::class.java, ex.failure)
        assertTrue(c.state.value is ConnectionState.Failed)
    }

    @Test
    fun `a changed host key is a hard failure without a prompt`() = runBlocking<Unit> {
        val e = env()
        val known = InMemoryKnownHostsStore()
        connection(profile(e), deps(e, Prompter(), known = known)).connect()
        e.sshd.restartWithNewHostKey()
        val prompter = Prompter()
        val ex = assertThrows<ConnectionFailureException> { connection(profile(e), deps(e, prompter, known = known)).connect() }
        val f = assertInstanceOf(ConnectionFailure.HostKeyChanged::class.java, ex.failure)
        assertTrue(f.detail.contains("Presented"))
        assertTrue(prompter.hostPrompts.isEmpty())
    }

    @Test
    fun `missing crush binary is explained`() = runBlocking<Unit> {
        val e = env()
        val p = profile(e).copy(crushCommand = "definitely-not-crush")
        val ex = assertThrows<ConnectionFailureException> { connection(p, deps(e, Prompter())).connect() }
        assertInstanceOf(ConnectionFailure.CrushNotInstalled::class.java, ex.failure)
    }

    @Test
    fun `password login prompts and remembers on request`() = runBlocking<Unit> {
        val e = env(PasswordMode.PasswordOnly)
        val secrets = FakeSecrets()
        val prompter = Prompter(password = SshdHarness.PASSWORD, remember = true)
        val p = profile(e, AuthKind.Password, SshdHarness.PASSWORD_USER)
        connection(p, deps(e, prompter, secrets)).connect()
        assertEquals(1, prompter.passwordPrompts.size)
        assertEquals(setOf("p1"), secrets.profilesWithPassword())

        // next time the remembered password is used without a prompt
        val again = Prompter(password = null)
        connection(p, deps(e, again, secrets)).connect()
        assertTrue(again.passwordPrompts.isEmpty())
    }

    @Test
    fun `a wrong remembered password is forgotten and asked again`() = runBlocking<Unit> {
        val e = env(PasswordMode.PasswordOnly)
        val secrets = FakeSecrets().also { it.passwords["p1"] = "wrong".toCharArray() }
        val prompter = Prompter(password = SshdHarness.PASSWORD)
        connection(profile(e, AuthKind.Password, SshdHarness.PASSWORD_USER), deps(e, prompter, secrets)).connect()
        assertEquals(1, prompter.passwordPrompts.size)
    }

    @Test
    fun `cancelling the password prompt is reported`() = runBlocking<Unit> {
        val e = env(PasswordMode.PasswordOnly)
        val ex = assertThrows<ConnectionFailureException> {
            connection(profile(e, AuthKind.Password, SshdHarness.PASSWORD_USER), deps(e, Prompter(password = null))).connect()
        }
        assertInstanceOf(ConnectionFailure.AuthCancelled::class.java, ex.failure)
    }

    @Test
    fun `socket and command expansion only allows safe text`() {
        assertEquals("\"\$HOME/.crush-mobile/crush.sock\"", CrushServerLauncher.expandable("~/.crush-mobile/crush.sock", "x"))
        assertEquals("\"\$HOME/bin/crush\"", CrushServerLauncher.expandable("\$HOME/bin/crush", "x"))
        assertEquals("\"crush\"", CrushServerLauncher.expandable("crush", "x"))
        assertEquals("\"/opt/crush/bin/crush\"", CrushServerLauncher.expandable("/opt/crush/bin/crush", "x"))
        listOf("crush; rm", "\$(id)", "a b", "`x`", "~/", "").forEach {
            assertThrows<IllegalArgumentException>(it) { CrushServerLauncher.expandable(it, "x") }
        }
    }
}
