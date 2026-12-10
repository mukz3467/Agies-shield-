package com.example.engine.protection

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import android.util.Log
import com.example.engine.ContentFilterEngine
import com.example.service.AegisVpnService
import com.example.service.SystemGuardChecker
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

data class NetworkBypassState(
    val hasActiveNetwork: Boolean = true,
    val anyVpnTransportActive: Boolean = false,
    val externalVpnConflictActive: Boolean = false,
    val privateDnsActive: Boolean = false,
    val privateDnsServerName: String? = null,
    val privateDnsBypassHost: String? = null,
    val httpProxyBypassHost: String? = null,
    val vpnAlwaysOnVerified: Boolean = false,
    val vpnLockdownVerified: Boolean = false,
    val lastUpdatedMs: Long = 0L
) {
    val hasAnyActiveBypass: Boolean
        get() = externalVpnConflictActive ||
            privateDnsBypassHost != null ||
            httpProxyBypassHost != null
}

/**
 * Continuous Android Network, External VPN, Private DNS & HTTP Proxy Bypass Monitor.
 *
 * - Distinguishes an *installed* VPN app from an *actually active* external VPN connection
 *   (`TRANSPORT_VPN` active while Aegis TUN is not established).
 * - Detects Android Private DNS configured to an unfiltered/bypass hostname (while honoring
 *   known adult-filtering Private DNS hostnames and stock Android "Automatic" mode).
 * - Detects non-localhost HTTP proxy configurations that can bypass local DNS resolution.
 * - Tracks honest OS-verified Always-on VPN and Lockdown status (API 29+) reported by
 *   [AegisVpnService] without silently modifying or faking system settings.
 * - Automatically re-evaluates on network switch (Wi-Fi <-> cellular), VPN connect/disconnect,
 *   Private DNS/proxy changes, and device reboot, and attempts supported Aegis VPN recovery
 *   when a conflicting external VPN disconnects.
 */
object NetworkBypassMonitor {

    private const val TAG = "NetworkBypassMonitor"
    private const val ALERT_COOLDOWN_MS = 25_000L

    private val started = AtomicBoolean(false)
    private var defaultCallback: ConnectivityManager.NetworkCallback? = null
    private var vpnCallback: ConnectivityManager.NetworkCallback? = null

    @Volatile
    private var lastAlertTimestampMs = 0L

    @Volatile
    private var lastReportedAlwaysOn = false

    @Volatile
    private var lastReportedLockdown = false

    private val _state = MutableStateFlow(NetworkBypassState())
    val state: StateFlow<NetworkBypassState> = _state.asStateFlow()

    private val KNOWN_ADULT_FILTER_PRIVATE_DNS_HOSTS = setOf(
        "adult-filter-dns.cleanbrowsing.org",
        "family-filter-dns.cleanbrowsing.org",
        "family.adguard-dns.com",
        "family.cloudflare-dns.com",
        "dns-family.adguard.com",
        "family-filter.dns.adguard.com",
        "family.dns.mullvad.net"
    )

    private val LOCALHOST_PROXY_HOSTS = setOf(
        "localhost", "127.0.0.1", "::1", "0.0.0.0"
    )

    fun isKnownAdultFilterPrivateDns(hostname: String?): Boolean {
        val cleaned = hostname?.trim()?.lowercase(Locale.US)?.trimEnd('.').orEmpty()
        if (cleaned.isEmpty()) return false
        return cleaned in KNOWN_ADULT_FILTER_PRIVATE_DNS_HOSTS
    }

    /**
     * Pure deterministic evaluator for network/VPN/Private-DNS/HTTP-proxy bypass state.
     */
    fun evaluateNetworkState(
        hasActiveNetwork: Boolean,
        anyVpnTransportActive: Boolean,
        aegisVpnEstablished: Boolean,
        privateDnsActive: Boolean,
        privateDnsServerName: String?,
        httpProxyHost: String?,
        httpProxyPort: Int = -1,
        vpnAlwaysOnVerified: Boolean = false,
        vpnLockdownVerified: Boolean = false,
        nowMs: Long = System.currentTimeMillis()
    ): NetworkBypassState {
        // Active external VPN conflict: Android reports an active TRANSPORT_VPN interface
        // while Aegis Shield's own TUN interface is NOT established.
        val externalVpnConflict = anyVpnTransportActive && !aegisVpnEstablished

        val cleanedPrivateDns = privateDnsServerName?.trim()?.lowercase(Locale.US)?.trimEnd('.')
            ?.takeIf { it.isNotEmpty() }
        // Only flag explicit strict Private DNS hostnames that are NOT adult-filtering resolvers.
        // Stock Android "Automatic" mode has privateDnsServerName == null and uses Aegis's local TUN DNS.
        val privateDnsBypass = if (privateDnsActive &&
            cleanedPrivateDns != null &&
            !isKnownAdultFilterPrivateDns(cleanedPrivateDns)
        ) {
            cleanedPrivateDns
        } else {
            null
        }

        val cleanedProxyHost = httpProxyHost?.trim()?.lowercase(Locale.US)?.takeIf { it.isNotEmpty() }
        val httpProxyBypass = if (cleanedProxyHost != null && cleanedProxyHost !in LOCALHOST_PROXY_HOSTS) {
            if (httpProxyPort > 0) "$cleanedProxyHost:$httpProxyPort" else cleanedProxyHost
        } else {
            null
        }

        return NetworkBypassState(
            hasActiveNetwork = hasActiveNetwork,
            anyVpnTransportActive = anyVpnTransportActive,
            externalVpnConflictActive = externalVpnConflict,
            privateDnsActive = privateDnsActive,
            privateDnsServerName = cleanedPrivateDns,
            privateDnsBypassHost = privateDnsBypass,
            httpProxyBypassHost = httpProxyBypass,
            vpnAlwaysOnVerified = vpnAlwaysOnVerified,
            vpnLockdownVerified = vpnLockdownVerified,
            lastUpdatedMs = nowMs
        )
    }

    fun updateAlwaysOnAndLockdownStatus(
        alwaysOn: Boolean,
        lockdown: Boolean
    ) {
        lastReportedAlwaysOn = alwaysOn
        lastReportedLockdown = lockdown
        val current = _state.value
        _state.value = current.copy(
            vpnAlwaysOnVerified = alwaysOn,
            vpnLockdownVerified = lockdown,
            lastUpdatedMs = System.currentTimeMillis()
        )
    }

    fun startMonitoring(context: Context) {
        val appContext = context.applicationContext
        if (!started.compareAndSet(false, true)) {
            refreshNow(appContext)
            return
        }
        val cm = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        if (cm == null) {
            started.set(false)
            return
        }

        val defCb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                refreshNow(appContext)
            }

            override fun onLost(network: Network) {
                refreshNow(appContext)
            }

            override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                refreshNow(appContext)
            }

            override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) {
                refreshNow(appContext)
            }
        }

        val vpnReq = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_VPN)
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
            .build()

        val vCb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                refreshNow(appContext)
            }

            override fun onLost(network: Network) {
                val updated = refreshNow(appContext)
                // If an external conflicting VPN just disconnected and Total Protection is armed,
                // attempt supported automatic recovery of Aegis's local DNS Firewall VPN.
                if (!updated.anyVpnTransportActive &&
                    !AegisVpnService.isInterfaceEstablished.value &&
                    ContentFilterEngine.isTotalProtectionArmed() &&
                    SystemGuardChecker.isVpnConsentGranted(appContext)
                ) {
                    Log.d(TAG, "External VPN disconnected — automatically restoring Aegis DNS Firewall")
                    AegisVpnService.start(appContext)
                }
            }
        }

        runCatching {
            cm.registerDefaultNetworkCallback(defCb)
            defaultCallback = defCb
        }
        runCatching {
            cm.registerNetworkCallback(vpnReq, vCb)
            vpnCallback = vCb
        }

        refreshNow(appContext)
    }

    fun refreshNow(context: Context): NetworkBypassState {
        val appContext = context.applicationContext
        val cm = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        val aegisEstablished = AegisVpnService.isInterfaceEstablished.value

        if (cm == null) {
            val fallback = evaluateNetworkState(
                hasActiveNetwork = false,
                anyVpnTransportActive = aegisEstablished,
                aegisVpnEstablished = aegisEstablished,
                privateDnsActive = false,
                privateDnsServerName = null,
                httpProxyHost = null,
                vpnAlwaysOnVerified = lastReportedAlwaysOn,
                vpnLockdownVerified = lastReportedLockdown
            )
            _state.value = fallback
            return fallback
        }

        val activeNetwork = runCatching { cm.activeNetwork }.getOrNull()
        val activeCaps = activeNetwork?.let { runCatching { cm.getNetworkCapabilities(it) }.getOrNull() }
        val activeLinkProps = activeNetwork?.let { runCatching { cm.getLinkProperties(it) }.getOrNull() }

        // Check ALL networks (not only activeNetwork) for an active TRANSPORT_VPN
        val anyVpnActive = runCatching {
            val activeIsVpn = activeCaps?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true
            if (activeIsVpn) {
                true
            } else {
                @Suppress("DEPRECATION")
                cm.allNetworks.any { net ->
                    cm.getNetworkCapabilities(net)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true
                }
            }
        }.getOrDefault(false)

        val privateDnsActive = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && activeLinkProps != null) {
            runCatching { activeLinkProps.isPrivateDnsActive }.getOrDefault(false)
        } else {
            false
        }
        val privateDnsHost = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && activeLinkProps != null) {
            runCatching { activeLinkProps.privateDnsServerName }.getOrNull()
        } else {
            null
        }
        val proxyInfo = activeLinkProps?.httpProxy
        val proxyHost = proxyInfo?.host
        val proxyPort = proxyInfo?.port ?: -1

        val evaluated = evaluateNetworkState(
            hasActiveNetwork = activeNetwork != null,
            anyVpnTransportActive = anyVpnActive,
            aegisVpnEstablished = aegisEstablished,
            privateDnsActive = privateDnsActive,
            privateDnsServerName = privateDnsHost,
            httpProxyHost = proxyHost,
            httpProxyPort = proxyPort,
            vpnAlwaysOnVerified = lastReportedAlwaysOn,
            vpnLockdownVerified = lastReportedLockdown
        )
        _state.value = evaluated

        maybeNotifyBypassAlert(appContext, evaluated)
        return evaluated
    }

    private fun maybeNotifyBypassAlert(context: Context, state: NetworkBypassState) {
        if (!state.hasAnyActiveBypass) return
        if (!ContentFilterEngine.isTotalProtectionArmed() && !ContentFilterEngine.isStrictLockArmed()) return
        val now = System.currentTimeMillis()
        if (now - lastAlertTimestampMs < ALERT_COOLDOWN_MS) return
        lastAlertTimestampMs = now

        val msg = when {
            state.externalVpnConflictActive ->
                "Another VPN is active and replaced Aegis DNS Firewall. Disconnect the external VPN to restore full protection."
            state.privateDnsBypassHost != null ->
                "Android Private DNS (${state.privateDnsBypassHost}) is bypassing Aegis DNS filtering. Set Private DNS to Off or Automatic."
            state.httpProxyBypassHost != null ->
                "Network HTTP proxy (${state.httpProxyBypassHost}) detected and may bypass Aegis DNS filtering."
            else -> return
        }
        SystemGuardChecker.notifyProtectionNeedsAttention(context, msg)
    }

    internal fun setStateForTests(testState: NetworkBypassState) {
        _state.value = testState
    }

    internal fun resetForTests() {
        started.set(false)
        defaultCallback = null
        vpnCallback = null
        lastAlertTimestampMs = 0L
        lastReportedAlwaysOn = false
        lastReportedLockdown = false
        _state.value = NetworkBypassState()
    }
}
