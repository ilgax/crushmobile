package dev.ilgax.crushmobile.data

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import dev.ilgax.crushmobile.domain.profile.AuthKind
import dev.ilgax.crushmobile.domain.profile.ConnectionProfile
import dev.ilgax.crushmobile.domain.profile.ProfileKind
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

class DataStoreProfileRepositoryTest {
    @TempDir lateinit var dir: File
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @AfterEach fun tearDown() { scope.cancel() }

    private fun repo(name: String = "p") =
        DataStoreProfileRepository(PreferenceDataStoreFactory.create(scope = scope) { File(dir, "$name.preferences_pb") })

    private val remote = ConnectionProfile(id = "r1", name = "dev box", host = "example.org", port = 2222, user = "me", auth = AuthKind.ImportedKey, crushCommand = "/opt/crush")

    @Test
    fun `profiles are stored and read back`() = runBlocking {
        val r = repo()
        r.upsert(remote)
        r.upsert(ConnectionProfile.termux("u0_a9"))
        val list = r.profiles.first()
        assertEquals(listOf("r1", ConnectionProfile.TERMUX_ID), list.map { it.id })
        assertEquals(remote, list[0])
        assertEquals(ProfileKind.LocalTermux, list[1].kind)
        assertEquals(8122, list[1].port)
    }

    @Test
    fun `legacy termux name is migrated and custom names are kept`() = runBlocking {
        val r = repo()
        r.upsert(ConnectionProfile.termux("u0_a9").copy(name = ConnectionProfile.LEGACY_TERMUX_NAME))
        r.upsert(remote.copy(name = ConnectionProfile.LEGACY_TERMUX_NAME))
        assertEquals("This device", r.get(ConnectionProfile.TERMUX_ID)!!.name)
        assertEquals(ConnectionProfile.LEGACY_TERMUX_NAME, r.get("r1")!!.name)
        r.upsert(ConnectionProfile.termux("u0_a9").copy(name = "My phone"))
        assertEquals("My phone", r.get(ConnectionProfile.TERMUX_ID)!!.name)
    }

    @Test
    fun `upsert replaces and delete removes`() = runBlocking {
        val r = repo()
        r.upsert(remote)
        r.upsert(remote.copy(name = "renamed").withRecentWorkspace("/a").withRecentWorkspace("/b").withRecentWorkspace("/a"))
        val got = r.get("r1")!!
        assertEquals("renamed", got.name)
        assertEquals(listOf("/a", "/b"), got.recentWorkspaces)
        r.delete("r1")
        assertNull(r.get("r1"))
        assertEquals(0, r.profiles.first().size)
    }

    @Test
    fun `recent workspaces are capped`() {
        var p = remote
        repeat(12) { p = p.withRecentWorkspace("/w$it") }
        assertEquals(ConnectionProfile.MAX_RECENT, p.recentWorkspaces.size)
        assertEquals("/w11", p.recentWorkspaces.first())
    }

    @Test
    fun `an empty store reads as no profiles`() = runBlocking {
        assertEquals(0, repo("c").profiles.first().size)
    }
}
