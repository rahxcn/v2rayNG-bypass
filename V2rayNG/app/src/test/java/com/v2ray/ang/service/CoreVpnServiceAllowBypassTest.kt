package com.v2ray.ang.service

import android.content.Intent
import android.content.pm.PackageManager
import android.net.VpnService
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.doThrow
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

class CoreVpnServiceAllowBypassTest {

    private val selfPkg = "com.v2ray.ang.bypass"
    private val sampleInstalledApps = listOf(
        CoreVpnService.InstalledVpnApp("android", uid = 1000, hasInternetPermission = true, isSystemApp = true),
        CoreVpnService.InstalledVpnApp("com.android.phone", uid = 1001, hasInternetPermission = true, isSystemApp = true),
        CoreVpnService.InstalledVpnApp("com.google.android.networkstack", uid = 1073, hasInternetPermission = true, isSystemApp = true),
        CoreVpnService.InstalledVpnApp("com.android.worksystem", uid = 1001000, hasInternetPermission = true, isSystemApp = true),
        CoreVpnService.InstalledVpnApp("vendor.qti.iwlan", uid = 10105, hasInternetPermission = true, isSystemApp = true),
        CoreVpnService.InstalledVpnApp("com.vendor.iwlan.sibling", uid = 10105, hasInternetPermission = true, isSystemApp = true),
        CoreVpnService.InstalledVpnApp("org.codeaurora.ims", uid = 10172, hasInternetPermission = true, isSystemApp = true),
        CoreVpnService.InstalledVpnApp("com.google.android.ims", uid = 10452, hasInternetPermission = true, isSystemApp = false),
        CoreVpnService.InstalledVpnApp("com.android.chrome", uid = 10188, hasInternetPermission = true, isSystemApp = true),
        CoreVpnService.InstalledVpnApp("com.android.vending", uid = 10133, hasInternetPermission = true, isSystemApp = true),
        CoreVpnService.InstalledVpnApp("com.google.android.gms", uid = 10132, hasInternetPermission = true, isSystemApp = true),
        CoreVpnService.InstalledVpnApp("com.google.android.gsf", uid = 10132, hasInternetPermission = true, isSystemApp = true),
        CoreVpnService.InstalledVpnApp("com.example.overlay", uid = 10014, hasInternetPermission = false, isSystemApp = true),
        CoreVpnService.InstalledVpnApp("com.example.bypassed", uid = 10400, hasInternetPermission = false, isSystemApp = false),
        CoreVpnService.InstalledVpnApp("com.example.bypassed.sibling", uid = 10400, hasInternetPermission = true, isSystemApp = false),
        CoreVpnService.InstalledVpnApp("org.telegram.messenger", uid = 10390, hasInternetPermission = true, isSystemApp = false),
        CoreVpnService.InstalledVpnApp(selfPkg, uid = 10354, hasInternetPermission = true, isSystemApp = false),
        CoreVpnService.InstalledVpnApp("com.example.invalid", uid = -1, hasInternetPermission = true, isSystemApp = false)
    )

    private val sampleUidMap: Map<String, Int> =
        sampleInstalledApps.filter { it.uid >= 0 }.associate { it.packageName to it.uid }

    @Test
    fun applyAllowBypass_whenEnabled_callsBuilderAllowBypass() {
        val builder = mock<VpnService.Builder>()

        val applied = CoreVpnService.applyAllowBypass(builder, allowBypass = true)

        assertTrue(applied)
        verify(builder).allowBypass()
    }

    @Test
    fun applyAllowBypass_whenDisabled_doesNotCallBuilderAllowBypass() {
        val builder = mock<VpnService.Builder>()

        val applied = CoreVpnService.applyAllowBypass(builder, allowBypass = false)

        assertFalse(applied)
        verify(builder, never()).allowBypass()
    }

    @Test
    fun resolvePerAppRules_whenExcludeSystemUidsEnabledInBypassMode_routesDeduplicatedEligibleUserUidApps() {
        val outcome = CoreVpnService.resolvePerAppRules(
            perAppProxyEnabled = true,
            bypassApps = true,
            selectedApps = setOf("com.example.bypassed"),
            selfPackageName = selfPkg,
            excludeSystemUids = true,
            installedAppsProvider = { CoreVpnService.InventoryResult.Success(sampleInstalledApps) },
            packageUidLookup = { sampleUidMap[it] }
        )

        val resolved = outcome as CoreVpnService.PerAppRuleOutcome.Resolved
        assertEquals(CoreVpnService.PerAppRoutingMode.ALLOW, resolved.mode)
        assertTrue(resolved.needsPackageObserver)
        // com.google.android.gms and com.google.android.gsf share uid 10132 -> deduplicated to one entry.
        assertEquals(
            listOf(
                "com.android.chrome",
                "com.android.vending",
                "com.google.android.gms",
                "org.telegram.messenger"
            ),
            resolved.packages
        )
        assertEquals(10132, resolved.packageUids["com.google.android.gms"])
    }

    @Test
    fun resolvePerAppRules_whenExcludeSystemUidsEnabledWithPerAppOff_stillExcludesSystemAndIms() {
        val outcome = CoreVpnService.resolvePerAppRules(
            perAppProxyEnabled = false,
            bypassApps = false,
            selectedApps = setOf("com.android.chrome"),
            selfPackageName = selfPkg,
            excludeSystemUids = true,
            installedAppsProvider = { CoreVpnService.InventoryResult.Success(sampleInstalledApps) },
            packageUidLookup = { sampleUidMap[it] }
        )

        val resolved = outcome as CoreVpnService.PerAppRuleOutcome.Resolved
        assertEquals(CoreVpnService.PerAppRoutingMode.ALLOW, resolved.mode)
        assertEquals(
            listOf(
                "com.android.chrome",
                "com.android.vending",
                "com.google.android.gms",
                "com.example.bypassed.sibling",
                "org.telegram.messenger"
            ),
            resolved.packages
        )
    }

    @Test
    fun resolvePerAppRules_inExplicitAllowlistWithExcludeSystemUids_stripsProtectedAndStaleEntries() {
        val outcome = CoreVpnService.resolvePerAppRules(
            perAppProxyEnabled = true,
            bypassApps = false,
            selectedApps = setOf(
                "com.android.chrome",
                "com.google.android.networkstack",
                "com.google.android.ims",
                "com.vendor.iwlan.sibling",
                "com.example.uninstalled",
                selfPkg
            ),
            selfPackageName = selfPkg,
            excludeSystemUids = true,
            installedAppsProvider = { CoreVpnService.InventoryResult.Success(sampleInstalledApps) },
            packageUidLookup = { sampleUidMap[it] }
        )

        val resolved = outcome as CoreVpnService.PerAppRuleOutcome.Resolved
        assertEquals(CoreVpnService.PerAppRoutingMode.ALLOW, resolved.mode)
        assertTrue(resolved.needsPackageObserver)
        assertEquals(listOf("com.android.chrome"), resolved.packages)
    }

    @Test
    fun resolvePerAppRules_inExplicitAllowlistWithOnlySelfOrStaleOrProtected_failsInsteadOfInvertingToAllApp() {
        val staleOnly = CoreVpnService.resolvePerAppRules(
            perAppProxyEnabled = true,
            bypassApps = false,
            selectedApps = setOf("com.example.uninstalled", selfPkg),
            selfPackageName = selfPkg,
            excludeSystemUids = false,
            installedAppsProvider = { CoreVpnService.InventoryResult.Success(sampleInstalledApps) },
            packageUidLookup = { sampleUidMap[it] }
        )
        assertEquals(
            CoreVpnService.PerAppRuleOutcome.Failed(CoreVpnService.PerAppFailureReason.EMPTY_EFFECTIVE_ALLOWLIST),
            staleOnly
        )

        val protectedOnly = CoreVpnService.resolvePerAppRules(
            perAppProxyEnabled = true,
            bypassApps = false,
            selectedApps = setOf("com.google.android.ims", "com.google.android.networkstack"),
            selfPackageName = selfPkg,
            excludeSystemUids = true,
            installedAppsProvider = { CoreVpnService.InventoryResult.Success(sampleInstalledApps) },
            packageUidLookup = { sampleUidMap[it] }
        )
        assertEquals(
            CoreVpnService.PerAppRuleOutcome.Failed(CoreVpnService.PerAppFailureReason.EMPTY_EFFECTIVE_ALLOWLIST),
            protectedOnly
        )
    }

    @Test
    fun resolvePerAppRules_whenAllEligibleAppsBypassed_failsInsteadOfFallingBackToDisallow() {
        val allBypassed = sampleInstalledApps.map { it.packageName }.toSet()
        val outcome = CoreVpnService.resolvePerAppRules(
            perAppProxyEnabled = true,
            bypassApps = true,
            selectedApps = allBypassed,
            selfPackageName = selfPkg,
            excludeSystemUids = true,
            installedAppsProvider = { CoreVpnService.InventoryResult.Success(sampleInstalledApps) },
            packageUidLookup = { sampleUidMap[it] }
        )

        assertEquals(
            CoreVpnService.PerAppRuleOutcome.Failed(CoreVpnService.PerAppFailureReason.EMPTY_EFFECTIVE_ALLOWLIST),
            outcome
        )
    }

    @Test
    fun resolvePerAppRules_whenInventoryUnavailable_failsInsteadOfFallingBackToDisallow() {
        val outcome = CoreVpnService.resolvePerAppRules(
            perAppProxyEnabled = false,
            bypassApps = false,
            selectedApps = emptySet(),
            selfPackageName = selfPkg,
            excludeSystemUids = true,
            installedAppsProvider = { CoreVpnService.InventoryResult.Failure("binder failed") },
            packageUidLookup = { sampleUidMap[it] }
        )

        assertEquals(
            CoreVpnService.PerAppRuleOutcome.Failed(CoreVpnService.PerAppFailureReason.INVENTORY_UNAVAILABLE),
            outcome
        )
    }

    @Test
    fun resolvePerAppRules_whenExcludeSystemUidsDisabled_preservesUpstreamDisallowBehavior() {
        var queried = false
        val outcome = CoreVpnService.resolvePerAppRules(
            perAppProxyEnabled = true,
            bypassApps = true,
            selectedApps = setOf("com.example.bypassed"),
            selfPackageName = selfPkg,
            excludeSystemUids = false,
            installedAppsProvider = {
                queried = true
                CoreVpnService.InventoryResult.Success(sampleInstalledApps)
            },
            packageUidLookup = { sampleUidMap[it] }
        )

        assertFalse(queried)
        val resolved = outcome as CoreVpnService.PerAppRuleOutcome.Resolved
        assertEquals(CoreVpnService.PerAppRoutingMode.DISALLOW, resolved.mode)
        assertEquals(listOf(selfPkg, "com.example.bypassed"), resolved.packages)
        assertTrue(resolved.needsPackageObserver)
    }

    @Test
    fun perAppSignature_detectsUidReassignmentForSamePackageName() {
        val before = CoreVpnService.PerAppRuleOutcome.Resolved(
            mode = CoreVpnService.PerAppRoutingMode.ALLOW,
            packages = listOf("org.telegram.messenger"),
            packageUids = mapOf("org.telegram.messenger" to 10390),
            needsPackageObserver = true
        ).toSignature(allowBypass = true)

        val afterReinstall = CoreVpnService.PerAppRuleOutcome.Resolved(
            mode = CoreVpnService.PerAppRoutingMode.ALLOW,
            packages = listOf("org.telegram.messenger"),
            packageUids = mapOf("org.telegram.messenger" to 10391),
            needsPackageObserver = true
        ).toSignature(allowBypass = true)

        assertNotEquals(before, afterReinstall)
    }

    @Test
    fun shouldReactToPackageBroadcast_skipsIntermediateReplacingEvents() {
        assertTrue(CoreVpnService.shouldReactToPackageBroadcast(Intent.ACTION_PACKAGE_ADDED, replacing = false))
        assertFalse(CoreVpnService.shouldReactToPackageBroadcast(Intent.ACTION_PACKAGE_ADDED, replacing = true))
        assertTrue(CoreVpnService.shouldReactToPackageBroadcast(Intent.ACTION_PACKAGE_REMOVED, replacing = false))
        assertFalse(CoreVpnService.shouldReactToPackageBroadcast(Intent.ACTION_PACKAGE_REMOVED, replacing = true))
        assertTrue(CoreVpnService.shouldReactToPackageBroadcast(Intent.ACTION_PACKAGE_REPLACED, replacing = true))
        assertTrue(CoreVpnService.shouldReactToPackageBroadcast(Intent.ACTION_PACKAGE_REPLACED, replacing = false))
        assertFalse(CoreVpnService.shouldReactToPackageBroadcast(Intent.ACTION_SCREEN_ON, replacing = false))
    }

    @Test
    fun applyPerAppRules_whenAllAllowedPackagesMissing_returnsZeroWithoutMixingDisallowCalls() {
        val builder = mock<VpnService.Builder>()
        whenever(builder.addAllowedApplication(any())).doThrow(PackageManager.NameNotFoundException("missing"))

        val rules = CoreVpnService.PerAppRuleOutcome.Resolved(
            mode = CoreVpnService.PerAppRoutingMode.ALLOW,
            packages = listOf("com.example.uninstalled"),
            packageUids = mapOf("com.example.uninstalled" to 10999),
            needsPackageObserver = true
        )

        val applied = CoreVpnService.applyPerAppRules(builder, rules) { _, _ -> }

        assertEquals(CoreVpnService.PerAppRoutingMode.ALLOW, applied.mode)
        assertEquals(0, applied.appliedCount)
        verify(builder, never()).addDisallowedApplication(any())
    }

    @Test
    fun shouldRollbackRejectedPolicy_preservesNewerConcurrentEdits() {
        assertTrue(CoreVpnService.shouldRollbackRejectedPolicy(attemptedRevision = 5L, currentRevision = 5L))
        assertFalse(CoreVpnService.shouldRollbackRejectedPolicy(attemptedRevision = 5L, currentRevision = 6L))
    }

    @Test
    fun requiresFreshNetworkAgent_triggersOnlyWhenSamePackageNamesGetNewUids() {
        val initial = CoreVpnService.PerAppSignature(
            mode = CoreVpnService.PerAppRoutingMode.ALLOW,
            packageUids = mapOf("org.telegram.messenger" to 10390),
            allowBypass = true
        )
        val sameUids = initial.copy()
        val reassignedUid = initial.copy(packageUids = mapOf("org.telegram.messenger" to 10391))
        val differentPackages = initial.copy(
            packageUids = mapOf("org.telegram.messenger" to 10390, "com.android.chrome" to 10188)
        )

        assertFalse(CoreVpnService.requiresFreshNetworkAgent(null, initial))
        assertFalse(CoreVpnService.requiresFreshNetworkAgent(initial, sameUids))
        assertTrue(CoreVpnService.requiresFreshNetworkAgent(initial, reassignedUid))
        assertFalse(CoreVpnService.requiresFreshNetworkAgent(initial, differentPackages))
    }

    @Test
    fun applyPerAppRules_whenSomeAllowedPackagesSucceed_appliesValidOnesOnly() {
        val builder = mock<VpnService.Builder>()
        whenever(builder.addAllowedApplication("com.example.missing"))
            .doThrow(PackageManager.NameNotFoundException("missing"))

        val rules = CoreVpnService.PerAppRuleOutcome.Resolved(
            mode = CoreVpnService.PerAppRoutingMode.ALLOW,
            packages = listOf("com.example.missing", "com.android.chrome"),
            packageUids = mapOf("com.example.missing" to 10999, "com.android.chrome" to 10188),
            needsPackageObserver = true
        )

        val applied = CoreVpnService.applyPerAppRules(builder, rules) { _, _ -> }

        assertEquals(CoreVpnService.PerAppRoutingMode.ALLOW, applied.mode)
        assertEquals(1, applied.appliedCount)
        verify(builder).addAllowedApplication("com.android.chrome")
        verify(builder, never()).addDisallowedApplication(any())
    }

    @Test
    fun applyPerAppRules_whenDuplicateFirstPackageRequested_changesPackageListWithoutAddingOtherUids() {
        val builder = mock<VpnService.Builder>()
        val rules = CoreVpnService.PerAppRuleOutcome.Resolved(
            mode = CoreVpnService.PerAppRoutingMode.ALLOW,
            packages = listOf("org.telegram.messenger"),
            packageUids = mapOf("org.telegram.messenger" to 10391),
            needsPackageObserver = true
        )

        val applied = CoreVpnService.applyPerAppRules(
            builder = builder,
            rules = rules,
            duplicateFirstPackage = true
        ) { _, _ -> }

        assertEquals(CoreVpnService.PerAppRoutingMode.ALLOW, applied.mode)
        assertEquals(1, applied.appliedCount)
        verify(builder, times(2)).addAllowedApplication("org.telegram.messenger")
        verify(builder, never()).addDisallowedApplication(any())
    }
}
