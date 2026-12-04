package dev.ilgax.crushmobile.domain.connection

/** What the user answered to a password prompt. */
public class PasswordAnswer(public val password: CharArray, public val remember: Boolean)

/**
 * Questions the connection code puts to the user. Implemented by the UI layer, which shows a
 * dialog and suspends until it is answered; anything unanswered must resolve to a refusal
 * (the connection then fails closed).
 */
public interface UserPrompter {
    /** An unknown host key (TOFU, D23): true to trust and remember it. */
    public suspend fun confirmHostKey(profileName: String, host: String, port: Int, keyType: String, fingerprint: String): Boolean

    /** SSH password needed (D30): null when the user cancelled. [retry] is true after a rejected password. */
    public suspend fun askPassword(profileName: String, host: String, user: String, retry: Boolean): PasswordAnswer?
}
