package dev.ilgax.crushmobile.domain.chat

import dev.ilgax.crushmobile.api.model.MCPPrompt
import dev.ilgax.crushmobile.api.model.SkillInfo
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** Crush's own rules for custom markdown commands (`internal/commands/commands.go`, `ui.go` substituteArgs). */
class CustomCommandsTest {
    private fun f(s: CommandSource, rel: String, content: String = "x") = CommandFile(s, rel, content)

    @Test fun `ids carry the source prefix and join folders with a colon, without the extension`() {
        assertEquals("user:review", CustomCommands.commandId(CommandSource.UserConfig, "review.md"))
        assertEquals("user:team:review", CustomCommands.commandId(CommandSource.UserHome, "team/review.md"))
        assertEquals("project:a:b:c", CustomCommands.commandId(CommandSource.Project, "a/b/c.md"))
        assertEquals("user:notes.v2", CustomCommands.commandId(CommandSource.UserConfig, "notes.v2.md"))
        assertEquals("user:Shout", CustomCommands.commandId(CommandSource.UserConfig, "Shout.MD"))
    }

    @Test fun `only markdown files count, in any case`() {
        val cmds = CustomCommands.parse(listOf(f(CommandSource.UserConfig, "a.md"), f(CommandSource.UserConfig, "b.txt"), f(CommandSource.UserConfig, "c.MD"), f(CommandSource.UserConfig, "d.md.bak")))
        assertEquals(listOf("user:a", "user:c"), cmds.map { it.id })
    }

    @Test fun `placeholders are a dollar sign and a capital with capitals digits and underscores`() {
        assertEquals(listOf("NAME", "PLACE_2", "X"), CustomCommands.argNames("Hi \$NAME from \$PLACE_2, \$NAME again, \$X"))
        assertEquals(emptyList<String>(), CustomCommands.argNames("\$lower \$1 \$_X cost \$ 5 and \$"))
        assertEquals(listOf("A"), CustomCommands.argNames("\$Abc"), "a lowercase letter ends the name")
    }

    @Test fun `commands load user config, then user home, then project, each in walk order`() {
        val cmds = CustomCommands.parse(listOf(
            f(CommandSource.Project, "z.md"), f(CommandSource.UserHome, "m.md"),
            f(CommandSource.UserConfig, "b/x.md"), f(CommandSource.UserConfig, "a-b/x.md"), f(CommandSource.UserConfig, "a/x.md"), f(CommandSource.UserConfig, "a.md"),
        ))
        assertEquals(listOf("user:a:x", "user:a-b:x", "user:a", "user:b:x", "user:m", "project:z"), cmds.map { it.id })
    }

    @Test fun `expansion replaces every occurrence and longer names first`() {
        assertEquals("Hi Ada, Ada!", CustomCommands.expand("Hi \$NAME, \$NAME!", mapOf("NAME" to "Ada")))
        assertEquals("1 and 2", CustomCommands.expand("\$FOO and \$FOOBAR", mapOf("FOO" to "1", "FOOBAR" to "2")))
        assertEquals("a \$B", CustomCommands.expand("\$A \$B", mapOf("A" to "a")), "unknown placeholders stay")
    }

    @Test fun `a command without placeholders is sent as it is, one with them is filled`() {
        val withArgs = CustomCommands.parse(listOf(f(CommandSource.UserConfig, "g.md", "Hello \$NAME"))).single()
        assertEquals(listOf("NAME"), withArgs.arguments)
        assertEquals("Hello Bo", CustomCommands.render(withArgs, mapOf("NAME" to "Bo")))
        val none = CustomCommands.parse(listOf(f(CommandSource.UserConfig, "n.md", "No placeholders \$lower"))).single()
        assertEquals("No placeholders \$lower", CustomCommands.render(none, mapOf("X" to "y")))
    }

    @Test fun `the slash list groups System, then User with commands before skills, then MCP`() {
        val custom = CustomCommands.parse(listOf(f(CommandSource.UserConfig, "r.md"), f(CommandSource.Project, "d.md")))
        val skill = SkillInfo(id = "/s/SKILL.md", name = "sk", userInvocable = true)
        val list = SlashCatalog.build(listOf(skill), listOf(MCPPrompt(id = "c:p", promptId = "p", clientId = "c")), null, true, ModeState(), custom)
        val user = list.filter { it.group == SlashCommand.USER }.map { it.title }
        assertEquals(listOf("user:r", "project:d", "user:sk"), user)
        assertEquals(listOf(SlashCommand.SYSTEM, SlashCommand.USER, SlashCommand.MCP), list.map { it.group }.distinct())
        assertTrue(SlashCatalog.filter(list, "proj:d").first() is SlashCommand.Custom)
    }
}
