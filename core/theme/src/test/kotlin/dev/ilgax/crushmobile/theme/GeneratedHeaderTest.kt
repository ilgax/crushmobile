package dev.ilgax.crushmobile.theme

import java.io.File
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/** The generated CrushThemes.kt must come from the pinned Crush tag (`crush` in gradle/libs.versions.toml). */
class GeneratedHeaderTest {
    @Test
    fun `CrushThemes kt is generated from the pinned tag`() {
        val pin = checkNotNull(System.getProperty("crush.version")) { "crush.version is set by core/theme/build.gradle.kts" }
        // Gradle runs tests with the module dir as the working directory.
        val first = File("src/main/kotlin/dev/ilgax/crushmobile/theme/CrushThemes.kt").useLines { it.first() }
        val tag = Regex("""from Crush (v\d+\.\d+\.\d+)""").find(first)?.groupValues?.get(1)
        assertEquals(
            "v$pin", tag,
            "CrushThemes.kt header says '$first'; regenerate with tools/themegen/gen.sh <crush-src-dir>",
        )
    }
}
