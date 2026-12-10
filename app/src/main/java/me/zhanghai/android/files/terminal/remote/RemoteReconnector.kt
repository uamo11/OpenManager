/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.terminal.remote

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.termux.terminal.TerminalSession
import me.zhanghai.android.files.terminal.ScriptExecutionManager
import java.net.InetAddress
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Brings SSH tabs back after a Wi-Fi / mobile switch. While a remote tab is open it watches the
 * networks: a connection that left from an address no network has any more is dropped at once
 * (instead of hanging until keepalive gives up), and tabs whose link died that way are reconnected
 * by the terminal as soon as a network is up again (the one on screen at once, others when shown).
 */
object RemoteReconnector {
    private const val TAG = "OMReconnect"
    /** At most this many automatic reconnects of one profile per [WINDOW_MS] (no endless loops). */
    private const val MAX_PER_WINDOW = 3
    private const val WINDOW_MS = 60_000L

    private val pending = CopyOnWriteArrayList<TerminalSession>()
    private val recent = HashMap<String, MutableList<Long>>()
    private val mainHandler = Handler(Looper.getMainLooper())
    @Volatile private var watching = false

    /** Set by the terminal while it exists: called on the main thread when a network is back. */
    @Volatile var onNetworkReady: (() -> Unit)? = null

    fun ensureWatching(context: Context) {
        if (watching) return
        val appContext = context.applicationContext
        val cm = appContext.getSystemService(ConnectivityManager::class.java) ?: return
        val request = NetworkRequest.Builder().addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET).build()
        runCatching {
            cm.registerNetworkCallback(request, object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) = onNetworksChanged(cm)
                override fun onLost(network: Network) = onNetworksChanged(cm)
                override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) =
                    onNetworksChanged(cm)
            })
            watching = true
        }.onFailure { Log.w(TAG, "Cannot watch networks", it) }
    }

    private fun onNetworksChanged(cm: ConnectivityManager) {
        val addresses = currentAddresses(cm)
        if (addresses.isNotEmpty()) {
            for (entry in ScriptExecutionManager.sessions) {
                if (!entry.isRunning) continue
                (entry.session.remoteTransport as? SshTransport)?.dropIfStale(addresses)
            }
        }
        if (pending.isNotEmpty() && isOnline(cm)) {
            mainHandler.post { onNetworkReady?.invoke() }
        }
    }

    fun currentAddresses(context: Context): Set<InetAddress> =
        context.getSystemService(ConnectivityManager::class.java)?.let { currentAddresses(it) } ?: emptySet()

    @Suppress("DEPRECATION")
    private fun currentAddresses(cm: ConnectivityManager): Set<InetAddress> =
        runCatching {
            cm.allNetworks.flatMap { network ->
                cm.getLinkProperties(network)?.linkAddresses?.map { it.address }.orEmpty()
            }.toSet()
        }.getOrDefault(emptySet())

    private fun isOnline(cm: ConnectivityManager): Boolean = runCatching {
        val network = cm.activeNetwork ?: return false
        cm.getNetworkCapabilities(network)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
    }.getOrDefault(false)

    fun isOnline(context: Context): Boolean =
        context.getSystemService(ConnectivityManager::class.java)?.let { isOnline(it) } ?: false

    /**
     * A tab's link died with the network. Returns false when this profile already reconnected too
     * often lately: the tab then shows "Connection lost" like any other end.
     */
    @Synchronized
    fun markPending(session: TerminalSession, profileId: String): Boolean {
        val now = System.currentTimeMillis()
        val times = recent.getOrPut(profileId) { mutableListOf() }
        times.removeAll { now - it > WINDOW_MS }
        if (times.size >= MAX_PER_WINDOW) {
            Log.w(TAG, "Not reconnecting $profileId again: ${times.size} times in the last minute")
            return false
        }
        times += now
        if (session !in pending) pending += session
        return true
    }

    fun isPending(session: TerminalSession): Boolean = session in pending

    fun clear(session: TerminalSession) {
        pending.remove(session)
    }
}
