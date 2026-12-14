package com.offline.reminder

import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime

class ReminderDateDefaultsTest {
    private val zone = ZoneId.of("UTC")

    @Test
    fun defaultTimeIsInTheFutureForTodayAndUnselectedDate() {
        val now = ZonedDateTime.of(2026, 12, 13, 10, 4, 37, 0, zone)

        assertEquals(now.plusMinutes(5).withSecond(0).withNano(0), defaultReminderDateTime(now, null))
        assertEquals(now.plusMinutes(5).withSecond(0).withNano(0), defaultReminderDateTime(now, now.toLocalDate()))
    }

    @Test
    fun futureCalendarDateDefaultsToNineAm() {
        val now = ZonedDateTime.of(2026, 12, 13, 10, 4, 37, 0, zone)
        val selected = LocalDate.of(2026, 12, 20)

        assertEquals(selected.atTime(LocalTime.of(9, 0)).atZone(zone), defaultReminderDateTime(now, selected))
    }
}
