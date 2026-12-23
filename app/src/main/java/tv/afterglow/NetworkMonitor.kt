package tv.afterglow

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network as AndroidNetwork
import android.net.NetworkCapabilities
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

internal fun evaluateOfflineState(hasInternetCapability: Boolean, isValidated: Boolean): Boolean =
    !(hasInternetCapability && isValidated)

internal class NetworkMonitor(context: Context) {
    private val connectivityManager =
        context.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager

    private val _isOffline = MutableStateFlow(computeOffline())
    val isOffline: StateFlow<Boolean> = _isOffline.asStateFlow()

    private val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: AndroidNetwork) {
            refresh()
        }

        override fun onLost(network: AndroidNetwork) {
            refresh()
        }

        override fun onCapabilitiesChanged(network: AndroidNetwork, networkCapabilities: NetworkCapabilities) {
            refresh()
        }

        override fun onUnavailable() {
            _isOffline.value = true
        }
    }

    private var registered = false

    init {
        try {
            connectivityManager?.registerDefaultNetworkCallback(callback)
            registered = true
        } catch (_: Exception) {
            // Fall back to current snapshot if callback registration fails on restricted devices.
        }
    }

    fun refresh() {
        _isOffline.value = computeOffline()
    }

    private fun computeOffline(): Boolean {
        val cm = connectivityManager ?: return false
        val active = cm.activeNetwork ?: return true
        val caps = cm.getNetworkCapabilities(active) ?: return true
        return evaluateOfflineState(
            hasInternetCapability = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET),
            isValidated = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
        )
    }

    fun close() {
        if (registered) {
            registered = false
            try {
                connectivityManager?.unregisterNetworkCallback(callback)
            } catch (_: Exception) {
            }
        }
    }
}
