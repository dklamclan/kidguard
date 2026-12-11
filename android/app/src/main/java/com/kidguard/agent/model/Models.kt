package com.kidguard.agent.model

data class FirebaseConfig(
    val apiKey: String,
    val databaseURL: String,
    val projectId: String,
    val appId: String
)

data class DeviceCommands(
    val manualLocked: Boolean = false,
    val lockTriggerAt: Long = 0L,
    val kidSessionActive: Boolean = false,
    val kidSessionEndsAt: Long = 0L,
    val kidSessionExpiredLock: Boolean = false,
    val sessionStartedAt: Long = 0L,
    val overrideUntil: Long = 0L,
    val alertMessage: String = "",
    val alertAt: Long = 0L,
    val protectSettings: Boolean = false,
    val dailyTotalLimitMinutes: Int = 0,
    val allowCallsWhileLocked: Boolean = true,
    val allowWhatsAppWhileLocked: Boolean = true
)

data class LockSchedule(
    val id: String = "",
    val name: String = "Schedule",
    val enabled: Boolean = true,
    val startTime: String = "21:00",
    val endTime: String = "07:00",
    val days: List<Int> = listOf(1, 2, 3, 4, 5, 6, 7)
)

data class AppRule(
    val packageName: String = "",
    val blocked: Boolean = false,
    val dailyLimitMinutes: Int = 0
)

data class InstalledAppInfo(
    val packageName: String,
    val label: String,
    val todayMinutes: Int
)

data class PolicySnapshot(
    val mode: String = "kid", // "kid" or "parent"
    val parentPin: String = "1234",
    val commands: DeviceCommands = DeviceCommands(),
    val schedules: List<LockSchedule> = emptyList(),
    val appRules: Map<String, AppRule> = emptyMap()
) {
    companion object {
        fun sanitizeKey(pkg: String): String {
            return pkg.replace(Regex("[.#$\\[\\]/]"), "_")
        }
    }
}
