package com.example.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.example.data.repository.AegisRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * Re-arms the local DNS Firewall VPN automatically on device reboot or app update,
 * reconciles persistent 96-hour countdown checkpoints across reboots and clock changes,
 * and notifies the user if any required permission was revoked externally.
 */
class AegisBootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        if (action != Intent.ACTION_BOOT_COMPLETED &&
            action != Intent.ACTION_MY_PACKAGE_REPLACED &&
            action != Intent.ACTION_TIME_CHANGED &&
            action != Intent.ACTION_TIMEZONE_CHANGED
        ) {
            return
        }

        val pendingResult = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val repo = AegisRepository.getInstance(context)
                repo.reconcileProtectionOffCooldownCheckpoint()

                if (action == Intent.ACTION_BOOT_COMPLETED || action == Intent.ACTION_MY_PACKAGE_REPLACED) {
                    val settings = repo.settingsFlow.first()
                    if (settings.totalProtectionEnabled || settings.vpnDesiredActive || settings.permanentLockEnabled) {
                        if (SystemGuardChecker.isVpnConsentGranted(context)) {
                            AegisVpnService.start(context)
                        } else {
                            SystemGuardChecker.notifyProtectionNeedsAttention(
                                context,
                                "VPN permission missing after reboot. Open Aegis Shield to restore protection."
                            )
                        }
                    }
                }
            } finally {
                pendingResult.finish()
            }
        }
    }
}
