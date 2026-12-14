package com.offline.reminder

import android.app.AlarmManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.offline.reminder.data.ReminderDatabase
import kotlinx.coroutines.*

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val supportedActions = setOf(
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_LOCKED_BOOT_COMPLETED,
            Intent.ACTION_MY_PACKAGE_REPLACED,
            Intent.ACTION_TIME_CHANGED,
            Intent.ACTION_TIMEZONE_CHANGED,
            AlarmManager.ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED
        )
        if (intent.action !in supportedActions) return
        val pending = goAsync()
        CoroutineScope(SupervisorJob()).launch(Dispatchers.IO) {
            try {
                ReminderDatabase.get(context).reminderDao().getActive().forEach { reminder ->
                    val trigger = reminder.snoozedUntil ?: reminder.scheduledAt
                    if (trigger > System.currentTimeMillis()) ReminderScheduler.schedule(context, reminder)
                }
            } finally { pending.finish() }
        }
    }
}
