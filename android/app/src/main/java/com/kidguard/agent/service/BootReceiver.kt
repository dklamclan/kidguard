package com.kidguard.agent.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.kidguard.agent.data.PrefsStore

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        if (action == Intent.ACTION_BOOT_COMPLETED || action == Intent.ACTION_MY_PACKAGE_REPLACED) {
            if (PrefsStore(context).isPaired()) {
                GuardForegroundService.start(context)
            }
        }
    }
}
