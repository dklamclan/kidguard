package com.kidguard.agent.service

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import com.kidguard.agent.data.PrefsStore

class WatchdogReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (!PrefsStore(context).isPaired()) return
        if (GuardForegroundService.instance == null) {
            try {
                GuardForegroundService.start(context)
            } catch (_: Exception) {}
        } else {
            GuardForegroundService.instance?.ensureSyncAlive()
        }
    }

    companion object {
        private const val REQUEST_PERIODIC = 2001
        private const val REQUEST_QUICK = 2002

        fun schedulePeriodic(context: Context) {
            val am = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
            val pi = PendingIntent.getBroadcast(
                context.applicationContext,
                REQUEST_PERIODIC,
                Intent(context.applicationContext, WatchdogReceiver::class.java),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            am.setInexactRepeating(
                AlarmManager.ELAPSED_REALTIME_WAKEUP,
                SystemClock.elapsedRealtime() + AlarmManager.INTERVAL_FIFTEEN_MINUTES,
                AlarmManager.INTERVAL_FIFTEEN_MINUTES,
                pi
            )
        }

        fun scheduleQuickRestart(context: Context, delayMs: Long = 3_000L) {
            val am = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
            val pi = PendingIntent.getBroadcast(
                context.applicationContext,
                REQUEST_QUICK,
                Intent(context.applicationContext, WatchdogReceiver::class.java),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            am.set(
                AlarmManager.ELAPSED_REALTIME_WAKEUP,
                SystemClock.elapsedRealtime() + delayMs,
                pi
            )
        }
    }
}
