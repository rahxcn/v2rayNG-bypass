package com.v2ray.ang.service

import android.Manifest
import android.annotation.SuppressLint
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.net.Network
import android.net.ProxyInfo
import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.StrictMode
import android.os.SystemClock
import androidx.core.content.ContextCompat
import com.v2ray.ang.AppConfig
import com.v2ray.ang.AppConfig.LOOPBACK
import com.v2ray.ang.BuildConfig
import com.v2ray.ang.R
import com.v2ray.ang.contracts.ServiceControl
import com.v2ray.ang.contracts.Tun2SocksControl
import com.v2ray.ang.core.CoreServiceManager
import com.v2ray.ang.handler.AppLocaleManager
import com.v2ray.ang.handler.MmkvManager
import com.v2ray.ang.handler.NotificationManager
import com.v2ray.ang.handler.SettingsManager
import com.v2ray.ang.helper.MessageHelper
import com.v2ray.ang.root.RootLanSharing
import com.v2ray.ang.ui.mobile.AppSelection
import com.v2ray.ang.util.LogUtil
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.lang.ref.SoftReference
import java.util.concurrent.atomic.AtomicBoolean

@SuppressLint("VpnServicePolicy")
class CoreVpnService : VpnService(), ServiceControl {
    private val vpnLock = Any()
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile
    private var mInterface: ParcelFileDescriptor? = null

    @Volatile
    private var isRunning = false

    @Volatile
    private var lastUnderlyingNetworks: Array<Network>? = null

    @Volatile
    private var pendingPackageEventDuringReconfigure = false

    private var tun2SocksService: Tun2SocksControl? = null
    private var activeUseHevTun: Boolean = false
    private var activeHevConfig: String? = null
    private var activeNetworkSnapshot: VpnNetworkSnapshot? = null
    private var lastAppliedPolicy: VpnPolicySnapshot? = null
    private var lastAppliedSignature: PerAppSignature? = null
    private var duplicateFirstAllowedForAgentRefresh = false
    private var packageObserverRegistered = false
    private var packageRefreshJob: Job? = null
    private var scheduledRefreshDeadlineMs: Long = 0L
    private var reconfigureJob: Job? = null
    private val isStartingLock = AtomicBoolean(false)

    private val packageReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val action = intent?.action ?: return
            val replacing = intent.getBooleanExtra(Intent.EXTRA_REPLACING, false)
            if (!shouldReactToPackageBroadcast(action, replacing)) return
            pendingPackageEventDuringReconfigure = true
            schedulePackageRefresh(immediate = action == Intent.ACTION_PACKAGE_ADDED)
        }
    }

    override fun onCreate() {
        super.onCreate()
        LogUtil.i(AppConfig.TAG, "StartCore-VPN: Service created")
        val policy = StrictMode.ThreadPolicy.Builder().permitAll().build()
        StrictMode.setThreadPolicy(policy)
        CoreServiceManager.serviceControl = SoftReference(this)
    }

    override fun onRevoke() {
        LogUtil.w(AppConfig.TAG, "StartCore-VPN: Permission revoked")
        stopAllService()
    }

    override fun onDestroy() {
        super.onDestroy()
        LogUtil.i(AppConfig.TAG, "StartCore-VPN: Service destroyed")

        synchronized(vpnLock) {
            cancelChildJobsLocked()
            unregisterPackageObserverLocked()
            lastUnderlyingNetworks = null
            lastAppliedPolicy = null
            lastAppliedSignature = null
            duplicateFirstAllowedForAgentRefresh = false
            activeNetworkSnapshot = null
            activeHevConfig = null
            activeUseHevTun = false

            // Ensure VPN interface is properly closed when the service is destroyed without
            // going through stopAllService() (e.g. when killed unexpectedly). isRunning is
            // set to false at the start of stopAllService(), so this guard prevents a double-close.
            if (isRunning) {
                isRunning = false
                closeInterfaceQuietly(mInterface, "in onDestroy")
                mInterface = null
            }
        }

        serviceScope.cancel()
        unlockStart()
        NotificationManager.cancelNotification()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        NotificationManager.ensureForeground()
        // Always-on VPN restarts from OS deliver intent.action == SERVICE_INTERFACE or null intent.
        // Reset any stuck start lock left by a killed process to allow setupVpnService() to run.
        val isSystemVpnStart = intent == null || intent.action == SERVICE_INTERFACE
        if (isSystemVpnStart) {
            unlockStart()
        }
        if (!tryLockStart()) {
            LogUtil.w(AppConfig.TAG, "StartCore-VPN: Start already in progress")
            return START_NOT_STICKY
        }
        LogUtil.i(AppConfig.TAG, "StartCore-VPN: Service command received, systemVpnStart=$isSystemVpnStart")
        return when (setupVpnService()) {
            StartOutcome.ALREADY_RUNNING -> {
                LogUtil.i(AppConfig.TAG, "StartCore-VPN: Already running, ignoring duplicate start command")
                unlockStart()
                START_STICKY
            }
            StartOutcome.FAILED -> {
                unlockStart()
                NotificationManager.cancelNotification()
                // Stop service if setup fails to avoid infinite restart loops (START_STICKY)
                stopSelf()
                START_NOT_STICKY
            }
            StartOutcome.STARTED -> {
                startService()
                START_STICKY
            }
        }
    }

    override fun getService(): Service = this

    override fun startService() {
        val activeInterface = mInterface
        if (activeInterface == null) {
            LogUtil.e(AppConfig.TAG, "StartCore-VPN: Interface not initialized")
            return
        }
        if (!CoreServiceManager.startCoreLoop(activeInterface)) {
            LogUtil.e(AppConfig.TAG, "StartCore-VPN: Failed to start core loop")
            stopAllService()
            return
        }

        // Start LAN sharing if enabled in settings
        RootLanSharing.startClientSharing(this)

        // Close the startup race window: if policy settings changed before CoreServiceManager
        // registered its broadcast receiver, immediately reconcile onto the latest policy.
        val applied = synchronized(vpnLock) { lastAppliedPolicy }
        val current = readPolicySnapshot()
        if (applied != null && current != applied) {
            LogUtil.i(AppConfig.TAG, "StartCore-VPN: Policy changed during startup, scheduling reconcile")
            scheduleReconfigureVpn()
        }
    }

    override fun stopService() {
        stopAllService(true)
    }

    override fun vpnProtect(socket: Int): Boolean = protect(socket)

    override fun setUnderlyingNetworks(networks: Array<Network>?): Boolean {
        lastUnderlyingNetworks = networks?.copyOf()
        return super<VpnService>.setUnderlyingNetworks(networks)
    }

    override fun scheduleReconfigureVpn(): Boolean {
        synchronized(vpnLock) {
            if (!isRunning || mInterface == null) return false
            reconfigureJob?.cancel()
            reconfigureJob = serviceScope.launch {
                reconfigureVpnInternal(fromPackageChange = false)
            }
            return true
        }
    }

    override fun attachBaseContext(newBase: Context?) {
        val context = newBase?.let(AppLocaleManager::localizedContext)
        super.attachBaseContext(context)
    }

    private fun schedulePackageRefresh(immediate: Boolean = false) {
        synchronized(vpnLock) {
            if (!isRunning || mInterface == null) return
            val nowMs = SystemClock.elapsedRealtime()
            val desiredDelayMs = if (immediate) PACKAGE_ADD_COALESCE_MS else PACKAGE_CHANGE_COALESCE_MS
            val desiredDeadlineMs = nowMs + desiredDelayMs
            // Preserve the earliest queued deadline so bursts never postpone an impending refresh,
            // while allowing a new addition to pull an existing slower refresh forward.
            if (packageRefreshJob?.isActive == true && scheduledRefreshDeadlineMs <= desiredDeadlineMs) {
                return
            }
            packageRefreshJob?.cancel()
            scheduledRefreshDeadlineMs = desiredDeadlineMs
            packageRefreshJob = serviceScope.launch {
                val waitMs = (desiredDeadlineMs - SystemClock.elapsedRealtime()).coerceAtLeast(0L)
                if (waitMs > 0L) delay(waitMs)
                synchronized(vpnLock) {
                    if (packageRefreshJob === coroutineContext[Job]) {
                        packageRefreshJob = null
                        scheduledRefreshDeadlineMs = 0L
                    }
                }
                reconfigureVpnInternal(fromPackageChange = true)
            }
        }
    }

    /**
     * Sets up the VPN service on initial start.
     */
    private fun setupVpnService(): StartOutcome {
        val prepare = prepare(this)
        if (prepare != null) {
            LogUtil.e(AppConfig.TAG, "StartCore-VPN: Permission not granted")
            return StartOutcome.FAILED
        }

        synchronized(vpnLock) {
            if (isRunning && CoreServiceManager.isRunning()) {
                return StartOutcome.ALREADY_RUNNING
            }

            val policy = readPolicySnapshot()
            // Register package observer before initial inventory so installs racing startup are captured.
            pendingPackageEventDuringReconfigure = false
            val observePackages = shouldObservePackagesForPolicy(policy)
            syncPackageObserverLocked(observePackages)

            val outcome = resolveRulesForPolicy(policy)
            if (outcome is PerAppRuleOutcome.Failed) {
                unregisterPackageObserverLocked()
                val message = failureMessageFor(outcome.reason)
                LogUtil.e(AppConfig.TAG, "StartCore-VPN: Per-app rule resolution failed (${outcome.reason})")
                MessageHelper.sendMsg2UI(this, AppConfig.MSG_STATE_START_FAILURE, message)
                return StartOutcome.FAILED
            }
            val rules = outcome as PerAppRuleOutcome.Resolved

            val networkSnapshot = captureNetworkSnapshot()
            val builder = Builder()
            configureNetworkSettings(builder, networkSnapshot)
            lastUnderlyingNetworks?.let { builder.setUnderlyingNetworks(it) }

            val applied = applyPerAppRules(builder, rules)
            if (rules.mode == PerAppRoutingMode.ALLOW && applied.appliedCount == 0) {
                unregisterPackageObserverLocked()
                val message = failureMessageFor(PerAppFailureReason.EMPTY_EFFECTIVE_ALLOWLIST)
                LogUtil.e(AppConfig.TAG, "StartCore-VPN: Zero allowed apps applied on startup")
                MessageHelper.sendMsg2UI(this, AppConfig.MSG_STATE_START_FAILURE, message)
                return StartOutcome.FAILED
            }

            configurePlatformFeatures(builder, policy.allowBypass, networkSnapshot)

            val oldInterface = mInterface
            val newInterface = try {
                builder.establish()
            } catch (e: Exception) {
                LogUtil.e(AppConfig.TAG, "Failed to establish VPN interface", e)
                null
            }
            if (newInterface == null) {
                unregisterPackageObserverLocked()
                LogUtil.e(AppConfig.TAG, "StartCore-VPN: builder.establish() returned null")
                return StartOutcome.FAILED
            }

            mInterface = newInterface
            closeInterfaceQuietly(oldInterface, "replacing previous startup interface")

            activeUseHevTun = SettingsManager.isUsingHevTun()
            if (activeUseHevTun) {
                val tproxy = TProxyService(
                    context = applicationContext,
                    vpnInterface = newInterface,
                    isRunningProvider = { isRunning },
                    restartCallback = { startHevTunLocked(newInterface, activeHevConfig) }
                )
                activeHevConfig = tproxy.snapshotConfig()
                tun2SocksService = tproxy
                if (!tproxy.startTun2Socks()) {
                    LogUtil.e(AppConfig.TAG, "StartCore-VPN: Failed to start tun2socks on startup")
                    tun2SocksService = null
                    activeHevConfig = null
                    closeInterfaceQuietly(newInterface, "after tun2socks start failure")
                    mInterface = null
                    unregisterPackageObserverLocked()
                    return StartOutcome.FAILED
                }
            } else {
                activeHevConfig = null
                tun2SocksService = null
            }

            isRunning = true
            activeNetworkSnapshot = networkSnapshot
            lastAppliedPolicy = policy
            lastAppliedSignature = rules.toSignature(policy.allowBypass)
            duplicateFirstAllowedForAgentRefresh = false
            syncPackageObserverLocked(rules.needsPackageObserver)

            logLockdownStateAfterEstablish(policy)
            LogUtil.i(
                AppConfig.TAG,
                "StartCore-VPN: Established mode=${applied.mode} count=${applied.appliedCount} " +
                    "allowBypass=${policy.allowBypass} excludeSystemUids=${policy.excludeSystemUids} " +
                    "hevTun=$activeUseHevTun"
            )
            if (pendingPackageEventDuringReconfigure && rules.needsPackageObserver) {
                pendingPackageEventDuringReconfigure = false
                schedulePackageRefresh()
            }
            return StartOutcome.STARTED
        }
    }

    /**
     * Atomically replaces the active VPN interface without tearing down the old tunnel first.
     */
    private fun reconfigureVpnInternal(fromPackageChange: Boolean) {
        try {
            synchronized(vpnLock) {
                if (!isRunning) return
                val oldInterface = mInterface ?: return
                val previousPolicy = lastAppliedPolicy
                val attemptedRevision = MmkvManager.decodeSettingsLong(AppConfig.PREF_VPN_POLICY_REVISION, 0L)
                val policy = readPolicySnapshot()

                if (prepare(this) != null) {
                    LogUtil.w(AppConfig.TAG, "StartCore-VPN: VPN permission revoked before reconfigure")
                    return
                }

                // Register observer before scanning installed packages so an install racing this
                // transition sets pendingPackageEventDuringReconfigure and triggers a follow-up sync.
                pendingPackageEventDuringReconfigure = false
                syncPackageObserverLocked(shouldObservePackagesForPolicy(policy))

                val outcome = resolveRulesForPolicy(policy)
                if (outcome is PerAppRuleOutcome.Failed) {
                    val message = failureMessageFor(outcome.reason)
                    LogUtil.w(
                        AppConfig.TAG,
                        "StartCore-VPN: Keeping active tunnel after reconfigure failure (${outcome.reason})"
                    )
                    syncPackageObserverLocked(previousPolicy?.let(::shouldObservePackagesForPolicy) == true)
                    if (!fromPackageChange && previousPolicy != null) {
                        revertRejectedLivePolicy(previousPolicy, policy, attemptedRevision)
                    }
                    MessageHelper.sendMsg2UI(this, AppConfig.MSG_STATE_RECONFIGURE_FAILURE, message)
                    return
                }
                val rules = outcome as PerAppRuleOutcome.Resolved
                val nextSignature = rules.toSignature(policy.allowBypass)
                if (nextSignature == lastAppliedSignature) {
                    lastAppliedPolicy = policy
                    syncPackageObserverLocked(rules.needsPackageObserver)
                    return
                }

                val networkSnapshot = activeNetworkSnapshot ?: captureNetworkSnapshot()
                val builder = Builder()
                configureNetworkSettings(builder, networkSnapshot)
                lastUnderlyingNetworks?.let { builder.setUnderlyingNetworks(it) }

                // On Android 15+, Vpn.java reuses the existing NetworkAgent's cached UID ranges
                // when allowedApplications equals the previous list even if a package was
                // reinstalled under a new UID. Toggling a harmless duplicate of the first allowed
                // package alters VpnConfig.allowedApplications List equality while preserving
                // identical UID membership, forcing Android to re-resolve UIDs atomically inside
                // establish() without closing oldInterface first.
                val needsFreshAgent = requiresFreshNetworkAgent(lastAppliedSignature, nextSignature)
                val nextDuplicateFirst = if (needsFreshAgent) {
                    !duplicateFirstAllowedForAgentRefresh
                } else {
                    false
                }

                val applied = applyPerAppRules(
                    builder = builder,
                    rules = rules,
                    duplicateFirstPackage = nextDuplicateFirst
                )
                if (rules.mode == PerAppRoutingMode.ALLOW && applied.appliedCount == 0) {
                    val message = failureMessageFor(PerAppFailureReason.EMPTY_EFFECTIVE_ALLOWLIST)
                    LogUtil.w(AppConfig.TAG, "StartCore-VPN: Zero allowed apps applied during reconfigure")
                    syncPackageObserverLocked(previousPolicy?.let(::shouldObservePackagesForPolicy) == true)
                    if (!fromPackageChange && previousPolicy != null) {
                        revertRejectedLivePolicy(previousPolicy, policy, attemptedRevision)
                    }
                    MessageHelper.sendMsg2UI(this, AppConfig.MSG_STATE_RECONFIGURE_FAILURE, message)
                    return
                }

                configurePlatformFeatures(builder, policy.allowBypass, networkSnapshot)

                // Establish replacement interface before retiring the active one (zero unprotected gap).
                val newInterface = try {
                    builder.establish()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    LogUtil.e(AppConfig.TAG, "StartCore-VPN: Failed to establish replacement VPN interface", e)
                    syncPackageObserverLocked(previousPolicy?.let(::shouldObservePackagesForPolicy) == true)
                    if (!fromPackageChange && previousPolicy != null) {
                        revertRejectedLivePolicy(previousPolicy, policy, attemptedRevision)
                    }
                    MessageHelper.sendMsg2UI(
                        this,
                        AppConfig.MSG_STATE_RECONFIGURE_FAILURE,
                        e.message ?: getString(R.string.toast_services_failure)
                    )
                    return
                }
                if (newInterface == null) {
                    LogUtil.w(AppConfig.TAG, "StartCore-VPN: Replacement establish() returned null")
                    syncPackageObserverLocked(previousPolicy?.let(::shouldObservePackagesForPolicy) == true)
                    if (!fromPackageChange && previousPolicy != null) {
                        revertRejectedLivePolicy(previousPolicy, policy, attemptedRevision)
                    }
                    MessageHelper.sendMsg2UI(
                        this,
                        AppConfig.MSG_STATE_RECONFIGURE_FAILURE,
                        getString(R.string.toast_services_failure)
                    )
                    return
                }

                // Android has committed traffic to newInterface; rebind the active backend and close oldInterface.
                if (activeUseHevTun) {
                    tun2SocksService?.stopTun2Socks()
                    mInterface = newInterface
                    val started = startHevTunLocked(newInterface, activeHevConfig)
                    closeInterfaceQuietly(oldInterface, "after HEV replacement")
                    if (!started) {
                        LogUtil.e(AppConfig.TAG, "StartCore-VPN: Replacement HEV start failed; failing closed")
                        MessageHelper.sendMsg2UI(
                            this,
                            AppConfig.MSG_STATE_START_FAILURE,
                            getString(R.string.toast_services_failure)
                        )
                        stopAllServiceLocked(isForced = true)
                        return
                    }
                    CoreServiceManager.updateVpnInterface(newInterface)
                } else {
                    mInterface = newInterface
                    val reloaded = CoreServiceManager.updateVpnInterface(newInterface)
                    closeInterfaceQuietly(oldInterface, "after Xray-TUN replacement")
                    if (!reloaded) {
                        LogUtil.e(AppConfig.TAG, "StartCore-VPN: Replacement Xray-TUN reload failed; failing closed")
                        MessageHelper.sendMsg2UI(
                            this,
                            AppConfig.MSG_STATE_START_FAILURE,
                            getString(R.string.toast_services_failure)
                        )
                        stopAllServiceLocked(isForced = true)
                        return
                    }
                }

                lastAppliedPolicy = policy
                lastAppliedSignature = nextSignature
                duplicateFirstAllowedForAgentRefresh = nextDuplicateFirst
                syncPackageObserverLocked(rules.needsPackageObserver)
                LogUtil.i(
                    AppConfig.TAG,
                    "StartCore-VPN: Reconfigured mode=${applied.mode} count=${applied.appliedCount} " +
                        "allowBypass=${policy.allowBypass} excludeSystemUids=${policy.excludeSystemUids} " +
                        "fromPackageChange=$fromPackageChange"
                )
                if (pendingPackageEventDuringReconfigure && rules.needsPackageObserver) {
                    pendingPackageEventDuringReconfigure = false
                    schedulePackageRefresh()
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            LogUtil.e(AppConfig.TAG, "StartCore-VPN: Unexpected error during VPN reconfigure", e)
        }
    }

    private fun startHevTunLocked(vpnInterface: ParcelFileDescriptor, configOverride: String?): Boolean {
        val tproxy = TProxyService(
            context = applicationContext,
            vpnInterface = vpnInterface,
            isRunningProvider = { isRunning },
            restartCallback = { startHevTunLocked(vpnInterface, activeHevConfig) },
            configOverride = configOverride
        )
        tun2SocksService = tproxy
        return tproxy.startTun2Socks()
    }

    private fun revertRejectedLivePolicy(
        previous: VpnPolicySnapshot,
        attempted: VpnPolicySnapshot,
        attemptedRevision: Long
    ) {
        val currentRevision = MmkvManager.decodeSettingsLong(AppConfig.PREF_VPN_POLICY_REVISION, 0L)
        if (!shouldRollbackRejectedPolicy(attemptedRevision, currentRevision)) {
            LogUtil.i(
                AppConfig.TAG,
                "StartCore-VPN: Skipping rollback because policy revision advanced ($attemptedRevision -> $currentRevision)"
            )
            return
        }
        if (attempted.allowBypass != previous.allowBypass) {
            MmkvManager.encodeSettings(AppConfig.PREF_VPN_ALLOW_BYPASS, previous.allowBypass)
        }
        if (attempted.excludeSystemUids != previous.excludeSystemUids) {
            MmkvManager.encodeSettings(AppConfig.PREF_VPN_EXCLUDE_SYSTEM_UIDS, previous.excludeSystemUids)
        }
        if (attempted.perAppProxyEnabled != previous.perAppProxyEnabled) {
            MmkvManager.encodeSettings(AppConfig.PREF_PER_APP_PROXY, previous.perAppProxyEnabled)
        }
        if (attempted.bypassApps != previous.bypassApps) {
            MmkvManager.encodeSettings(AppConfig.PREF_BYPASS_APPS, previous.bypassApps)
        }
        if (attempted.selectedApps != previous.selectedApps) {
            MmkvManager.encodeSettings(AppConfig.PREF_PER_APP_PROXY_SET, previous.selectedApps.toMutableSet())
        }
    }

    private fun failureMessageFor(reason: PerAppFailureReason): String {
        return when (reason) {
            PerAppFailureReason.EMPTY_EFFECTIVE_ALLOWLIST -> getString(R.string.toast_vpn_empty_effective_allowlist)
            PerAppFailureReason.INVENTORY_UNAVAILABLE -> getString(R.string.toast_vpn_package_inventory_failed)
        }
    }

    private fun readPolicySnapshot(): VpnPolicySnapshot {
        return VpnPolicySnapshot(
            perAppProxyEnabled = MmkvManager.decodeSettingsBool(AppConfig.PREF_PER_APP_PROXY, false),
            bypassApps = MmkvManager.decodeSettingsBool(AppConfig.PREF_BYPASS_APPS, false),
            selectedApps = MmkvManager.decodeSettingsStringSet(AppConfig.PREF_PER_APP_PROXY_SET)
                ?.toSet()
                ?: emptySet(),
            allowBypass = MmkvManager.decodeSettingsBool(
                AppConfig.PREF_VPN_ALLOW_BYPASS,
                AppConfig.DEFAULT_VPN_ALLOW_BYPASS
            ),
            excludeSystemUids = MmkvManager.decodeSettingsBool(
                AppConfig.PREF_VPN_EXCLUDE_SYSTEM_UIDS,
                AppConfig.DEFAULT_VPN_EXCLUDE_SYSTEM_UIDS
            )
        )
    }

    private fun resolveRulesForPolicy(policy: VpnPolicySnapshot): PerAppRuleOutcome {
        return resolvePerAppRules(
            perAppProxyEnabled = policy.perAppProxyEnabled,
            bypassApps = policy.bypassApps,
            selectedApps = policy.selectedApps,
            selfPackageName = BuildConfig.APPLICATION_ID,
            excludeSystemUids = policy.excludeSystemUids,
            installedAppsProvider = ::loadInstalledVpnApps,
            packageUidLookup = ::lookupInstalledPackageUid
        )
    }

    private fun loadInstalledVpnApps(): InventoryResult {
        val packagesWithPerms = try {
            getInstalledPackagesCompat(packageManager)
        } catch (e: Exception) {
            LogUtil.w(
                AppConfig.TAG,
                "StartCore-VPN: getInstalledPackages(GET_PERMISSIONS) failed; falling back to lightweight scan",
                e
            )
            null
        }

        val allAppInfos = try {
            getInstalledApplicationsCompat(packageManager)
        } catch (e: Exception) {
            LogUtil.w(AppConfig.TAG, "StartCore-VPN: getInstalledApplications(0) failed", e)
            null
        }

        if (packagesWithPerms == null && allAppInfos == null) {
            return InventoryResult.Failure("PackageManager inventory queries failed")
        }

        val appsByPackage = LinkedHashMap<String, InstalledVpnApp>()
        packagesWithPerms?.forEach { pkg ->
            val appInfo = pkg.applicationInfo ?: return@forEach
            val hasInternet = pkg.requestedPermissions?.contains(Manifest.permission.INTERNET) == true
            val isSystem = (appInfo.flags and ApplicationInfo.FLAG_SYSTEM) != 0
            appsByPackage[pkg.packageName] = InstalledVpnApp(
                packageName = pkg.packageName,
                uid = appInfo.uid,
                hasInternetPermission = hasInternet,
                isSystemApp = isSystem
            )
        }

        // Cross-check against lightweight inventory to recover any entries omitted by a truncated
        // permission-heavy ParceledListSlice (e.g. Android 10-12 Binder page failure).
        var recoveredCount = 0
        allAppInfos?.forEach { appInfo ->
            if (appInfo.packageName !in appsByPackage) {
                recoveredCount++
                val hasInternet =
                    packageManager.checkPermission(Manifest.permission.INTERNET, appInfo.packageName) ==
                        PackageManager.PERMISSION_GRANTED
                val isSystem = (appInfo.flags and ApplicationInfo.FLAG_SYSTEM) != 0
                appsByPackage[appInfo.packageName] = InstalledVpnApp(
                    packageName = appInfo.packageName,
                    uid = appInfo.uid,
                    hasInternetPermission = hasInternet,
                    isSystemApp = isSystem
                )
            }
        }
        if (recoveredCount > 0) {
            LogUtil.w(
                AppConfig.TAG,
                "StartCore-VPN: Recovered $recoveredCount package(s) via lightweight application inventory cross-check"
            )
        }

        val apps = appsByPackage.values.toList()
        if (apps.isEmpty()) {
            return InventoryResult.Failure("PackageManager returned empty installed package list")
        }
        val visibleNonSelfUserApps = apps.count { !it.isSystemApp && it.packageName != BuildConfig.APPLICATION_ID }
        if (visibleNonSelfUserApps == 0) {
            LogUtil.w(
                AppConfig.TAG,
                "StartCore-VPN: PackageManager returned zero non-system user apps besides self; " +
                    "OEM app-list visibility restriction may be active"
            )
        }
        return InventoryResult.Success(apps)
    }

    private fun lookupInstalledPackageUid(packageName: String): Int? {
        return try {
            getApplicationInfoCompat(packageManager, packageName).uid.takeIf { it >= 0 }
        } catch (_: PackageManager.NameNotFoundException) {
            null
        } catch (e: Exception) {
            LogUtil.w(AppConfig.TAG, "StartCore-VPN: Failed UID lookup for $packageName", e)
            null
        }
    }

    private fun syncPackageObserverLocked(shouldObserve: Boolean) {
        if (shouldObserve && !packageObserverRegistered) {
            val filter = IntentFilter().apply {
                addAction(Intent.ACTION_PACKAGE_ADDED)
                addAction(Intent.ACTION_PACKAGE_REPLACED)
                addAction(Intent.ACTION_PACKAGE_REMOVED)
                addDataScheme("package")
            }
            ContextCompat.registerReceiver(this, packageReceiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
            packageObserverRegistered = true
        } else if (!shouldObserve && packageObserverRegistered) {
            unregisterPackageObserverLocked()
        }
    }

    private fun unregisterPackageObserverLocked() {
        if (!packageObserverRegistered) return
        packageObserverRegistered = false
        try {
            unregisterReceiver(packageReceiver)
        } catch (e: Exception) {
            LogUtil.w(AppConfig.TAG, "StartCore-VPN: Failed to unregister package observer", e)
        }
    }

    private fun cancelChildJobsLocked() {
        packageRefreshJob?.cancel()
        packageRefreshJob = null
        scheduledRefreshDeadlineMs = 0L
        reconfigureJob?.cancel()
        reconfigureJob = null
        serviceScope.coroutineContext.cancelChildren()
    }

    private fun captureNetworkSnapshot(): VpnNetworkSnapshot {
        val vpnConfig = SettingsManager.getCurrentVpnInterfaceAddressConfig()
        return VpnNetworkSnapshot(
            mtu = SettingsManager.getVpnMtu(),
            ipv4Client = vpnConfig.ipv4Client,
            ipv6Client = vpnConfig.ipv6Client,
            bypassLan = SettingsManager.routingRulesetsBypassLan(),
            ipv6Enabled = MmkvManager.decodeSettingsBool(AppConfig.PREF_IPV6_ENABLED),
            dnsServers = SettingsManager.getVpnDnsServers().filter { com.v2ray.ang.util.Utils.isPureIpAddress(it) },
            appendHttpProxy = MmkvManager.decodeSettingsBool(AppConfig.PREF_APPEND_HTTP_PROXY),
            httpPort = SettingsManager.getHttpPort()
        )
    }

    /**
     * Configures the basic network settings for the VPN.
     * This includes IP addresses, routing rules, and DNS servers.
     */
    private fun configureNetworkSettings(builder: Builder, network: VpnNetworkSnapshot) {
        // Configure IPv4 settings
        builder.setMtu(network.mtu)
        builder.addAddress(network.ipv4Client, 30)

        // Configure routing rules
        if (network.bypassLan) {
            AppConfig.ROUTED_IP_LIST.forEach {
                val addr = it.split('/')
                builder.addRoute(addr[0], addr[1].toInt())
            }
        } else {
            builder.addRoute("0.0.0.0", 0)
        }

        // Configure IPv6 if enabled
        if (network.ipv6Enabled) {
            builder.addAddress(network.ipv6Client, 126)
            if (network.bypassLan) {
                builder.addRoute("2000::", 3) // Currently only 1/8 of total IPv6 is in use
                builder.addRoute("fc00::", 18) // Xray-core default FakeIPv6 Pool
            } else {
                builder.addRoute("::", 0)
            }
        }

        // Configure DNS servers
        network.dnsServers.forEach {
            builder.addDnsServer(it)
        }
    }

    /**
     * Configures platform-specific VPN features for different Android versions.
     */
    private fun configurePlatformFeatures(
        builder: Builder,
        allowBypass: Boolean,
        network: VpnNetworkSnapshot
    ) {
        // Android API 21+ (within minSdk 24): mark VPN bypassable so explicit-network sockets
        // (such as IMS / Wi-Fi Calling / Backup Calling) resolve above bypassable VPN policy
        // routing. Remove once upstream 2dust/v2rayNG ships native allowBypass() support.
        applyAllowBypass(builder, allowBypass)
        LogUtil.i(AppConfig.TAG, "StartCore-VPN: allowBypass=$allowBypass")

        // Android Q (API 29) and above: Configure metering and HTTP proxy
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            builder.setMetered(false)
            if (network.appendHttpProxy) {
                builder.setHttpProxy(ProxyInfo.buildDirectProxy(LOOPBACK, network.httpPort))
            }
        }
    }

    private fun logLockdownStateAfterEstablish(policy: VpnPolicySnapshot) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val lockdown = try {
                isLockdownEnabled
            } catch (_: Exception) {
                false
            }
            if (lockdown && (policy.allowBypass || policy.excludeSystemUids)) {
                LogUtil.w(
                    AppConfig.TAG,
                    "StartCore-VPN: Android Lockdown VPN (Block connections without VPN) is active; " +
                        "non-exempt excluded apps (including IMS packages) are blocked by Android despite " +
                        "allowBypass=${policy.allowBypass} excludeSystemUids=${policy.excludeSystemUids}"
                )
            }
        }
    }

    private fun stopAllService(isForced: Boolean = true) {
        synchronized(vpnLock) {
            stopAllServiceLocked(isForced)
        }
    }

    private fun stopAllServiceLocked(isForced: Boolean) {
        unlockStart()
        isRunning = false
        cancelChildJobsLocked()
        unregisterPackageObserverLocked()
        lastUnderlyingNetworks = null
        lastAppliedPolicy = null
        lastAppliedSignature = null
        duplicateFirstAllowedForAgentRefresh = false
        activeNetworkSnapshot = null
        activeHevConfig = null
        activeUseHevTun = false

        tun2SocksService?.stopTun2Socks()
        tun2SocksService = null

        RootLanSharing.stopClientSharing(this)

        CoreServiceManager.stopCoreLoop()

        if (isForced) {
            // stopSelf has to be called ahead of mInterface.close(). otherwise v2ray core cannot be stopped.
            stopSelf()

            try {
                Thread.sleep(100)
            } catch (e: InterruptedException) {
                LogUtil.w(AppConfig.TAG, "StartCore-VPN: Sleep interrupted", e)
            }

            closeInterfaceQuietly(mInterface, "on stopAllService")
            mInterface = null
        }
    }

    private fun closeInterfaceQuietly(vpnInterface: ParcelFileDescriptor?, reason: String) {
        if (vpnInterface == null) return
        try {
            vpnInterface.close()
            LogUtil.i(AppConfig.TAG, "StartCore-VPN: VPN interface closed ($reason)")
        } catch (e: Exception) {
            LogUtil.e(AppConfig.TAG, "StartCore-VPN: Failed to close interface ($reason)", e)
        }
    }

    fun tryLockStart(): Boolean {
        LogUtil.w(AppConfig.TAG, "StartCore-VPN: tryLockStart: ${isStartingLock.get()}")
        return isStartingLock.compareAndSet(false, true)
    }

    fun unlockStart() {
        isStartingLock.set(false)
        LogUtil.w(AppConfig.TAG, "StartCore-VPN: unlockStart")
    }

    private enum class StartOutcome {
        STARTED,
        ALREADY_RUNNING,
        FAILED
    }

    private data class VpnNetworkSnapshot(
        val mtu: Int,
        val ipv4Client: String,
        val ipv6Client: String,
        val bypassLan: Boolean,
        val ipv6Enabled: Boolean,
        val dnsServers: List<String>,
        val appendHttpProxy: Boolean,
        val httpPort: Int
    )

    internal data class VpnPolicySnapshot(
        val perAppProxyEnabled: Boolean,
        val bypassApps: Boolean,
        val selectedApps: Set<String>,
        val allowBypass: Boolean,
        val excludeSystemUids: Boolean
    )

    internal data class InstalledVpnApp(
        val packageName: String,
        val uid: Int,
        val hasInternetPermission: Boolean,
        val isSystemApp: Boolean = false
    )

    internal sealed class InventoryResult {
        data class Success(val apps: List<InstalledVpnApp>) : InventoryResult()
        data class Failure(val reason: String) : InventoryResult()
    }

    internal enum class PerAppRoutingMode {
        ALLOW,
        DISALLOW
    }

    internal enum class PerAppFailureReason {
        EMPTY_EFFECTIVE_ALLOWLIST,
        INVENTORY_UNAVAILABLE
    }

    internal data class PerAppSignature(
        val mode: PerAppRoutingMode,
        val packageUids: Map<String, Int>,
        val allowBypass: Boolean
    )

    internal sealed class PerAppRuleOutcome {
        data class Resolved(
            val mode: PerAppRoutingMode,
            val packages: List<String>,
            val packageUids: Map<String, Int>,
            val needsPackageObserver: Boolean
        ) : PerAppRuleOutcome() {
            fun toSignature(allowBypass: Boolean): PerAppSignature =
                PerAppSignature(mode = mode, packageUids = packageUids, allowBypass = allowBypass)
        }

        data class Failed(val reason: PerAppFailureReason) : PerAppRuleOutcome()
    }

    internal data class AppliedPerAppRules(
        val mode: PerAppRoutingMode,
        val appliedCount: Int
    )

    companion object {
        private const val PACKAGE_ADD_COALESCE_MS = 50L
        private const val PACKAGE_CHANGE_COALESCE_MS = 250L

        internal fun applyAllowBypass(builder: Builder, allowBypass: Boolean): Boolean {
            if (!allowBypass) return false
            builder.allowBypass()
            return true
        }

        internal fun shouldReactToPackageBroadcast(action: String?, replacing: Boolean): Boolean {
            return when (action) {
                Intent.ACTION_PACKAGE_REPLACED -> true
                Intent.ACTION_PACKAGE_ADDED, Intent.ACTION_PACKAGE_REMOVED -> !replacing
                else -> false
            }
        }

        internal fun shouldObservePackagesForPolicy(policy: VpnPolicySnapshot): Boolean {
            if (policy.excludeSystemUids) return true
            return policy.perAppProxyEnabled && policy.selectedApps.isNotEmpty()
        }

        internal fun shouldRollbackRejectedPolicy(attemptedRevision: Long, currentRevision: Long): Boolean {
            return currentRevision == attemptedRevision
        }

        internal fun requiresFreshNetworkAgent(
            previous: PerAppSignature?,
            next: PerAppSignature
        ): Boolean {
            if (previous == null) return false
            return previous.mode == next.mode &&
                previous.packageUids.keys == next.packageUids.keys &&
                previous.packageUids != next.packageUids
        }

        internal fun resolvePerAppRules(
            perAppProxyEnabled: Boolean,
            bypassApps: Boolean,
            selectedApps: Set<String>,
            selfPackageName: String,
            excludeSystemUids: Boolean,
            installedAppsProvider: () -> InventoryResult,
            packageUidLookup: (String) -> Int?,
            protectedImsPackages: Set<String> = AppSelection.DEFAULT_PROTECTED_IMS_PACKAGES
        ): PerAppRuleOutcome {
            // Explicit non-empty allowlist mode: never silently invert into all-app routing.
            if (perAppProxyEnabled && !bypassApps && selectedApps.isNotEmpty()) {
                if (excludeSystemUids) {
                    val inventory = installedAppsProvider()
                    if (inventory is InventoryResult.Failure) {
                        return PerAppRuleOutcome.Failed(PerAppFailureReason.INVENTORY_UNAVAILABLE)
                    }
                    val installedApps = (inventory as InventoryResult.Success).apps
                    val explicitlyExcluded = buildSet {
                        add(selfPackageName)
                        addAll(protectedImsPackages)
                    }
                    val excludedUids = computeExcludedUids(installedApps, explicitlyExcluded)
                    val allowedPackages = ArrayList<String>()
                    val packageUids = LinkedHashMap<String, Int>()
                    val seenUids = HashSet<Int>()
                    installedApps.forEach { app ->
                        if (app.uid < 0) return@forEach
                        if (app.packageName !in selectedApps) return@forEach
                        if (app.packageName in explicitlyExcluded) return@forEach
                        if (app.uid in excludedUids) return@forEach
                        if (seenUids.add(app.uid)) {
                            allowedPackages.add(app.packageName)
                            packageUids[app.packageName] = app.uid
                        }
                    }
                    return if (allowedPackages.isNotEmpty()) {
                        PerAppRuleOutcome.Resolved(
                            mode = PerAppRoutingMode.ALLOW,
                            packages = allowedPackages,
                            packageUids = packageUids,
                            needsPackageObserver = true
                        )
                    } else {
                        PerAppRuleOutcome.Failed(PerAppFailureReason.EMPTY_EFFECTIVE_ALLOWLIST)
                    }
                } else {
                    val allowedPackages = ArrayList<String>()
                    val packageUids = LinkedHashMap<String, Int>()
                    val seenUids = HashSet<Int>()
                    selectedApps.forEach { pkg ->
                        if (pkg == selfPackageName) return@forEach
                        val uid = packageUidLookup(pkg) ?: return@forEach
                        if (seenUids.add(uid)) {
                            allowedPackages.add(pkg)
                            packageUids[pkg] = uid
                        }
                    }
                    return if (allowedPackages.isNotEmpty()) {
                        PerAppRuleOutcome.Resolved(
                            mode = PerAppRoutingMode.ALLOW,
                            packages = allowedPackages,
                            packageUids = packageUids,
                            needsPackageObserver = true
                        )
                    } else {
                        PerAppRuleOutcome.Failed(PerAppFailureReason.EMPTY_EFFECTIVE_ALLOWLIST)
                    }
                }
            }

            val bypassSelection = if (perAppProxyEnabled && bypassApps) selectedApps else emptySet()

            if (!excludeSystemUids) {
                val disallowed = ArrayList<String>()
                val packageUids = LinkedHashMap<String, Int>()
                disallowed.add(selfPackageName)
                packageUidLookup(selfPackageName)?.let { packageUids[selfPackageName] = it }
                bypassSelection.forEach { pkg ->
                    if (pkg != selfPackageName) {
                        disallowed.add(pkg)
                        packageUidLookup(pkg)?.let { packageUids[pkg] = it }
                    }
                }
                return PerAppRuleOutcome.Resolved(
                    mode = PerAppRoutingMode.DISALLOW,
                    packages = disallowed,
                    packageUids = packageUids,
                    needsPackageObserver = bypassSelection.isNotEmpty()
                )
            }

            // Dynamic native-UID-safe mode: never silently fall back to addDisallowedApplication.
            val inventory = installedAppsProvider()
            if (inventory is InventoryResult.Failure) {
                return PerAppRuleOutcome.Failed(PerAppFailureReason.INVENTORY_UNAVAILABLE)
            }
            val installedApps = (inventory as InventoryResult.Success).apps

            val explicitlyExcluded = buildSet {
                add(selfPackageName)
                addAll(protectedImsPackages)
                addAll(bypassSelection)
            }
            val excludedUids = computeExcludedUids(installedApps, explicitlyExcluded)

            val allowedPackages = ArrayList<String>()
            val packageUids = LinkedHashMap<String, Int>()
            val seenUids = HashSet<Int>()
            installedApps.forEach { app ->
                if (app.uid < 0) return@forEach
                if (!app.hasInternetPermission) return@forEach
                if (app.uid in excludedUids) return@forEach
                if (app.packageName in explicitlyExcluded) return@forEach
                if (seenUids.add(app.uid)) {
                    allowedPackages.add(app.packageName)
                    packageUids[app.packageName] = app.uid
                }
            }

            return if (allowedPackages.isNotEmpty()) {
                PerAppRuleOutcome.Resolved(
                    mode = PerAppRoutingMode.ALLOW,
                    packages = allowedPackages,
                    packageUids = packageUids,
                    needsPackageObserver = true
                )
            } else {
                PerAppRuleOutcome.Failed(PerAppFailureReason.EMPTY_EFFECTIVE_ALLOWLIST)
            }
        }

        private fun computeExcludedUids(
            installedApps: List<InstalledVpnApp>,
            explicitlyExcludedPackages: Set<String>
        ): Set<Int> {
            return buildSet {
                installedApps.forEach { app ->
                    if (app.uid >= 0) {
                        val isLowSystemAppId =
                            (app.uid % AppSelection.PER_USER_RANGE) < AppSelection.FIRST_APPLICATION_UID
                        if (isLowSystemAppId || app.packageName in explicitlyExcludedPackages) {
                            add(app.uid)
                        }
                    }
                }
            }
        }

        internal fun applyPerAppRules(
            builder: Builder,
            rules: PerAppRuleOutcome.Resolved,
            duplicateFirstPackage: Boolean = false,
            onWarning: (String, Throwable?) -> Unit = { message, error ->
                if (error != null) {
                    LogUtil.w(AppConfig.TAG, message, error)
                } else {
                    LogUtil.w(AppConfig.TAG, message)
                }
            }
        ): AppliedPerAppRules {
            var count = 0
            var firstAppliedPackage: String? = null
            if (rules.mode == PerAppRoutingMode.ALLOW) {
                rules.packages.forEach { pkg ->
                    try {
                        builder.addAllowedApplication(pkg)
                        if (firstAppliedPackage == null) firstAppliedPackage = pkg
                        count++
                    } catch (e: PackageManager.NameNotFoundException) {
                        onWarning("StartCore-VPN: Skipping missing allowed app: $pkg", e)
                    }
                }
                val duplicatePkg = firstAppliedPackage
                if (duplicateFirstPackage && duplicatePkg != null) {
                    try {
                        builder.addAllowedApplication(duplicatePkg)
                        Unit
                    } catch (e: PackageManager.NameNotFoundException) {
                        onWarning("StartCore-VPN: Skipping duplicate allowed app: $duplicatePkg", e)
                    }
                }
            } else {
                rules.packages.forEach { pkg ->
                    try {
                        builder.addDisallowedApplication(pkg)
                        if (firstAppliedPackage == null) firstAppliedPackage = pkg
                        count++
                    } catch (e: PackageManager.NameNotFoundException) {
                        onWarning("StartCore-VPN: Skipping missing disallowed app: $pkg", e)
                    }
                }
                val duplicatePkg = firstAppliedPackage
                if (duplicateFirstPackage && duplicatePkg != null) {
                    try {
                        builder.addDisallowedApplication(duplicatePkg)
                        Unit
                    } catch (e: PackageManager.NameNotFoundException) {
                        onWarning("StartCore-VPN: Skipping duplicate disallowed app: $duplicatePkg", e)
                    }
                }
            }
            return AppliedPerAppRules(rules.mode, count)
        }

        // Remove legacy Int-flag PackageManager branches once minSdk >= 33 (TIRAMISU).
        @Suppress("DEPRECATION")
        private fun getInstalledPackagesCompat(pm: PackageManager): List<PackageInfo> {
            return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getInstalledPackages(PackageManager.PackageInfoFlags.of(PackageManager.GET_PERMISSIONS.toLong()))
            } else {
                pm.getInstalledPackages(PackageManager.GET_PERMISSIONS)
            }
        }

        @Suppress("DEPRECATION")
        private fun getInstalledApplicationsCompat(pm: PackageManager): List<ApplicationInfo> {
            return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getInstalledApplications(PackageManager.ApplicationInfoFlags.of(0L))
            } else {
                pm.getInstalledApplications(0)
            }
        }

        @Suppress("DEPRECATION")
        private fun getApplicationInfoCompat(pm: PackageManager, packageName: String): ApplicationInfo {
            return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getApplicationInfo(packageName, PackageManager.ApplicationInfoFlags.of(0L))
            } else {
                pm.getApplicationInfo(packageName, 0)
            }
        }
    }
}
