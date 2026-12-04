package dev.ilgax.crushmobile.crash

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

class CrashReporterTest {
    @TempDir lateinit var dir: File

    @Test fun `the report has build info, thread and the stack trace`() {
        val r = CrashReporter.format(IllegalStateException("boom"), "main", linkedMapOf("app" to "0.1.0 (1)", "device" to "Pixel"), 0L)
        assertTrue(r.contains("app: 0.1.0 (1)") && r.contains("device: Pixel") && r.contains("thread: main"), r)
        assertTrue(r.contains("java.lang.IllegalStateException: boom") && r.contains("CrashReporterTest"), r)
    }

    @Test fun `a huge trace is cut`() {
        val t = RuntimeException("x".repeat(200_000))
        assertTrue(CrashReporter.format(t, "t", emptyMap(), 0L).length <= 64 * 1024)
    }

    @Test fun `write read and clear round trip`() {
        val crash = File(dir, "crash")
        assertNull(CrashReporter.read(crash))
        CrashReporter.write(crash, "report")
        assertEquals("report", CrashReporter.read(crash))
        CrashReporter.clear(crash)
        assertNull(CrashReporter.read(crash))
    }
}
