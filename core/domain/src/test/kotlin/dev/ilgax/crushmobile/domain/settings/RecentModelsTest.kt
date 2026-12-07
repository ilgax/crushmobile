package dev.ilgax.crushmobile.domain.settings

import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class RecentModelsTest {
    private val cfg = Json.parseToJsonElement(
        """{"recent_models":{"large":[{"provider":"a","model":"m1"},{"provider":"b","model":"m2"},{"provider":"a","model":"gone"},{"provider":"","model":"x"}],"small":[{"provider":"a","model":"s1"}]}}""",
    )

    @Test fun `large and small have their own lists, most recent first`() {
        assertEquals(listOf("a" to "m1", "b" to "m2", "a" to "gone"), RecentModels.of(cfg, "large"))
        assertEquals(listOf("a" to "s1"), RecentModels.of(cfg, "small"))
    }

    @Test fun `models that are no longer available are skipped`() {
        assertEquals(listOf("a" to "m1", "b" to "m2"), RecentModels.of(cfg, "large") { _, m -> m != "gone" })
    }

    @Test fun `no config or no recents gives nothing`() {
        assertEquals(emptyList<Pair<String, String>>(), RecentModels.of(null, "large"))
        assertEquals(emptyList<Pair<String, String>>(), RecentModels.of(Json.parseToJsonElement("{}"), "large"))
        assertEquals(emptyList<Pair<String, String>>(), RecentModels.of(cfg, "other"))
    }
}
