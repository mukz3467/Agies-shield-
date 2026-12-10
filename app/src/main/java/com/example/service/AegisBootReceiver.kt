package com.example.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.example.data.repository.AegisRepository
import com.example.engine.protection.NetworkBypassMonitor
import com.example.engine.video.LocalVideoLibraryScanner
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * Re-arms the local DNS Firewall VPN automatically on device reboot or app update,
 * re-evaluates network/VPN/Private-DNS bypass state, reconciles persistent 96-hour countdown
 * checkpoints across reboots and clock changes, schedules optional incremental saved-video
 * scanning if permitted, and notifies the user if any required permission was revoked externally.
 */
class AegisBootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        if (action != Intent.ACTION_BOOT_COMPLETED &&
            action != Intent.ACTION_LOCKED_BOOT_COMPLETED &&
            action != Intent.ACTION_MY_PACKAGE_REPLACED &&
            action != Intent.ACTION_TIME_CHANGED &&
            action != Intent.ACTION_TIMEZONE_CHANGED
        ) {
            return
        }

        val pendingResult = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                NetworkBypassMonitor.startMonitoring(context)
                val netState = NetworkBypassMonitor.refreshNow(context)
                val repo = AegisRepository.getInstance(context)
                repo.reconcileProtectionOffCooldownCheckpoint()

                val isBootOrUpdate = action == Intent.ACTION_BOOT_COMPLETED ||
                    action == Intent.ACTION_LOCKED_BOOT_COMPLETED ||
                    action == Intent.ACTION_MY_PACKAGE_REPLACED

                if (isBootOrUpdate) {
                    val settings = repo.settingsFlow.first()
                    if (settings.totalProtectionEnabled || settings.vpnDesiredActive || settings.permanentLockEnabled) {
                        if (netState.externalVpnConflictActive) {
                            SystemGuardChecker.notifyProtectionNeedsAttention(
                                context,
                                "Another VPN is active after reboot and blocking Aegis DNS Firewall."
                            )
                        } else if (SystemGuardChecker.isVpnConsentGranted(context)) {
                            AegisVpnService.start(context)
                        } else {
                            SystemGuardChecker.notifyProtectionNeedsAttention(
                                context,
                                "VPN permission missing after reboot. Open Aegis Shield to restore protection."
                            )
                        }
                        if (action != Intent.ACTION_LOCKED_BOOT_COMPLETED) {
                            LocalVideoLibraryScanner.hydrateFlaggedVideoNames(repo)
                            LocalVideoLibraryScanner.scheduleIncrementalScanIfPermitted(context)
                        }
                    }
                }
            } finally {
                pendingResult.finish()
            }
        }
    }
}
