package com.kidguard.agent.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.Network
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.telecom.TelecomManager
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.kidguard.agent.MainActivity
import com.kidguard.agent.R
import com.kidguard.agent.data.FirebaseSyncManager
import com.kidguard.agent.data.PrefsStore
import com.kidguard.agent.model.PolicySnapshot
import com.kidguard.agent.policy.PolicyEvaluator
import com.kidguard.agent.ui.LockOverlayManager
import com.kidguard.agent.usage.UsageSummary
import com.kidguard.agent.usage.UsageTracker
import java.time.LocalDate
import java.util.concurrent.ConcurrentHashMap

class GuardForegroundService : Service() {

    companion object {
        private const val CHANNEL_ID = "kidguard_monitor_channel"
        private const val NOTIF_ID = 1001

        @Volatile
        var instance: GuardForegroundService? = null
            private set

        fun start(context: Context) {
            val intent = Intent(context.applicationContext, GuardForegroundService::class.java)
            ContextCompat.startForegroundService(context.applicationContext, intent)
        }

        fun stop(context: Context) {
            val intent = Intent(context.applicationContext, GuardForegroundService::class.java)
            context.applicationContext.stopService(intent)
        }
    }

    private lateinit var store: PrefsStore
    private lateinit var usageTracker: UsageTracker
    private lateinit var overlayManager: LockOverlayManager
    private lateinit var syncManager: FirebaseSyncManager
    private var networkCallback: ConnectivityManager.NetworkCallback? = null

    private val handler = Handler(Looper.getMainLooper())
    private var homePackages: Set<String> = emptySet()
    private var dialerPackages: Set<String> = emptySet()
    private var imePackages: Set<String> = emptySet()
    private var whatsAppPackage: String? = null

    private var cachedUsage: UsageSummary = UsageSummary(emptyMap(), 0)
    private var trackedDate: LocalDate = LocalDate.now()
    private val highWaterPerAppMs = ConcurrentHashMap<String, Long>()
    @Volatile
    private var highWaterTotalMs: Long = 0L
    private var lastTickAt: Long = System.currentTimeMillis()
    private var currentForegroundPkg: String = ""
    private var lastLockState: Boolean = false
    private var lastLockReason: String = ""
    private var lastKidSessionActive: Boolean = false
    private var allowedAppGraceUntil: Long = 0L
    private var inAllowedLockedApp: Boolean = false
    private var tickCount: Long = 0L

    @Volatile
    var connectionStatus: String = "Connecting..."
        private set

    var onStatusListener: (() -> Unit)? = null

    private val tickerRunnable = object : Runnable {
        override fun run() {
            runTick()
            handler.postDelayed(this, 2_500L)
        }
    }

    override fun onCreate() {
        super.onCreate()
        instance = this
        store = PrefsStore(this)
        usageTracker = UsageTracker(this)
        refreshSystemPackages()

        overlayManager = LockOverlayManager(
            context = this,
            getParentPin = { syncManager.currentPolicy.parentPin },
            onParentPinVerified = {
                inAllowedLockedApp = false
                allowedAppGraceUntil = 0L
                syncManager.handleParentPinUnlock()
                lastLockState = false
                lastLockReason = ""
                onStatusListener?.invoke()
            },
            onOpenPhoneDialer = { launchAllowedPhoneDialer() },
            onOpenWhatsApp = { launchAllowedWhatsApp() },
            onReturnToLock = {
                inAllowedLockedApp = false
                allowedAppGraceUntil = 0L
                val policy = syncManager.currentPolicy
                if (lastLockState) {
                    showFullLockOverlay(policy, lastLockReason)
                }
            }
        )

        syncManager = FirebaseSyncManager(
            context = this,
            store = store,
            onPolicyChanged = { policy ->
                handler.post {
                    handlePolicyUpdate(policy)
                    onStatusListener?.invoke()
                }
            },
            onConnectionChanged = { _, status ->
                connectionStatus = status
                updateNotification(status)
                onStatusListener?.invoke()
            }
        )

        createNotificationChannel()
        startForegroundCompat(buildNotification("Monitoring active"))

        WatchdogReceiver.schedulePeriodic(this)
        registerNetworkWatcher()
        syncManager.start()
        refreshUsageAndApps(uploadApps = true)
        handler.post(tickerRunnable)
    }

    private fun registerNetworkWatcher() {
        try {
            val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
            val cb = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    handler.post { syncManager.ensureConnected() }
                }
            }
            cm.registerDefaultNetworkCallback(cb)
            networkCallback = cb
        } catch (_: Exception) {}
    }

    fun ensureSyncAlive() {
        handler.post {
            syncManager.ensureConnected()
        }
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        super.onTaskRemoved(rootIntent)
        if (store.isPaired()) {
            WatchdogReceiver.scheduleQuickRestart(this, 2_000L)
        }
    }

    private fun refreshSystemPackages() {
        homePackages = usageTracker.getHomeLauncherPackages()
        dialerPackages = usageTracker.getDialerPackages()
        imePackages = usageTracker.getInputMethodPackages()
        whatsAppPackage = usageTracker.getInstalledWhatsAppPackage()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!syncManager.isConnected && store.isPaired()) {
            syncManager.start()
        }
        return START_STICKY
    }

    override fun onDestroy() {
        super.onDestroy()
        handler.removeCallbacks(tickerRunnable)
        networkCallback?.let { cb ->
            try {
                val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                cm?.unregisterNetworkCallback(cb)
            } catch (_: Exception) {}
        }
        networkCallback = null
        overlayManager.dismissDeviceLock()
        syncManager.stop()
        if (instance === this) {
            instance = null
        }
        if (store.isPaired()) {
            WatchdogReceiver.scheduleQuickRestart(this, 3_000L)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    fun getCurrentPolicy(): PolicySnapshot = syncManager.currentPolicy

    fun startLocalKidSession(durationMinutes: Int) {
        syncManager.startLocalKidSession(durationMinutes)
        onStatusListener?.invoke()
    }

    fun endLocalKidSessionWithPin(pin: String): Boolean {
        if (pin == syncManager.currentPolicy.parentPin) {
            inAllowedLockedApp = false
            allowedAppGraceUntil = 0L
            syncManager.handleParentPinUnlock()
            overlayManager.dismissDeviceLock()
            lastLockState = false
            lastLockReason = ""
            onStatusListener?.invoke()
            return true
        }
        return false
    }

    fun reconnectNow(onResult: ((Boolean, String) -> Unit)? = null) {
        syncManager.stop()
        syncManager.start { ok, msg ->
            if (ok) {
                refreshUsageAndApps(uploadApps = true)
            }
            onResult?.invoke(ok, msg)
        }
    }

    private fun launchAllowedPhoneDialer() {
        val policy = syncManager.currentPolicy
        if (!policy.commands.allowCallsWhileLocked) return

        inAllowedLockedApp = true
        allowedAppGraceUntil = System.currentTimeMillis() + 4_000L
        overlayManager.showMiniLockedPill("Phone")

        var launched = false
        try {
            val dialIntent = Intent(Intent.ACTION_DIAL, Uri.parse("tel:")).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            }
            startActivity(dialIntent)
            launched = true
        } catch (_: Exception) {}

        if (!launched) {
            try {
                val tm = getSystemService(Context.TELECOM_SERVICE) as? TelecomManager
                val pkg = tm?.defaultDialerPackage
                val launch = pkg?.let { packageManager.getLaunchIntentForPackage(it) }
                if (launch != null) {
                    launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                    startActivity(launch)
                    launched = true
                }
            } catch (_: Exception) {}
        }

        if (!launched) {
            inAllowedLockedApp = false
            Toast.makeText(this, "Could not open Phone app", Toast.LENGTH_SHORT).show()
            showFullLockOverlay(policy, lastLockReason)
        }
    }

    private fun launchAllowedWhatsApp() {
        val policy = syncManager.currentPolicy
        if (!policy.commands.allowWhatsAppWhileLocked) return
        val waPkg = whatsAppPackage ?: usageTracker.getInstalledWhatsAppPackage()
        if (waPkg == null) {
            Toast.makeText(this, "WhatsApp is not installed", Toast.LENGTH_SHORT).show()
            return
        }

        val launch = packageManager.getLaunchIntentForPackage(waPkg)
        if (launch == null) {
            Toast.makeText(this, "Could not launch WhatsApp", Toast.LENGTH_SHORT).show()
            return
        }

        inAllowedLockedApp = true
        allowedAppGraceUntil = System.currentTimeMillis() + 4_000L
        overlayManager.showMiniLockedPill("WhatsApp")
        try {
            launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            startActivity(launch)
        } catch (_: Exception) {
            inAllowedLockedApp = false
            showFullLockOverlay(policy, lastLockReason)
        }
    }

    private fun showFullLockOverlay(policy: PolicySnapshot, reason: String) {
        val allowWa = policy.commands.allowWhatsAppWhileLocked && (whatsAppPackage != null)
        overlayManager.showDeviceLock(
            reason = reason,
            allowCalls = policy.commands.allowCallsWhileLocked,
            allowWhatsApp = allowWa
        )
    }

    private fun getEffectiveTotalMinutes(): Int {
        return maxOf(cachedUsage.totalMinutes, (highWaterTotalMs / 60_000L).toInt())
    }

    private fun getEffectiveAppMinutes(pkg: String): Int {
        val hw = ((highWaterPerAppMs[pkg] ?: 0L) / 60_000L).toInt()
        return maxOf(cachedUsage.perAppMinutes[pkg] ?: 0, hw)
    }

    private fun advanceLiveStopwatch(now: Long) {
        val today = LocalDate.now()
        if (today != trackedDate) {
            trackedDate = today
            highWaterPerAppMs.clear()
            highWaterTotalMs = 0L
            lastTickAt = now
            return
        }

        val dt = (now - lastTickAt).coerceIn(0L, 5_000L)
        lastTickAt = now
        if (dt <= 0L) return

        val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager
        val screenOn = pm?.isInteractive ?: true
        if (!screenOn || lastLockState) return

        val pkg = currentForegroundPkg
        if (pkg.isBlank() || pkg == packageName || pkg == "com.android.systemui" || pkg in homePackages) {
            return
        }

        val baseAppMs = maxOf(highWaterPerAppMs[pkg] ?: 0L, (cachedUsage.perAppMinutes[pkg] ?: 0) * 60_000L)
        highWaterPerAppMs[pkg] = baseAppMs + dt

        val baseTotalMs = maxOf(highWaterTotalMs, cachedUsage.totalMinutes * 60_000L)
        highWaterTotalMs = baseTotalMs + dt
    }

    fun onForegroundAppChanged(pkg: String): Boolean {
        // Ignore keyboards & SystemUI overlays so typing in WhatsApp or adjusting volume doesn't re-lock
        if (pkg in imePackages || pkg == "com.android.systemui") {
            return false
        }

        val now = System.currentTimeMillis()
        advanceLiveStopwatch(now)
        currentForegroundPkg = pkg
        val policy = syncManager.currentPolicy

        val lockDecision = PolicyEvaluator.evaluateDeviceLock(
            policy = policy,
            todayTotalMinutes = getEffectiveTotalMinutes(),
            localOverrideUntil = store.localOverrideUntil,
            nowMillis = now
        )
        if (lockDecision.locked) {
            // Allow Phone/Dialer (including incoming calls!) and WhatsApp while locked
            if (PolicyEvaluator.isAllowedWhileLocked(policy, pkg, dialerPackages)) {
                inAllowedLockedApp = true
                val pillLabel = if (pkg in PolicyEvaluator.WHATSAPP_PACKAGES) "WhatsApp" else "Phone"
                overlayManager.showMiniLockedPill(pillLabel)
                return false
            }

            // Still inside brief launch grace window after tapping Phone/WhatsApp on the Lock Screen
            if (inAllowedLockedApp && now < allowedAppGraceUntil) {
                return false
            }

            // User left Phone/WhatsApp -> snap full Lock Shield right back on!
            inAllowedLockedApp = false
            showFullLockOverlay(policy, lockDecision.reason)
            return pkg != packageName && pkg !in homePackages
        }

        val appMinutes = getEffectiveAppMinutes(pkg)
        val appDecision = PolicyEvaluator.evaluateAppBlock(
            policy = policy,
            packageName = pkg,
            appTodayMinutes = appMinutes,
            homePackages = homePackages,
            localOverrideUntil = store.localOverrideUntil,
            nowMillis = now
        )
        if (appDecision.blocked) {
            val label = usageTracker.getAppLabel(pkg)
            overlayManager.showAppBlocked(label, appDecision.reason)
            return true
        }
        return false
    }

    private fun handlePolicyUpdate(policy: PolicySnapshot) {
        val cmd = policy.commands

        // Detect fresh Kid Session start (even if started from an older dashboard version)
        val sessionJustStarted = (!lastKidSessionActive && cmd.kidSessionActive) ||
            (cmd.sessionStartedAt > store.lastHandledSessionStartAt)
        lastKidSessionActive = cmd.kidSessionActive

        if (sessionJustStarted) {
            if (cmd.sessionStartedAt > store.lastHandledSessionStartAt) {
                store.lastHandledSessionStartAt = cmd.sessionStartedAt
            }
            store.localOverrideUntil = 0L
            if (cmd.overrideUntil > 0L) {
                syncManager.clearRemoteOverride()
            }
        } else if (cmd.overrideUntil == 0L && (cmd.kidSessionActive || cmd.manualLocked)) {
            store.localOverrideUntil = 0L
        }

        if (cmd.alertAt > store.lastHandledAlertAt && cmd.alertMessage.isNotBlank()) {
            store.lastHandledAlertAt = cmd.alertAt
            overlayManager.showParentMessage(cmd.alertMessage)
        }

        evaluateAndEnforce(policy)
    }

    private fun runTick() {
        tickCount++
        advanceLiveStopwatch(System.currentTimeMillis())
        val policy = syncManager.currentPolicy

        // Refresh usage every ~15s so per-app & daily limits trigger quickly
        if (tickCount % 6L == 0L) {
            val uploadApps = (tickCount % 60L == 0L)
            refreshUsageAndApps(uploadApps = uploadApps)
            if (uploadApps) refreshSystemPackages()
        }

        evaluateAndEnforce(policy)

        if (tickCount % 6L == 1L) {
            if (!syncManager.isConnected) {
                syncManager.ensureConnected()
            } else {
                sendHeartbeat()
            }
        }
    }

    private fun evaluateAndEnforce(policy: PolicySnapshot) {
        val now = System.currentTimeMillis()
        val decision = PolicyEvaluator.evaluateDeviceLock(
            policy = policy,
            todayTotalMinutes = getEffectiveTotalMinutes(),
            localOverrideUntil = store.localOverrideUntil,
            nowMillis = now
        )

        if (decision.sessionJustExpired) {
            syncManager.markKidSessionExpiredLocked()
        }

        val cmd = policy.commands
        val newRemoteLockTrigger = cmd.lockTriggerAt > store.lastHandledLockTriggerAt

        if (decision.locked) {
            val becameLocked = !lastLockState
            lastLockState = true
            lastLockReason = decision.reason

            val currentlyInAllowed = inAllowedLockedApp && (
                now < allowedAppGraceUntil ||
                    PolicyEvaluator.isAllowedWhileLocked(policy, currentForegroundPkg, dialerPackages) ||
                    !AppBlockerAccessibilityService.isEnabled(this)
                )

            if (becameLocked || newRemoteLockTrigger) {
                inAllowedLockedApp = false
                allowedAppGraceUntil = 0L
                if (newRemoteLockTrigger) {
                    store.lastHandledLockTriggerAt = cmd.lockTriggerAt
                }
                showFullLockOverlay(policy, decision.reason)
                AppBlockerAccessibilityService.instance?.goHome()
                KidGuardDeviceAdminReceiver.lockScreenNow(this)
                sendHeartbeat()
            } else if (!currentlyInAllowed) {
                inAllowedLockedApp = false
                showFullLockOverlay(policy, decision.reason)
            }
        } else {
            if (lastLockState) {
                lastLockState = false
                lastLockReason = ""
                inAllowedLockedApp = false
                allowedAppGraceUntil = 0L
                overlayManager.dismissDeviceLock()
                sendHeartbeat()
            }
            if (currentForegroundPkg.isNotBlank()) {
                val appMins = getEffectiveAppMinutes(currentForegroundPkg)
                val appDecision = PolicyEvaluator.evaluateAppBlock(
                    policy = policy,
                    packageName = currentForegroundPkg,
                    appTodayMinutes = appMins,
                    homePackages = homePackages,
                    localOverrideUntil = store.localOverrideUntil,
                    nowMillis = now
                )
                if (appDecision.blocked) {
                    AppBlockerAccessibilityService.instance?.goHome()
                    overlayManager.showAppBlocked(
                        usageTracker.getAppLabel(currentForegroundPkg),
                        appDecision.reason
                    )
                }
            }
        }

        val modeLabel = if (policy.mode == "parent") {
            if (cmd.kidSessionActive) "Kid Session active" else "Standby (Parent Mode)"
        } else {
            if (decision.locked) "Locked: ${decision.reason}" else "Kid Phone protected"
        }
        updateNotification(modeLabel)
    }

    private fun refreshUsageAndApps(uploadApps: Boolean) {
        Thread {
            try {
                val summary = usageTracker.getTodayUsageSummary()
                cachedUsage = summary
                // Merge UsageStats with real-time high-water stopwatch (never goes backwards or double-counts)
                highWaterTotalMs = maxOf(highWaterTotalMs, summary.totalMinutes * 60_000L)
                for ((pkg, mins) in summary.perAppMinutes) {
                    val existing = highWaterPerAppMs[pkg] ?: 0L
                    if (mins * 60_000L > existing) {
                        highWaterPerAppMs[pkg] = mins * 60_000L
                    }
                }
                if (uploadApps) {
                    val mergedMap = summary.perAppMinutes.toMutableMap()
                    for ((pkg, ms) in highWaterPerAppMs) {
                        val mins = (ms / 60_000L).toInt()
                        if (mins > (mergedMap[pkg] ?: 0)) mergedMap[pkg] = mins
                    }
                    val apps = usageTracker.getLaunchableInstalledApps(mergedMap)
                    syncManager.uploadInstalledApps(apps)
                }
            } catch (_: Exception) {}
        }.start()
    }

    private fun sendHeartbeat() {
        val label = if (currentForegroundPkg.isNotBlank()) {
            usageTracker.getAppLabel(currentForegroundPkg)
        } else {
            "Home"
        }
        val appVer = try {
            packageManager.getPackageInfo(packageName, 0).versionName ?: "1.3.1"
        } catch (_: Exception) {
            "1.3.1"
        }
        syncManager.updateHeartbeat(
            batteryPct = getBatteryPercentage(),
            currentPkg = currentForegroundPkg,
            currentLabel = label,
            todayTotalMinutes = getEffectiveTotalMinutes(),
            lockState = if (lastLockState) "locked" else "unlocked",
            lockReason = lastLockReason,
            appVersion = appVer,
            permAccessibility = AppBlockerAccessibilityService.isEnabled(this),
            permUsage = usageTracker.hasUsagePermission(),
            permOverlay = overlayManager.canDrawOverlays()
        )
        if (currentForegroundPkg.isNotBlank() &&
            currentForegroundPkg != packageName &&
            currentForegroundPkg !in homePackages
        ) {
            syncManager.updateSingleAppUsage(
                packageName = currentForegroundPkg,
                label = label,
                todayMinutes = getEffectiveAppMinutes(currentForegroundPkg)
            )
        }
    }

    private fun getBatteryPercentage(): Int {
        val intent = registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = intent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = intent?.getIntExtra(BatteryManager.EXTRA_SCALE, -1) ?: -1
        return if (level >= 0 && scale > 0) (level * 100) / scale else -1
    }

    private fun createNotificationChannel() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val channel = NotificationChannel(
            CHANNEL_ID,
            "KidGuard Protection",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "Keeps KidGuard connected for remote locks and schedules"
            setShowBadge(false)
        }
        nm.createNotificationChannel(channel)
    }

    private fun buildNotification(text: String): Notification {
        val openIntent = Intent(this, MainActivity::class.java)
        val pi = PendingIntent.getActivity(
            this,
            0,
            openIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_shield)
            .setContentTitle("KidGuard Active")
            .setContentText(text)
            .setOngoing(true)
            .setContentIntent(pi)
            .build()
    }

    private fun updateNotification(text: String) {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(NOTIF_ID, buildNotification(text))
    }

    private fun startForegroundCompat(notification: Notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(
                NOTIF_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            )
        } else {
            startForeground(NOTIF_ID, notification)
        }
    }
}
