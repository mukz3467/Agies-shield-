package com.example.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
import android.util.Log
import androidx.core.app.NotificationCompat
import com.example.MainActivity
import com.example.R
import com.example.data.local.ShieldLayers
import com.example.data.model.DnsProvider
import com.example.data.repository.AegisRepository
import com.example.engine.ContentFilterEngine
import com.example.engine.diagnostics.AegisLiveDiagnostics
import com.example.engine.protection.NetworkBypassMonitor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress

/**
 * Layer 1: Local on-device DNS Firewall VPN Service.
 * Routes ONLY local DNS queries (10.88.0.2/32) through the TUN interface so normal
 * browsing/video bandwidth runs at 100% native speed while every DNS lookup across
 * Chrome, Google, Facebook, Instagram, TikTok, YouTube, Snapchat, and all apps is
 * inspected locally and forwarded to SafeSearch-enforcing Adult-Filter DNS upstream.
 */
class AegisVpnService : VpnService() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var tunInterface: ParcelFileDescriptor? = null
    private var vpnJob: Job? = null
    private var networkCallback: ConnectivityManager.NetworkCallback? = null
    private lateinit var repository: AegisRepository

    @Volatile
    private var activeUpstreamDns: DnsProvider = DnsProvider.CLEANBROWSING_ADULT

    override fun onCreate() {
        super.onCreate()
        repository = AegisRepository.getInstance(applicationContext)
        NetworkBypassMonitor.startMonitoring(applicationContext)
    }

    private fun refreshAlwaysOnAndLockdownStatus() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val alwaysOn = runCatching { isAlwaysOn }.getOrDefault(false)
            val lockdown = runCatching { isLockdownEnabled }.getOrDefault(false)
            NetworkBypassMonitor.updateAlwaysOnAndLockdownStatus(alwaysOn, lockdown)
        }
    }

    private fun registerNetworkSwitchCallback() {
        unregisterNetworkSwitchCallback()
        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
        val request = NetworkRequest.Builder()
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
            .build()
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                // Rebind VPN to current system default network seamlessly on Wi-Fi <-> 4G/5G switch
                runCatching { setUnderlyingNetworks(null) }
                NetworkBypassMonitor.refreshNow(applicationContext)
            }

            override fun onLost(network: Network) {
                runCatching { setUnderlyingNetworks(null) }
                NetworkBypassMonitor.refreshNow(applicationContext)
            }
        }
        runCatching {
            cm.registerNetworkCallback(request, callback)
            networkCallback = callback
        }
    }

    private fun unregisterNetworkSwitchCallback() {
        val cb = networkCallback ?: return
        networkCallback = null
        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
        runCatching { cm.unregisterNetworkCallback(cb) }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                if (!ContentFilterEngine.ALLOW_INSTANT_UNINSTALL && (
                        ContentFilterEngine.isTotalProtectionArmed() ||
                            ContentFilterEngine.isPermanentLockArmed()
                        )
                ) {
                    startFirewall()
                    return START_STICKY
                }
                stopFirewall()
                return START_NOT_STICKY
            }
            ACTION_FORCE_DEACTIVATE -> {
                stopFirewall()
                return START_NOT_STICKY
            }
            else -> {
                startFirewall()
                return START_STICKY
            }
        }
    }

    private fun startFirewall() {
        startForegroundNotification()
        if (_isRunning.value && _isInterfaceEstablished.value && tunInterface != null && vpnJob?.isActive == true) {
            return
        }
        _isStarting.value = true
        _isInterfaceEstablished.value = false
        runCatching { tunInterface?.close() }
        tunInterface = null
        vpnJob?.cancel()
        vpnJob = serviceScope.launch {
            var localPfd: ParcelFileDescriptor? = null
            var settingsCollectorJob: Job? = null
            try {
                val settings = repository.settingsFlow.first()
                activeUpstreamDns = settings.dnsProvider

                tunInterface?.close()
                val builder = Builder()
                    .setSession("Aegis Shield DNS Firewall")
                    .setMtu(1500)
                    .addAddress(LOCAL_VPN_ADDRESS, 32)
                    .addDnsServer(LOCAL_DNS_SERVER)
                    .addRoute(LOCAL_DNS_SERVER, 32)

                // Seal IPv6 DNS leaks on 4G/5G carrier networks
                runCatching {
                    builder.addAddress(LOCAL_VPN_IPV6_ADDRESS, 128)
                    builder.addDnsServer(LOCAL_DNS_IPV6_SERVER)
                    builder.addRoute(LOCAL_DNS_IPV6_SERVER, 128)
                }

                // Exclude ourselves to avoid any loop
                runCatching { builder.addDisallowedApplication(packageName) }

                val pfd = builder.establish()
                if (pfd == null) {
                    Log.w(TAG, "Failed to establish local VPN interface")
                    _isStarting.value = false
                    _isInterfaceEstablished.value = false
                    _isRunning.value = false
                    _dnsOperational.value = false
                    _lastVpnError.value = "Android denied or revoked local VPN TUN interface"
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelf()
                    return@launch
                }

                localPfd = pfd
                tunInterface = pfd
                consecutiveDnsFailures.set(0)
                _isStarting.value = false
                _isInterfaceEstablished.value = true
                _dnsOperational.value = true
                _lastVpnError.value = null
                _lastVpnRevokedExternally.value = false
                _isRunning.value = true
                refreshAlwaysOnAndLockdownStatus()
                registerNetworkSwitchCallback()
                val netState = NetworkBypassMonitor.refreshNow(applicationContext)
                val dnsHostDesc = netState.privateDnsServerName ?: if (netState.privateDnsActive) "auto" else "off"
                AegisLiveDiagnostics.log(
                    "VPN",
                    "Local DNS Firewall active (upstream=${activeUpstreamDns.displayName}, privateDns=$dnsHostDesc)"
                )
                if (netState.privateDnsBypassHost != null) {
                    AegisLiveDiagnostics.log(
                        "VPN",
                        "Private DNS (${netState.privateDnsBypassHost}) bypasses local UDP-53 VPN — set Private DNS to adult-filter-dns.cleanbrowsing.org",
                        isWarning = true
                    )
                }
                SystemGuardChecker.clearAttentionNotification(applicationContext)
                repository.setVpnDesiredActive(true)

                // Observe DNS provider changes only while TUN is active
                settingsCollectorJob = launch {
                    repository.settingsFlow.collect { updated ->
                        activeUpstreamDns = updated.dnsProvider
                    }
                }

                val input = FileInputStream(pfd.fileDescriptor)
                val output = FileOutputStream(pfd.fileDescriptor)
                val buffer = ByteArray(4096)

                while (isActive) {
                    val length = try {
                        input.read(buffer)
                    } catch (e: Exception) {
                        Log.w(TAG, "TUN read stream closed", e)
                        break
                    }
                    if (length <= 0) continue

                    val packetCopy = buffer.copyOf(length)
                    launch {
                        val result = processDnsPacket(
                            packetBytes = packetCopy,
                            length = length,
                            forwardUpstream = { dnsPayload -> forwardToUpstreamDns(dnsPayload) }
                        )
                        val responsePacket = result.responsePacket
                        if (responsePacket != null) {
                            synchronized(output) {
                                runCatching { output.write(responsePacket) }
                                    .onFailure { writeErr ->
                                        Log.w(TAG, "Failed to write DNS response to TUN interface", writeErr)
                                        _dnsErrorsCount.value = _dnsErrorsCount.value + 1L
                                    }
                            }
                        }
                        if (result.disposition == DnsPacketDisposition.BLOCKED_NXDOMAIN && result.domain != null) {
                            AegisLiveDiagnostics.log(
                                "DNS",
                                "Blocked domain: ${result.domain} (${result.matchedCategory ?: "Adult"})"
                            )
                            repository.recordBlockedEvent(
                                platformKey = "dns_network",
                                platformName = "Network / Browser",
                                layer = ShieldLayers.DNS_FIREWALL,
                                matchedRule = "${result.domain} (${result.matchedCategory ?: "Blocked"})"
                            )
                        }
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "VPN firewall loop interrupted", e)
                _dnsErrorsCount.value = _dnsErrorsCount.value + 1L
                _lastVpnError.value = "VPN firewall loop error: ${e.message ?: "unexpected failure"}"
                _dnsOperational.value = false
            } finally {
                _isStarting.value = false
                settingsCollectorJob?.cancel()
                if (localPfd != null && tunInterface === localPfd) {
                    runCatching { localPfd.close() }
                    tunInterface = null
                    _isInterfaceEstablished.value = false
                    _isRunning.value = false
                }
            }
        }
    }

    private fun forwardToUpstreamDns(dnsQuery: ByteArray): ByteArray? {
        val provider = activeUpstreamDns
        val fallbackProvider = if (provider == DnsProvider.ADGUARD_FAMILY) {
            DnsProvider.CLEANBROWSING_ADULT
        } else {
            DnsProvider.ADGUARD_FAMILY
        }
        val resp = queryUpstream(provider.primaryIp, dnsQuery)
            ?: queryUpstream(provider.secondaryIp, dnsQuery)
            ?: queryUpstream(fallbackProvider.primaryIp, dnsQuery)
        if (resp != null) {
            consecutiveDnsFailures.set(0)
            _dnsOperational.value = true
            _lastVpnError.value = null
        } else {
            val fails = consecutiveDnsFailures.incrementAndGet()
            Log.w(TAG, "Upstream DNS (${provider.displayName}) failed to respond (consecutive=$fails)")
            if (fails == 1 || fails % 5 == 0) {
                AegisLiveDiagnostics.log(
                    "VPN",
                    "Upstream UDP-53 DNS timeout ($fails) — mobile ISP may block port 53; use Android Private DNS",
                    isWarning = true
                )
            }
            if (fails >= DNS_FAILURE_THRESHOLD) {
                _dnsOperational.value = false
                _lastVpnError.value = "Upstream DNS (${provider.displayName}) unreachable ($fails timeouts)"
            }
        }
        return resp
    }

    private fun queryUpstream(serverIp: String, dnsQuery: ByteArray): ByteArray? {
        var socket: DatagramSocket? = null
        return try {
            socket = DatagramSocket()
            if (!protect(socket)) {
                Log.w(TAG, "VpnService.protect(socket) returned false for upstream $serverIp")
                return null
            }
            socket.soTimeout = 2500
            val addr = InetAddress.getByName(serverIp)
            val sendPacket = DatagramPacket(dnsQuery, dnsQuery.size, addr, 53)
            socket.send(sendPacket)

            val respBuf = ByteArray(2048)
            val recvPacket = DatagramPacket(respBuf, respBuf.size)
            socket.receive(recvPacket)
            respBuf.copyOf(recvPacket.length)
        } catch (e: Exception) {
            Log.w(TAG, "Upstream DNS UDP query to $serverIp failed: ${e.message}")
            null
        } finally {
            runCatching { socket?.close() }
        }
    }

    private fun stopFirewall(clearDesiredActive: Boolean = true) {
        unregisterNetworkSwitchCallback()
        runCatching { tunInterface?.close() }
        tunInterface = null
        vpnJob?.cancel()
        vpnJob = null
        _isStarting.value = false
        _isInterfaceEstablished.value = false
        _isRunning.value = false
        NetworkBypassMonitor.refreshNow(applicationContext)
        if (clearDesiredActive) {
            serviceScope.launch {
                repository.setVpnDesiredActive(false)
            }
        }
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun startForegroundNotification() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.vpn_notification_channel_name),
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = getString(R.string.vpn_notification_channel_desc)
                setShowBadge(false)
            }
            nm.createNotificationChannel(channel)
        }

        val openAppIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val notification: Notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_lock_lock)
            .setContentTitle(getString(R.string.vpn_notification_title))
            .setContentText(getString(R.string.vpn_notification_text))
            .setOngoing(true)
            .setSilent(true)
            .setContentIntent(openAppIntent)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    override fun onRevoke() {
        _lastVpnRevokedExternally.value = true
        _dnsOperational.value = false
        _isInterfaceEstablished.value = false
        _isStarting.value = false
        val netState = NetworkBypassMonitor.refreshNow(applicationContext)
        val reason = if (netState.externalVpnConflictActive) {
            "Another VPN replaced Aegis DNS Firewall — protection degraded until external VPN is disconnected."
        } else {
            "VPN connection revoked externally in Android Settings"
        }
        _lastVpnError.value = reason
        AegisLiveDiagnostics.log("VPN", reason, isWarning = true)
        val preserveDesiredActive = ContentFilterEngine.isTotalProtectionArmed() ||
            ContentFilterEngine.isPermanentLockArmed()
        if (preserveDesiredActive) {
            SystemGuardChecker.notifyProtectionNeedsAttention(
                applicationContext,
                reason
            )
            serviceScope.launch {
                repository.recordBlockedEvent(
                    platformKey = "network_bypass",
                    platformName = "VPN & Network Guard",
                    layer = ShieldLayers.NETWORK_BYPASS_GUARD,
                    matchedRule = reason
                )
            }
        }
        // CRITICAL: Preserve vpnDesiredActive when revoked externally while Total Protection is armed
        // so boot/reconnect auto-recovery knows to restore Aegis DNS Firewall!
        stopFirewall(clearDesiredActive = !preserveDesiredActive)
        super.onRevoke()
    }

    override fun onDestroy() {
        unregisterNetworkSwitchCallback()
        runCatching { tunInterface?.close() }
        tunInterface = null
        _isStarting.value = false
        _isInterfaceEstablished.value = false
        _isRunning.value = false
        serviceScope.cancel()
        super.onDestroy()
    }

    enum class DnsPacketDisposition {
        IGNORED,
        BLOCKED_NXDOMAIN,
        FORWARDED,
        UPSTREAM_FAILED
    }

    data class DnsPacketHandlingResult(
        val disposition: DnsPacketDisposition,
        val domain: String? = null,
        val matchedCategory: String? = null,
        val responsePacket: ByteArray? = null
    )

    companion object {
        private const val TAG = "AegisVpnService"
        private const val CHANNEL_ID = "aegis_vpn_shield_channel"
        private const val NOTIFICATION_ID = 4109
        private const val DNS_FAILURE_THRESHOLD = 5
        private const val LOCAL_VPN_ADDRESS = "10.88.0.1"
        private const val LOCAL_DNS_SERVER = "10.88.0.2"
        private const val LOCAL_VPN_IPV6_ADDRESS = "fd00:ae61:5::1"
        private const val LOCAL_DNS_IPV6_SERVER = "fd00:ae61:5::2"

        const val ACTION_START = "com.example.action.START_VPN_SHIELD"
        const val ACTION_STOP = "com.example.action.STOP_VPN_SHIELD"
        const val ACTION_FORCE_DEACTIVATE = "com.example.action.FORCE_DEACTIVATE_VPN"

        private val consecutiveDnsFailures = java.util.concurrent.atomic.AtomicInteger(0)

        private val _isStarting = MutableStateFlow(false)
        val isStarting: StateFlow<Boolean> = _isStarting.asStateFlow()

        private val _isInterfaceEstablished = MutableStateFlow(false)
        val isInterfaceEstablished: StateFlow<Boolean> = _isInterfaceEstablished.asStateFlow()

        private val _isRunning = MutableStateFlow(false)
        val isRunning: StateFlow<Boolean> = _isRunning.asStateFlow()

        private val _dnsOperational = MutableStateFlow(true)
        val dnsOperational: StateFlow<Boolean> = _dnsOperational.asStateFlow()

        private val _lastVpnError = MutableStateFlow<String?>(null)
        val lastVpnError: StateFlow<String?> = _lastVpnError.asStateFlow()

        private val _lastVpnRevokedExternally = MutableStateFlow(false)
        val lastVpnRevokedExternally: StateFlow<Boolean> = _lastVpnRevokedExternally.asStateFlow()

        private val _dnsRequestsReceived = MutableStateFlow(0L)
        val dnsRequestsReceived: StateFlow<Long> = _dnsRequestsReceived.asStateFlow()

        private val _dnsRequestsBlocked = MutableStateFlow(0L)
        val dnsRequestsBlocked: StateFlow<Long> = _dnsRequestsBlocked.asStateFlow()

        private val _dnsRequestsForwarded = MutableStateFlow(0L)
        val dnsRequestsForwarded: StateFlow<Long> = _dnsRequestsForwarded.asStateFlow()

        private val _dnsErrorsCount = MutableStateFlow(0L)
        val dnsErrorsCount: StateFlow<Long> = _dnsErrorsCount.asStateFlow()

        /**
         * Core DNS firewall packet pipeline shared by runtime TUN loop and automated tests:
         * parses IPv4/IPv6 UDP DNS packet, evaluates adult-domain/TLD rules, returns an instant
         * NXDOMAIN packet for blocked queries, or forwards allowed queries upstream.
         */
        fun processDnsPacket(
            packetBytes: ByteArray,
            length: Int,
            forwardUpstream: (ByteArray) -> ByteArray?
        ): DnsPacketHandlingResult {
            val parsed = DnsPacketCodec.parseDnsPacket(packetBytes, length)
                ?: return DnsPacketHandlingResult(DnsPacketDisposition.IGNORED)
            val domain = parsed.queryDomain
                ?: return DnsPacketHandlingResult(DnsPacketDisposition.IGNORED)

            _dnsRequestsReceived.value = _dnsRequestsReceived.value + 1L

            val filterResult = ContentFilterEngine.evaluateDomain(domain)
            if (filterResult.blocked) {
                val nxPayload = DnsPacketCodec.buildNxDomainDnsPayload(parsed.dnsPayload)
                val responsePacket = DnsPacketCodec.buildDnsResponse(parsed, nxPayload)
                _dnsRequestsBlocked.value = _dnsRequestsBlocked.value + 1L
                return DnsPacketHandlingResult(
                    disposition = DnsPacketDisposition.BLOCKED_NXDOMAIN,
                    domain = domain,
                    matchedCategory = filterResult.category,
                    responsePacket = responsePacket
                )
            }

            val upstreamPayload = forwardUpstream(parsed.dnsPayload)
            if (upstreamPayload != null) {
                val responsePacket = DnsPacketCodec.buildDnsResponse(parsed, upstreamPayload)
                _dnsRequestsForwarded.value = _dnsRequestsForwarded.value + 1L
                return DnsPacketHandlingResult(
                    disposition = DnsPacketDisposition.FORWARDED,
                    domain = domain,
                    responsePacket = responsePacket
                )
            }

            _dnsErrorsCount.value = _dnsErrorsCount.value + 1L
            return DnsPacketHandlingResult(
                disposition = DnsPacketDisposition.UPSTREAM_FAILED,
                domain = domain
            )
        }

        internal fun resetTelemetryForTests() {
            consecutiveDnsFailures.set(0)
            _isStarting.value = false
            _isInterfaceEstablished.value = false
            _isRunning.value = false
            _dnsOperational.value = true
            _lastVpnError.value = null
            _lastVpnRevokedExternally.value = false
            _dnsRequestsReceived.value = 0L
            _dnsRequestsBlocked.value = 0L
            _dnsRequestsForwarded.value = 0L
            _dnsErrorsCount.value = 0L
        }

        fun start(context: Context) {
            val intent = Intent(context, AegisVpnService::class.java).apply {
                action = ACTION_START
            }
            _isStarting.value = true
            runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    context.startForegroundService(intent)
                } else {
                    context.startService(intent)
                }
            }.onFailure { e ->
                _isStarting.value = false
                _isInterfaceEstablished.value = false
                _lastVpnError.value = "Unable to start VPN service: ${e.message ?: "foreground blocked"}"
                Log.w(TAG, "Unable to start VPN foreground service right now", e)
            }
        }

        fun stop(context: Context) {
            val intent = Intent(context, AegisVpnService::class.java).apply {
                action = ACTION_STOP
            }
            runCatching { context.startService(intent) }
        }

        fun forceDeactivate(context: Context) {
            val intent = Intent(context, AegisVpnService::class.java).apply {
                action = ACTION_FORCE_DEACTIVATE
            }
            runCatching { context.startService(intent) }
        }
    }
}
