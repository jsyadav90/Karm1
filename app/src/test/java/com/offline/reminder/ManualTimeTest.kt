package com.offline.reminder

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.ZonedDateTime

class ManualTimeTest {
    @Test fun twelveHourTimeParsesAmAndPm() {
        assertEquals(23 to 45, parseManualTime("11:45 PM", false))
        assertEquals(0 to 5, parseManualTime("12:05 AM", false))
    }

    @Test fun twentyFourHourTimeParses() {
        assertEquals(23 to 45, parseManualTime("23:45", true))
        assertEquals(0 to 5, parseManualTime("00:05", true))
    }

    @Test fun invalidManualTimeIsRejected() {
        assertNull(parseManualTime("25:00", true))
        assertNull(parseManualTime("13:00 PM", false))
        assertNull(parseManualTime("not a time", false))
    }

    @Test fun pastScheduleIsRejected() {
        assertEquals(false, isFutureSchedule(1_000L, 1_001L))
        assertEquals(false, isFutureSchedule(1_000L, 1_000L))
        assertEquals(true, isFutureSchedule(1_001L, 1_000L))
    }

    @Test fun minuteDialLabelsAreEvenlySpacedAroundTheClock() {
        assertEquals(0f, clockDialLabelAngle("MINUTE", 0, false))
        assertEquals(30f, clockDialLabelAngle("MINUTE", 1, false))
        assertEquals(330f, clockDialLabelAngle("MINUTE", 11, false))
    }

    @Test fun selectedTimeDropsSecondsAndNanoseconds() {
        val initial = ZonedDateTime.parse("2026-12-11T17:49:37.123456789+05:30[Asia/Kolkata]")
        val selected = setManualTimeAtMinutePrecision(initial, 17, 56)
        assertEquals(17, selected.hour)
        assertEquals(56, selected.minute)
        assertEquals(0, selected.second)
        assertEquals(0, selected.nano)
    }
}
