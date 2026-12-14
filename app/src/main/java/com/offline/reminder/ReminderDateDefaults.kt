package com.offline.reminder

import java.time.LocalDate
import java.time.LocalTime
import java.time.ZonedDateTime

internal fun defaultReminderDateTime(now: ZonedDateTime, initialDate: LocalDate?): ZonedDateTime {
    val nearestFutureTime = now.plusMinutes(5).withSecond(0).withNano(0)
    if (initialDate == null || initialDate == now.toLocalDate() || initialDate.isBefore(now.toLocalDate())) {
        return nearestFutureTime
    }
    return initialDate.atTime(LocalTime.of(9, 0)).atZone(now.zone)
}
