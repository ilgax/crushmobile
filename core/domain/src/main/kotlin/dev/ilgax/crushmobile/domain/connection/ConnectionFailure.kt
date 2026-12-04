package dev.ilgax.crushmobile.domain.connection

import dev.ilgax.crushmobile.api.CrushApiException
import dev.ilgax.crushmobile.transport.HostKeyChangedException
import dev.ilgax.crushmobile.transport.HostKeyRejectedException
import dev.ilgax.crushmobile.transport.SshAuthCancelledException
import dev.ilgax.crushmobile.transport.SshAuthFailedException
import java.io.IOException

/** A connection that did not come up, in terms the UI can explain. */
public sealed class ConnectionFailure(public val title: String, public val detail: String) {
    /** The server presents a different key than the one remembered (D23): never prompted. */
    public class HostKeyChanged(public val host: String, public val port: Int, public val presented: String, public val known: List<String>) :
        ConnectionFailure(
            "Host key changed",
            "$host:$port presents a different key than the one this app trusted. This can mean the server was " +
                "reinstalled, or that someone is intercepting the connection.\n\nPresented: $presented\nTrusted: " +
                known.joinToString() + "\n\nIf you did reinstall the server, forget the host key in Settings and connect again.",
        )

    public class HostKeyRejected(public val host: String) : ConnectionFailure("Host not trusted", "You did not trust the key of $host.")
    public class AuthFailed(detail: String) : ConnectionFailure("Login failed", detail)
    public class AuthCancelled : ConnectionFailure("Login cancelled", "No password was entered.")

    /** `crush` is not installed (or not on PATH) on the server. */
    public class CrushNotInstalled(public val command: String) : ConnectionFailure(
        "Crush not found",
        "The command `$command` was not found on the server. Install Crush there, or set the full path of the " +
            "binary in this connection's settings.",
    )

    /** A live Crush owns the socket but the app cannot talk to it (forwarding refused, or no answer). */
    public class ServerUnreachable(detail: String) : ConnectionFailure("Cannot reach the Crush server", detail)

    public class ServerStartFailed(detail: String) : ConnectionFailure("Could not start the Crush server", detail)
    public class Network(detail: String) : ConnectionFailure("Cannot reach the server", detail)
    public class Other(detail: String) : ConnectionFailure("Connection failed", detail)

    public companion object {
        public fun from(t: Throwable): ConnectionFailure = when (t) {
            is HostKeyChangedException -> HostKeyChanged(t.host, t.port, t.presentedFingerprint, t.knownFingerprints)
            is HostKeyRejectedException -> HostKeyRejected(t.host)
            is SshAuthCancelledException -> AuthCancelled()
            is SshAuthFailedException -> AuthFailed(t.message ?: "Authentication failed.")
            is CrushNotInstalledException -> CrushNotInstalled(t.command)
            is ServerUnreachableException -> ServerUnreachable(t.message.orEmpty())
            is ServerStartException -> ServerStartFailed(t.message ?: "The server did not start.")
            is CrushApiException -> Other(t.message ?: "The server answered with an error.")
            is IOException -> Network(t.message ?: t.javaClass.simpleName)
            else -> Other(t.message ?: t.javaClass.simpleName)
        }
    }
}

internal class CrushNotInstalledException(val command: String) : IOException("crush not found: $command")
internal class ServerUnreachableException(message: String) : IOException(message)
internal class ServerStartException(message: String) : IOException(message)
