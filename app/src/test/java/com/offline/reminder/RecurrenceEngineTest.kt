package com.offline.reminder

import com.offline.reminder.data.ReminderEntity
import org.junit.Assert.*
import org.junit.Test
import java.time.*

class RecurrenceEngineTest {
    private fun reminder(type: String, interval: Int = 1, count: Int = 0): ReminderEntity {
        val zone = ZoneId.systemDefault()
        val millis = LocalDateTime.of(2024, 1, 31, 9, 30).atZone(zone).toInstant().toEpochMilli()
        val now = System.currentTimeMillis()
        return ReminderEntity(1, "Test", "", millis, zone.id, recurrenceType = type, interval = interval, occurrenceCount = count, createdAt = now, updatedAt = now)
    }

    @Test fun dailyAddsOneDay() {
        val next = RecurrenceEngine.nextOccurrence(reminder("DAILY"), reminder("DAILY").scheduledAt)
        assertEquals(LocalDate.of(2024, 2, 1), Instant.ofEpochMilli(next!!).atZone(ZoneId.systemDefault()).toLocalDate())
    }

    @Test fun monthlyClampsToFebruary() {
        val next = RecurrenceEngine.nextOccurrence(reminder("MONTHLY"), reminder("MONTHLY").scheduledAt)
        assertEquals(LocalDate.of(2024, 2, 29), Instant.ofEpochMilli(next!!).atZone(ZoneId.systemDefault()).toLocalDate())
    }

    @Test fun leapYearHandled() {
        val next = RecurrenceEngine.nextOccurrence(reminder("YEARLY"), reminder("YEARLY").scheduledAt)
        assertEquals(LocalDate.of(2025, 1, 31), Instant.ofEpochMilli(next!!).atZone(ZoneId.systemDefault()).toLocalDate())
    }

    @Test fun customIntervalUsesRequestedDays() {
        val reminder = reminder("CUSTOM_DAYS", 5)
        val next = RecurrenceEngine.nextOccurrence(reminder, reminder.scheduledAt)
        assertEquals(LocalDate.of(2024, 2, 5), Instant.ofEpochMilli(next!!).atZone(ZoneId.systemDefault()).toLocalDate())
    }

    @Test fun customIntervalSupportsYears() {
        val reminder = reminder("CUSTOM_YEARS", 2)
        val next = RecurrenceEngine.nextOccurrence(reminder, reminder.scheduledAt)
        assertEquals(LocalDate.of(2026, 1, 31), Instant.ofEpochMilli(next!!).atZone(ZoneId.systemDefault()).toLocalDate())
    }

    @Test fun weeklyRepeatUsesSelectedWeekdays() {
        val reminder = reminder("WEEKLY").copy(weekdays = "FRIDAY,MONDAY")
        val first = RecurrenceEngine.nextOccurrence(reminder, reminder.scheduledAt)
        val second = RecurrenceEngine.nextOccurrence(reminder, first!!)
        assertEquals(LocalDate.of(2024, 2, 2), Instant.ofEpochMilli(first).atZone(ZoneId.systemDefault()).toLocalDate())
        assertEquals(LocalDate.of(2024, 2, 5), Instant.ofEpochMilli(second!!).atZone(ZoneId.systemDefault()).toLocalDate())
    }

    @Test fun customWeeksUsesSelectedWeekdays() {
        val reminder = reminder("CUSTOM_WEEKS", interval = 1).copy(weekdays = "MONDAY,FRIDAY,SATURDAY")
        val first = RecurrenceEngine.nextOccurrence(reminder, reminder.scheduledAt)
        assertEquals(LocalDate.of(2024, 2, 2), Instant.ofEpochMilli(first!!).atZone(ZoneId.systemDefault()).toLocalDate())
    }

    @Test fun weeklyIntervalSkipsConfiguredNumberOfWeeks() {
        val reminder = reminder("WEEKLY", interval = 2).copy(weekdays = "FRIDAY")
        val first = RecurrenceEngine.nextOccurrence(reminder, reminder.scheduledAt)
        val second = RecurrenceEngine.nextOccurrence(reminder, first!!)
        assertEquals(LocalDate.of(2024, 2, 2), Instant.ofEpochMilli(first).atZone(ZoneId.systemDefault()).toLocalDate())
        assertEquals(LocalDate.of(2024, 2, 16), Instant.ofEpochMilli(second!!).atZone(ZoneId.systemDefault()).toLocalDate())
    }

    @Test fun noneHasNoNextOccurrence() {
        assertNull(RecurrenceEngine.nextOccurrence(reminder("NONE"), reminder("NONE").scheduledAt))
    }

    @Test fun calendarRangeIncludesEveryDailyOccurrence() {
        val reminder = reminder("DAILY")
        val zone = ZoneId.systemDefault()
        val start = LocalDate.of(2024, 1, 31).atStartOfDay(zone).toInstant().toEpochMilli()
        val end = LocalDate.of(2024, 2, 6).atStartOfDay(zone).toInstant().toEpochMilli()
        val occurrences = RecurrenceEngine.occurrencesInRange(reminder, start, end)
        assertEquals(6, occurrences.size)
        assertEquals(LocalDate.of(2024, 2, 5), Instant.ofEpochMilli(occurrences.last()).atZone(zone).toLocalDate())
    }

    @Test fun repeatEndDateIsInclusiveAndStopsEveryRecurrenceType() {
        val zone = ZoneId.systemDefault()
        val endDate = LocalDate.of(2024, 2, 1)
        val repeatUntil = endDate.atTime(8, 0).atZone(zone).toInstant().toEpochMilli()
        val base = reminder("DAILY").copy(repeatUntil = repeatUntil)
        val types = listOf(
            "DAILY", "WEEKLY", "MONTHLY", "YEARLY",
            "CUSTOM_DAYS", "CUSTOM_WEEKS", "CUSTOM_MONTHS", "CUSTOM_YEARS"
        )

        types.forEach { type ->
            val configured = base.copy(
                recurrenceType = type,
                weekdays = "THURSDAY",
                monthlyDay = 31,
                monthlyDaySet = true,
                yearlyMonth = 1,
                yearlyDay = 31,
                yearlyDateSet = true
            )
            val first = RecurrenceEngine.nextOccurrence(configured, configured.scheduledAt)
            if (type == "DAILY" || type == "CUSTOM_DAYS" || type == "WEEKLY" || type == "CUSTOM_WEEKS") {
                assertNotNull("$type should include the selected end date", first)
                assertEquals(endDate, Instant.ofEpochMilli(first!!).atZone(zone).toLocalDate())
                assertNull("$type should stop after the end date", RecurrenceEngine.nextOccurrence(configured, first))
            } else {
                assertNull("$type must not recur after the end date", first)
            }
        }

        val dailyOccurrences = RecurrenceEngine.occurrencesInRange(
            base,
            endDate.atStartOfDay(zone).toInstant().toEpochMilli(),
            endDate.plusDays(3).atStartOfDay(zone).toInstant().toEpochMilli()
        )
        assertEquals(1, dailyOccurrences.size)
        assertEquals(endDate, Instant.ofEpochMilli(dailyOccurrences.single()).atZone(zone).toLocalDate())

        val weeklyOccurrences = RecurrenceEngine.occurrencesInRange(
            base.copy(recurrenceType = "WEEKLY", weekdays = "THURSDAY"),
            endDate.atStartOfDay(zone).toInstant().toEpochMilli(),
            endDate.plusDays(14).atStartOfDay(zone).toInstant().toEpochMilli()
        )
        assertEquals(1, weeklyOccurrences.size)
        assertEquals(endDate, Instant.ofEpochMilli(weeklyOccurrences.single()).atZone(zone).toLocalDate())

        val scheduleAfterEnd = base.copy(
            recurrenceType = "DAILY",
            scheduledAt = endDate.plusDays(1).atTime(9, 30).atZone(zone).toInstant().toEpochMilli()
        )
        assertFalse(RecurrenceEngine.isWithinRepeatEnd(scheduleAfterEnd, scheduleAfterEnd.scheduledAt))
        assertTrue(
            RecurrenceEngine.occurrencesInRange(
                scheduleAfterEnd,
                scheduleAfterEnd.scheduledAt,
                scheduleAfterEnd.scheduledAt + 1
            ).isEmpty()
        )
    }

    @Test fun weeklyStartSkipsUnselectedWeekday() {
        val zone = ZoneId.systemDefault()
        val saturday = LocalDate.of(2024, 3, 2)
        val reminder = reminder("WEEKLY").copy(
            scheduledAt = saturday.atTime(9, 30).atZone(zone).toInstant().toEpochMilli(),
            weekdays = "SUNDAY,MONDAY,TUESDAY,WEDNESDAY,THURSDAY,FRIDAY"
        )

        assertFalse(RecurrenceEngine.isSelectedWeeklyOccurrence(reminder, reminder.scheduledAt))
        val next = RecurrenceEngine.nextOccurrence(reminder, reminder.scheduledAt)
        assertEquals(LocalDate.of(2024, 3, 3), Instant.ofEpochMilli(next!!).atZone(zone).toLocalDate())
        val saturdayStart = saturday.atStartOfDay(zone).toInstant().toEpochMilli()
        val sundayStart = saturday.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
        val mondayStart = saturday.plusDays(2).atStartOfDay(zone).toInstant().toEpochMilli()
        assertTrue(RecurrenceEngine.occurrencesInRange(reminder, saturdayStart, sundayStart).isEmpty())
        assertEquals(1, RecurrenceEngine.occurrencesInRange(reminder, sundayStart, mondayStart).size)
        assertEquals(
            LocalDate.of(2024, 3, 3),
            RecurrenceEngine.nextSelectedWeekday(
                saturday,
                reminder.weekdays.split(",").map { DayOfWeek.valueOf(it) }.toSet()
            )
        )
    }

    @Test fun deletingCurrentOccurrenceAdvancesAndClearsSnoozeState() {
        val reminder = reminder("DAILY").copy(
            dueAt = reminder("DAILY").scheduledAt + 3_600_000L,
            snoozedUntil = reminder("DAILY").scheduledAt + 600_000L,
            snoozeCount = 2,
            occurrenceCount = 1
        )

        val updated = RecurrenceEngine.skipOccurrence(reminder, reminder.scheduledAt, 123L)!!

        assertEquals(
            LocalDate.of(2024, 2, 1),
            Instant.ofEpochMilli(updated.scheduledAt).atZone(ZoneId.of(reminder.timezone)).toLocalDate()
        )
        assertEquals(2, updated.occurrenceCount)
        assertEquals(0, updated.snoozeCount)
        assertNull(updated.snoozedUntil)
        assertEquals(123L, updated.updatedAt)
        assertEquals(reminder.dueAt!! + (updated.scheduledAt - reminder.scheduledAt), updated.dueAt)
    }

    @Test fun deletingFutureOccurrenceHidesItAndAdvancesPastItLaterForEveryRepeatType() {
        val zone = ZoneId.systemDefault()
        val base = reminder("DAILY")
        val types = listOf(
            "DAILY", "WEEKLY", "MONTHLY", "YEARLY",
            "CUSTOM_DAYS", "CUSTOM_WEEKS", "CUSTOM_MONTHS", "CUSTOM_YEARS"
        )

        types.forEach { type ->
            val configured = base.copy(
                recurrenceType = type,
                interval = 1,
                weekdays = "THURSDAY",
                monthlyDay = 31,
                monthlyDaySet = true,
                yearlyMonth = 2,
                yearlyDay = 29,
                yearlyDateSet = true
            )
            val removed = RecurrenceEngine.nextOccurrence(configured, configured.scheduledAt)!!
            val following = RecurrenceEngine.nextOccurrence(configured, removed)!!
            val updated = RecurrenceEngine.skipOccurrence(configured, removed, 123L)!!
            val progress = RecurrenceEngine.nextOccurrenceProgress(updated, configured.scheduledAt)!!
            val removedDate = Instant.ofEpochMilli(removed).atZone(zone).toLocalDate()
            val removedDayStart = removedDate.atStartOfDay(zone).toInstant().toEpochMilli()
            val removedDayEnd = removedDate.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()

            assertEquals("$type next date", following, progress.scheduledAt)
            assertEquals("$type skipped count", 1, progress.skippedCount)
            assertTrue(
                "$type calendar should not show the removed date",
                RecurrenceEngine.occurrencesInRange(updated, removedDayStart, removedDayEnd).isEmpty()
            )
        }
    }

    @Test fun deletingFinalOccurrenceRemovesSeriesAndHonorsRepeatEnd() {
        val current = reminder("DAILY").copy(
            repeatUntil = reminder("DAILY").scheduledAt + 1
        )

        assertNull(RecurrenceEngine.skipOccurrence(current, current.scheduledAt, 123L))
    }

    @Test fun skippingBiweeklyOccurrenceDoesNotShiftTheWeekAnchor() {
        val zone = ZoneId.systemDefault()
        val firstFriday = LocalDate.of(2024, 2, 2)
        val configured = reminder("WEEKLY", interval = 2).copy(
            scheduledAt = firstFriday.atTime(9, 30).atZone(zone).toInstant().toEpochMilli(),
            weekdays = "FRIDAY"
        )
        val skippedFriday = LocalDate.of(2024, 2, 16)
            .atTime(9, 30).atZone(zone).toInstant().toEpochMilli()
        val updated = RecurrenceEngine.skipOccurrence(configured, skippedFriday, 123L)!!
        val next = RecurrenceEngine.nextOccurrence(updated, configured.scheduledAt)

        assertEquals(
            LocalDate.of(2024, 3, 1),
            Instant.ofEpochMilli(next!!).atZone(zone).toLocalDate()
        )
    }
}
