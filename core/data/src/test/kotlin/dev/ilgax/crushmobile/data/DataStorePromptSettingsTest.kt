package dev.ilgax.crushmobile.data

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import dev.ilgax.crushmobile.domain.chat.BusyPromptMode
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

class DataStorePromptSettingsTest {
    @TempDir lateinit var dir: File
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @AfterEach fun tearDown() { scope.cancel() }

    @Test fun `steer is the default and the choice persists`() = runBlocking {
        val s = DataStorePromptSettings(PreferenceDataStoreFactory.create(scope = scope) { File(dir, "p.preferences_pb") })
        assertEquals(BusyPromptMode.Steer, s.busyPromptMode.first())
        s.setBusyPromptMode(BusyPromptMode.Queue)
        assertEquals(BusyPromptMode.Queue, s.busyPromptMode.first())
        s.setBusyPromptMode(BusyPromptMode.Steer)
        assertEquals(BusyPromptMode.Steer, s.busyPromptMode.first())
    }
}
