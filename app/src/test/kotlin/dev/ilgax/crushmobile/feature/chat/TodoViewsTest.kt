package dev.ilgax.crushmobile.feature.chat

import dev.ilgax.crushmobile.api.model.Todo
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class TodoViewsTest {
    private fun t(status: String) = Todo(content = "c", status = status, activeForm = "a")

    @Test fun `the pill counts finished todos and hides when all are done or none exist`() {
        assertEquals("To-Do 1/3", todoPillLabel(listOf(t("completed"), t("in_progress"), t("pending"))))
        assertNull(todoPillLabel(listOf(t("completed"), t("completed"))))
        assertNull(todoPillLabel(emptyList()))
    }

    @Test fun `a todos tool input is read, and garbage gives an empty list`() {
        val l = parseTodosInput("""{"todos":[{"content":"Write","status":"pending","active_form":"Writing"}]}""")
        assertEquals(listOf(Todo("Write", "pending", "Writing")), l)
        assertEquals(emptyList<Todo>(), parseTodosInput("{not json"))
        assertEquals(emptyList<Todo>(), parseTodosInput("{}"))
    }
}
