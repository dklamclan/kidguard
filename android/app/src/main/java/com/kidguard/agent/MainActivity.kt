package com.kidguard.agent

import android.Manifest
import android.app.AlertDialog
import android.app.admin.DevicePolicyManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.text.InputType
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import com.kidguard.agent.data.PrefsStore
import com.kidguard.agent.service.AppBlockerAccessibilityService
import com.kidguard.agent.service.GuardForegroundService
import com.kidguard.agent.service.KidGuardDeviceAdminReceiver
import com.kidguard.agent.usage.UsageTracker

class MainActivity : AppCompatActivity() {

    private lateinit var store: PrefsStore
    private lateinit var usageTracker: UsageTracker

    private lateinit var statusSubtitle: TextView
    private lateinit var parentSessionCard: LinearLayout
    private lateinit var localSessionStatus: TextView
    private lateinit var btnEndLocalSession: Button
    private lateinit var pairingFormCard: LinearLayout
    private lateinit var pairedInfoCard: LinearLayout
    private lateinit var pairedDetailsText: TextView

    private lateinit var btnPermNotif: Button
    private lateinit var btnPermOverlay: Button
    private lateinit var btnPermUsage: Button
    private lateinit var btnPermAccessibility: Button
    private lateinit var btnPermAdmin: Button
    private lateinit var btnPermBattery: Button

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        store = PrefsStore(this)
        usageTracker = UsageTracker(this)

        statusSubtitle = findViewById(R.id.statusSubtitle)
        parentSessionCard = findViewById(R.id.parentSessionCard)
        localSessionStatus = findViewById(R.id.localSessionStatus)
        btnEndLocalSession = findViewById(R.id.btnEndLocalSession)
        pairingFormCard = findViewById(R.id.pairingFormCard)
        pairedInfoCard = findViewById(R.id.pairedInfoCard)
        pairedDetailsText = findViewById(R.id.pairedDetailsText)

        btnPermNotif = findViewById(R.id.btnPermNotif)
        btnPermOverlay = findViewById(R.id.btnPermOverlay)
        btnPermUsage = findViewById(R.id.btnPermUsage)
        btnPermAccessibility = findViewById(R.id.btnPermAccessibility)
        btnPermAdmin = findViewById(R.id.btnPermAdmin)
        btnPermBattery = findViewById(R.id.btnPermBattery)

        val inputDeviceName = findViewById<EditText>(R.id.inputDeviceName)
        inputDeviceName.setText(store.deviceName)

        bindPermissionButtons()
        bindPairingActions()
        bindParentSessionActions()

        if (store.isPaired()) {
            GuardForegroundService.start(this)
        }
    }

    override fun onResume() {
        super.onResume()
        GuardForegroundService.instance?.onStatusListener = {
            runOnUiThread { refreshUI() }
        }
        refreshUI()
    }

    override fun onPause() {
        super.onPause()
        GuardForegroundService.instance?.onStatusListener = null
    }

    private fun bindPermissionButtons() {
        findViewById<Button>(R.id.btnPermRestricted).setOnClickListener {
            val intent = Intent(
                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.parse("package:$packageName")
            )
            startActivity(intent)
        }

        btnPermNotif.setOnClickListener {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                ActivityCompat.requestPermissions(
                    this,
                    arrayOf(Manifest.permission.POST_NOTIFICATIONS),
                    101
                )
            }
        }

        btnPermOverlay.setOnClickListener {
            val intent = Intent(
                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.parse("package:$packageName")
            )
            startActivity(intent)
        }

        btnPermUsage.setOnClickListener {
            try {
                startActivity(
                    Intent(
                        Settings.ACTION_USAGE_ACCESS_SETTINGS,
                        Uri.parse("package:$packageName")
                    )
                )
            } catch (_: Exception) {
                startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS))
            }
        }

        btnPermAccessibility.setOnClickListener {
            AlertDialog.Builder(this)
                .setTitle("Enable Accessibility Service")
                .setMessage(
                    "1. If greyed out/denied, tap '0. Open App Info → Allow Restricted Settings' first.\n\n" +
                        "2. On phones with General / Vision / Hearing / Physical tabs:\n" +
                        "   Tap General → Downloaded apps (or Installed apps) → KidGuard App & Screen Guard → Turn ON."
                )
                .setPositiveButton("Open Accessibility") { _, _ ->
                    startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                }
                .setNegativeButton("Cancel", null)
                .show()
        }

        btnPermAdmin.setOnClickListener {
            val intent = Intent(DevicePolicyManager.ACTION_ADD_DEVICE_ADMIN).apply {
                putExtra(
                    DevicePolicyManager.EXTRA_DEVICE_ADMIN,
                    KidGuardDeviceAdminReceiver.getComponentName(this@MainActivity)
                )
                putExtra(
                    DevicePolicyManager.EXTRA_ADD_EXPLANATION,
                    "Required so parents can remotely lock this device."
                )
            }
            startActivity(intent)
        }

        btnPermBattery.setOnClickListener {
            try {
                val intent = Intent(
                    Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                    Uri.parse("package:$packageName")
                )
                startActivity(intent)
            } catch (_: Exception) {
                startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
            }
        }
    }

    private fun bindPairingActions() {
        findViewById<Button>(R.id.btnPairConnect).setOnClickListener {
            val code = findViewById<EditText>(R.id.inputPairingCode).text.toString().trim()
            val email = findViewById<EditText>(R.id.inputEmail).text.toString().trim()
            val password = findViewById<EditText>(R.id.inputPassword).text.toString()
            val devName = findViewById<EditText>(R.id.inputDeviceName).text.toString().trim()
                .ifBlank { Build.MODEL ?: "Android Phone" }
            val mode = if (findViewById<RadioButton>(R.id.radioModeParent).isChecked) "parent" else "kid"

            if (code.isBlank() || email.isBlank() || password.length < 6) {
                Toast.makeText(this, "Please paste Pairing Code and enter Email + Password", Toast.LENGTH_LONG).show()
                return@setOnClickListener
            }

            try {
                val config = PrefsStore.decodePairingCode(code)
                store.saveFirebaseConfig(config)
                store.parentEmail = email
                store.parentPassword = password
                store.deviceName = devName
                store.deviceMode = mode

                GuardForegroundService.start(this)
                statusSubtitle.text = "Connecting to Firebase..."
                Toast.makeText(this, "Connecting...", Toast.LENGTH_SHORT).show()

                // Reconnect if service was already running
                GuardForegroundService.instance?.reconnectNow { ok, msg ->
                    runOnUiThread {
                        Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
                        refreshUI()
                    }
                }
                refreshUI()
            } catch (e: Exception) {
                Toast.makeText(this, "Invalid Pairing Code: ${e.message}", Toast.LENGTH_LONG).show()
            }
        }

        findViewById<Button>(R.id.btnUnpair).setOnClickListener {
            promptParentPin("Enter Parent PIN to Unpair") { pin ->
                val expectedPin = GuardForegroundService.instance?.getCurrentPolicy()?.parentPin
                    ?: store.loadPolicySnapshot().parentPin
                if (pin == expectedPin) {
                    store.clearPairing()
                    GuardForegroundService.stop(this)
                    Toast.makeText(this, "Device unpaired", Toast.LENGTH_SHORT).show()
                    refreshUI()
                } else {
                    Toast.makeText(this, "Incorrect Parent PIN", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    private fun bindParentSessionActions() {
        findViewById<Button>(R.id.btnStart30).setOnClickListener {
            GuardForegroundService.instance?.startLocalKidSession(30)
            Toast.makeText(this, "30 min Kid Session started!", Toast.LENGTH_SHORT).show()
            refreshUI()
        }
        findViewById<Button>(R.id.btnStart60).setOnClickListener {
            GuardForegroundService.instance?.startLocalKidSession(60)
            Toast.makeText(this, "1 hour Kid Session started!", Toast.LENGTH_SHORT).show()
            refreshUI()
        }
        findViewById<Button>(R.id.btnStartUnlimited).setOnClickListener {
            GuardForegroundService.instance?.startLocalKidSession(0)
            Toast.makeText(this, "Kid Session started (until locked)", Toast.LENGTH_SHORT).show()
            refreshUI()
        }
        btnEndLocalSession.setOnClickListener {
            promptParentPin("Enter Parent PIN to End Kid Session") { pin ->
                val ok = GuardForegroundService.instance?.endLocalKidSessionWithPin(pin) ?: false
                if (ok) {
                    Toast.makeText(this, "Kid Session ended — back to Parent Mode", Toast.LENGTH_SHORT).show()
                    refreshUI()
                } else {
                    Toast.makeText(this, "Incorrect Parent PIN", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    private fun refreshUI() {
        // Permissions status
        val notifOk = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        val overlayOk = Settings.canDrawOverlays(this)
        val usageOk = usageTracker.hasUsagePermission()
        val accOk = AppBlockerAccessibilityService.isEnabled(this)
        val adminOk = KidGuardDeviceAdminReceiver.isAdminActive(this)
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        val batteryOk = pm.isIgnoringBatteryOptimizations(packageName)

        setPermButton(btnPermNotif, notifOk, "Notifications")
        setPermButton(btnPermOverlay, overlayOk, "Display Over Other Apps (Lock Screen)")
        setPermButton(btnPermUsage, usageOk, "Usage Access (Screen Time & Limits)")
        setPermButton(btnPermAccessibility, accOk, "Accessibility Service (App Blocker)")
        setPermButton(btnPermAdmin, adminOk, "Device Admin (Remote Screen Lock)")
        setPermButton(btnPermBattery, batteryOk, "Ignore Battery Optimizations")

        val paired = store.isPaired()
        pairingFormCard.visibility = if (paired) View.GONE else View.VISIBLE
        pairedInfoCard.visibility = if (paired) View.VISIBLE else View.GONE

        if (paired) {
            val svc = GuardForegroundService.instance
            val policy = svc?.getCurrentPolicy() ?: store.loadPolicySnapshot()
            val conn = svc?.connectionStatus ?: "Starting service..."
            val modeText = if (policy.mode == "parent") "My Phone (Borrow Mode)" else "Kid's Phone (Always Managed)"

            statusSubtitle.text = "$conn • $modeText"
            pairedDetailsText.text =
                "Device: ${store.deviceName}\nAccount: ${store.parentEmail}\nMode: $modeText\nDevice ID: ${store.deviceId}"

            if (policy.mode == "parent") {
                parentSessionCard.visibility = View.VISIBLE
                val active = policy.commands.kidSessionActive
                btnEndLocalSession.visibility = if (active) View.VISIBLE else View.GONE
                localSessionStatus.text = if (active) {
                    val endsAt = policy.commands.kidSessionEndsAt
                    if (endsAt > 0L) {
                        val remMin = maxOf(0L, (endsAt - System.currentTimeMillis()) / 60_000L)
                        "Kid Session ACTIVE (~$remMin min left). Blocked apps & timer enforced."
                    } else {
                        "Kid Session ACTIVE (until locked or ended)."
                    }
                } else {
                    "Standby — rules are OFF while you use your phone."
                }
            } else {
                parentSessionCard.visibility = View.GONE
            }
        } else {
            statusSubtitle.text = "Not paired yet — complete Step 1 & Step 2 below"
            parentSessionCard.visibility = View.GONE
        }
    }

    private fun setPermButton(btn: Button, granted: Boolean, title: String) {
        btn.text = if (granted) "✅  $title" else "❌  $title  (Tap to enable)"
    }

    private fun promptParentPin(title: String, onSubmit: (String) -> Unit) {
        val input = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD
            hint = "Parent PIN"
        }
        AlertDialog.Builder(this)
            .setTitle(title)
            .setView(input)
            .setPositiveButton("Confirm") { _, _ ->
                onSubmit(input.text.toString().trim())
            }
            .setNegativeButton("Cancel", null)
            .show()
    }
}
