package app.kreate.di

import okhttp3.Interceptor
import okhttp3.Response
import java.net.InetAddress
import java.net.Socket
import java.util.Collections
import java.util.WeakHashMap

/**
 * Music+: the connections that are open now, with the address of the phone each was made from.
 *
 * When the phone leaves a network, a connection made on it is dead, but nothing says so: requests kept
 * going into it and each waited 10 seconds for nothing. So it's closed as soon as the network is lost.
 */
object LiveSockets : Interceptor {

    private val sockets = Collections.synchronizedMap( WeakHashMap<Socket, InetAddress>() )

    override fun intercept( chain: Interceptor.Chain ): Response {
        chain.connection()?.socket()?.let { s -> s.localAddress?.let { sockets[s] = it } }
        return chain.proceed( chain.request() )
    }

    /** Only connections made from [addresses]; the ones on another network go on. */
    fun closeFrom( addresses: Collection<InetAddress> ) {
        val dead = synchronized( sockets ) { sockets.filterValues { it in addresses }.keys.toList() }
        dead.forEach { s ->
            sockets.remove( s )
            runCatching { s.close() }
        }
    }
}
