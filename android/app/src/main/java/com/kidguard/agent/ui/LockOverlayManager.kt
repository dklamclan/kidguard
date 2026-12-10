package com.kidguard.agent.ui

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.GridLayout
import android.widget.LinearLayout
import android.widget.TextView

class LockOverlayManager(
    private val context: Context,
    private val getParentPin: () -> String,
    private val onParentPinVerified: () -> Unit
) {
    private val windowManager = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val mainHandler = Handler(Looper.getMainLooper())

    private var lockView: View? = null
    private var lockReasonText: TextView? = null
    private var pinContainer: LinearLayout? = null
    private var pinDotsText: TextView? = null
    private var pinErrorText: TextView? = null
    private var enteredPin = StringBuilder()

    private var appBlockView: View? = null
    private var alertView: View? = null

    fun canDrawOverlays(): Boolean = Settings.canDrawOverlays(context)

    fun showDeviceLock(reason: String) {
        mainHandler.post {
            if (!canDrawOverlays()) return@post
            dismissAppBlockedInternal()

            if (lockView != null) {
                lockReasonText?.text = reason
                return@post
            }

            enteredPin.clear()
            val root = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                setBackgroundColor(Color.parseColor("#FA0B1120"))
                setPadding(dp(28), dp(48), dp(28), dp(36))
            }

            val icon = TextView(context).apply {
                text = "🔒"
                textSize = 48f
                gravity = Gravity.CENTER
            }
            root.addView(icon)

            val title = TextView(context).apply {
                text = "Phone Locked"
                setTextColor(Color.WHITE)
                textSize = 26f
                typeface = Typeface.DEFAULT_BOLD
                gravity = Gravity.CENTER
                setPadding(0, dp(12), 0, dp(8))
            }
            root.addView(title)

            val reasonTv = TextView(context).apply {
                text = reason
                setTextColor(Color.parseColor("#94A3B8"))
                textSize = 16f
                gravity = Gravity.CENTER
                setPadding(0, 0, 0, dp(24))
            }
            lockReasonText = reasonTv
            root.addView(reasonTv)

            val pinPanel = buildPinPadPanel()
            pinPanel.visibility = View.GONE
            pinContainer = pinPanel
            root.addView(pinPanel)

            val actionRow = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER
                setPadding(0, dp(16), 0, 0)
            }

            val unlockBtn = makeButton("🔑 Parent Unlock", "#3B82F6") {
                enteredPin.clear()
                updatePinDisplay()
                pinErrorText?.text = ""
                pinPanel.visibility = if (pinPanel.visibility == View.VISIBLE) View.GONE else View.VISIBLE
            }
            actionRow.addView(unlockBtn, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { rightMargin = dp(12) })

            val emergencyBtn = makeButton("📞 Emergency", "#334155") {
                try {
                    val dialIntent = Intent(Intent.ACTION_DIAL, Uri.parse("tel:")).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    context.startActivity(dialIntent)
                } catch (_: Exception) {}
            }
            actionRow.addView(emergencyBtn)
            root.addView(actionRow)

            val params = WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                    WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON,
                PixelFormat.TRANSLUCENT
            )

            try {
                windowManager.addView(root, params)
                lockView = root
            } catch (_: Exception) {}
        }
    }

    fun dismissDeviceLock() {
        mainHandler.post {
            lockView?.let {
                try { windowManager.removeView(it) } catch (_: Exception) {}
            }
            lockView = null
            lockReasonText = null
            pinContainer = null
            pinDotsText = null
            pinErrorText = null
            enteredPin.clear()
        }
    }

    fun showAppBlocked(appLabel: String, reason: String) {
        mainHandler.post {
            if (!canDrawOverlays() || lockView != null) return@post
            dismissAppBlockedInternal()

            val root = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                setBackgroundColor(Color.parseColor("#E60B1120"))
                setPadding(dp(28), dp(36), dp(28), dp(36))
            }

            val card = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                background = roundedBg("#111827", "#334155", 16)
                setPadding(dp(24), dp(24), dp(24), dp(24))
            }

            card.addView(TextView(context).apply {
                text = "⛔"
                textSize = 40f
                gravity = Gravity.CENTER
            })
            card.addView(TextView(context).apply {
                text = "$appLabel is Restricted"
                setTextColor(Color.WHITE)
                textSize = 20f
                typeface = Typeface.DEFAULT_BOLD
                gravity = Gravity.CENTER
                setPadding(0, dp(10), 0, dp(6))
            })
            card.addView(TextView(context).apply {
                text = reason
                setTextColor(Color.parseColor("#94A3B8"))
                textSize = 15f
                gravity = Gravity.CENTER
                setPadding(0, 0, 0, dp(20))
            })
            card.addView(makeButton("OK, Go Back", "#3B82F6") {
                dismissAppBlockedInternal()
            })

            root.addView(card, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ))

            val params = WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT
            )

            try {
                windowManager.addView(root, params)
                appBlockView = root
            } catch (_: Exception) {}
        }
    }

    fun showParentMessage(message: String) {
        mainHandler.post {
            if (!canDrawOverlays()) return@post
            dismissAlertInternal()

            val card = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                background = roundedBg("#1E293B", "#3B82F6", 16)
                setPadding(dp(20), dp(18), dp(20), dp(18))
            }

            card.addView(TextView(context).apply {
                text = "💬 Message from Parent"
                setTextColor(Color.parseColor("#93C5FD"))
                textSize = 14f
                typeface = Typeface.DEFAULT_BOLD
            })
            card.addView(TextView(context).apply {
                text = message
                setTextColor(Color.WHITE)
                textSize = 18f
                gravity = Gravity.CENTER
                setPadding(0, dp(10), 0, dp(16))
            })
            card.addView(makeButton("Got it", "#3B82F6") {
                dismissAlertInternal()
            })

            val wrapper = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
                setPadding(dp(20), dp(48), dp(20), dp(20))
                addView(card, LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ))
            }

            val params = WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.TOP
            }

            try {
                windowManager.addView(wrapper, params)
                alertView = wrapper
            } catch (_: Exception) {}
        }
    }

    private fun buildPinPadPanel(): LinearLayout {
        val panel = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            background = roundedBg("#111827", "#334155", 16)
            setPadding(dp(18), dp(16), dp(18), dp(16))
        }

        panel.addView(TextView(context).apply {
            text = "Enter Parent PIN"
            setTextColor(Color.parseColor("#CBD5E1"))
            textSize = 14f
            gravity = Gravity.CENTER
        })

        val dots = TextView(context).apply {
            text = "• • • •"
            setTextColor(Color.WHITE)
            textSize = 24f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setPadding(0, dp(8), 0, dp(4))
        }
        pinDotsText = dots
        panel.addView(dots)

        val err = TextView(context).apply {
            text = ""
            setTextColor(Color.parseColor("#FCA5A5"))
            textSize = 13f
            gravity = Gravity.CENTER
            setPadding(0, 0, 0, dp(10))
        }
        pinErrorText = err
        panel.addView(err)

        val grid = GridLayout(context).apply {
            columnCount = 3
            rowCount = 4
        }

        val keys = listOf("1", "2", "3", "4", "5", "6", "7", "8", "9", "⌫", "0", "OK")
        for (key in keys) {
            val btnBg = when (key) {
                "OK" -> "#16A34A"
                "⌫" -> "#475569"
                else -> "#1E293B"
            }
            val btn = makeButton(key, btnBg) {
                when (key) {
                    "⌫" -> {
                        if (enteredPin.isNotEmpty()) {
                            enteredPin.deleteCharAt(enteredPin.length - 1)
                            updatePinDisplay()
                        }
                    }
                    "OK" -> {
                        if (enteredPin.toString() == getParentPin()) {
                            dismissDeviceLock()
                            onParentPinVerified()
                        } else {
                            pinErrorText?.text = "Incorrect PIN"
                            enteredPin.clear()
                            updatePinDisplay()
                        }
                    }
                    else -> {
                        if (enteredPin.length < 8) {
                            enteredPin.append(key)
                            pinErrorText?.text = ""
                            updatePinDisplay()
                        }
                    }
                }
            }
            val lp = GridLayout.LayoutParams().apply {
                width = dp(76)
                height = dp(52)
                setMargins(dp(5), dp(5), dp(5), dp(5))
            }
            grid.addView(btn, lp)
        }
        panel.addView(grid)
        return panel
    }

    private fun updatePinDisplay() {
        pinDotsText?.text = if (enteredPin.isEmpty()) {
            "—"
        } else {
            "● ".repeat(enteredPin.length).trim()
        }
    }

    private fun dismissAppBlockedInternal() {
        appBlockView?.let {
            try { windowManager.removeView(it) } catch (_: Exception) {}
        }
        appBlockView = null
    }

    private fun dismissAlertInternal() {
        alertView?.let {
            try { windowManager.removeView(it) } catch (_: Exception) {}
        }
        alertView = null
    }

    private fun makeButton(label: String, bgHex: String, onClick: () -> Unit): Button {
        return Button(context).apply {
            text = label
            isAllCaps = false
            setTextColor(Color.WHITE)
            textSize = 15f
            typeface = Typeface.DEFAULT_BOLD
            background = roundedBg(bgHex, bgHex, 10)
            setPadding(dp(16), dp(10), dp(16), dp(10))
            setOnClickListener { onClick() }
        }
    }

    private fun roundedBg(fillHex: String, strokeHex: String, radiusDp: Int): GradientDrawable {
        return GradientDrawable().apply {
            setColor(Color.parseColor(fillHex))
            setStroke(dp(1), Color.parseColor(strokeHex))
            cornerRadius = dp(radiusDp).toFloat()
        }
    }

    private fun dp(value: Int): Int {
        return (value * context.resources.displayMetrics.density).toInt()
    }
}
