package com.zenread.data.library.transfer

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import dagger.hilt.android.qualifiers.ApplicationContext
import java.net.Inet4Address
import java.net.InetAddress
import javax.inject.Inject
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.distinctUntilChanged

/** Whether the phone is on a local network the transfer server can listen on. */
sealed interface LanState {
    /** Not connected to Wi-Fi or Ethernet (mobile data alone does not count). */
    data object Unavailable : LanState

    data class Available(val address: Inet4Address, val ethernet: Boolean) : LanState
}

object LanAddresses {
    /**
     * The IPv4 address to listen on: never loopback, link-local (169.254/16) or the wildcard;
     * a private (site-local) address is preferred over any other.
     */
    fun pick(addresses: List<InetAddress>): Inet4Address? {
        val usable = addresses.filterIsInstance<Inet4Address>()
            .filter { !it.isLoopbackAddress && !it.isLinkLocalAddress && !it.isAnyLocalAddress && !it.isMulticastAddress }
        return usable.firstOrNull { it.isSiteLocalAddress } ?: usable.firstOrNull()
    }
}

/**
 * Follows Wi-Fi and Ethernet networks and reports the IPv4 address to listen on. Networks
 * without internet access count too (a router without an uplink is fine for a transfer);
 * VPNs and mobile data do not.
 */
class LanAddressMonitor @Inject constructor(@param:ApplicationContext private val context: Context) {

    val state: Flow<LanState> = callbackFlow {
        val connectivity = context.getSystemService(ConnectivityManager::class.java)
        val networks = LinkedHashMap<Network, Pair<NetworkCapabilities?, LinkProperties?>>()

        fun publish() {
            val state = synchronized(networks) {
                networks.values.firstNotNullOfOrNull { (caps, link) ->
                    val address = link?.linkAddresses?.map { it.address }?.let(LanAddresses::pick)
                    address?.let { LanState.Available(it, caps?.isEthernetOnly() == true) }
                } ?: LanState.Unavailable
            }
            trySend(state)
        }

        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
                synchronized(networks) { networks[network] = capabilities to networks[network]?.second }
                publish()
            }

            override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) {
                synchronized(networks) { networks[network] = networks[network]?.first to linkProperties }
                publish()
            }

            override fun onLost(network: Network) {
                synchronized(networks) { networks.remove(network) }
                publish()
            }
        }
        val request = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .addTransportType(NetworkCapabilities.TRANSPORT_ETHERNET)
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .build()
        // Matching networks are reported right after registering; until then, assume none.
        trySend(initialState(connectivity))
        connectivity.registerNetworkCallback(request, callback)
        awaitClose { connectivity.unregisterNetworkCallback(callback) }
    }.distinctUntilChanged()

    /** The default network if it is Wi-Fi or Ethernet, so the first frame is usually right. */
    private fun initialState(connectivity: ConnectivityManager): LanState {
        val network = connectivity.activeNetwork ?: return LanState.Unavailable
        val caps = connectivity.getNetworkCapabilities(network) ?: return LanState.Unavailable
        val wifi = caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
        val ethernet = caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
        if (!wifi && !ethernet || caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) return LanState.Unavailable
        val address = connectivity.getLinkProperties(network)?.linkAddresses?.map { it.address }
            ?.let(LanAddresses::pick) ?: return LanState.Unavailable
        return LanState.Available(address, caps.isEthernetOnly())
    }

    private fun NetworkCapabilities.isEthernetOnly(): Boolean =
        hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) && !hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
}
