package app.kreate.android.utils

import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import io.ktor.util.collections.ConcurrentSet
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

object ConnectivityUtils: ConnectivityManager.NetworkCallback() {

    private val _networks = ConcurrentSet<Network>()
    private val _addresses = java.util.concurrent.ConcurrentHashMap<Network, List<java.net.InetAddress>>()
    private val _isAvailable = MutableStateFlow(false)
    private val _isMetered = MutableStateFlow(false)

    /**
     * A [StateFlow] that emits current connectivity status.
     *
     * This state is immutable
     */
    val isAvailable = _isAvailable.asStateFlow()

    /**
     * A [StateFlow] that emits current connection metered
     *
     * This state is immutable
     */
    val isMetered = _isMetered.asStateFlow()

    override fun onAvailable( network: Network ) {
        super.onAvailable( network )

        if( _networks.add( network ) ) app.kreate.di.clearCachedStreamUrls()
        _isAvailable.update { true }
    }

    override fun onUnavailable() {
        super.onUnavailable()

        _networks.clear()
        _isAvailable.update { false }
    }

    override fun onLost( network: Network ) {
        super.onLost( network )

        _networks.remove( network )
        _addresses.remove( network )?.let { gone ->
            // closing a secure connection writes to it, so never on the main thread
            kotlin.concurrent.thread { app.kreate.di.LiveSockets.closeFrom( gone ) }
        }
        app.kreate.di.clearCachedStreamUrls()
        _isAvailable.update { _networks.isNotEmpty() }
    }

    override fun onLinkPropertiesChanged( network: Network, linkProperties: android.net.LinkProperties ) {
        super.onLinkPropertiesChanged( network, linkProperties )

        _addresses[network] = linkProperties.linkAddresses.map { it.address }
    }

    override fun onCapabilitiesChanged( network: Network, networkCapabilities: NetworkCapabilities ) {
        super.onCapabilitiesChanged( network, networkCapabilities )

        _isMetered.update {
            !networkCapabilities.hasCapability( NetworkCapabilities.NET_CAPABILITY_NOT_METERED )
        }
    }
}