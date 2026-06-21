package com.homelab.voiceassistant.tools

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.util.Log
import java.net.Inet4Address

/**
 * Resolves the address Hermes should use to reach this phone's webhook server, accounting for
 * roaming. The phone is only inbound-reachable from the cloud agent over a routable overlay:
 *
 *  - **Away / on a WireGuard tunnel:** advertise the **VPN overlay IPv4** (stable per device,
 *    reachable from the server across cell / foreign Wi-Fi).
 *  - **Home, no VPN:** advertise the **site-local LAN IPv4** (server is on the same LAN).
 *
 * Uses [ConnectivityManager] (authoritative) rather than matching interface names like wg0/tun0.
 */
object WebhookEndpoint {
    private const val TAG = "WebhookEndpoint"

    data class Address(val ip: String, val viaVpn: Boolean)

    /** Best address to advertise right now, or null if nothing routable is up. */
    fun resolve(context: Context): Address? {
        val cm = context.getSystemService(ConnectivityManager::class.java) ?: return null
        // Prefer an active VPN (WireGuard) — that's what's reachable from the server when away.
        vpnIpv4(cm)?.let { return Address(it, viaVpn = true) }
        // Otherwise the site-local LAN address (home, server on the LAN).
        siteLocalIpv4(cm)?.let { return Address(it, viaVpn = false) }
        return null
    }

    /** http base URL for the webhook server at the current best address, or null. */
    fun baseUrl(context: Context, port: Int): String? =
        resolve(context)?.let { "http://${it.ip}:$port" }

    private fun vpnIpv4(cm: ConnectivityManager): String? {
        for (net in cm.allNetworks) {
            val caps = cm.getNetworkCapabilities(net) ?: continue
            if (!caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) continue
            val lp = cm.getLinkProperties(net) ?: continue
            lp.linkAddresses
                .map { it.address }
                .filterIsInstance<Inet4Address>()
                .firstOrNull { !it.isLoopbackAddress && !it.isLinkLocalAddress }
                ?.let { return it.hostAddress }
        }
        return null
    }

    private fun siteLocalIpv4(cm: ConnectivityManager): String? {
        // The active non-VPN network's site-local v4 (Wi-Fi LAN). Falls back across all networks.
        val candidates = buildList {
            cm.activeNetwork?.let { add(it) }
            addAll(cm.allNetworks.asList())
        }
        for (net in candidates) {
            val caps = cm.getNetworkCapabilities(net) ?: continue
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) continue
            val lp = cm.getLinkProperties(net) ?: continue
            lp.linkAddresses
                .map { it.address }
                .filterIsInstance<Inet4Address>()
                .firstOrNull { it.isSiteLocalAddress }
                ?.let { return it.hostAddress }
        }
        Log.d(TAG, "no site-local IPv4 found")
        return null
    }
}
