package com.v2ray.ang.ui.mobile

import com.v2ray.ang.dto.AppInfo

/**
 * Pure selection operations shared by application-list screens.
 *
 * Keeping the calculations separate lets bulk actions build one result before it is published.
 */
internal object AppSelection {

    // Mirror Android UserHandle.PER_USER_RANGE and Process.FIRST_APPLICATION_UID as pure Kotlin
    // constants so JVM unit tests run without Android framework stubs or Robolectric.
    internal const val PER_USER_RANGE = 100_000
    internal const val FIRST_APPLICATION_UID = 10_000

    internal val DEFAULT_PROTECTED_IMS_PACKAGES: Set<String> = setOf(
        "org.codeaurora.ims",
        "com.qualcomm.qti.telephonyservice",
        "com.qualcomm.qcrilmsgtunnel",
        "com.qualcomm.qti.cne",
        "vendor.qti.iwlan",
        "com.qualcomm.qti.iwlan",
        "com.google.android.ims",
        "com.android.imsserviceentitlement",
        "com.qti.phone"
    )

    internal enum class ProtectionOutcome {
        UPDATED,
        UNCHANGED,
        BLOCKED_EMPTY_ALLOWLIST
    }

    internal data class ProtectionResult(
        val selection: Set<String>,
        val outcome: ProtectionOutcome,
        val affectedCount: Int
    )

    fun filterApps(
        apps: List<AppInfo>,
        query: String,
        showSystemApps: Boolean
    ): List<AppInfo> {
        return apps.filter { app ->
            (showSystemApps || !app.isSystemApp) && (
                query.isEmpty() ||
                    app.appName.contains(query, ignoreCase = true) ||
                    app.packageName.contains(query, ignoreCase = true)
                )
        }
    }

    /**
     * Finds all installed packages that belong to low per-user system app IDs (< 10000)
     * or share a valid UID with known IMS/IWLAN/CNE telephony packages.
     */
    fun findProtectedSystemAndImsPackages(
        apps: List<AppInfo>,
        protectedImsPackages: Set<String> = DEFAULT_PROTECTED_IMS_PACKAGES
    ): Set<String> {
        val protectedUids = buildSet {
            apps.forEach { app ->
                val isLowSystemAppId = app.uid >= 0 && (app.uid % PER_USER_RANGE) < FIRST_APPLICATION_UID
                if (app.uid >= 0 && (isLowSystemAppId || app.packageName in protectedImsPackages)) {
                    add(app.uid)
                }
            }
        }
        return buildSet {
            apps.forEach { app ->
                if ((app.uid >= 0 && app.uid in protectedUids) || app.packageName in protectedImsPackages) {
                    add(app.packageName)
                }
            }
        }
    }

    fun applySystemAndImsProtection(
        currentSelection: Set<String>,
        installedApps: List<AppInfo>,
        selfPackageName: String,
        bypassApps: Boolean,
        protectedImsPackages: Set<String> = DEFAULT_PROTECTED_IMS_PACKAGES
    ): ProtectionResult {
        val protectedPackages = findProtectedSystemAndImsPackages(installedApps, protectedImsPackages)
        if (bypassApps) {
            val candidate = currentSelection + protectedPackages
            val addedCount = (candidate - currentSelection).size
            val outcome = if (addedCount > 0) ProtectionOutcome.UPDATED else ProtectionOutcome.UNCHANGED
            return ProtectionResult(candidate, outcome, addedCount)
        }

        val candidate = currentSelection - protectedPackages
        val installedNonSelf = buildSet(installedApps.size) {
            installedApps.forEach { app ->
                if (app.packageName != selfPackageName) {
                    add(app.packageName)
                }
            }
        }
        // CoreVpnService falls back to tunneling all apps when the allowlist is effectively empty.
        if (candidate.none { it in installedNonSelf }) {
            return ProtectionResult(currentSelection, ProtectionOutcome.BLOCKED_EMPTY_ALLOWLIST, 0)
        }
        val removedCount = (currentSelection - candidate).size
        val outcome = if (removedCount > 0) ProtectionOutcome.UPDATED else ProtectionOutcome.UNCHANGED
        return ProtectionResult(candidate, outcome, removedCount)
    }

    fun invert(currentSelection: Set<String>, packageNames: Collection<String>): Set<String> {
        return currentSelection.toMutableSet().apply {
            packageNames.forEach { packageName ->
                if (!add(packageName)) {
                    remove(packageName)
                }
            }
        }
    }

    /**
     * Builds the selected package set while preserving the legacy list matching behavior.
     *
     * The full list text is searched for each installed package name. This is intentionally not
     * exact line matching; changing that behavior should be handled separately.
     */
    fun fromProxyList(
        packageNames: Collection<String>,
        proxyAppList: String,
        bypassApps: Boolean,
        forceGoogleApps: Boolean
    ): Set<String> {
        return buildSet(packageNames.size) {
            packageNames.forEach { packageName ->
                val shouldProxy = shouldProxy(packageName, proxyAppList, forceGoogleApps)
                val shouldSelect = if (bypassApps) !shouldProxy else shouldProxy
                if (shouldSelect) {
                    add(packageName)
                }
            }
        }
    }

    private fun shouldProxy(packageName: String, proxyAppList: String, forceGoogleApps: Boolean): Boolean {
        if (forceGoogleApps) {
            if (packageName == "com.google.android.webview") return false
            if (packageName.startsWith("com.google")) return true
        }
        return proxyAppList.contains(packageName)
    }
}
