package com.kidguard.agent.data

import android.content.Context
import android.util.Base64
import com.kidguard.agent.model.AppRule
import com.kidguard.agent.model.DeviceCommands
import com.kidguard.agent.model.FirebaseConfig
import com.kidguard.agent.model.LockSchedule
import com.kidguard.agent.model.PolicySnapshot
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

class PrefsStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("kidguard_prefs", Context.MODE_PRIVATE)

    var deviceId: String
        get() {
            var id = prefs.getString("device_id", null)
            if (id.isNullOrBlank()) {
                id = "dev_" + UUID.randomUUID().toString().replace("-", "").take(10)
                prefs.edit().putString("device_id", id).apply()
            }
            return id
        }
        set(value) = prefs.edit().putString("device_id", value).apply()

    var deviceName: String
        get() = prefs.getString("device_name", android.os.Build.MODEL ?: "Android Phone") ?: "Android Phone"
        set(value) = prefs.edit().putString("device_name", value).apply()

    var deviceMode: String
        get() = prefs.getString("device_mode", "kid") ?: "kid"
        set(value) = prefs.edit().putString("device_mode", value).apply()

    var parentEmail: String
        get() = prefs.getString("parent_email", "") ?: ""
        set(value) = prefs.edit().putString("parent_email", value).apply()

    var parentPassword: String
        get() = prefs.getString("parent_password", "") ?: ""
        set(value) = prefs.edit().putString("parent_password", value).apply()

    var lastHandledLockTriggerAt: Long
        get() = prefs.getLong("last_lock_trigger", 0L)
        set(value) = prefs.edit().putLong("last_lock_trigger", value).apply()

    var lastHandledAlertAt: Long
        get() = prefs.getLong("last_alert_at", 0L)
        set(value) = prefs.edit().putLong("last_alert_at", value).apply()

    var localOverrideUntil: Long
        get() = prefs.getLong("local_override_until", 0L)
        set(value) = prefs.edit().putLong("local_override_until", value).apply()

    var lastHandledSessionStartAt: Long
        get() = prefs.getLong("last_session_start_at", 0L)
        set(value) = prefs.edit().putLong("last_session_start_at", value).apply()

    fun saveFirebaseConfig(config: FirebaseConfig) {
        val obj = JSONObject().apply {
            put("apiKey", config.apiKey)
            put("databaseURL", config.databaseURL)
            put("projectId", config.projectId)
            put("appId", config.appId)
        }
        prefs.edit().putString("firebase_config", obj.toString()).apply()
    }

    fun getFirebaseConfig(): FirebaseConfig? {
        val raw = prefs.getString("firebase_config", null) ?: return null
        return try {
            val obj = JSONObject(raw)
            FirebaseConfig(
                apiKey = obj.getString("apiKey"),
                databaseURL = obj.getString("databaseURL"),
                projectId = obj.getString("projectId"),
                appId = obj.getString("appId")
            )
        } catch (_: Exception) {
            null
        }
    }

    fun isPaired(): Boolean {
        return getFirebaseConfig() != null && parentEmail.isNotBlank() && parentPassword.isNotBlank()
    }

    fun clearPairing() {
        prefs.edit()
            .remove("firebase_config")
            .remove("parent_email")
            .remove("parent_password")
            .remove("policy_snapshot")
            .apply()
    }

    fun savePolicySnapshot(snapshot: PolicySnapshot) {
        val root = JSONObject().apply {
            put("mode", snapshot.mode)
            put("parentPin", snapshot.parentPin)
            put("commands", JSONObject().apply {
                put("manualLocked", snapshot.commands.manualLocked)
                put("lockTriggerAt", snapshot.commands.lockTriggerAt)
                put("kidSessionActive", snapshot.commands.kidSessionActive)
                put("kidSessionEndsAt", snapshot.commands.kidSessionEndsAt)
                put("kidSessionExpiredLock", snapshot.commands.kidSessionExpiredLock)
                put("sessionStartedAt", snapshot.commands.sessionStartedAt)
                put("overrideUntil", snapshot.commands.overrideUntil)
                put("alertMessage", snapshot.commands.alertMessage)
                put("alertAt", snapshot.commands.alertAt)
                put("protectSettings", snapshot.commands.protectSettings)
                put("dailyTotalLimitMinutes", snapshot.commands.dailyTotalLimitMinutes)
                put("allowCallsWhileLocked", snapshot.commands.allowCallsWhileLocked)
                put("allowWhatsAppWhileLocked", snapshot.commands.allowWhatsAppWhileLocked)
            })
            val schedArr = JSONArray()
            snapshot.schedules.forEach { s ->
                schedArr.put(JSONObject().apply {
                    put("id", s.id)
                    put("name", s.name)
                    put("enabled", s.enabled)
                    put("startTime", s.startTime)
                    put("endTime", s.endTime)
                    val dArr = JSONArray()
                    s.days.forEach { dArr.put(it) }
                    put("days", dArr)
                })
            }
            put("schedules", schedArr)

            val rulesObj = JSONObject()
            snapshot.appRules.forEach { (pkg, rule) ->
                rulesObj.put(pkg, JSONObject().apply {
                    put("packageName", rule.packageName)
                    put("blocked", rule.blocked)
                    put("dailyLimitMinutes", rule.dailyLimitMinutes)
                })
            }
            put("appRules", rulesObj)
        }
        prefs.edit().putString("policy_snapshot", root.toString()).apply()
    }

    fun loadPolicySnapshot(): PolicySnapshot {
        val raw = prefs.getString("policy_snapshot", null)
            ?: return PolicySnapshot(mode = deviceMode)
        return try {
            val root = JSONObject(raw)
            val c = root.optJSONObject("commands") ?: JSONObject()
            val commands = DeviceCommands(
                manualLocked = c.optBoolean("manualLocked", false),
                lockTriggerAt = c.optLong("lockTriggerAt", 0L),
                kidSessionActive = c.optBoolean("kidSessionActive", false),
                kidSessionEndsAt = c.optLong("kidSessionEndsAt", 0L),
                kidSessionExpiredLock = c.optBoolean("kidSessionExpiredLock", false),
                sessionStartedAt = c.optLong("sessionStartedAt", 0L),
                overrideUntil = c.optLong("overrideUntil", 0L),
                alertMessage = c.optString("alertMessage", ""),
                alertAt = c.optLong("alertAt", 0L),
                protectSettings = c.optBoolean("protectSettings", false),
                dailyTotalLimitMinutes = c.optInt("dailyTotalLimitMinutes", 0),
                allowCallsWhileLocked = c.optBoolean("allowCallsWhileLocked", true),
                allowWhatsAppWhileLocked = c.optBoolean("allowWhatsAppWhileLocked", true)
            )
            val schedules = mutableListOf<LockSchedule>()
            val sArr = root.optJSONArray("schedules") ?: JSONArray()
            for (i in 0 until sArr.length()) {
                val o = sArr.getJSONObject(i)
                val dArr = o.optJSONArray("days") ?: JSONArray()
                val days = mutableListOf<Int>()
                for (j in 0 until dArr.length()) days.add(dArr.getInt(j))
                schedules.add(
                    LockSchedule(
                        id = o.optString("id"),
                        name = o.optString("name", "Schedule"),
                        enabled = o.optBoolean("enabled", true),
                        startTime = o.optString("startTime", "21:00"),
                        endTime = o.optString("endTime", "07:00"),
                        days = if (days.isEmpty()) listOf(1, 2, 3, 4, 5, 6, 7) else days
                    )
                )
            }
            val appRules = mutableMapOf<String, AppRule>()
            val rObj = root.optJSONObject("appRules") ?: JSONObject()
            val keys = rObj.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                val ro = rObj.getJSONObject(k)
                val pkg = ro.optString("packageName", k)
                appRules[pkg] = AppRule(
                    packageName = pkg,
                    blocked = ro.optBoolean("blocked", false),
                    dailyLimitMinutes = ro.optInt("dailyLimitMinutes", 0)
                )
            }
            PolicySnapshot(
                mode = root.optString("mode", deviceMode),
                parentPin = root.optString("parentPin", "1234"),
                commands = commands,
                schedules = schedules,
                appRules = appRules
            )
        } catch (_: Exception) {
            PolicySnapshot(mode = deviceMode)
        }
    }

    companion object {
        fun decodePairingCode(code: String): FirebaseConfig {
            val cleaned = code.trim()
            val jsonStr = if (cleaned.startsWith("{")) {
                cleaned
            } else {
                String(Base64.decode(cleaned, Base64.DEFAULT), Charsets.UTF_8)
            }
            val obj = JSONObject(jsonStr)
            return FirebaseConfig(
                apiKey = obj.getString("apiKey"),
                databaseURL = obj.getString("databaseURL"),
                projectId = obj.getString("projectId"),
                appId = obj.getString("appId")
            )
        }
    }
}
