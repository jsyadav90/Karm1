package com.offline.reminder

import com.offline.reminder.data.ReminderEntity
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

internal data class ReminderSections(
    val snoozed: List<ReminderEntity>,
    val today: List<ReminderEntity>,
    val tomorrow: List<ReminderEntity>,
    val upcoming: List<ReminderEntity>,
    val overdue: List<ReminderEntity>
)

internal fun classifyReminders(
    reminders: List<ReminderEntity>,
    nowMillis: Long = System.currentTimeMillis(),
    zone: ZoneId = ZoneId.systemDefault()
): ReminderSections {
    val today = Instant.ofEpochMilli(nowMillis).atZone(zone).toLocalDate()
    val todayStart = today.atStartOfDay(zone).toInstant().toEpochMilli()
    val tomorrowStart = today.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
    val dayAfterTomorrowStart = today.plusDays(2).atStartOfDay(zone).toInstant().toEpochMilli()
    val active = reminders.filter { it.active && !it.completed }

    return ReminderSections(
        snoozed = active.filter { it.snoozedUntil != null },
        today = active.filter {
            it.snoozedUntil == null && it.scheduledAt >= nowMillis &&
                RecurrenceEngine.occurrencesInRange(it, todayStart, tomorrowStart).isNotEmpty()
        },
        tomorrow = active.filter { it.snoozedUntil == null && RecurrenceEngine.occurrencesInRange(it, tomorrowStart, dayAfterTomorrowStart).isNotEmpty() },
        upcoming = active.filter {
            it.snoozedUntil == null && it.scheduledAt >= dayAfterTomorrowStart
        },
        overdue = reminders.filter {
            !it.completed && (
                it.dueAt?.let { dueAt -> dueAt < nowMillis } == true ||
                    (it.active && (it.snoozedUntil ?: it.scheduledAt) < nowMillis)
                )
        }
    )
}