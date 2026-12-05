package dev.ilgax.crushmobile.domain.credential

import dev.ilgax.crushmobile.api.model.PinentryPromptRequest
import dev.ilgax.crushmobile.api.model.SSHPromptRequest

/** A secret or confirmation Crush on the server is waiting for (D52). The secret is only ever sent, never kept or logged. */
public sealed interface CredentialPrompt {
    public val id: String

    /** What the dialog shows. */
    public val title: String
    public val message: String

    /** Lines of key detail under the message ("Key: ...", "Holder: ..."). */
    public val details: List<String>

    /** The input is masked and needs text; false for a plain yes (confirmation). */
    public val needsSecret: Boolean
    public val placeholder: String
    public val submitLabel: String

    /** A GPG passphrase or security key PIN (`pinentry`). */
    public data class Pinentry(val request: PinentryPromptRequest) : CredentialPrompt {
        override val id: String get() = request.id
        private val pin get() = request.kind == "pin"
        override val title: String get() = "Enter your " + if (pin) "Security Key PIN" else "GPG Passphrase"
        override val message: String get() = request.prompt
        override val details: List<String>
            get() = buildList {
                val k = request.key ?: return@buildList
                k.cardNumber?.takeIf { it.isNotBlank() }?.let { add("Number: $it") }
                (k.keyId?.takeIf { it.isNotBlank() } ?: k.fingerprint?.takeIf { it.isNotBlank() })?.let { add("Key: $it") }
                k.holder?.takeIf { it.isNotBlank() }?.let { add("Holder: $it") }
            }
        override val needsSecret: Boolean get() = true
        override val placeholder: String get() = if (pin) "Type your PIN..." else "Type your passphrase..."
        override val submitLabel: String get() = "Submit"

        /** The server reports retries and the failure of the last try. */
        val error: String? get() = request.error?.takeIf { it.isNotBlank() }
    }

    /** An SSH askpass question: a password, a key passphrase or PIN, or a yes/no confirmation. */
    public data class Ssh(val request: SSHPromptRequest) : CredentialPrompt {
        private val text = SshPromptText.of(request)
        override val id: String get() = request.id
        override val title: String get() = text.title
        override val message: String get() = text.message
        override val details: List<String> get() = listOfNotNull(text.keyInfo?.let { "${text.keyLabel}: $it" })
        override val needsSecret: Boolean get() = text.kind != "confirm"
        override val placeholder: String
            get() = when (text.title) {
                "SSH Passphrase" -> "Type your passphrase..."
                "Security Key PIN" -> "Type your PIN..."
                else -> "Type your password..."
            }
        override val submitLabel: String get() = if (needsSecret) "Submit" else "Confirm"

        /** A touch request needs no answer: the touch is the answer, so it shows as a hint, not a dialog. */
        val isTouch: Boolean get() = text.kind == "touch"
    }
}

/** What the SSH prompt says, from the server's fields or, when empty, from the raw OpenSSH text (port of `sshaskpass.ParsePrompt`). */
public class SshPromptText private constructor(
    public val kind: String, public val title: String, public val message: String, public val keyInfo: String?, public val keyLabel: String,
) {
    public companion object {
        private val PIN = Regex("""\bpin\b""")
        private val TOUCH = listOf("confirm user presence", "touch the device", "touch your security key", "touch the key")
        private val CONFIRM = listOf("are you sure you want to continue connecting", "yes/no", "allow use of key")

        public fun of(r: SSHPromptRequest): SshPromptText {
            val raw = r.prompt
            val lower = raw.lowercase()
            val kind = r.kind.ifBlank { if (TOUCH.any { it in lower }) "touch" else if (CONFIRM.any { it in lower }) "confirm" else "password" }
            val keyUse = "allow use of key" in lower
            val hostKey = kind == "confirm" && !keyUse
            val passphrase = kind != "touch" && !hostKey && !keyUse && "passphrase" in lower
            val pin = kind != "touch" && !hostKey && !keyUse && !passphrase && PIN.containsMatchIn(lower)
            val info = (r.keyInfo?.takeIf { it.isNotBlank() } ?: if (kind == "touch") null else keyInfoOf(raw, lower, hostKey))?.takeIf { it.isNotBlank() }
            val title = r.title?.takeIf { it.isNotBlank() } ?: when {
                kind == "touch" -> "Touch Your Security Key"
                hostKey -> "New Host"
                keyUse -> "Use SSH Key"
                passphrase -> "SSH Passphrase"
                pin -> "Security Key PIN"
                else -> "SSH Password"
            }
            val message = r.message?.takeIf { it.isNotBlank() } ?: when {
                kind == "touch" -> "Tap your security key to continue."
                hostKey -> "OpenSSH has not seen this host before. Trust its key?"
                keyUse -> if (info != null) "Something wants to use the SSH key at $info." else "Something wants to use one of your SSH keys."
                passphrase -> if (info != null) "Unlock the SSH key at $info." else "Unlock your SSH key."
                pin -> "Please enter the PIN for your security key:"
                info != null -> "OpenSSH needs the password for $info."
                else -> tidy(raw).let { if (it.isEmpty()) "OpenSSH needs your input." else if (it.endsWith("?") || it.endsWith(".")) it else "$it." }
            }
            val label = if (hostKey) "Fingerprint" else if (passphrase || pin || keyUse || kind == "touch") "Key" else "Account"
            return SshPromptText(kind, title, message, info, label)
        }

        private fun tidy(s: String) = s.trim().trimEnd(':', ' ')

        private fun keyInfoOf(raw: String, lower: String, hostKey: Boolean): String? {
            if (hostKey) return Regex("""SHA256:[A-Za-z0-9+/=]+""").find(raw)?.value
            for (p in listOf("passphrase for key", "passphrase for", "pin for key", "pin for", "allow use of key")) {
                val i = lower.indexOf(p)
                if (i >= 0) return tidy(raw.substring(i + p.length)).trim('\'', '"', ' ', '?')
            }
            return Regex("""(\S+@\S+?)'?s password""").find(raw)?.groupValues?.get(1)
        }
    }
}
