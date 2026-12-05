package dev.ilgax.crushmobile.domain.credential

import dev.ilgax.crushmobile.api.model.PinentryKey
import dev.ilgax.crushmobile.api.model.PinentryPromptRequest
import dev.ilgax.crushmobile.api.model.SSHPromptRequest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class CredentialPromptTest {
    @Test
    fun `pinentry titles, placeholders and key lines follow the TUI dialog`() {
        val pass = CredentialPrompt.Pinentry(PinentryPromptRequest(id = "a", prompt = "Unlock", kind = "passphrase", key = PinentryKey(keyId = "ABCD", holder = "Me")))
        assertEquals("Enter your GPG Passphrase", pass.title)
        assertEquals("Type your passphrase...", pass.placeholder)
        assertEquals(listOf("Key: ABCD", "Holder: Me"), pass.details)
        val pin = CredentialPrompt.Pinentry(PinentryPromptRequest(id = "b", kind = "pin", key = PinentryKey(cardNumber = "123", fingerprint = "F00")))
        assertEquals("Enter your Security Key PIN", pin.title)
        assertEquals("Type your PIN...", pin.placeholder)
        assertEquals(listOf("Number: 123", "Key: F00"), pin.details)
        assertTrue(pin.needsSecret)
    }

    @Test
    fun `ssh prompts are classified from the raw OpenSSH text`() {
        fun p(raw: String, kind: String = "") = CredentialPrompt.Ssh(SSHPromptRequest(id = "x", prompt = raw, kind = kind))
        val pw = p("me@host's password: ")
        assertEquals("SSH Password", pw.title)
        assertEquals("OpenSSH needs the password for me@host.", pw.message)
        assertTrue(pw.needsSecret)
        val pass = p("Enter passphrase for key '/home/me/.ssh/id_ed25519': ")
        assertEquals("SSH Passphrase", pass.title)
        assertEquals("Type your passphrase...", pass.placeholder)
        assertEquals(listOf("Key: /home/me/.ssh/id_ed25519"), pass.details)
        assertEquals("Security Key PIN", p("Enter PIN for ED25519-SK key /k: ").title)
        val host = p("Are you sure you want to continue connecting (yes/no/[fingerprint])? SHA256:abc+/=")
        assertEquals("New Host", host.title)
        assertFalse(host.needsSecret)
        assertEquals("Confirm", host.submitLabel)
        val touch = p("Confirm user presence for key ED25519-SK SHA256:zzz")
        assertTrue(touch.isTouch)
        assertEquals("Touch Your Security Key", touch.title)
    }

    @Test
    fun `fields from the server win over the parsed ones`() {
        val r = CredentialPrompt.Ssh(SSHPromptRequest(id = "x", prompt = "x", kind = "password", title = "Custom", message = "Say it", keyInfo = "k"))
        assertEquals("Custom", r.title)
        assertEquals("Say it", r.message)
        assertEquals(listOf("Account: k"), r.details)
    }
}
