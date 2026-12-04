package dev.ilgax.crushmobile.data

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import dev.ilgax.crushmobile.domain.profile.ConnectionProfile
import dev.ilgax.crushmobile.domain.profile.FolderDefaults
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

class DataStoreFolderSettingsTest {
    @TempDir lateinit var dir: File
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @AfterEach fun tearDown() { scope.cancel() }

    private fun settings() = DataStoreFolderSettings(PreferenceDataStoreFactory.create(scope = scope) { File(dir, "s.preferences_pb") })

    @Test fun `defaults are projects for Termux and home for SSH`() = runBlocking {
        val d = settings().defaults.first()
        assertEquals("~/projects", d.termux)
        assertEquals("~", d.ssh)
        assertEquals("~/projects", d.forProfile(ConnectionProfile.termux()))
        assertEquals("~", d.forProfile(ConnectionProfile("i", "n", host = "h", user = "u")))
    }

    @Test fun `values are stored and a blank one falls back to the default`() = runBlocking {
        val s = settings()
        s.setTermux("  ~/code ")
        s.setSsh("/srv/work")
        assertEquals(FolderDefaults("~/code", "/srv/work"), s.defaults.first())
        s.setTermux("   ")
        s.setSsh("")
        assertEquals(FolderDefaults(), s.defaults.first())
    }
}
