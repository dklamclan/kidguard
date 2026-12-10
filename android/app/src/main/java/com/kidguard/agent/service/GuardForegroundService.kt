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
import android.os.BatteryManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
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

    private val handler = Handler(Looper.getMainLooper())
    private var homePackages: Set<String> = emptySet()
    private var cachedUsage: UsageSummary = UsageSummary(emptyMap(), 0)
    private var currentForegroundPkg: String = ""
    private var lastLockState: Boolean = false
    private var lastLockReason: String = ""
    private var tickCount: Long = 0L

    @Volatile
    var connectionStatus: String = "Connecting..."
        private set

    var onStatusListener: (() -> Unit)? = null

    private val tickerRunnable = object : Runnable {
        override fun run() {
            runTick()
            handler.postDelayed(this, 3_000L)
        }
    }

    override fun onCreate() {
        super.onCreate()
        instance = this
        store = PrefsStore(this)
        usageTracker = UsageTracker(this)
        homePackages = usageTracker.getHomeLauncherPackages()

        overlayManager = LockOverlayManager(
            context = this,
            getParentPin = { syncManager.currentPolicy.parentPin },
            onParentPinVerified = {
                syncManager.handleParentPinUnlock()
                lastLockState = false
                lastLockReason = ""
                onStatusListener?.invoke()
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

        syncManager.start()
        refreshUsageAndApps(uploadApps = true)
        handler.post(tickerRunnable)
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
        overlayManager.dismissDeviceLock()
        syncManager.stop()
        if (instance === this) {
            instance = null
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

    fun onForegroundAppChanged(pkg: String): Boolean {
        currentForegroundPkg = pkg
        val policy = syncManager.currentPolicy

        val lockDecision = PolicyEvaluator.evaluateDeviceLock(
            policy = policy,
            todayTotalMinutes = cachedUsage.totalMinutes,
            localOverrideUntil = store.localOverrideUntil
        )
        if (lockDecision.locked) {
            overlayManager.showDeviceLock(lockDecision.reason)
            return pkg != packageName && pkg !in homePackages
        }

        val appMinutes = cachedUsage.perAppMinutes[pkg] ?: 0
        val appDecision = PolicyEvaluator.evaluateAppBlock(
            policy = policy,
            packageName = pkg,
            appTodayMinutes = appMinutes,
            homePackages = homePackages,
            localOverrideUntil = store.localOverrideUntil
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

        // Show parent pop-up alert if new
        if (cmd.alertAt > store.lastHandledAlertAt && cmd.alertMessage.isNotBlank()) {
            store.lastHandledAlertAt = cmd.alertAt
            overlayManager.showParentMessage(cmd.alertMessage)
        }

        evaluateAndEnforce(policy)
    }

    private fun runTick() {
        tickCount++
        val policy = syncManager.currentPolicy

        // Every ~30 seconds refresh usage stats; every ~5 minutes re-upload full installed apps list
        if (tickCount % 10L == 0L) {
            val uploadApps = (tickCount % 100L == 0L)
            refreshUsageAndApps(uploadApps = uploadApps)
        }

        evaluateAndEnforce(policy)

        // Heartbeat every ~30 seconds
        if (tickCount % 10L == 1L) {
            sendHeartbeat()
        }
    }

    private fun evaluateAndEnforce(policy: PolicySnapshot) {
        val decision = PolicyEvaluator.evaluateDeviceLock(
            policy = policy,
            todayTotalMinutes = cachedUsage.totalMinutes,
            localOverrideUntil = store.localOverrideUntil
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

            overlayManager.showDeviceLock(decision.reason)
            if (becameLocked || newRemoteLockTrigger) {
                if (newRemoteLockTrigger) {
                    store.lastHandledLockTriggerAt = cmd.lockTriggerAt
                }
                AppBlockerAccessibilityService.instance?.goHome()
                KidGuardDeviceAdminReceiver.lockScreenNow(this)
                sendHeartbeat()
            }
        } else {
            if (lastLockState) {
                lastLockState = false
                lastLockReason = ""
                overlayManager.dismissDeviceLock()
                sendHeartbeat()
            }
            // Re-check currently foreground app in case a limit was just reached or rule toggled
            if (currentForegroundPkg.isNotBlank()) {
                val appMins = cachedUsage.perAppMinutes[currentForegroundPkg] ?: 0
                val appDecision = PolicyEvaluator.evaluateAppBlock(
                    policy = policy,
                    packageName = currentForegroundPkg,
                    appTodayMinutes = appMins,
                    homePackages = homePackages,
                    localOverrideUntil = store.localOverrideUntil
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
                if (uploadApps) {
                    val apps = usageTracker.getLaunchableInstalledApps(summary.perAppMinutes)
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
        syncManager.updateHeartbeat(
            batteryPct = getBatteryPercentage(),
            currentPkg = currentForegroundPkg,
            currentLabel = label,
            todayTotalMinutes = cachedUsage.totalMinutes,
            lockState = if (lastLockState) "locked" else "unlocked",
            lockReason = lastLockReason
        )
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
