package com.kidguard.agent.service

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.provider.Settings
import android.view.accessibility.AccessibilityEvent
import com.kidguard.agent.data.PrefsStore

class AppBlockerAccessibilityService : AccessibilityService() {

    companion object {
        @Volatile
        var instance: AppBlockerAccessibilityService? = null
            private set

        fun isEnabled(context: Context): Boolean {
            val enabled = Settings.Secure.getString(
                context.contentResolver,
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
            ) ?: return false
            val expected = "${context.packageName}/${AppBlockerAccessibilityService::class.java.name}"
            val shortExpected = "${context.packageName}/.service.AppBlockerAccessibilityService"
            return enabled.contains(expected) || enabled.contains(shortExpected)
        }
    }

    private var lastPackage: String = ""

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        // Ensure foreground guard service is running if already paired
        if (PrefsStore(this).isPaired() && GuardForegroundService.instance == null) {
            GuardForegroundService.start(this)
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val pkg = event?.packageName?.toString() ?: return
        if (pkg.isBlank()) return

        if (event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED || pkg != lastPackage) {
            lastPackage = pkg
            val service = GuardForegroundService.instance
            if (service != null) {
                val shouldKickHome = service.onForegroundAppChanged(pkg)
                if (shouldKickHome) {
                    performGlobalAction(GLOBAL_ACTION_HOME)
                }
            }
        }
    }

    override fun onInterrupt() {
        // No-op
    }

    override fun onDestroy() {
        super.onDestroy()
        if (instance === this) {
            instance = null
        }
    }

    fun goHome() {
        performGlobalAction(GLOBAL_ACTION_HOME)
    }
}
