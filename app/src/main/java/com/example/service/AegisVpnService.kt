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
            }

            override fun onLost(network: Network) {
                runCatching { setUnderlyingNetworks(null) }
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
                if (ContentFilterEngine.isPermanentLockArmed()) {
                    startFirewall()
                    return START_STICKY
                }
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
        if (_isRunning.value && tunInterface != null && vpnJob?.isActive == true) {
            return
        }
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
                    _isRunning.value = false
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelf()
                    return@launch
                }

                localPfd = pfd
                tunInterface = pfd
                _isRunning.value = true
                registerNetworkSwitchCallback()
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
                    } catch (_: Exception) {
                        break
                    }
                    if (length <= 0) continue

                    val packetCopy = buffer.copyOf(length)
                    val parsed = DnsPacketCodec.parseDnsPacket(packetCopy, length) ?: continue
                    val domain = parsed.queryDomain ?: continue

                    val filterResult = ContentFilterEngine.evaluateDomain(domain)
                    if (filterResult.blocked) {
                        val nxPayload = DnsPacketCodec.buildNxDomainDnsPayload(parsed.dnsPayload)
                        val responsePacket = DnsPacketCodec.buildDnsResponse(parsed, nxPayload)
                        synchronized(output) {
                            runCatching { output.write(responsePacket) }
                        }
                        launch {
                            repository.recordBlockedEvent(
                                platformKey = "dns_network",
                                platformName = "Network / Browser",
                                layer = ShieldLayers.DNS_FIREWALL,
                                matchedRule = "$domain (${filterResult.category})"
                            )
                        }
                    } else {
                        // Forward non-blocked query to SafeSearch-enforcing upstream DNS asynchronously
                        launch {
                            val upstreamPayload = forwardToUpstreamDns(parsed.dnsPayload)
                            if (upstreamPayload != null) {
                                val responsePacket = DnsPacketCodec.buildDnsResponse(parsed, upstreamPayload)
                                synchronized(output) {
                                    runCatching { output.write(responsePacket) }
                                }
                            }
                        }
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "VPN firewall loop interrupted", e)
            } finally {
                settingsCollectorJob?.cancel()
                if (localPfd != null && tunInterface === localPfd) {
                    runCatching { localPfd.close() }
                    tunInterface = null
                    _isRunning.value = false
                }
            }
        }
    }

    private fun forwardToUpstreamDns(dnsQuery: ByteArray): ByteArray? {
        val provider = activeUpstreamDns
        return queryUpstream(provider.primaryIp, dnsQuery)
            ?: queryUpstream(provider.secondaryIp, dnsQuery)
    }

    private fun queryUpstream(serverIp: String, dnsQuery: ByteArray): ByteArray? {
        var socket: DatagramSocket? = null
        return try {
            socket = DatagramSocket()
            if (!protect(socket)) {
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
        } catch (_: Exception) {
            null
        } finally {
            runCatching { socket?.close() }
        }
    }

    private fun stopFirewall() {
        unregisterNetworkSwitchCallback()
        runCatching { tunInterface?.close() }
        tunInterface = null
        vpnJob?.cancel()
        vpnJob = null
        _isRunning.value = false
        serviceScope.launch {
            repository.setVpnDesiredActive(false)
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
        stopFirewall()
        super.onRevoke()
    }

    override fun onDestroy() {
        unregisterNetworkSwitchCallback()
        runCatching { tunInterface?.close() }
        tunInterface = null
        _isRunning.value = false
        serviceScope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val TAG = "AegisVpnService"
        private const val CHANNEL_ID = "aegis_vpn_shield_channel"
        private const val NOTIFICATION_ID = 4109
        private const val LOCAL_VPN_ADDRESS = "10.88.0.1"
        private const val LOCAL_DNS_SERVER = "10.88.0.2"
        private const val LOCAL_VPN_IPV6_ADDRESS = "fd00:ae61:5::1"
        private const val LOCAL_DNS_IPV6_SERVER = "fd00:ae61:5::2"

        const val ACTION_START = "com.example.action.START_VPN_SHIELD"
        const val ACTION_STOP = "com.example.action.STOP_VPN_SHIELD"

        private val _isRunning = MutableStateFlow(false)
        val isRunning: StateFlow<Boolean> = _isRunning.asStateFlow()

        fun start(context: Context) {
            val intent = Intent(context, AegisVpnService::class.java).apply {
                action = ACTION_START
            }
            runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    context.startForegroundService(intent)
                } else {
                    context.startService(intent)
                }
            }.onFailure { e ->
                Log.w(TAG, "Unable to start VPN foreground service right now", e)
            }
        }

        fun stop(context: Context) {
            val intent = Intent(context, AegisVpnService::class.java).apply {
                action = ACTION_STOP
            }
            runCatching { context.startService(intent) }
        }
    }
}
