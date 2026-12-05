package dev.ilgax.crushmobile.domain.chat

import dev.ilgax.crushmobile.api.model.MCPPrompt
import dev.ilgax.crushmobile.api.model.RunComplete
import dev.ilgax.crushmobile.api.model.SkillInfo
import dev.ilgax.crushmobile.api.model.UpdateAvailable
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class Phase3Test {
    // ---- modes ------------------------------------------------------------

    @Test fun `the badge puts plan before sysadmin before yolo and hides in plain coding`() {
        assertNull(ModeState().badge)
        assertEquals(ModeBadge.Yolo, ModeState(permission = PermissionMode.Yolo).badge)
        assertEquals(ModeBadge.Sysadmin, ModeState(permission = PermissionMode.Sysadmin).badge)
        assertEquals(ModeBadge.Plan, ModeState(InputMode.Plan, PermissionMode.Yolo).badge)
        assertEquals(ModeBadge.Plan, ModeState(InputMode.Plan, PermissionMode.Sysadmin).badge)
    }

    @Test fun `the banner follows the mode landed in`() {
        assertEquals(ModeRules.PLAN_BANNER, ModeRules.banner(ModeState(InputMode.Plan, PermissionMode.Yolo)))
        assertEquals(ModeRules.SYSADMIN_BANNER, ModeRules.banner(ModeState(permission = PermissionMode.Sysadmin)))
        assertEquals(ModeRules.YOLO_BANNER, ModeRules.banner(ModeState(permission = PermissionMode.Yolo)))
        assertEquals(ModeRules.CODE_BANNER, ModeRules.banner(ModeState()))
        assertEquals("Plan with Crush before generating any code.", ModeRules.PLAN_BANNER)
    }

    @Test fun `a toggle goes to normal when the target is already active`() {
        assertEquals(PermissionMode.Yolo, ModeRules.toggled(PermissionMode.Normal, PermissionMode.Yolo))
        assertEquals(PermissionMode.Normal, ModeRules.toggled(PermissionMode.Yolo, PermissionMode.Yolo))
        assertEquals(PermissionMode.Sysadmin, ModeRules.toggled(PermissionMode.Yolo, PermissionMode.Sysadmin))
        assertTrue(ModeState(permission = PermissionMode.Sysadmin).yoloActive)
    }

    @Test fun `permission and agent names map as on the wire and unknown ones are ignored`() {
        assertEquals(PermissionMode.Sysadmin, PermissionMode.of("sysadmin"))
        assertEquals(PermissionMode.Normal, PermissionMode.of(null))
        assertEquals(PermissionMode.Normal, PermissionMode.of("whatever"))
        assertEquals(InputMode.Plan, InputMode.ofAgent("plan"))
        assertEquals(InputMode.Code, InputMode.ofAgent("coder"))
        assertNull(InputMode.ofAgent(""))
        assertNull(InputMode.ofAgent(null))
    }

    // ---- plan handoff -----------------------------------------------------

    @Test fun `the plan marker counts only on a line of its own`() {
        val m = ModeRules.PLAN_READY_MARKER
        assertTrue(ModeRules.planReady("# Plan\n1. do it\n$m"))
        assertTrue(ModeRules.planReady("plan\n  $m   \nmore"))
        assertTrue(ModeRules.planReady("plan\n`$m`"))
        assertFalse(ModeRules.planReady("I will end with $m when done"))
        assertFalse(ModeRules.planReady("no marker"))
        assertFalse(ModeRules.planReady(null))
    }

    @Test fun `the handoff opens for a clean plan mode run of this session only`() {
        val s = ChatState("s1")
        val ok = RunComplete(sessionId = "s1", text = "plan\n" + ModeRules.PLAN_READY_MARKER)
        assertTrue(ChatReducer.planHandoffDue(s, ok, InputMode.Plan))
        assertFalse(ChatReducer.planHandoffDue(s, ok, InputMode.Code))
        assertFalse(ChatReducer.planHandoffDue(s, ok.copy(sessionId = "s2"), InputMode.Plan))
        assertFalse(ChatReducer.planHandoffDue(s, ok.copy(error = "boom"), InputMode.Plan))
        assertFalse(ChatReducer.planHandoffDue(s, ok.copy(cancelled = true), InputMode.Plan))
        assertFalse(ChatReducer.planHandoffDue(s, ok.copy(text = "just chatting"), InputMode.Plan))
    }

    // ---- slash commands ---------------------------------------------------

    private val skill = SkillInfo(id = "/p/SKILL.md", name = "review", description = "Review code", label = "", userInvocable = true)
    private val hidden = SkillInfo(id = "/q/SKILL.md", name = "internal", userInvocable = false)
    private val prompt = MCPPrompt(id = "srv:fix", promptId = "fix", clientId = "srv", description = "Fix a bug")

    @Test fun `the slash list holds palette commands then skills then mcp prompts`() {
        val list = SlashCatalog.build(listOf(skill, hidden), listOf(prompt), null, hasSession = true, ModeState())
        val titles = list.map { it.title }
        assertEquals(
            listOf("New Session", "Switch Model", "Summarize Session", "Plan Mode", "Toggle Yolo Mode", "Toggle Sysadmin Mode", "Initialize Project", "user:review", "fix"),
            titles,
        )
        assertEquals("srv · Fix a bug", list.last().subtitle)
    }

    @Test fun `summarize needs a session and the thinking toggle names what it does`() {
        val none = SlashCatalog.build(emptyList(), emptyList(), null, hasSession = false, ModeState())
        assertFalse(none.any { it.title == "Summarize Session" })
        assertTrue(SlashCatalog.build(emptyList(), emptyList(), SlashCatalog.Thinking(on = false), true, ModeState()).any { it.title == "Enable Thinking Mode" })
        assertTrue(SlashCatalog.build(emptyList(), emptyList(), SlashCatalog.Thinking(on = true), true, ModeState()).any { it.title == "Disable Thinking Mode" })
        assertTrue(SlashCatalog.build(emptyList(), emptyList(), null, true, ModeState(InputMode.Plan)).any { it.title == "Leave Plan Mode" })
    }

    @Test fun `a slash query is a leading slash without whitespace`() {
        assertEquals("", SlashCatalog.query("/"))
        assertEquals("su", SlashCatalog.query("/su"))
        assertNull(SlashCatalog.query(""))
        assertNull(SlashCatalog.query("hi /su"))
        assertNull(SlashCatalog.query("/su mm"))
    }

    @Test fun `the slash filter is fuzzy and ranks the closer match first`() {
        val list = SlashCatalog.build(listOf(skill), listOf(prompt), null, true, ModeState())
        assertEquals(list, SlashCatalog.filter(list, ""))
        assertEquals("Summarize Session", SlashCatalog.filter(list, "summ").first().title)
        assertEquals("Toggle Yolo Mode", SlashCatalog.filter(list, "yolo").first().title)
        assertTrue(SlashCatalog.filter(list, "zzz").isEmpty())
        assertEquals("Initialize Project", SlashCatalog.filter(list, "ini").first().title)
    }

    @Test fun `fuzzy matching is case-insensitive in order and drops what does not match`() {
        val l = listOf("Fix login", "Refactor", "fixture")
        assertEquals(setOf("Fix login", "fixture"), Fuzzy.filter(l, "FIX") { it }.toSet())
        assertEquals("fixture", Fuzzy.filter(l, "fix") { it }.first(), "the shorter, tighter match wins")
        assertEquals(listOf("Refactor"), Fuzzy.filter(l, "rfc") { it })
        assertTrue(Fuzzy.filter(l, "xif") { it }.isEmpty())
        assertEquals(l, Fuzzy.filter(l, "  ") { it })
    }

    // ---- update notice ----------------------------------------------------

    @Test fun `the update notice uses the TUI wording`() {
        assertEquals("Crush update available: v0.105.0 → v0.106.0.", UpdateNotice.text(UpdateAvailable("0.105.0", "0.106.0")))
        assertEquals(
            "This is a development version of Crush. The latest version is v0.106.0.",
            UpdateNotice.text(UpdateAvailable("devel", "0.106.0", isDevelopment = true)),
        )
    }
}
