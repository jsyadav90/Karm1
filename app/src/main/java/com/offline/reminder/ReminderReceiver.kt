package com.offline.reminder

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.RingtoneManager
import androidx.core.app.NotificationCompat
import com.offline.reminder.data.ReminderDatabase
import kotlinx.coroutines.*

class ReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val id = intent.getLongExtra("reminder_id", -1)
        if (id < 0) return
        val pending = goAsync()
        CoroutineScope(SupervisorJob()).launch(Dispatchers.IO) {
            try {
                val dao = ReminderDatabase.get(context).reminderDao()
                val reminder = dao.getById(id) ?: return@launch
                if (!reminder.active || reminder.completed) return@launch

                if (reminder.snoozedUntil == null && reminder.recurrenceType != "NONE" &&
                    !RecurrenceEngine.isWithinRepeatEnd(reminder, reminder.scheduledAt)) {
                    val now = System.currentTimeMillis()
                    dao.update(reminder.copy(active = false, completed = true, completedAt = now, updatedAt = now))
                    return@launch
                }

                if (reminder.snoozedUntil == null && !RecurrenceEngine.isSelectedWeeklyOccurrence(reminder, reminder.scheduledAt)) {
                    val now = System.currentTimeMillis()
                    val progress = RecurrenceEngine.nextOccurrenceProgress(reminder, reminder.scheduledAt)
                    val updated = if (progress == null) {
                        reminder.copy(active = false, completed = true, completedAt = now, updatedAt = now)
                    } else {
                        val next = progress.scheduledAt
                        reminder.copy(
                            scheduledAt = next,
                            dueAt = reminder.dueAt?.let { it + (next - reminder.scheduledAt) },
                            occurrenceCount = reminder.occurrenceCount + 1 + progress.skippedCount,
                            updatedAt = now
                        )
                    }
                    dao.update(updated)
                    if (progress != null) ReminderScheduler.schedule(context, updated)
                    return@launch
                }

                val trigger = reminder.snoozedUntil ?: reminder.scheduledAt
                if (trigger > System.currentTimeMillis()) {
                    ReminderScheduler.schedule(context, reminder)
                    return@launch
                }
                if (reminder.snoozedUntil != null) {
                    dao.snooze(id, null, reminder.snoozeCount, System.currentTimeMillis())
                }

                val manager = context.getSystemService(NotificationManager::class.java)
                val preferences = context.getSharedPreferences("reminder_settings", Context.MODE_PRIVATE)
                val snoozeLimit = preferences.getInt("snooze_limit", 5).let { if (it < 1) 5 else it }
                val silentReminder = false
                val notificationSoundEnabled = !silentReminder && reminder.soundEnabled && preferences.getBoolean("notification_sound", true)
                val notificationVibrationEnabled = !silentReminder && preferences.getBoolean("notification_vibration", true)
                val channelId = "reminders_${reminder.alarmType}_${if (notificationSoundEnabled) 1 else 0}_${if (notificationVibrationEnabled) 1 else 0}"
                val importance = if (reminder.alarmType == "NONE") NotificationManager.IMPORTANCE_LOW else NotificationManager.IMPORTANCE_HIGH
                val channel = NotificationChannel(channelId, "Reminders", importance).apply {
                    description = "Reminder notifications"
                    enableVibration(reminder.vibrationEnabled && notificationVibrationEnabled)
                    val audioAttributes = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_NOTIFICATION).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build()
                    setSound(if (notificationSoundEnabled) RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION) else null, audioAttributes)
                }
                manager.createNotificationChannel(channel)

                val alarmActivityIntent = Intent(context, AlarmActivity::class.java).apply {
                    putExtra("reminder_id", id)
                    putExtra("title", reminder.title)
                    putExtra("description", reminder.description)
                    putExtra("due_at", reminder.dueAt ?: -1L)
                    putExtra("priority", reminder.priority)
                    putExtra("alarm_type", reminder.alarmType)
                    putExtra("scheduled_at", reminder.scheduledAt)
                    putExtra("recurrence_type", reminder.recurrenceType)
                    putExtra("weekdays", reminder.weekdays)
                    putExtra("repeat_until", reminder.repeatUntil ?: -1L)
                    putExtra("sound_enabled", reminder.soundEnabled)
                    putExtra("vibration_enabled", reminder.vibrationEnabled)
                    putExtra("ringtone_uri", reminder.ringtoneUri)
                    putExtra("snooze_minutes", reminder.snoozeMinutes)
                    putExtra("snooze_count", reminder.snoozeCount)
                    putExtra("snooze_limit", snoozeLimit)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                }
                val notificationIntent = if (preferences.getString("notification_behavior", "ALARM_SCREEN") == "APP") {
                    Intent(context, MainActivity::class.java).apply {
                        putExtra("open_home_from_notification", true)
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                    }
                } else {
                    Intent(alarmActivityIntent)
                }
                val openPending = PendingIntent.getActivity(context, id.toInt() + 200000, notificationIntent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)

                val snoozeIntent = Intent(context, SnoozeReceiver::class.java).apply { putExtra("reminder_id", id) }
                val snoozePending = PendingIntent.getBroadcast(context, id.toInt() + 100000, snoozeIntent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)

                val snoozeActionIntent = Intent(context, AlarmActivity::class.java).apply {
                    putExtras(alarmActivityIntent)
                    putExtra("show_snooze", true)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                }
                val snoozeActionPending = PendingIntent.getActivity(context, id.toInt() + 500000, snoozeActionIntent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)

                val stopIntent = Intent(context, StopReceiver::class.java).apply { putExtra("reminder_id", id) }
                val stopPending = PendingIntent.getBroadcast(context, id.toInt() + 400000, stopIntent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)

                val isLoudAlarm = reminder.alarmType == "LOUD_ALARM"
                val notificationBuilder = NotificationCompat.Builder(context, channelId)
                    .setSmallIcon(android.R.drawable.ic_popup_reminder)
                    .setContentTitle(reminder.title)
                    .setContentText(reminder.description.ifBlank { "Reminder is due" })
                    .setPriority(NotificationCompat.PRIORITY_HIGH)
                    .setOnlyAlertOnce(true)
                    .setContentIntent(openPending)
                    .setDeleteIntent(snoozePending)
                    .setAutoCancel(!isLoudAlarm)
                    .setOngoing(isLoudAlarm)
                    .setCategory(if (isLoudAlarm) NotificationCompat.CATEGORY_ALARM else NotificationCompat.CATEGORY_REMINDER)
                    .addAction(android.R.drawable.ic_media_pause, "Snooze", snoozePending)
                    .addAction(android.R.drawable.ic_delete, "Stop", stopPending)

                val notification = notificationBuilder.build()

                if (!isLoudAlarm && reminder.notificationEnabled && preferences.getBoolean("notifications_enabled", true)) {
                    manager.notify(id.toInt(), notification)
                }

                if (isLoudAlarm) {
                    val alarmIntent = Intent(context, AlarmPlaybackService::class.java).apply {
                        putExtra("reminder_id", id)
                        putExtra("snooze_minutes", reminder.snoozeMinutes)
                        putExtra("title", reminder.title)
                        putExtra("description", reminder.description)
                        putExtra("sound_enabled", reminder.soundEnabled)
                        putExtra("vibration_enabled", reminder.vibrationEnabled)
                        putExtra("ringtone_uri", reminder.ringtoneUri)
                        putExtra("due_at", reminder.dueAt ?: -1L)
                        putExtra("priority", reminder.priority)
                        putExtra("alarm_type", reminder.alarmType)
                        putExtra("scheduled_at", reminder.scheduledAt)
                        putExtra("recurrence_type", reminder.recurrenceType)
                        putExtra("weekdays", reminder.weekdays)
                        putExtra("repeat_until", reminder.repeatUntil ?: -1L)
                        putExtra("snooze_count", reminder.snoozeCount)
                        putExtra("snooze_limit", snoozeLimit)
                    }
                    context.startForegroundService(alarmIntent)
                }

            } finally {
                pending.finish()
            }
        }
    }
}
