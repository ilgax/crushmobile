package dev.ilgax.crushmobile.api

import java.io.File
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/** The generated Proto.kt must come from the pinned Crush tag (`crush` in gradle/libs.versions.toml). */
class GeneratedHeaderTest {
    @Test
    fun `Proto kt is generated from the pinned tag`() {
        // Gradle runs tests with the module dir as the working directory.
        val first = File("src/main/kotlin/dev/ilgax/crushmobile/api/model/Proto.kt").useLines { it.first() }
        val tag = Regex("""from Crush (v\d+\.\d+\.\d+)""").find(first)?.groupValues?.get(1)
        assertEquals(
            "v${CrushVersion.VERSION}", tag,
            "Proto.kt header says '$first'; regenerate with tools/protogen/gen.sh <crush-src-dir>",
        )
    }
}
