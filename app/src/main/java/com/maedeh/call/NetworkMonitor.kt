package com.maedeh.call

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network

/** وقتی شبکه عوض شد (مثلاً Wi‑Fi ⇄ دیتا) خبر می‌دهد؛ اولین callback (شبکهٔ فعلی) نادیده گرفته می‌شود. */
class NetworkMonitor(context: Context, private val onChanged: () -> Unit) {
    private val cm = context.getSystemService(ConnectivityManager::class.java)
    private var first = true
    private var registered = false

    private val cb = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            if (first) { first = false; return }
            onChanged()
        }
    }

    fun start() {
        registered = runCatching { cm.registerDefaultNetworkCallback(cb) }.isSuccess
    }

    fun stop() {
        if (registered) runCatching { cm.unregisterNetworkCallback(cb) }
        registered = false
    }
}
