package dev.ilgax.crushmobile.session

import dev.ilgax.crushmobile.domain.connection.PasswordAnswer
import dev.ilgax.crushmobile.domain.connection.UserPrompter
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import javax.inject.Inject
import javax.inject.Singleton

/** A question the connection code is blocked on; the root UI shows a dialog and completes [answer]. */
sealed interface Prompt {
    val profileName: String

    class HostKey(
        override val profileName: String, val host: String, val port: Int, val keyType: String, val fingerprint: String,
        val answer: CompletableDeferred<Boolean>,
    ) : Prompt

    class Password(
        override val profileName: String, val host: String, val user: String, val retry: Boolean,
        val answer: CompletableDeferred<PasswordAnswer?>,
    ) : Prompt
}

/** [UserPrompter] that turns each question into a [Prompt] for the UI, one at a time. */
@Singleton
class PromptBridge @Inject constructor() : UserPrompter {
    private val lock = Mutex()
    private val _current = MutableStateFlow<Prompt?>(null)
    val current: StateFlow<Prompt?> = _current.asStateFlow()

    override suspend fun confirmHostKey(profileName: String, host: String, port: Int, keyType: String, fingerprint: String): Boolean =
        lock.withLock {
            val d = CompletableDeferred<Boolean>()
            _current.value = Prompt.HostKey(profileName, host, port, keyType, fingerprint, d)
            try { d.await() } finally { _current.value = null }
        }

    override suspend fun askPassword(profileName: String, host: String, user: String, retry: Boolean): PasswordAnswer? =
        lock.withLock {
            val d = CompletableDeferred<PasswordAnswer?>()
            _current.value = Prompt.Password(profileName, host, user, retry, d)
            try { d.await() } finally { _current.value = null }
        }
}
