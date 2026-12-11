package com.kidguard.agent.policy

import com.kidguard.agent.model.LockSchedule
import com.kidguard.agent.model.PolicySnapshot
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZonedDateTime

data class DeviceLockDecision(
    val locked: Boolean,
    val reason: String = "",
    val sessionJustExpired: Boolean = false
)

data class AppBlockDecision(
    val blocked: Boolean,
    val reason: String = ""
)

object PolicyEvaluator {

    val WHATSAPP_PACKAGES = setOf(
        "com.whatsapp",
        "com.whatsapp.w4b"
    )

    private val ALWAYS_ALLOWED_PACKAGES = setOf(
        "com.kidguard.agent",
        "com.android.systemui",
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
        "com.google.android.permissioncontroller",
        "com.android.permissioncontroller",
        "com.android.packageinstaller",
        "com.google.android.packageinstaller"
    )

    fun isAllowedWhileLocked(
        policy: PolicySnapshot,
        packageName: String,
        dialerPackages: Set<String>
    ): Boolean {
        if (packageName.isBlank()) return false
        if (policy.commands.allowCallsWhileLocked && packageName in dialerPackages) {
            return true
        }
        if (policy.commands.allowWhatsAppWhileLocked && packageName in WHATSAPP_PACKAGES) {
            return true
        }
        return false
    }

    private val SETTINGS_PACKAGES = setOf(
        "com.android.settings",
        "com.samsung.android.settings"
    )

    fun isEnforcementActive(policy: PolicySnapshot, nowMillis: Long): Boolean {
        val cmd = policy.commands
        if (policy.mode != "parent") {
            return true
        }
        // On Parent's phone, rules ONLY apply during manual lock or an active/expired Kid Session
        return cmd.manualLocked || cmd.kidSessionActive || cmd.kidSessionExpiredLock
    }

    fun evaluateDeviceLock(
        policy: PolicySnapshot,
        todayTotalMinutes: Int,
        localOverrideUntil: Long,
        nowMillis: Long = System.currentTimeMillis(),
        zonedNow: ZonedDateTime = ZonedDateTime.now()
    ): DeviceLockDecision {
        val cmd = policy.commands
        val effectiveOverrideUntil = maxOf(cmd.overrideUntil, localOverrideUntil)

        // 1. Manual remote lock always takes priority (even on Parent's phone!)
        if (cmd.manualLocked) {
            return DeviceLockDecision(true, "Locked by Parent")
        }

        // If on Parent's phone and no Kid Session is active/expired, stay unlocked
        if (!isEnforcementActive(policy, nowMillis)) {
            return DeviceLockDecision(false)
        }

        // 2. Parent's phone Kid Session timer expiration
        if (policy.mode == "parent") {
            if (cmd.kidSessionExpiredLock) {
                return DeviceLockDecision(true, "Kid Session Time's Up")
            }
            if (cmd.kidSessionActive && cmd.kidSessionEndsAt > 0L && nowMillis >= cmd.kidSessionEndsAt) {
                return DeviceLockDecision(true, "Kid Session Time's Up", sessionJustExpired = true)
            }
        }

        // Parent override grace window bypasses schedules & daily total limit
        if (nowMillis < effectiveOverrideUntil) {
            return DeviceLockDecision(false)
        }

        // 3. Active lock schedule
        for (schedule in policy.schedules) {
            if (schedule.enabled && isScheduleActiveNow(schedule, zonedNow)) {
                return DeviceLockDecision(
                    true,
                    "${schedule.name} (${schedule.startTime} – ${schedule.endTime})"
                )
            }
        }

        // 4. Total daily screen time limit
        if (cmd.dailyTotalLimitMinutes > 0 && todayTotalMinutes >= cmd.dailyTotalLimitMinutes) {
            return DeviceLockDecision(
                true,
                "Daily limit reached (${cmd.dailyTotalLimitMinutes} min)"
            )
        }

        return DeviceLockDecision(false)
    }

    fun evaluateAppBlock(
        policy: PolicySnapshot,
        packageName: String,
        appTodayMinutes: Int,
        homePackages: Set<String>,
        localOverrideUntil: Long,
        nowMillis: Long = System.currentTimeMillis()
    ): AppBlockDecision {
        if (packageName.isBlank()) return AppBlockDecision(false)
        if (packageName in ALWAYS_ALLOWED_PACKAGES || packageName in homePackages) {
            return AppBlockDecision(false)
        }

        if (!isEnforcementActive(policy, nowMillis)) {
            return AppBlockDecision(false)
        }

        // Optional Settings protection (never bypassed by grace window)
        if (policy.commands.protectSettings && packageName in SETTINGS_PACKAGES) {
            return AppBlockDecision(true, "Android Settings is protected by Parent")
        }

        val rule = policy.appRules[packageName] ?: return AppBlockDecision(false)
        // Explicitly blocked apps stay blocked even during +15m screen-time grace periods
        if (rule.blocked) {
            return AppBlockDecision(true, "Blocked by Parent")
        }

        val effectiveOverrideUntil = maxOf(policy.commands.overrideUntil, localOverrideUntil)
        if (nowMillis < effectiveOverrideUntil) {
            return AppBlockDecision(false)
        }

        if (rule.dailyLimitMinutes > 0 && appTodayMinutes >= rule.dailyLimitMinutes) {
            return AppBlockDecision(true, "Daily limit reached (${rule.dailyLimitMinutes} min)")
        }

        return AppBlockDecision(false)
    }

    fun isScheduleActiveNow(schedule: LockSchedule, zonedNow: ZonedDateTime): Boolean {
        val start = parseTime(schedule.startTime) ?: return false
        val end = parseTime(schedule.endTime) ?: return false
        val currentTime = zonedNow.toLocalTime()
        val todayDay = zonedNow.dayOfWeek.value // 1=Mon .. 7=Sun
        val yesterdayDay = LocalDate.from(zonedNow).minusDays(1).dayOfWeek.value

        return if (start <= end) {
            todayDay in schedule.days && !currentTime.isBefore(start) && currentTime.isBefore(end)
        } else {
            // Overnight schedule (e.g., 21:00 to 07:00)
            (todayDay in schedule.days && !currentTime.isBefore(start)) ||
                (yesterdayDay in schedule.days && currentTime.isBefore(end))
        }
    }

    private fun parseTime(str: String): LocalTime? {
        return try {
            val parts = str.trim().split(":")
            if (parts.size < 2) return null
            LocalTime.of(parts[0].toInt(), parts[1].toInt())
        } catch (_: Exception) {
            null
        }
    }
}
