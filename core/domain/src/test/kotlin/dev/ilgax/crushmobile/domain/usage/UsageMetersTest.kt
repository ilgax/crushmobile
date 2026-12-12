package dev.ilgax.crushmobile.domain.usage

import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.IOException

/** Expected values are what Crush v1.0.0's `common.FormatCredits`, `usage.Meter` and `usage.Fetch` give. */
class UsageMetersTest {
    @Test
    fun `credits get comma thousands like FormatCredits`() {
        assertEquals("0", UsageFormat.credits(0))
        assertEquals("999", UsageFormat.credits(999))
        assertEquals("1,000", UsageFormat.credits(1000))
        assertEquals("12,345", UsageFormat.credits(12345))
        assertEquals("123,456", UsageFormat.credits(123456))
        assertEquals("1,234,567", UsageFormat.credits(1234567))
        assertEquals("-1234", UsageFormat.credits(-1234), "Go only groups n >= 1000")
    }

    @Test
    fun `amounts print as Go percent-g`() {
        assertEquals("12.5", UsageFormat.g(12.5))
        assertEquals("100", UsageFormat.g(100.0))
        assertEquals("100000", UsageFormat.g(100000.0))
        assertEquals("123456", UsageFormat.g(123456.0))
        assertEquals("1e+06", UsageFormat.g(1_000_000.0))
        assertEquals("1.234567e+06", UsageFormat.g(1_234_567.0))
        assertEquals("0.0001", UsageFormat.g(0.0001))
        assertEquals("1e-05", UsageFormat.g(0.00001))
        assertEquals("2.5", UsageFormat.g(2.5))
        assertEquals("0", UsageFormat.g(0.0))
    }

    @Test
    fun `header segments are a share for fractions and an amount otherwise`() {
        assertEquals("5h 42%", UsageMeter(short = "5h", label = "Session", left = 0.58).headerSegment())
        assertEquals("Weekly 100%", UsageMeter(label = "Weekly", left = 0.0).headerSegment(), "the tag falls back to the label")
        assertEquals("Credits 12.5", UsageMeter(label = "Credits", left = 12.5).headerSegment())
        assertEquals("Credits 1e+06", UsageMeter(label = "Credits", left = 1_000_000.0).headerSegment())
        assertEquals(42, UsageMeter(left = 0.58).percentUsed)
        assertEquals(100, UsageMeter(left = 0.0).percentUsed)
    }

    @Test
    fun `summary spells out the meter with its refill time`() {
        val now = 1_000_000_000L
        val m = UsageMeter(group = "Gemini Models", label = "Weekly Limit", left = 0.25, resetAtMillis = now + (4 * 3600 + 17 * 60) * 1000L)
        assertEquals("Gemini Models · Weekly Limit: 75% used · resets in 4h 17m", m.summary(now))
        assertEquals("Credits: 30 left", UsageMeter(label = "Credits", left = 30.0).summary(now))
    }

    @Test
    fun `until reads like humanUntil`() {
        assertEquals("now", UsageFormat.until(0))
        assertEquals("now", UsageFormat.until(-5000))
        assertEquals("in 4h 17m", UsageFormat.until((4 * 3600 + 17 * 60) * 1000L))
        assertEquals("in 6d 23h", UsageFormat.until(((6 * 24 + 23) * 3600 + 59 * 60) * 1000L), "two parts at most")
        assertEquals("in 2d 3h", UsageFormat.until(((2 * 24 + 3) * 3600) * 1000L))
        assertEquals("in 5m", UsageFormat.until(5 * 60_000L))
    }

    private val geminiSpec = UsageSpec(url = "https://x/quota", groups = "groups", modelGroups = mapOf("gemini-3-pro" to "pro", "gemini" to "Flash"))

    @Test
    fun `groups and meters are read with the spec defaults`() {
        val body = """{"groups":[
          {"displayName":"Gemini Pro Models","buckets":[{"displayName":"Weekly Limit","window":"7d","remainingFraction":0.9,"resetTime":"2026-12-12T10:00:00Z"}]},
          {"displayName":"Gemini Flash Models","buckets":[{"displayName":"5h","remainingFraction":"0.5"},{"remainingFraction":0.25}]}]}"""
        val meters = UsageParser.parse(body, geminiSpec)
        assertEquals(3, meters.size)
        assertEquals(UsageMeter("Gemini Pro Models", "Weekly Limit", "7d", 0.9, java.time.Instant.parse("2026-12-12T10:00:00Z").toEpochMilli()), meters[0])
        assertEquals(0.5, meters[1].left, 0.0, "a numeric string counts, as gjson's Float")
        assertEquals("Remaining", meters[2].label, "an unlabeled meter takes the spec title")
        assertNull(meters[2].resetAtMillis)
    }

    @Test
    fun `spent percent replaces the remaining fraction`() {
        val spec = UsageSpec(url = "u", meters = "windows", spentPercent = "used", label = "name", window = "tag", title = "Plan")
        val m = UsageParser.parse("""{"windows":[{"name":"Session","tag":"5h","used":30},{"used":150}]}""", spec)
        assertEquals(0.7, m[0].left, 1e-9)
        assertEquals("5h 30%", m[0].headerSegment())
        assertEquals(0.0, m[1].left, 0.0, "never below nothing left")
        assertEquals("Plan", m[1].label)
    }

    @Test
    fun `a flat document, nested paths, indexes and wildcards`() {
        val flat = UsageSpec(url = "u", meters = ".", remaining = "data.credits", title = "Credits")
        assertEquals(listOf(UsageMeter(label = "Credits", left = 42.0)), UsageParser.parse("""{"data":{"credits":42}}""", flat))
        val arr = UsageSpec(url = "u", meters = "plan.limits", remaining = "left.0", label = "n")
        assertEquals(0.4, UsageParser.parse("""{"plan":{"limits":[{"n":"a","left":[0.4]}]}}""", arr)[0].left, 0.0)
        val wild = UsageSpec(url = "u", meters = "data", remaining = "rem*")
        assertEquals(0.3, UsageParser.parse("""{"data":{"remainingFraction":0.3}}""", wild)[0].left, 0.0)
    }

    @Test
    fun `no meters or no JSON is an error`() {
        assertThrows(IOException::class.java) { UsageParser.parse("""{"buckets":[]}""", UsageSpec(url = "u")) }
        assertThrows(IOException::class.java) { UsageParser.parse("nope", UsageSpec(url = "u")) }
    }

    @Test
    fun `meters are narrowed to the model in use`() {
        val pro = UsageMeter(group = "Gemini Pro Models", label = "W", left = 0.9)
        val flash = UsageMeter(group = "Gemini Flash Models", label = "W", left = 0.5)
        val all = listOf(pro, flash)
        assertEquals(listOf(pro), UsageParser.forModel(all, geminiSpec, "gemini-3-pro-preview"), "longest prefix wins")
        assertEquals(listOf(flash), UsageParser.forModel(all, geminiSpec, "Gemini-2.5-flash"))
        assertEquals(emptyList<UsageMeter>(), UsageParser.forModel(all, geminiSpec, "claude-x"), "a mapped spec shows nothing for an unmapped model")
        assertEquals(all, UsageParser.forModel(all, UsageSpec(url = "u"), "anything"), "no mapping: plan-wide")
        assertEquals(all, UsageParser.forModel(all, geminiSpec.copy(modelGroups = mapOf("m" to "nomatch")), "m1"), "no group matched: everything")
        assertEquals("pro", UsageParser.groupForModel(geminiSpec, "gemini-3-pro"))
        assertEquals("", UsageParser.groupForModel(geminiSpec, ""))
    }

    @Test
    fun `credits balance is an integer, absent when the team shows dollars`() {
        assertEquals(12345, ProviderUsage.parseCredits("""{"balance":12345}"""))
        assertNull(ProviderUsage.parseCredits("""{"balance_usd":1.5}"""))
        assertNull(ProviderUsage.parseCredits("""{"balance":null}"""))
        assertThrows(IOException::class.java) { ProviderUsage.parseCredits("""{"balance":1.5}""") }
        assertThrows(IOException::class.java) { ProviderUsage.parseCredits("""{"balance":"x"}""") }
    }

    @Test
    fun `the display follows the model in use`() {
        val config = Json.parseToJsonElement(
            """{"models":{"large":{"provider":"hyper","model":"prism"}},"providers":{"hyper":{"usage":{"url":"https://h/u","meters":"."}}}}""",
        )
        val state = UsageState(credits = 1234, meters = listOf(UsageMeter(label = "Plan", short = "5h", left = 0.9)), meterProvider = "hyper")
        val d = UsageDisplay.of(state, config)
        assertEquals(listOf("◆ 1,234", "◆ 5h 10%"), d.headerParts())
        val other = Json.parseToJsonElement("""{"models":{"large":{"provider":"openai","model":"gpt"}},"providers":{"hyper":{"usage":{"url":"u"}}}}""")
        assertTrue(UsageDisplay.of(state, other).isEmpty, "credits are Hyper's; meters belong to their provider")
        assertTrue(UsageDisplay.of(UsageState(), config).isEmpty)
    }

    @Test
    fun `a spec needs a url`() {
        assertNull(UsageSpec.fromJson(Json.parseToJsonElement("""{"meters":"x"}""")))
        assertEquals("u", UsageSpec.fromJson(Json.parseToJsonElement("""{"url":"u","model_groups":{"a":"b"}}"""))?.url)
    }
}
