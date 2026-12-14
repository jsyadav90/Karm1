package com.offline.reminder

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.media.Ringtone
import android.media.RingtoneManager
import android.net.Uri
import android.os.*
import android.app.PendingIntent
import androidx.core.app.NotificationCompat

class AlarmPlaybackService : Service() {
    private var ringtone: Ringtone? = null
    private var vibrator: Vibrator? = null
    private var stopRequested = false
    private var reminderId = -1L
    private var defaultSnoozeMinutes = 10

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_SILENCE) {
            val requestedReminderId = intent.getLongExtra(EXTRA_REMINDER_ID, -1L)
            if (requestedReminderId >= 0L && requestedReminderId == reminderId) {
                ringtone?.stop()
                ringtone = null
            }
            return START_NOT_STICKY
        }
        if (intent?.action == ACTION_STOP) {
            val requestedReminderId = intent.getLongExtra(EXTRA_REMINDER_ID, -1L)
            if (requestedReminderId >= 0L && requestedReminderId != reminderId) return START_NOT_STICKY
            stopRequested = true
            stopSelf()
            return START_NOT_STICKY
        }
        reminderId = intent?.getLongExtra("reminder_id", -1L) ?: -1L
        defaultSnoozeMinutes = intent?.getIntExtra("snooze_minutes", 10) ?: 10
        val title = intent?.getStringExtra("title") ?: "Reminder"
        val description = intent?.getStringExtra("description") ?: ""
        val soundEnabled = intent?.getBooleanExtra("sound_enabled", true) ?: true
        val vibrationEnabled = intent?.getBooleanExtra("vibration_enabled", true) ?: true
        val preferences = getSharedPreferences("reminder_settings", Context.MODE_PRIVATE)
        val selectedRingtone = intent?.getStringExtra("ringtone_uri")
            ?: preferences.getString("default_ringtone_uri", null)
        val manager = getSystemService(NotificationManager::class.java)
        val channel = NotificationChannel("loud_alarm", "Loud alarms", NotificationManager.IMPORTANCE_HIGH)
        manager.createNotificationChannel(channel)
        val snoozeIntent = PendingIntent.getActivity(this, reminderId.toInt() + 500000,
            Intent(this, AlarmActivity::class.java).apply {
                putExtra("reminder_id", reminderId)
                putExtra("title", title)
                putExtra("description", description)
                putExtra("snooze_minutes", defaultSnoozeMinutes)
                putExtra("alarm_type", "LOUD_ALARM")
                putExtra("due_at", intent?.getLongExtra("due_at", -1L) ?: -1L)
                putExtra("priority", intent?.getStringExtra("priority") ?: "DEFAULT")
                putExtra("snooze_count", intent?.getIntExtra("snooze_count", 0) ?: 0)
                putExtra("snooze_limit", intent?.getIntExtra("snooze_limit", 5) ?: 5)
                putExtra("show_snooze", true)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            }, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val stopIntent = PendingIntent.getBroadcast(this, reminderId.toInt() + 400000,
            Intent(this, StopReceiver::class.java).apply { putExtra("reminder_id", reminderId) },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val alarmScreenIntent = Intent(this, AlarmActivity::class.java).apply {
            putExtra("reminder_id", reminderId)
            putExtra("title", title)
            putExtra("description", description)
            putExtra("due_at", intent?.getLongExtra("due_at", -1L) ?: -1L)
            putExtra("priority", intent?.getStringExtra("priority") ?: "DEFAULT")
            putExtra("alarm_type", intent?.getStringExtra("alarm_type") ?: "LOUD_ALARM")
            putExtra("scheduled_at", intent?.getLongExtra("scheduled_at", -1L) ?: -1L)
            putExtra("recurrence_type", intent?.getStringExtra("recurrence_type") ?: "NONE")
            putExtra("weekdays", intent?.getStringExtra("weekdays") ?: "")
            putExtra("repeat_until", intent?.getLongExtra("repeat_until", -1L) ?: -1L)
            putExtra("snooze_minutes", defaultSnoozeMinutes)
            putExtra("snooze_count", intent?.getIntExtra("snooze_count", 0) ?: 0)
            putExtra("snooze_limit", intent?.getIntExtra("snooze_limit", 5) ?: 5)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }
        val homeIntent = Intent(this, MainActivity::class.java).apply {
            putExtra("open_home_from_notification", true)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }
        val tapIntent = if (preferences.getString("notification_behavior", "ALARM_SCREEN") == "APP") homeIntent else alarmScreenIntent
        val contentPending = PendingIntent.getActivity(this, reminderId.toInt() + 200000,
            tapIntent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val fullScreenPending = PendingIntent.getActivity(this, reminderId.toInt() + 300000,
            alarmScreenIntent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val fullScreenAllowed = Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE || manager.canUseFullScreenIntent()
        val notification = NotificationCompat.Builder(this, "loud_alarm")
            .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
            .setContentTitle(title)
            .setContentText(description.ifBlank { "Reminder alarm" })
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setOngoing(true)
            .setContentIntent(contentPending)
            .addAction(android.R.drawable.ic_media_pause, "Snooze", snoozeIntent)
            .addAction(android.R.drawable.ic_delete, "Stop", stopIntent)
            .also { if (reminderId >= 0 && fullScreenAllowed) it.setFullScreenIntent(fullScreenPending, true) }
            .build()
        startForeground(if (reminderId >= 0) reminderId.toInt() else 9001, notification)

        if (soundEnabled) {
            val selected = selectedRingtone?.let { uri ->
                try { RingtoneManager.getRingtone(this, Uri.parse(uri)) } catch (_: Exception) { null }
            }
            val fallback = RingtoneManager.getRingtone(this, RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM))
            ringtone = selected ?: fallback
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                ringtone?.volume = preferences.getInt("alarm_volume", 100).coerceIn(0, 100) / 100f
            }
            ringtone?.play()
        }
        val ringMinutes = preferences.getInt("alarm_ring_minutes", 5).coerceIn(1, 30)
        Handler(Looper.getMainLooper()).postDelayed({
            stopRequested = true
            ringtone?.stop()
            vibrator?.cancel()
            stopSelf()
        }, ringMinutes * 60_000L)
        if (vibrationEnabled) {
            vibrator = getSystemService(Vibrator::class.java)?.also { vibrator ->
                vibrator.vibrate(VibrationEffect.createWaveform(longArrayOf(0, 700, 300), 0))
            }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        ringtone?.stop()
        vibrator?.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        const val ACTION_STOP = "com.offline.reminder.action.STOP_ALARM"
        const val ACTION_SILENCE = "com.offline.reminder.action.SILENCE_ALARM"
        fun stop(context: Context, reminderId: Long? = null) {
            val intent = Intent(context, AlarmPlaybackService::class.java).setAction(ACTION_STOP)
            reminderId?.let { intent.putExtra(EXTRA_REMINDER_ID, it) }
            context.startService(intent)
        }

        fun silence(context: Context, reminderId: Long) {
            context.startService(
                Intent(context, AlarmPlaybackService::class.java)
                    .setAction(ACTION_SILENCE)
                    .putExtra(EXTRA_REMINDER_ID, reminderId)
            )
        }

        private const val EXTRA_REMINDER_ID = "reminder_id"
    }
}
