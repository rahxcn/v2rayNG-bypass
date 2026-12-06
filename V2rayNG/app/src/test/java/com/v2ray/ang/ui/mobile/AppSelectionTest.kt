package com.v2ray.ang.ui.mobile

import com.v2ray.ang.dto.AppInfo
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class AppSelectionTest {

    private val userChrome = AppInfo("Chrome", "com.android.chrome", isSystemApp = false, isSelected = 0, uid = 10188)
    private val userTelegram = AppInfo("Telegram", "org.telegram.messenger", isSystemApp = false, isSelected = 0, uid = 10390)
    private val selfApp = AppInfo("v2rayNG", "com.v2ray.ang.bypass", isSystemApp = false, isSelected = 0, uid = 10650)
    private val sysAndroid = AppInfo("Android System", "android", isSystemApp = true, isSelected = 0, uid = 1000)
    private val sysOplus = AppInfo("Oplus", "com.oplus.subsys", isSystemApp = true, isSelected = 0, uid = 1000)
    private val sysSecondaryProfile = AppInfo("Work System", "com.android.worksystem", isSystemApp = true, isSelected = 0, uid = 1001000)
    private val sysPhone = AppInfo("Phone", "com.android.phone", isSystemApp = true, isSelected = 0, uid = 1001)
    private val sysNetStack = AppInfo("NetworkStack", "com.google.android.networkstack", isSystemApp = true, isSelected = 0, uid = 1073)
    private val imsCodeaurora = AppInfo("IMS", "org.codeaurora.ims", isSystemApp = true, isSelected = 0, uid = 10172)
    private val imsSibling = AppInfo("QtiSibling", "com.vendor.qti.sibling", isSystemApp = true, isSelected = 0, uid = 10172)
    private val iwlanVendor = AppInfo("IWLAN", "vendor.qti.iwlan", isSystemApp = true, isSelected = 0, uid = 10105)
    private val cneSibling = AppInfo("CNE", "com.qualcomm.qti.cne", isSystemApp = true, isSelected = 0, uid = 10105)
    private val unknownIms = AppInfo("UnknownIms", "com.google.android.ims", isSystemApp = true, isSelected = 0, uid = -1)
    private val unknownUser = AppInfo("UnknownUser", "com.example.unknown", isSystemApp = false, isSelected = 0, uid = -1)

    @Test
    fun filterApps_hidesSystemAppsByDefaultAndAppliesSearch() {
        val all = listOf(userChrome, userTelegram, sysAndroid, imsCodeaurora)

        assertEquals(listOf(userChrome, userTelegram), AppSelection.filterApps(all, "", showSystemApps = false))
        assertEquals(listOf(userChrome), AppSelection.filterApps(all, "chr", showSystemApps = false))
        assertEquals(all, AppSelection.filterApps(all, "", showSystemApps = true))
        assertEquals(listOf(imsCodeaurora), AppSelection.filterApps(all, "codeaurora", showSystemApps = true))
    }

    @Test
    fun findProtectedSystemAndImsPackages_expandsSharedUidsAndSecondaryUserLowAppIds() {
        val all = listOf(
            userChrome,
            sysAndroid,
            sysOplus,
            sysSecondaryProfile,
            sysPhone,
            sysNetStack,
            imsCodeaurora,
            imsSibling,
            iwlanVendor,
            cneSibling,
            unknownIms,
            unknownUser
        )

        val protectedPkgs = AppSelection.findProtectedSystemAndImsPackages(all)

        assertEquals(
            setOf(
                "android",
                "com.oplus.subsys",
                "com.android.worksystem",
                "com.android.phone",
                "com.google.android.networkstack",
                "org.codeaurora.ims",
                "com.vendor.qti.sibling",
                "vendor.qti.iwlan",
                "com.qualcomm.qti.cne",
                "com.google.android.ims"
            ),
            protectedPkgs
        )
    }

    @Test
    fun applySystemAndImsProtection_inBypassMode_addsProtectedAndDetectsUnchanged() {
        val all = listOf(userChrome, sysAndroid, imsCodeaurora, imsSibling)

        val first = AppSelection.applySystemAndImsProtection(
            currentSelection = setOf(userChrome.packageName),
            installedApps = all,
            selfPackageName = selfApp.packageName,
            bypassApps = true
        )
        assertEquals(AppSelection.ProtectionOutcome.UPDATED, first.outcome)
        assertEquals(3, first.affectedCount)
        assertEquals(
            setOf(userChrome.packageName, sysAndroid.packageName, imsCodeaurora.packageName, imsSibling.packageName),
            first.selection
        )

        val second = AppSelection.applySystemAndImsProtection(
            currentSelection = first.selection,
            installedApps = all,
            selfPackageName = selfApp.packageName,
            bypassApps = true
        )
        assertEquals(AppSelection.ProtectionOutcome.UNCHANGED, second.outcome)
        assertEquals(0, second.affectedCount)
    }

    @Test
    fun applySystemAndImsProtection_inAllowlistMode_blocksWhenNoEligibleNonSelfRemains() {
        val all = listOf(userChrome, selfApp, sysAndroid, imsCodeaurora)

        val protectedOnly = AppSelection.applySystemAndImsProtection(
            currentSelection = setOf(sysAndroid.packageName, imsCodeaurora.packageName),
            installedApps = all,
            selfPackageName = selfApp.packageName,
            bypassApps = false
        )
        assertEquals(AppSelection.ProtectionOutcome.BLOCKED_EMPTY_ALLOWLIST, protectedOnly.outcome)
        assertEquals(setOf(sysAndroid.packageName, imsCodeaurora.packageName), protectedOnly.selection)

        val selfAndStaleOnly = AppSelection.applySystemAndImsProtection(
            currentSelection = setOf(selfApp.packageName, "com.uninstalled.stale", sysAndroid.packageName),
            installedApps = all,
            selfPackageName = selfApp.packageName,
            bypassApps = false
        )
        assertEquals(AppSelection.ProtectionOutcome.BLOCKED_EMPTY_ALLOWLIST, selfAndStaleOnly.outcome)

        val emptyInitial = AppSelection.applySystemAndImsProtection(
            currentSelection = emptySet(),
            installedApps = all,
            selfPackageName = selfApp.packageName,
            bypassApps = false
        )
        assertEquals(AppSelection.ProtectionOutcome.BLOCKED_EMPTY_ALLOWLIST, emptyInitial.outcome)
    }

    @Test
    fun applySystemAndImsProtection_inAllowlistMode_removesProtectedWhenUserAppRemains() {
        val all = listOf(userChrome, sysAndroid, imsCodeaurora, imsSibling)

        val result = AppSelection.applySystemAndImsProtection(
            currentSelection = setOf(userChrome.packageName, sysAndroid.packageName, imsSibling.packageName),
            installedApps = all,
            selfPackageName = selfApp.packageName,
            bypassApps = false
        )
        assertEquals(AppSelection.ProtectionOutcome.UPDATED, result.outcome)
        assertEquals(2, result.affectedCount)
        assertEquals(setOf(userChrome.packageName), result.selection)
    }

    @Test
    fun legacyInvertAndFromProxyList_remainUnchanged() {
        val inverted = AppSelection.invert(setOf("a", "b"), listOf("b", "c"))
        assertEquals(setOf("a", "c"), inverted)

        val selected = AppSelection.fromProxyList(
            packageNames = listOf("com.android.chrome", "org.telegram.messenger"),
            proxyAppList = "com.android.chrome\n",
            bypassApps = false,
            forceGoogleApps = false
        )
        assertEquals(setOf("com.android.chrome"), selected)
    }
}
