package dev.ilgax.crushmobile.data

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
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

class DataStoreAppearanceSettingsTest {
    @TempDir lateinit var dir: File
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @AfterEach fun tearDown() { scope.cancel() }

    @Test fun `amoled is off by default and persists`() = runBlocking {
        val s = DataStoreAppearanceSettings(PreferenceDataStoreFactory.create(scope = scope) { File(dir, "a.preferences_pb") })
        assertEquals(false, s.amoled.first())
        s.setAmoled(true)
        assertEquals(true, s.amoled.first())
        s.setAmoled(false)
        assertEquals(false, s.amoled.first())
    }

    @Test fun `logo stretch is on by default and persists`() = runBlocking {
        val s = DataStoreAppearanceSettings(PreferenceDataStoreFactory.create(scope = scope) { File(dir, "b.preferences_pb") })
        assertEquals(true, s.stretchLogo.first())
        s.setStretchLogo(false)
        assertEquals(false, s.stretchLogo.first())
    }
}
