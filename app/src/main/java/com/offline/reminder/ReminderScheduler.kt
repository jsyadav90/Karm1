package com.offline.reminder

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import com.offline.reminder.data.ReminderEntity

object ReminderScheduler {
    fun ensureExactAlarmPermission(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return true
        val alarmManager = context.getSystemService(AlarmManager::class.java)
        if (alarmManager.canScheduleExactAlarms()) return true
        context.startActivity(Intent(android.provider.Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM).apply {
            data = android.net.Uri.parse("package:${context.packageName}")
            flags = Intent.FLAG_ACTIVITY_NEW_TASK
        })
        return false
    }

    fun schedule(context: Context, reminder: ReminderEntity): Boolean {
        val alarmManager = context.getSystemService(AlarmManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && !alarmManager.canScheduleExactAlarms()) return false
        val trigger = reminder.snoozedUntil ?: reminder.scheduledAt
        if (!reminder.active || reminder.completed || trigger <= System.currentTimeMillis()) return false
        if (reminder.snoozedUntil == null && reminder.recurrenceType != "NONE" &&
            !RecurrenceEngine.isWithinRepeatEnd(reminder, reminder.scheduledAt)) return false

        val intent = Intent(context, ReminderReceiver::class.java).apply {
            putExtra("reminder_id", reminder.id)
        }
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        val pending = PendingIntent.getBroadcast(context, reminder.id.toInt(), intent, flags)
        val showIntent = Intent(context, AlarmActivity::class.java).apply {
            putExtra("reminder_id", reminder.id)
            putExtra("title", reminder.title)
            putExtra("description", reminder.description)
            putExtra("due_at", reminder.dueAt ?: -1L)
            putExtra("priority", reminder.priority)
            putExtra("alarm_type", reminder.alarmType)
            putExtra("scheduled_at", reminder.scheduledAt)
            putExtra("recurrence_type", reminder.recurrenceType)
            putExtra("weekdays", reminder.weekdays)
            putExtra("repeat_until", reminder.repeatUntil ?: -1L)
            putExtra("snooze_minutes", reminder.snoozeMinutes)
            putExtra("snooze_count", reminder.snoozeCount)
            putExtra("snooze_limit", context.getSharedPreferences("reminder_settings", Context.MODE_PRIVATE)
                .getInt("snooze_limit", 5).let { if (it < 1) 5 else it })
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }
        val showPending = PendingIntent.getActivity(context, reminder.id.toInt() + 700000, showIntent, flags)

        return try {
            alarmManager.setAlarmClock(AlarmManager.AlarmClockInfo(trigger, showPending), pending)
            true
        } catch (_: SecurityException) {
            false
        }
    }

    fun cancel(context: Context, reminderId: Long) {
        val intent = Intent(context, ReminderReceiver::class.java)
        val pending = PendingIntent.getBroadcast(context, reminderId.toInt(), intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        context.getSystemService(AlarmManager::class.java).cancel(pending)
    }
}
