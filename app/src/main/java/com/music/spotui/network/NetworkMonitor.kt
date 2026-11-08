package com.music.spotui.network

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.util.Log
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow

/**
 * Monitors active network connectivity and interface transitions (e.g. Wi-Fi <-> Cellular,
 * 5G <-> 4G, Airplane mode toggles).
 *
 * When the transport or public IP changes, IP-bound stream URLs (such as YouTube's googlevideo
 * tokens) are immediately rejected by CDNs with 403 Forbidden. This monitor emits events so
 * playback caches can be refreshed seamlessly.
 */
object NetworkMonitor {
    private const val TAG = "NetworkMonitor"

    sealed interface NetworkEvent {
        data class TransportChanged(val isWifi: Boolean, val isCellular: Boolean) : NetworkEvent
        data object NetworkLost : NetworkEvent
        data object NetworkRestored : NetworkEvent
    }

    private val _events = MutableSharedFlow<NetworkEvent>(extraBufferCapacity = 16)
    val events: SharedFlow<NetworkEvent> = _events.asSharedFlow()

    @Volatile private var isInitialized = false
    @Volatile var isOnline: Boolean = true
        private set
    @Volatile var isWifi: Boolean = false
        private set
    @Volatile var isCellular: Boolean = false
        private set

    fun initialize(context: Context) {
        if (isInitialized) return
        synchronized(this) {
            if (isInitialized) return
            val cm = context.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                ?: return

            val active = cm.activeNetwork
            val caps = cm.getNetworkCapabilities(active)
            updateCapabilities(caps)

            val request = NetworkRequest.Builder()
                .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .build()

            cm.registerNetworkCallback(request, object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    val newCaps = cm.getNetworkCapabilities(network)
                    val wasOffline = !isOnline
                    updateCapabilities(newCaps)
                    Log.d(TAG, "Network available: wifi=$isWifi, cellular=$isCellular")
                    if (wasOffline) {
                        _events.tryEmit(NetworkEvent.NetworkRestored)
                    }
                    _events.tryEmit(NetworkEvent.TransportChanged(isWifi, isCellular))
                }

                override fun onLost(network: Network) {
                    Log.d(TAG, "Network lost")
                    isOnline = false
                    _events.tryEmit(NetworkEvent.NetworkLost)
                }

                override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
                    val prevWifi = isWifi
                    val prevCellular = isCellular
                    updateCapabilities(networkCapabilities)
                    if (prevWifi != isWifi || prevCellular != isCellular) {
                        Log.d(TAG, "Network transport changed: wifi=$isWifi, cellular=$isCellular")
                        _events.tryEmit(NetworkEvent.TransportChanged(isWifi, isCellular))
                    }
                }
            })

            isInitialized = true
            Log.d(TAG, "NetworkMonitor initialized successfully")
        }
    }

    private fun updateCapabilities(caps: NetworkCapabilities?) {
        if (caps != null && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) {
            isOnline = true
            isWifi = caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
            isCellular = caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)
        } else {
            isOnline = false
            isWifi = false
            isCellular = false
        }
    }
}

