package com.raspify.player.data.net

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Tracks whether the default network is metered (mobile data) to pick the stream quality. */
class NetworkMonitor(context: Context) {
    private val cm = context.applicationContext.getSystemService(ConnectivityManager::class.java)

    private val _metered = MutableStateFlow(cm?.isActiveNetworkMetered ?: false)
    val isMetered: StateFlow<Boolean> = _metered.asStateFlow()

    private val _online = MutableStateFlow(cm?.activeNetwork != null)
    val isOnline: StateFlow<Boolean> = _online.asStateFlow()

    init {
        runCatching {
            cm?.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    _online.value = true
                }

                override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                    _online.value = true
                    _metered.value = !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
                }

                override fun onLost(network: Network) {
                    _online.value = cm.activeNetwork != null
                    _metered.value = cm.isActiveNetworkMetered
                }
            })
        }
    }

    fun isMeteredNow(): Boolean = _metered.value
}
