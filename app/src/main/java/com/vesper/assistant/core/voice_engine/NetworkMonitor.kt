package com.vesper.assistant.core.voice_engine

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * Monitors Wi-Fi <-> 4G/5G network transitions and connectivity recoveries during active
 * Live Voice sessions so VESPER proactively executes a clean 1-shot WebSocket reconnect
 * instead of hanging for 20s on a stale socket.
 */
class NetworkMonitor(
    context: Context,
    private val onNetworkSwitched: (newTransportLabel: String) -> Unit
) {
    private val connectivityManager =
        context.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager

    private val isRegistered = AtomicBoolean(false)
    private val activeNetworkKey = AtomicReference<String?>(null)
    private val lostSeen = AtomicBoolean(false)
    private var lastNotifyMs = 0L

    private val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            val transport = currentTransportLabel(network)
            val key = "${network.hashCode()}:$transport"
            val prev = activeNetworkKey.getAndSet(key)
            if ((prev != null && prev != key) || lostSeen.getAndSet(false)) {
                dispatchDebounced(transport)
            }
        }

        override fun onLost(network: Network) {
            lostSeen.set(true)
        }

        override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
            val hasInternet = networkCapabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            if (!hasInternet) return
            val transport = labelFromCapabilities(networkCapabilities)
            val key = "${network.hashCode()}:$transport"
            val prev = activeNetworkKey.getAndSet(key)
            if (prev != null && prev.substringAfter(":") != transport) {
                dispatchDebounced(transport)
            }
        }
    }

    private fun dispatchDebounced(label: String) {
        val now = System.currentTimeMillis()
        if (now - lastNotifyMs < SWITCH_DEBOUNCE_MS) return
        lastNotifyMs = now
        onNetworkSwitched(label)
    }

    private fun currentTransportLabel(network: Network): String {
        val caps = connectivityManager?.getNetworkCapabilities(network) ?: return "Network"
        return labelFromCapabilities(caps)
    }

    private fun labelFromCapabilities(caps: NetworkCapabilities): String = when {
        caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "Wi-Fi"
        caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "Mobile Data"
        caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "Ethernet"
        else -> "Network"
    }

    fun start() {
        if (!isRegistered.compareAndSet(false, true)) return
        val cm = connectivityManager ?: run {
            isRegistered.set(false)
            return
        }
        try {
            val request = NetworkRequest.Builder()
                .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .build()
            cm.registerNetworkCallback(request, callback)
            val active = cm.activeNetwork
            if (active != null) {
                activeNetworkKey.set("${active.hashCode()}:${currentTransportLabel(active)}")
            }
        } catch (_: Exception) {
            isRegistered.set(false)
        }
    }

    fun stop() {
        if (!isRegistered.compareAndSet(true, false)) return
        try {
            connectivityManager?.unregisterNetworkCallback(callback)
        } catch (_: Exception) {
        }
        activeNetworkKey.set(null)
        lostSeen.set(false)
    }

    companion object {
        private const val SWITCH_DEBOUNCE_MS = 1800L

        /** Pure helper for deterministic JVM tests verifying network transport change detection. */
        fun shouldTriggerReconnect(previousTransport: String?, newTransport: String?, wasLost: Boolean): Boolean {
            if (newTransport.isNullOrBlank()) return false
            if (wasLost) return true
            if (previousTransport.isNullOrBlank()) return false
            return !previousTransport.equals(newTransport, ignoreCase = true)
        }
    }
}
