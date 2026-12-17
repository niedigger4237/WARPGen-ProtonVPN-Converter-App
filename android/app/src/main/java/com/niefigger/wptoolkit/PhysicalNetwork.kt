package com.niefigger.wptoolkit

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities

// Network handles identify a connection lifetime, without SSID or subscriber data.
internal fun physicalNetwork(context: Context): Long? = runCatching {
    val cm = context.getSystemService(ConnectivityManager::class.java) ?: return null
    val network = cm.activeNetwork ?: return null
    val caps = cm.getNetworkCapabilities(network) ?: return null
    if (!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN) ||
        !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) ||
        caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) ||
        listOf(NetworkCapabilities.TRANSPORT_WIFI, NetworkCapabilities.TRANSPORT_CELLULAR,
            NetworkCapabilities.TRANSPORT_ETHERNET).count { caps.hasTransport(it) } != 1 ||
        cm.activeNetwork != network) return null
    network.networkHandle.takeIf { it != 0L }
}.getOrNull()
