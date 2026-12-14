package com.offline.reminder

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.offline.reminder.data.ReminderDatabase
import kotlinx.coroutines.*

class StopReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val id = intent.getLongExtra("reminder_id", -1)
        val pending = goAsync()
        CoroutineScope(SupervisorJob()).launch(Dispatchers.IO) {
            try {
                val dao = ReminderDatabase.get(context).reminderDao()
                val reminder = dao.getById(id) ?: return@launch
                val now = System.currentTimeMillis()
                if (reminder.recurrenceType == "NONE") {
                    dao.setCompleted(id, true, now, now)
                    ReminderScheduler.cancel(context, id)
                } else {
                    val updated = ReminderRepository(dao).completeOccurrence(reminder)
                    ReminderScheduler.cancel(context, id)
                    if (!updated.completed) ReminderScheduler.schedule(context, updated)
                }
                context.getSystemService(Context.NOTIFICATION_SERVICE)?.let { service ->
                    (service as android.app.NotificationManager).cancel(id.toInt())
                    (service as android.app.NotificationManager).cancel(id.toInt() + 600000)
                }
                AlarmPlaybackService.stop(context)
            } finally { pending.finish() }
        }
    }
}
