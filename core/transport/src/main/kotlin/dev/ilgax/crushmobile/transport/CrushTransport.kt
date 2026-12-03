package dev.ilgax.crushmobile.transport

import okhttp3.Dns
import okhttp3.OkHttpClient
import okhttp3.Protocol
import java.io.Closeable
import java.net.InetAddress
import java.net.Proxy
import javax.net.SocketFactory

/** Host used in every request URL; it is never resolved (see [FixedDns]). */
public const val TRANSPORT_HOST: String = "crush"

/** Base URL for [okHttpClient] requests: `http://crush`. The host is arbitrary. */
public const val TRANSPORT_BASE_URL: String = "http://$TRANSPORT_HOST"

/**
 * A way to reach a Crush server. Implementations hand out an [OkHttpClient]
 * whose sockets are tunnelled (unix socket, SSH channel, ...). Requests must use
 * [TRANSPORT_BASE_URL]; the host part is ignored.
 */
public interface CrushTransport : Closeable {
    /** HTTP/1.1 client bound to this transport. Safe to share. */
    public fun okHttpClient(): OkHttpClient

    override fun close()
}

/** Resolves every name to a fixed placeholder address; no real DNS lookup. */
internal object FixedDns : Dns {
    private val addr = InetAddress.getByAddress(TRANSPORT_HOST, byteArrayOf(0, 0, 0, 0))
    override fun lookup(hostname: String): List<InetAddress> = listOf(addr)
}

/** OkHttp client builder shared by all transports. */
internal fun tunnelledClient(socketFactory: SocketFactory): OkHttpClient =
    OkHttpClient.Builder()
        .socketFactory(socketFactory)
        .dns(FixedDns)
        .proxy(Proxy.NO_PROXY)
        .protocols(listOf(Protocol.HTTP_1_1))
        .retryOnConnectionFailure(true)
        .build()
