package com.example.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.example.data.local.DetectedAdultAppEntity
import com.example.data.local.ShieldLayers
import com.example.data.repository.AegisRepository
import com.example.engine.ContentFilterEngine
import com.example.engine.protection.AdultAppInstallGuard
import com.example.engine.protection.AppInstallSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * Monitors Android package installation and update events (`ACTION_PACKAGE_ADDED`,
 * `ACTION_PACKAGE_REPLACED`, `ACTION_PACKAGE_CHANGED`) across ALL installation sources
 * (Play Store, 3rd-party stores, browser APK downloads, file managers, sideloading).
 *
 * When an adult/XXX application is installed via any route that could not be blocked beforehand,
 * immediately inspects its package name AND user-visible app label, persists it to Room,
 * arms immediate launch blocking in [AdultAppInstallGuard], applies Device Owner hiding if
 * genuinely provisioned as Device Owner, and notifies the user.
 */
class PackageInstallMonitorReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        if (action != Intent.ACTION_PACKAGE_ADDED &&
            action != Intent.ACTION_PACKAGE_REPLACED &&
            action != Intent.ACTION_PACKAGE_CHANGED
        ) {
            return
        }

        val installedPackage = intent.data?.schemeSpecificPart?.trim().orEmpty()
        if (installedPackage.isEmpty() || installedPackage == context.packageName) return
        if (AdultAppInstallGuard.isProtectedLegitimatePackage(installedPackage)) return

        val appLabel = runCatching {
            val pm = context.packageManager
            val appInfo = pm.getApplicationInfo(installedPackage, 0)
            pm.getApplicationLabel(appInfo)?.toString().orEmpty()
        }.getOrDefault("")

        val evaluation = AdultAppInstallGuard.evaluateInstalledPackage(
            packageName = installedPackage,
            appLabel = appLabel,
            source = AppInstallSource.POST_INSTALL_BROADCAST
        )

        if (!evaluation.blocked) return

        AdultAppInstallGuard.registerDetectedAdultPackage(
            packageName = installedPackage,
            reason = evaluation.matchedRule
        )

        val enforcement = AdultAppInstallGuard.enforcePostInstallDeviceOwnerHideIfAvailable(
            context = context,
            targetPackage = installedPackage
        )
        Log.w(
            TAG,
            "Blocked adult app detected post-install: pkg=$installedPackage label=\"$appLabel\" (${enforcement.detail})"
        )

        val pendingResult = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val repo = AegisRepository.getInstance(context)
                repo.recordDetectedAdultApp(
                    DetectedAdultAppEntity(
                        packageName = installedPackage,
                        appLabel = appLabel.ifBlank { installedPackage },
                        matchedRule = evaluation.matchedRule,
                        source = evaluation.source.displayName,
                        hiddenViaDeviceOwner = enforcement.hiddenApplied
                    )
                )
                repo.recordBlockedEvent(
                    platformKey = "adult_app_install",
                    platformName = "Adult App Install Guard",
                    layer = ShieldLayers.APP_INSTALL_GUARD,
                    matchedRule = "${appLabel.ifBlank { installedPackage }} (${evaluation.matchedRule})"
                )
                if (ContentFilterEngine.isTotalProtectionArmed() ||
                    ContentFilterEngine.isStrictLockArmed()
                ) {
                    val actionSummary = if (enforcement.hiddenApplied) {
                        "Adult app \"$appLabel\" was hidden automatically by Aegis Shield."
                    } else {
                        "Adult app \"${appLabel.ifBlank { installedPackage }}\" detected — launch blocked by Aegis Shield. Please uninstall it."
                    }
                    SystemGuardChecker.notifyProtectionNeedsAttention(context, actionSummary)
                }
            } finally {
                pendingResult.finish()
            }
        }
    }

    companion object {
        private const val TAG = "PackageInstallMonitor"
    }
}
