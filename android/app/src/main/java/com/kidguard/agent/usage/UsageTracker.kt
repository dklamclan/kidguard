package com.kidguard.agent.usage

import android.app.AppOpsManager
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Process
import android.telecom.TelecomManager
import android.view.inputmethod.InputMethodManager
import com.kidguard.agent.model.InstalledAppInfo
import java.time.LocalDate
import java.time.ZoneId

data class UsageSummary(
    val perAppMinutes: Map<String, Int>,
    val totalMinutes: Int
)

class UsageTracker(private val context: Context) {

    @Suppress("DEPRECATION")
    fun hasUsagePermission(): Boolean {
        val appOps = context.getSystemService(Context.APP_OPS_SERVICE) as AppOpsManager
        val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            appOps.unsafeCheckOpNoThrow(
                AppOpsManager.OPSTR_GET_USAGE_STATS,
                Process.myUid(),
                context.packageName
            )
        } else {
            appOps.checkOpNoThrow(
                AppOpsManager.OPSTR_GET_USAGE_STATS,
                Process.myUid(),
                context.packageName
            )
        }
        return mode == AppOpsManager.MODE_ALLOWED
    }

    fun getHomeLauncherPackages(): Set<String> {
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        val resolved = context.packageManager.queryIntentActivities(intent, PackageManager.MATCH_DEFAULT_ONLY)
        return resolved.mapNotNull { it.activityInfo?.packageName }.toSet()
    }

    fun getDialerPackages(): Set<String> {
        val pkgs = mutableSetOf(
            "com.android.phone",
            "com.android.server.telecom",
            "com.android.dialer",
            "com.google.android.dialer",
            "com.samsung.android.dialer",
            "com.samsung.android.incallui",
            "com.android.incallui",
            "com.android.contacts",
            "com.android.emergency",
            "com.google.android.apps.safetyhub",
            "com.miui.contacts"
        )
        try {
            val tm = context.getSystemService(Context.TELECOM_SERVICE) as? TelecomManager
            tm?.defaultDialerPackage?.takeIf { it.isNotBlank() }?.let { pkgs.add(it) }
        } catch (_: Exception) {}
        try {
            val dialIntent = Intent(Intent.ACTION_DIAL, Uri.parse("tel:"))
            val resolved = context.packageManager.queryIntentActivities(dialIntent, 0)
            resolved.mapNotNull { it.activityInfo?.packageName }.forEach { pkgs.add(it) }
        } catch (_: Exception) {}
        return pkgs
    }

    fun getInputMethodPackages(): Set<String> {
        return try {
            val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
            imm?.inputMethodList?.mapNotNull { it.packageName }?.toSet() ?: emptySet()
        } catch (_: Exception) {
            emptySet()
        }
    }

    fun getInstalledWhatsAppPackage(): String? {
        val candidates = listOf("com.whatsapp", "com.whatsapp.w4b")
        for (pkg in candidates) {
            if (context.packageManager.getLaunchIntentForPackage(pkg) != null) {
                return pkg
            }
        }
        return null
    }

    fun getAppLabel(packageName: String): String {
        return try {
            val ai = context.packageManager.getApplicationInfo(packageName, 0)
            context.packageManager.getApplicationLabel(ai).toString()
        } catch (_: Exception) {
            packageName
        }
    }

    fun getTodayUsageSummary(): UsageSummary {
        if (!hasUsagePermission()) {
            return UsageSummary(emptyMap(), 0)
        }
        val usm = context.getSystemService(Context.USAGE_STATS_SERVICE) as UsageStatsManager
        val startOfDay = LocalDate.now()
            .atStartOfDay(ZoneId.systemDefault())
            .toInstant()
            .toEpochMilli()
        val now = System.currentTimeMillis()

        val events = usm.queryEvents(startOfDay, now)
        val event = UsageEvents.Event()
        val activeStart = mutableMapOf<String, Long>()
        val totalsMs = mutableMapOf<String, Long>()

        while (events.hasNextEvent()) {
            events.getNextEvent(event)
            val pkg = event.packageName
            when (event.eventType) {
                1 -> { // ACTIVITY_RESUMED / MOVE_TO_FOREGROUND
                    if (!pkg.isNullOrBlank()) {
                        // Close any previously active other package in case PAUSED event was dropped
                        val iterator = activeStart.entries.iterator()
                        while (iterator.hasNext()) {
                            val entry = iterator.next()
                            if (entry.key != pkg && event.timeStamp >= entry.value) {
                                totalsMs[entry.key] = (totalsMs[entry.key] ?: 0L) + (event.timeStamp - entry.value)
                                iterator.remove()
                            }
                        }
                        if (!activeStart.containsKey(pkg)) {
                            activeStart[pkg] = event.timeStamp
                        }
                    }
                }
                2, 23 -> { // ACTIVITY_PAUSED / MOVE_TO_BACKGROUND / ACTIVITY_STOPPED
                    if (!pkg.isNullOrBlank()) {
                        val started = activeStart.remove(pkg)
                        if (started != null && event.timeStamp >= started) {
                            totalsMs[pkg] = (totalsMs[pkg] ?: 0L) + (event.timeStamp - started)
                        }
                    }
                }
                16 -> { // SCREEN_NON_INTERACTIVE (screen turned off)
                    for ((openPkg, started) in activeStart) {
                        if (event.timeStamp >= started) {
                            totalsMs[openPkg] = (totalsMs[openPkg] ?: 0L) + (event.timeStamp - started)
                        }
                    }
                    activeStart.clear()
                }
            }
        }

        // Account for currently active app
        for ((pkg, started) in activeStart) {
            if (now >= started) {
                val delta = minOf(now - started, 30 * 60_000L) // cap stale unclosed session
                totalsMs[pkg] = (totalsMs[pkg] ?: 0L) + delta
            }
        }

        val homePkgs = getHomeLauncherPackages()
        val ignoredForTotal = homePkgs + setOf(context.packageName, "com.android.systemui")

        val perAppMins = mutableMapOf<String, Int>()
        var totalMs = 0L
        for ((pkg, ms) in totalsMs) {
            val mins = (ms / 60_000L).toInt()
            if (mins > 0) {
                perAppMins[pkg] = mins
            }
            if (pkg !in ignoredForTotal) {
                totalMs += ms
            }
        }

        return UsageSummary(
            perAppMinutes = perAppMins,
            totalMinutes = (totalMs / 60_000L).toInt()
        )
    }

    fun getLaunchableInstalledApps(usageMap: Map<String, Int>): List<InstalledAppInfo> {
        val pm = context.packageManager
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val activities = pm.queryIntentActivities(intent, 0)
        val homePkgs = getHomeLauncherPackages()
        val seen = mutableSetOf<String>()
        val result = mutableListOf<InstalledAppInfo>()

        for (ri in activities) {
            val pkg = ri.activityInfo?.packageName ?: continue
            if (pkg == context.packageName || pkg in homePkgs || !seen.add(pkg)) continue
            val label = ri.loadLabel(pm)?.toString()?.takeIf { it.isNotBlank() } ?: pkg
            result.add(
                InstalledAppInfo(
                    packageName = pkg,
                    label = label,
                    todayMinutes = usageMap[pkg] ?: 0
                )
            )
        }
        return result.sortedBy { it.label.lowercase() }
    }
}
