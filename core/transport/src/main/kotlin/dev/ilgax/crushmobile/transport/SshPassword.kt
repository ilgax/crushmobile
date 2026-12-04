package dev.ilgax.crushmobile.transport

import com.jcraft.jsch.UIKeyboardInteractive
import com.jcraft.jsch.UserInfo
import java.io.IOException

/**
 * Supplies the login password on demand, so the UI decides whether to prompt, use a
 * stored secret or give up. Called on the connecting thread, at most once per connection
 * attempt, and only when public-key authentication did not succeed. Never logged by us.
 * The returned array is zeroed by the transport after the attempt, so return a copy
 * if you keep the secret.
 */
public fun interface PasswordProvider {
    /** @return the password, or null to cancel (the connection fails with [SshAuthCancelledException]). */
    public fun password(host: String, user: String): CharArray?
}

/** Authentication failed (wrong or missing credentials). */
public open class SshAuthFailedException(message: String) : IOException(message)

/** The [PasswordProvider] returned null: the user cancelled. */
public class SshAuthCancelledException(message: String) : IOException(message)

/**
 * JSch's answer channel for password and keyboard-interactive authentication. The
 * provider is asked lazily (so a working key never prompts), once, and the answer is
 * reused for both methods. Each method answers once: a rejected password is not
 * resent. JSch's API hands the secret over as a [String], which cannot be wiped; only
 * our [CharArray] copy is zeroed ([wipe]).
 */
internal class PasswordUserInfo(
    private val host: String,
    private val user: String,
    private val provider: PasswordProvider,
) : UserInfo, UIKeyboardInteractive {
    @Volatile var cancelled = false
        private set
    private var password: CharArray? = null
    private var passwordAnswered = false
    private var kbdAnswered = false

    private fun obtain(): CharArray? {
        if (cancelled) return null
        password?.let { return it }
        val p = provider.password(host, user)
        if (p == null) cancelled = true
        password = p
        return p
    }

    override fun getPassword(): String? = password?.let { String(it) }

    override fun promptPassword(message: String?): Boolean {
        if (passwordAnswered) return false
        passwordAnswered = true
        return obtain() != null
    }

    override fun promptKeyboardInteractive(
        destination: String?, name: String?, instruction: String?, prompt: Array<out String>, echo: BooleanArray?,
    ): Array<String>? {
        if (prompt.isEmpty()) return emptyArray() // informational round
        if (kbdAnswered || prompt.size != 1) return null // only the single "Password:" prompt is understood
        kbdAnswered = true
        val p = obtain() ?: return null
        return arrayOf(String(p))
    }

    override fun getPassphrase(): String? = null
    override fun promptPassphrase(message: String?): Boolean = false
    override fun promptYesNo(message: String?): Boolean = false // host keys go through HostKeyVerifier
    override fun showMessage(message: String?) {}

    fun wipe() {
        password?.fill('\u0000')
        password = null
    }
}
