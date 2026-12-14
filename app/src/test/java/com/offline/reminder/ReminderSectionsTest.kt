package com.offline.reminder

import com.offline.reminder.data.ReminderEntity
import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

class ReminderSectionsTest {
    private val zone = ZoneId.of("UTC")
    private val today = LocalDate.of(2026, 12, 11)
    private val now = today.atTime(8, 0).atZone(zone).toInstant().toEpochMilli()

    private fun reminder(
        id: Long,
        scheduledDate: LocalDate,
        dueAt: Long? = null,
        snoozedUntil: Long? = null,
        active: Boolean = true,
        completed: Boolean = false
    ) = ReminderEntity(
        id = id,
        title = "Reminder $id",
        scheduledAt = scheduledDate.atTime(9, 0).atZone(zone).toInstant().toEpochMilli(),
        timezone = zone.id,
        dueAt = dueAt,
        snoozedUntil = snoozedUntil,
        active = active,
        completed = completed,
        createdAt = now,
        updatedAt = now
    )

    @Test
    fun groupsActiveRemindersWithoutCountingSnoozedAsTodayOrUpcoming() {
        val overdueDue = now - 1
        val reminders = listOf(
            reminder(1, today),
            reminder(2, today.plusDays(1)),
            reminder(3, today.plusDays(2)),
            reminder(4, today.plusDays(3)),
            reminder(9, today.plusDays(10)),
            reminder(5, today.plusDays(2), snoozedUntil = now + 60_000),
            reminder(6, today.minusDays(1), dueAt = overdueDue),
            reminder(7, today, dueAt = overdueDue, active = false),
            reminder(8, today, completed = true)
        )

        val sections = classifyReminders(reminders, now, zone)

        assertEquals(listOf(5L), sections.snoozed.map { it.id })
        assertEquals(listOf(1L), sections.today.map { it.id })
        assertEquals(listOf(2L), sections.tomorrow.map { it.id })
        assertEquals(listOf(3L, 4L, 9L), sections.upcoming.map { it.id })
        assertEquals(listOf(6L, 7L), sections.overdue.map { it.id })
    }

    @Test
    fun overdueIncludesAnUnacknowledgedReminderWithoutDueDate() {
        val reminder = reminder(10, today.minusDays(1))

        val sections = classifyReminders(listOf(reminder), now, zone)

        assertEquals(listOf(10L), sections.overdue.map { it.id })
    }

    @Test
    fun recurringReminderAppearsInTomorrowSection() {
        val reminder = ReminderEntity(
            id = 20,
            title = "Weekly tomorrow",
            scheduledAt = today.atTime(9, 0).atZone(zone).toInstant().toEpochMilli(),
            timezone = zone.id,
            recurrenceType = "WEEKLY",
            weekdays = "SATURDAY",
            interval = 1,
            createdAt = now,
            updatedAt = now
        )
        val sections = classifyReminders(listOf(reminder), today.atTime(8, 0).atZone(zone).toInstant().toEpochMilli(), zone)
        assertEquals(listOf(20L), sections.tomorrow.map { it.id })
    }

    @Test
    fun snoozedReminderWithPassedDueDateRemainsOverdue() {
        val reminder = reminder(1, today.minusDays(1), dueAt = now - 1, snoozedUntil = now + 60_000)

        val sections = classifyReminders(listOf(reminder), now, zone)

        assertEquals(listOf(1L), sections.snoozed.map { it.id })
        assertEquals(listOf(1L), sections.overdue.map { it.id })
    }
}