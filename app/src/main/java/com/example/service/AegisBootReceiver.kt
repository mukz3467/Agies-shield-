package com.example.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.VpnService
import com.example.data.repository.AegisRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * Re-arms the local DNS Firewall VPN automatically on device reboot
 * whenever Permanent Lock or VPN Shield was armed.
 */
class AegisBootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != Intent.ACTION_BOOT_COMPLETED) return
        val pendingResult = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val repo = AegisRepository.getInstance(context)
                val settings = repo.settingsFlow.first()
                if ((settings.vpnDesiredActive || settings.permanentLockEnabled) &&
                    VpnService.prepare(context) == null
                ) {
                    AegisVpnService.start(context)
                }
            } finally {
                pendingResult.finish()
            }
        }
    }
}
