package com.kidguard.agent.data

import android.content.Context
import android.os.Build
import android.util.Log
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.database.DataSnapshot
import com.google.firebase.database.DatabaseError
import com.google.firebase.database.DatabaseReference
import com.google.firebase.database.FirebaseDatabase
import com.google.firebase.database.ValueEventListener
import com.kidguard.agent.model.AppRule
import com.kidguard.agent.model.DeviceCommands
import com.kidguard.agent.model.FirebaseConfig
import com.kidguard.agent.model.InstalledAppInfo
import com.kidguard.agent.model.LockSchedule
import com.kidguard.agent.model.PolicySnapshot

class FirebaseSyncManager(
    private val context: Context,
    private val store: PrefsStore,
    private val onPolicyChanged: (PolicySnapshot) -> Unit,
    private val onConnectionChanged: (Boolean, String) -> Unit
) {
    companion object {
        private const val TAG = "KidGuardSync"
        private const val APP_NAME = "kidguard_app"
    }

    private var firebaseApp: FirebaseApp? = null
    private var auth: FirebaseAuth? = null
    private var database: FirebaseDatabase? = null
    private var uid: String? = null

    private var deviceRef: DatabaseReference? = null
    private var pinRef: DatabaseReference? = null
    private var connectedRef: DatabaseReference? = null
    private var deviceListener: ValueEventListener? = null
    private var pinListener: ValueEventListener? = null
    private var connectedListener: ValueEventListener? = null
    private var lastConnectAttemptAt: Long = 0L

    @Volatile
    var currentPolicy: PolicySnapshot = store.loadPolicySnapshot()
        private set

    @Volatile
    var isConnected: Boolean = false
        private set

    fun start(onSignInResult: ((Boolean, String) -> Unit)? = null) {
        val cfg = store.getFirebaseConfig()
        val email = store.parentEmail
        val password = store.parentPassword
        if (cfg == null || email.isBlank() || password.isBlank()) {
            onConnectionChanged(false, "Not paired yet")
            onSignInResult?.invoke(false, "Missing pairing code or credentials")
            return
        }

        try {
            val app = getOrInitApp(cfg)
            firebaseApp = app
            auth = FirebaseAuth.getInstance(app)
            val db = FirebaseDatabase.getInstance(app)
            try {
                db.setPersistenceEnabled(true)
            } catch (_: Exception) {
                // Already enabled on this instance
            }
            database = db

            val existingUser = auth?.currentUser
            if (existingUser != null && existingUser.email.equals(email, ignoreCase = true)) {
                uid = existingUser.uid
                attachListeners()
                onSignInResult?.invoke(true, "Connected")
            } else {
                auth?.signInWithEmailAndPassword(email, password)
                    ?.addOnSuccessListener { result ->
                        uid = result.user?.uid
                        attachListeners()
                        onSignInResult?.invoke(true, "Signed in & connected")
                    }
                    ?.addOnFailureListener { e ->
                        Log.e(TAG, "Sign-in failed", e)
                        isConnected = false
                        onConnectionChanged(false, "Sign-in failed: ${e.message}")
                        onSignInResult?.invoke(false, e.message ?: "Sign-in failed")
                    }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Firebase init failed", e)
            onConnectionChanged(false, "Init error: ${e.message}")
            onSignInResult?.invoke(false, e.message ?: "Init failed")
        }
    }

    private fun getOrInitApp(cfg: FirebaseConfig): FirebaseApp {
        FirebaseApp.getApps(context).firstOrNull { it.name == APP_NAME }?.let { return it }
        val options = FirebaseOptions.Builder()
            .setApiKey(cfg.apiKey)
            .setApplicationId(cfg.appId)
            .setDatabaseUrl(cfg.databaseURL)
            .setProjectId(cfg.projectId)
            .build()
        return FirebaseApp.initializeApp(context, options, APP_NAME)
    }

    private fun attachListeners() {
        detachListeners()
        val userId = uid ?: return
        val db = database ?: return
        val devId = store.deviceId

        val dRef = db.getReference("users/$userId/devices/$devId")
        val pRef = db.getReference("users/$userId/settings/parentPin")
        val cRef = db.getReference(".info/connected")
        deviceRef = dRef
        pinRef = pRef
        connectedRef = cRef

        try {
            dRef.keepSynced(true)
            pRef.keepSynced(true)
        } catch (_: Exception) {}

        val infoRef = dRef.child("info")
        connectedListener = object : ValueEventListener {
            override fun onDataChange(snapshot: DataSnapshot) {
                val connected = snapshot.getValue(Boolean::class.java) ?: false
                isConnected = connected
                if (connected) {
                    infoRef.child("online").onDisconnect().setValue(false)
                    infoRef.updateChildren(
                        mapOf(
                            "name" to store.deviceName,
                            "mode" to store.deviceMode,
                            "model" to "${Build.MANUFACTURER} ${Build.MODEL}".trim(),
                            "online" to true,
                            "lastSeen" to System.currentTimeMillis()
                        )
                    )
                    onConnectionChanged(true, "Connected")
                } else {
                    onConnectionChanged(false, "Reconnecting...")
                }
            }

            override fun onCancelled(error: DatabaseError) {
                isConnected = false
            }
        }
        cRef.addValueEventListener(connectedListener!!)

        pinListener = object : ValueEventListener {
            override fun onDataChange(snapshot: DataSnapshot) {
                val pin = snapshot.getValue(String::class.java)
                if (!pin.isNullOrBlank()) {
                    currentPolicy = currentPolicy.copy(parentPin = pin)
                    store.savePolicySnapshot(currentPolicy)
                    onPolicyChanged(currentPolicy)
                }
            }

            override fun onCancelled(error: DatabaseError) {
                Log.w(TAG, "PIN listener cancelled: ${error.message}")
            }
        }
        pRef.addValueEventListener(pinListener!!)

        deviceListener = object : ValueEventListener {
            override fun onDataChange(snapshot: DataSnapshot) {
                isConnected = true
                onConnectionChanged(true, "Connected")

                val infoSnap = snapshot.child("info")
                val remoteMode = infoSnap.child("mode").getValue(String::class.java)
                if (!remoteMode.isNullOrBlank()) {
                    store.deviceMode = remoteMode
                }
                val remoteName = infoSnap.child("name").getValue(String::class.java)
                if (!remoteName.isNullOrBlank()) {
                    store.deviceName = remoteName
                }

                val cmdSnap = snapshot.child("commands")
                val commands = DeviceCommands(
                    manualLocked = cmdSnap.child("manualLocked").getValue(Boolean::class.java) ?: false,
                    lockTriggerAt = cmdSnap.child("lockTriggerAt").getValue(Long::class.java) ?: 0L,
                    kidSessionActive = cmdSnap.child("kidSessionActive").getValue(Boolean::class.java) ?: false,
                    kidSessionEndsAt = cmdSnap.child("kidSessionEndsAt").getValue(Long::class.java) ?: 0L,
                    kidSessionExpiredLock = cmdSnap.child("kidSessionExpiredLock").getValue(Boolean::class.java) ?: false,
                    sessionStartedAt = cmdSnap.child("sessionStartedAt").getValue(Long::class.java) ?: 0L,
                    overrideUntil = cmdSnap.child("overrideUntil").getValue(Long::class.java) ?: 0L,
                    alertMessage = cmdSnap.child("alertMessage").getValue(String::class.java) ?: "",
                    alertAt = cmdSnap.child("alertAt").getValue(Long::class.java) ?: 0L,
                    protectSettings = cmdSnap.child("protectSettings").getValue(Boolean::class.java) ?: false,
                    dailyTotalLimitMinutes = (cmdSnap.child("dailyTotalLimitMinutes").getValue(Long::class.java) ?: 0L).toInt(),
                    allowCallsWhileLocked = cmdSnap.child("allowCallsWhileLocked").getValue(Boolean::class.java) ?: true,
                    allowWhatsAppWhileLocked = cmdSnap.child("allowWhatsAppWhileLocked").getValue(Boolean::class.java) ?: true
                )

                val schedules = mutableListOf<LockSchedule>()
                for (child in snapshot.child("schedules").children) {
                    val days = mutableListOf<Int>()
                    for (d in child.child("days").children) {
                        d.getValue(Long::class.java)?.toInt()?.let { days.add(it) }
                    }
                    schedules.add(
                        LockSchedule(
                            id = child.key ?: "",
                            name = child.child("name").getValue(String::class.java) ?: "Schedule",
                            enabled = child.child("enabled").getValue(Boolean::class.java) ?: true,
                            startTime = child.child("startTime").getValue(String::class.java) ?: "21:00",
                            endTime = child.child("endTime").getValue(String::class.java) ?: "07:00",
                            days = if (days.isEmpty()) listOf(1, 2, 3, 4, 5, 6, 7) else days
                        )
                    )
                }

                val appRules = mutableMapOf<String, AppRule>()
                for (child in snapshot.child("appRules").children) {
                    val pkg = child.child("packageName").getValue(String::class.java) ?: continue
                    val blocked = child.child("blocked").getValue(Boolean::class.java) ?: false
                    val limit = (child.child("dailyLimitMinutes").getValue(Long::class.java) ?: 0L).toInt()
                    appRules[pkg] = AppRule(packageName = pkg, blocked = blocked, dailyLimitMinutes = limit)
                }

                currentPolicy = currentPolicy.copy(
                    mode = store.deviceMode,
                    commands = commands,
                    schedules = schedules,
                    appRules = appRules
                )
                store.savePolicySnapshot(currentPolicy)
                onPolicyChanged(currentPolicy)
            }

            override fun onCancelled(error: DatabaseError) {
                isConnected = false
                onConnectionChanged(false, "Sync error: ${error.message}")
            }
        }
        dRef.addValueEventListener(deviceListener!!)
    }

    fun ensureConnected() {
        if (!store.isPaired()) return
        val now = System.currentTimeMillis()
        if (now - lastConnectAttemptAt < 10_000L) return
        lastConnectAttemptAt = now

        val db = database
        val user = auth?.currentUser
        if (db == null || user == null || deviceListener == null) {
            start()
        } else {
            try {
                db.goOnline()
                user.getIdToken(false)
            } catch (_: Exception) {
                start()
            }
        }
    }

    fun updateHeartbeat(
        batteryPct: Int,
        currentPkg: String,
        currentLabel: String,
        todayTotalMinutes: Int,
        lockState: String,
        lockReason: String,
        appVersion: String,
        permAccessibility: Boolean,
        permUsage: Boolean,
        permOverlay: Boolean
    ) {
        val ref = deviceRef?.child("info") ?: return
        ref.updateChildren(
            mapOf(
                "name" to store.deviceName,
                "mode" to store.deviceMode,
                "model" to "${Build.MANUFACTURER} ${Build.MODEL}".trim(),
                "appVersion" to appVersion,
                "permAccessibility" to permAccessibility,
                "permUsage" to permUsage,
                "permOverlay" to permOverlay,
                "online" to true,
                "lastSeen" to System.currentTimeMillis(),
                "battery" to batteryPct,
                "currentApp" to currentPkg,
                "currentAppLabel" to currentLabel,
                "todayTotalMinutes" to todayTotalMinutes,
                "lockState" to lockState,
                "lockReason" to lockReason
            )
        )
    }

    fun clearRemoteOverride() {
        deviceRef?.child("commands")?.updateChildren(mapOf("overrideUntil" to 0L))
    }

    fun uploadInstalledApps(apps: List<InstalledAppInfo>) {
        val ref = deviceRef?.child("installedApps") ?: return
        val map = mutableMapOf<String, Any>()
        for (app in apps) {
            val key = PolicySnapshot.sanitizeKey(app.packageName)
            map[key] = mapOf(
                "packageName" to app.packageName,
                "label" to app.label,
                "todayMinutes" to app.todayMinutes
            )
        }
        ref.setValue(map)
    }

    fun updateSingleAppUsage(packageName: String, label: String, todayMinutes: Int) {
        if (packageName.isBlank()) return
        val key = PolicySnapshot.sanitizeKey(packageName)
        deviceRef?.child("installedApps")?.child(key)?.updateChildren(
            mapOf(
                "packageName" to packageName,
                "label" to label,
                "todayMinutes" to todayMinutes
            )
        )
    }

    fun startLocalKidSession(durationMinutes: Int) {
        val now = System.currentTimeMillis()
        val endsAt = if (durationMinutes > 0) now + durationMinutes * 60_000L else 0L
        store.localOverrideUntil = 0L
        store.lastHandledSessionStartAt = now
        val updatedCmd = currentPolicy.commands.copy(
            kidSessionActive = true,
            kidSessionEndsAt = endsAt,
            kidSessionExpiredLock = false,
            sessionStartedAt = now,
            overrideUntil = 0L,
            manualLocked = false
        )
        currentPolicy = currentPolicy.copy(commands = updatedCmd)
        store.savePolicySnapshot(currentPolicy)
        onPolicyChanged(currentPolicy)

        deviceRef?.child("commands")?.updateChildren(
            mapOf(
                "kidSessionActive" to true,
                "kidSessionEndsAt" to endsAt,
                "kidSessionExpiredLock" to false,
                "sessionStartedAt" to now,
                "overrideUntil" to 0L,
                "manualLocked" to false
            )
        )
    }

    fun markKidSessionExpiredLocked() {
        val updatedCmd = currentPolicy.commands.copy(kidSessionExpiredLock = true)
        currentPolicy = currentPolicy.copy(commands = updatedCmd)
        store.savePolicySnapshot(currentPolicy)
        deviceRef?.child("commands")?.updateChildren(
            mapOf("kidSessionExpiredLock" to true)
        )
    }

    fun handleParentPinUnlock() {
        val now = System.currentTimeMillis()
        val isParentDevice = currentPolicy.mode == "parent"
        val updatedCmd = if (isParentDevice) {
            // Ending Kid Session on Parent Phone already disables all rules; no grace window needed
            store.localOverrideUntil = 0L
            currentPolicy.commands.copy(
                manualLocked = false,
                kidSessionActive = false,
                kidSessionEndsAt = 0L,
                kidSessionExpiredLock = false,
                overrideUntil = 0L
            )
        } else {
            store.localOverrideUntil = now + 15 * 60_000L
            currentPolicy.commands.copy(
                manualLocked = false,
                overrideUntil = now + 15 * 60_000L
            )
        }
        currentPolicy = currentPolicy.copy(commands = updatedCmd)
        store.savePolicySnapshot(currentPolicy)
        onPolicyChanged(currentPolicy)

        val updates = mutableMapOf<String, Any>(
            "manualLocked" to false,
            "overrideUntil" to if (isParentDevice) 0L else (now + 15 * 60_000L)
        )
        if (isParentDevice) {
            updates["kidSessionActive"] = false
            updates["kidSessionEndsAt"] = 0L
            updates["kidSessionExpiredLock"] = false
        }
        deviceRef?.child("commands")?.updateChildren(updates)
    }

    fun detachListeners() {
        deviceListener?.let { deviceRef?.removeEventListener(it) }
        pinListener?.let { pinRef?.removeEventListener(it) }
        connectedListener?.let { connectedRef?.removeEventListener(it) }
        deviceListener = null
        pinListener = null
        connectedListener = null
    }

    fun stop() {
        deviceRef?.child("info/online")?.setValue(false)
        detachListeners()
        isConnected = false
    }
}
