package com.example.engine.protection

import android.app.admin.DevicePolicyManager
import android.content.Context
import android.os.Build
import com.example.engine.ContentFilterEngine
import com.example.service.AccessibilityInterventionPolicy
import com.example.service.SystemGuardChecker
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

enum class AppInstallSource(val displayName: String) {
    PLAY_STORE("Google Play Store"),
    THIRD_PARTY_STORE("Third-Party App Store"),
    BROWSER_APK_DOWNLOAD("Browser APK Download"),
    FILE_MANAGER("File Manager / Downloads"),
    PACKAGE_INSTALLER("Android Package Installer"),
    POST_INSTALL_BROADCAST("Package Installation Event"),
    FOREGROUND_LAUNCH("Installed Adult App Launch")
}

data class AdultAppEvaluation(
    val blocked: Boolean,
    val source: AppInstallSource,
    val matchedRule: String = "",
    val category: String = "",
    val packageName: String = "",
    val appLabel: String = ""
)

data class DeviceOwnerEnforcementResult(
    val isDeviceOwner: Boolean,
    val hiddenApplied: Boolean,
    val detail: String
)

/**
 * Multi-source Adult / XXX App Installation & Launch Protection Engine.
 *
 * Covers:
 * - Google Play Store & third-party app store searches + app listing detail pages
 * - Web browser APK download prompts and explicit APK URLs
 * - File managers & Downloads folder `.apk` files
 * - Android Package Installer confirmation dialogs
 * - Post-install `ACTION_PACKAGE_ADDED` / `ACTION_PACKAGE_REPLACED` / `ACTION_PACKAGE_CHANGED` events
 * - Immediate launch blocking for any adult app that slipped through an unblocked install route
 *
 * Strictly allowlists legitimate system, browser, messaging, media-player, file-manager,
 * educational, and social apps so normal apps are never blocked.
 */
object AdultAppInstallGuard {

    private val detectedAdultPackagesMap = ConcurrentHashMap<String, String>()
    private val _detectedAdultPackages = MutableStateFlow<Set<String>>(emptySet())
    val detectedAdultPackages: StateFlow<Set<String>> = _detectedAdultPackages.asStateFlow()

    val FILE_MANAGER_PACKAGES = setOf(
        "com.google.android.apps.nbu.files",
        "com.google.android.documentsui",
        "com.android.documentsui",
        "com.sec.android.app.myfiles",
        "com.mi.android.globalFileexplorer",
        "com.android.fileexplorer",
        "com.coloros.filemanager",
        "com.oneplus.filemanager",
        "com.vivo.filemanager",
        "com.huawei.filemanager",
        "com.asus.filemanager",
        "pl.solidexplorer2",
        "nextapp.fx",
        "ru.zdevs.zarchiver",
        "com.alphainventor.filemanager",
        "com.cxinventor.file.explorer",
        "com.mixplorer.silver",
        "com.estrongs.android.pop",
        "com.android.providers.downloads.ui"
    )

    private val SAFE_LEGITIMATE_PACKAGES = setOf(
        "org.videolan.vlc",
        "com.mxtech.videoplayer.ad",
        "com.mxtech.videoplayer.pro",
        "com.google.android.apps.photos",
        "com.sec.android.gallery3d",
        "com.miui.gallery",
        "com.coloros.gallery3d",
        "com.oneplus.gallery",
        "com.vivo.gallery",
        "com.huawei.photos",
        "com.simplemobiletools.gallery.pro",
        "com.google.android.apps.docs",
        "com.google.android.gm",
        "com.google.android.calendar",
        "com.google.android.calculator",
        "com.spotify.music",
        "com.netflix.mediaclient",
        "com.amazon.avod.thirdpartyclient",
        "com.duolingo",
        "org.wikipedia",
        "com.quran.labs.androidquran"
    )

    private val EXPLICIT_APK_FILENAME_REGEX = Regex(
        """[a-z0-9._\-\s()]{2,80}\.(apk|apks|apkm|xapk)\b""",
        RegexOption.IGNORE_CASE
    )

    private val ADULT_APK_AND_LISTING_SIGNATURES = setOf(
        "pornhub", "xvideos", "xnxx", "xhamster", "redtube", "youporn",
        "spankbang", "brazzers", "bangbros", "hentai", "rule34", "nutaku",
        "f95zone", "onlyfans", "fansly", "chaturbate", "stripchat", "bongacams",
        "livejasmin", "camsoda", "myfreecams", "adultfriendfinder", "fetlife",
        "nudify", "deepnude", "clothoff", "undress ai", "spicychat", "crushon ai",
        "porn app", "porn player", "porn video", "xxx app", "xxx player",
        "xxx video", "xxx videos", "xxx tube", "xxx browser", "xxx hub",
        "adult video", "adult videos", "adult game", "adult games", "adult app",
        "adult apps", "adult hub", "adult tube", "adult cam", "adult live",
        "18+ app", "18+ game", "18+ games", "18+ video", "18+ live", "18+ chat",
        "live sex", "sex video", "sex videos", "sex game", "sex chat", "sex cam",
        "nude video", "nude cam", "naked girl", "naked video", "desisex",
        "desiporn", "desixxx", "bhabhi video call", "sexy video call", "hot live girls",
        "erogame", "erogames", "hentai game", "nsfw ai", "ai porn"
    )

    fun isProtectedLegitimatePackage(packageName: String): Boolean {
        val lower = packageName.trim().lowercase(Locale.US)
        if (lower.isEmpty()) return true
        if (lower in SAFE_LEGITIMATE_PACKAGES) return true
        if (lower in FILE_MANAGER_PACKAGES) return true
        return AccessibilityInterventionPolicy.isNormalUserOrSystemApp(lower)
    }

    fun registerDetectedAdultPackage(packageName: String, reason: String) {
        val key = packageName.trim().lowercase(Locale.US)
        if (key.isEmpty() || isProtectedLegitimatePackage(key)) return
        detectedAdultPackagesMap[key] = reason
        _detectedAdultPackages.value = detectedAdultPackagesMap.keys.toSet()
    }

    fun seedDetectedAdultPackages(packages: Map<String, String>) {
        packages.forEach { (pkg, reason) ->
            val key = pkg.trim().lowercase(Locale.US)
            if (key.isNotEmpty() && !isProtectedLegitimatePackage(key)) {
                detectedAdultPackagesMap[key] = reason
            }
        }
        _detectedAdultPackages.value = detectedAdultPackagesMap.keys.toSet()
    }

    fun isKnownAdultOrFlaggedPackage(packageName: String): Boolean {
        val lower = packageName.trim().lowercase(Locale.US)
        if (lower.isEmpty() || isProtectedLegitimatePackage(lower)) return false
        if (detectedAdultPackagesMap.containsKey(lower)) return true
        return ContentFilterEngine.isAdultOrPornAppPackage(lower)
    }

    fun getFlaggedReasonForPackage(packageName: String): String? {
        val lower = packageName.trim().lowercase(Locale.US)
        return detectedAdultPackagesMap[lower]
    }

    /**
     * Evaluates a newly installed, updated, or foreground-launched package using BOTH its
     * package name and its user-visible application label (catches obfuscated adult APKs whose
     * package ID looks generic while the app title is explicit).
     */
    fun evaluateInstalledPackage(
        packageName: String,
        appLabel: String = "",
        source: AppInstallSource = AppInstallSource.POST_INSTALL_BROADCAST
    ): AdultAppEvaluation {
        val pkgLower = packageName.trim().lowercase(Locale.US)
        if (pkgLower.isEmpty() || isProtectedLegitimatePackage(pkgLower)) {
            return AdultAppEvaluation(
                blocked = false,
                source = source,
                packageName = packageName,
                appLabel = appLabel
            )
        }

        if (detectedAdultPackagesMap.containsKey(pkgLower)) {
            return AdultAppEvaluation(
                blocked = true,
                source = source,
                matchedRule = detectedAdultPackagesMap[pkgLower] ?: "Previously flagged adult app",
                category = "Installed Adult App Blocked",
                packageName = packageName,
                appLabel = appLabel
            )
        }

        if (ContentFilterEngine.isAdultOrPornAppPackage(pkgLower)) {
            return AdultAppEvaluation(
                blocked = true,
                source = source,
                matchedRule = "Adult package signature ($pkgLower)",
                category = "Adult / XXX App Package",
                packageName = packageName,
                appLabel = appLabel
            )
        }

        val cleanedLabel = appLabel.trim()
        if (cleanedLabel.length >= 3 && !cleanedLabel.lowercase(Locale.US).contains("aegis shield")) {
            val labelMatch = matchStrictAdultAppNameOrApk(cleanedLabel)
            if (labelMatch != null) {
                return AdultAppEvaluation(
                    blocked = true,
                    source = source,
                    matchedRule = "Adult app label \"$cleanedLabel\" ($labelMatch)",
                    category = "Adult / XXX App Label",
                    packageName = packageName,
                    appLabel = cleanedLabel
                )
            }
        }

        return AdultAppEvaluation(
            blocked = false,
            source = source,
            packageName = packageName,
            appLabel = appLabel
        )
    }

    /**
     * Evaluates a file manager entry, Downloads item, or browser download prompt/URL for
     * adult/XXX APK installers (e.g. `PornHub_v6.apk`, `xnxx_player.xapk`, `https://xxxapk.com/app.apk`).
     * Never blocks normal APK files (`vlc.apk`, `calculator.apk`, `whatsapp.apk`) or regular files.
     */
    fun evaluateApkFilenameOrDownload(
        rawText: String,
        source: AppInstallSource,
        includeVpnBypass: Boolean = false
    ): AdultAppEvaluation {
        val trimmed = rawText.trim()
        if (trimmed.length < 4 || trimmed.length > 360) {
            return AdultAppEvaluation(blocked = false, source = source)
        }
        val lower = trimmed.lowercase(Locale.US)
        if (lower.contains("aegis shield")) {
            return AdultAppEvaluation(blocked = false, source = source)
        }

        val looksLikeApkOrDownload = EXPLICIT_APK_FILENAME_REGEX.containsMatchIn(lower) ||
            lower.contains(".apk") ||
            lower.contains(".xapk") ||
            lower.contains(".apks") ||
            lower.contains(".apkm") ||
            lower.contains("download file") ||
            lower.contains("file might be harmful") ||
            lower.contains("download anyway") ||
            lower.contains("install unknown") ||
            source == AppInstallSource.PACKAGE_INSTALLER

        if (!looksLikeApkOrDownload && source == AppInstallSource.FILE_MANAGER) {
            return AdultAppEvaluation(blocked = false, source = source)
        }

        val normalizedForApk = lower
            .replace(".xapk", " ")
            .replace(".apks", " ")
            .replace(".apkm", " ")
            .replace(".apk", " ")
            .replace('_', ' ')
            .replace('-', ' ')
            .replace('.', ' ')

        val strictHit = matchStrictAdultAppNameOrApk(normalizedForApk)
        if (strictHit != null) {
            return AdultAppEvaluation(
                blocked = true,
                source = source,
                matchedRule = strictHit,
                category = "Adult APK Download / Install Blocked"
            )
        }

        val storeCheck = ContentFilterEngine.evaluateAppStoreOrApkInstall(
            rawText = normalizedForApk,
            includeVpnBypass = includeVpnBypass
        )
        if (storeCheck.blocked) {
            return AdultAppEvaluation(
                blocked = true,
                source = source,
                matchedRule = storeCheck.matchedRule,
                category = storeCheck.category.ifBlank { "Adult APK Blocked" }
            )
        }

        // Also check direct adult APK store URLs in browser bars/downloads
        if (source == AppInstallSource.BROWSER_APK_DOWNLOAD && lower.contains(".")) {
            val linkHit = ContentFilterEngine.evaluateChatLinkOnly(trimmed)
            if (linkHit.blocked) {
                return AdultAppEvaluation(
                    blocked = true,
                    source = source,
                    matchedRule = linkHit.matchedRule,
                    category = "Adult APK Download Site Blocked"
                )
            }
        }

        return AdultAppEvaluation(blocked = false, source = source)
    }

    /**
     * Evaluates a Google Play Store or third-party app store listing detail page (non-editable
     * app title / install prompt screen). Only triggers on unmistakable adult app titles when
     * an install surface is visible, so store homepages or normal listings are never interrupted.
     */
    fun evaluateStoreListingDetail(
        visibleTitleOrSummary: String,
        hasInstallActionVisible: Boolean,
        source: AppInstallSource,
        includeVpnBypass: Boolean = false
    ): AdultAppEvaluation {
        if (!hasInstallActionVisible) {
            return AdultAppEvaluation(blocked = false, source = source)
        }
        val trimmed = visibleTitleOrSummary.trim()
        if (trimmed.length < 3 || trimmed.length > 260) {
            return AdultAppEvaluation(blocked = false, source = source)
        }
        val lower = trimmed.lowercase(Locale.US)
        if (lower.contains("aegis shield")) {
            return AdultAppEvaluation(blocked = false, source = source)
        }

        val strictHit = matchStrictAdultAppNameOrApk(trimmed)
        if (strictHit != null) {
            return AdultAppEvaluation(
                blocked = true,
                source = source,
                matchedRule = strictHit,
                category = "Adult App Store Listing Blocked"
            )
        }

        val engineMatch = ContentFilterEngine.evaluateAppStoreOrApkInstall(
            rawText = trimmed,
            includeVpnBypass = includeVpnBypass
        )
        if (engineMatch.blocked) {
            return AdultAppEvaluation(
                blocked = true,
                source = source,
                matchedRule = engineMatch.matchedRule,
                category = engineMatch.category.ifBlank { "Adult App Listing Blocked" }
            )
        }

        return AdultAppEvaluation(blocked = false, source = source)
    }

    /**
     * Checks whether Aegis Shield genuinely holds Android Device Owner privileges.
     * Standard user-installed apps return `false` honestly.
     */
    fun isDeviceOwner(context: Context): Boolean {
        val dpm = context.getSystemService(Context.DEVICE_POLICY_SERVICE) as? DevicePolicyManager
            ?: return false
        return runCatching { dpm.isDeviceOwnerApp(context.packageName) }.getOrDefault(false)
    }

    /**
     * If (and ONLY if) Aegis Shield is genuinely provisioned as Device Owner, hides the
     * offending installed adult package immediately via `DevicePolicyManager.setApplicationHidden`.
     * Otherwise honestly reports that standard Android mode uses immediate launch blocking.
     */
    fun enforcePostInstallDeviceOwnerHideIfAvailable(
        context: Context,
        targetPackage: String
    ): DeviceOwnerEnforcementResult {
        if (isProtectedLegitimatePackage(targetPackage)) {
            return DeviceOwnerEnforcementResult(
                isDeviceOwner = isDeviceOwner(context),
                hiddenApplied = false,
                detail = "Refused to hide protected normal/system package"
            )
        }
        val dpm = context.getSystemService(Context.DEVICE_POLICY_SERVICE) as? DevicePolicyManager
            ?: return DeviceOwnerEnforcementResult(
                isDeviceOwner = false,
                hiddenApplied = false,
                detail = "DevicePolicyManager unavailable; immediate launch blocking active"
            )
        val deviceOwner = runCatching { dpm.isDeviceOwnerApp(context.packageName) }.getOrDefault(false)
        if (!deviceOwner) {
            return DeviceOwnerEnforcementResult(
                isDeviceOwner = false,
                hiddenApplied = false,
                detail = "Standard Android install (not Device Owner); blocking via immediate launch interception"
            )
        }
        val adminComponent = SystemGuardChecker.getDeviceAdminComponent(context)
        val hidden = runCatching {
            dpm.setApplicationHidden(adminComponent, targetPackage, true)
        }.getOrDefault(false)
        return DeviceOwnerEnforcementResult(
            isDeviceOwner = true,
            hiddenApplied = hidden,
            detail = if (hidden) {
                "Device Owner hid adult package $targetPackage"
            } else {
                "Device Owner active but setApplicationHidden returned false for $targetPackage"
            }
        )
    }

    private fun matchStrictAdultAppNameOrApk(rawText: String): String? {
        val lower = rawText.trim().lowercase(Locale.ROOT)
        if (lower.length < 3) return null
        val variants = ContentFilterEngine.buildBypassNormalizedVariants(lower)
        for (variant in variants) {
            for (sig in ADULT_APK_AND_LISTING_SIGNATURES) {
                if (variant.contains(sig)) return sig
            }
        }
        // Check unambiguous explicit pornography terms & multilingual rules
        val explicitHeader = ContentFilterEngine.evaluateVisibleContentHeader(rawText)
        if (explicitHeader.blocked) return explicitHeader.matchedRule
        return null
    }

    internal fun clearDetectedPackagesForTests() {
        detectedAdultPackagesMap.clear()
        _detectedAdultPackages.value = emptySet()
    }
}
