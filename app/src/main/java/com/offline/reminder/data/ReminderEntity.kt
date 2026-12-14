package com.offline.reminder.data

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
    tableName = "reminders",
    indices = [Index("scheduledAt"), Index("completed"), Index("active")]
)
data class ReminderEntity(
    @PrimaryKey val id: Long,
    val title: String,
    val description: String = "",
    val scheduledAt: Long,
    val timezone: String,
    val dueAt: Long? = null,
    val alarmType: String = "NOTIFICATION",
    val notificationEnabled: Boolean = true,
    val soundEnabled: Boolean = true,
    val vibrationEnabled: Boolean = true,
    val ringtoneUri: String? = null,
    val priority: String = "DEFAULT",
    val recurrenceType: String = "NONE",
    val interval: Int = 1,
    val weekdays: String = "",
    val skippedOccurrenceDates: String = "",
    val monthlyDay: Int = 1,
    val monthlyDaySet: Boolean = false,
    val yearlyMonth: Int = 1,
    val yearlyDay: Int = 1,
    val yearlyDateSet: Boolean = false,
    val repeatUntil: Long? = null,
    val maxOccurrences: Int? = null,
    val occurrenceCount: Int = 0,
    val snoozeMinutes: Int = 10,
    val snoozedUntil: Long? = null,
    val snoozeCount: Int = 0,
    val active: Boolean = true,
    val completed: Boolean = false,
    val completedAt: Long? = null,
    val completedOccurrenceCount: Int = 0,
    val dismissed: Boolean = false,
    val createdAt: Long,
    val updatedAt: Long
)
