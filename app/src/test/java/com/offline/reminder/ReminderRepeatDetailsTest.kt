package com.offline.reminder

import com.offline.reminder.data.ReminderEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

class ReminderRepeatDetailsTest {
    private val zone = ZoneId.of("UTC")
    private val scheduledAt = LocalDate.of(2026, 12, 13)
        .atTime(14, 30)
        .atZone(zone)
        .toInstant()
        .toEpochMilli()

    private fun reminder(type: String) = ReminderEntity(
        id = 1,
        title = "Test",
        scheduledAt = scheduledAt,
        timezone = zone.id,
        recurrenceType = type,
        createdAt = scheduledAt,
        updatedAt = scheduledAt
    )

    @Test
    fun showsWeeklyDaysAndInterval() {
        val reminder = reminder("CUSTOM_WEEKS").copy(
            interval = 2,
            weekdays = "FRIDAY,MONDAY"
        )

        assertEquals("Every 2 weeks on Monday, Friday", reminderRepeatDetails(reminder))
    }

    @Test
    fun showsMonthlyDayAndYearlyDate() {
        val monthly = reminder("MONTHLY").copy(monthlyDay = 31, monthlyDaySet = true)
        val yearly = reminder("YEARLY").copy(yearlyMonth = 2, yearlyDay = 29, yearlyDateSet = true)

        assertEquals("Every month on the 31st", reminderRepeatDetails(monthly))
        assertEquals("Every year on February 29th", reminderRepeatDetails(yearly))
    }

    @Test
    fun oneTimeReminderHasNoRepeatDescription() {
        assertNull(reminderRepeatDetails(reminder("NONE")))
    }
}
