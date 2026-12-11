package dev.ilgax.crushmobile.domain.chat

import dev.ilgax.crushmobile.api.model.SelectedModel
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class ReasoningLabelTest {
    private fun model(reasoning: String?): JsonElement =
        Json.parseToJsonElement("""{"name":"M","context_window":200000${reasoning?.let { ""","reasoning":$it""" } ?: ""}}""")
    private fun sel(effort: String? = null, think: Boolean = false) = SelectedModel("m", "p", reasoningEffort = effort, think = think)
    private val levels = """{"thinking":"toggleable","effort_levels":[{"value":"low","display":"Low"},{"value":"high","display":"High"}],"default_effort_level":"low"}"""

    @Test fun `a model that cannot reason has no line`() {
        assertNull(ReasoningLabel.of(model(null), sel()))
        assertNull(ReasoningLabel.of(model("""{"thinking":"never"}"""), sel()))
        assertNull(ReasoningLabel.of(null, null))
    }

    @Test fun `without effort levels it is Thinking On or Off`() {
        val m = model("""{"thinking":"toggleable"}""")
        assertEquals("Thinking On", ReasoningLabel.of(m, sel(think = true)))
        assertEquals("Thinking Off", ReasoningLabel.of(m, sel()))
        assertEquals("Thinking Off", ReasoningLabel.of(m, null))
    }

    @Test fun `with effort levels it is the selected effort, else the default`() {
        assertEquals("Reasoning High", ReasoningLabel.of(model(levels), sel("high")))
        assertEquals("Reasoning Low", ReasoningLabel.of(model(levels), sel()))
        assertEquals("Reasoning X-High", ReasoningLabel.of(model(levels), sel("xhigh")))
    }

    @Test fun `the model info carries the window and the line`() {
        val info = ChatController.modelInfo(model(levels), Json.parseToJsonElement("""{"model":"m","provider":"p","reasoning_effort":"high"}"""))!!
        assertEquals(200_000L, info.contextWindow)
        assertEquals("Reasoning High", info.reasoning)
        assertEquals("p", info.provider)
    }
}
