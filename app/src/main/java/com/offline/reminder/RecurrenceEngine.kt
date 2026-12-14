package com.offline.reminder

import com.offline.reminder.data.ReminderEntity
import java.time.*
import java.time.temporal.ChronoUnit
import java.time.temporal.TemporalAdjusters

object RecurrenceEngine {
    data class OccurrenceProgress(val scheduledAt: Long, val skippedCount: Int)

    fun nextOccurrence(reminder: ReminderEntity, afterMillis: Long): Long? {
        if (!reminder.active) return null
        return nextOccurrenceProgress(reminder, afterMillis)?.scheduledAt
    }

    fun nextOccurrenceProgress(reminder: ReminderEntity, afterMillis: Long): OccurrenceProgress? {
        if (!reminder.active) return null
        return findNextOccurrenceProgress(reminder, afterMillis)
    }

    fun skipOccurrence(
        reminder: ReminderEntity,
        occurrenceMillis: Long,
        now: Long = System.currentTimeMillis()
    ): ReminderEntity? {
        if (reminder.recurrenceType == "NONE") return null
        val zone = ZoneId.of(reminder.timezone)
        val occurrenceDate = Instant.ofEpochMilli(occurrenceMillis).atZone(zone).toLocalDate()
        val skippedDates = skippedOccurrenceDates(reminder).toMutableSet()
        skippedDates.add(occurrenceDate.toString())
        val updated = reminder.copy(skippedOccurrenceDates = skippedDates.sorted().joinToString(","))

        if (occurrenceMillis != reminder.scheduledAt) return updated

        val next = findNextOccurrenceProgress(updated.copy(active = true), occurrenceMillis) ?: return null
        val nextDate = Instant.ofEpochMilli(next.scheduledAt).atZone(zone).toLocalDate()
        val remainingSkippedDates = skippedDates.filter { LocalDate.parse(it).isAfter(nextDate) }
        return updated.copy(
            scheduledAt = next.scheduledAt,
            dueAt = reminder.dueAt?.plus(next.scheduledAt - reminder.scheduledAt),
            occurrenceCount = reminder.occurrenceCount + 1 + next.skippedCount,
            snoozedUntil = null,
            snoozeCount = 0,
            skippedOccurrenceDates = remainingSkippedDates.sorted().joinToString(","),
            updatedAt = now
        )
    }

    private fun findNextOccurrenceProgress(reminder: ReminderEntity, afterMillis: Long): OccurrenceProgress? {
        var cursor = afterMillis
        var skippedCount = 0
        var guard = 0
        while (guard < 3660) {
            val candidate = nextCandidate(reminder, cursor) ?: return null
            if (reminder.maxOccurrences?.let { reminder.occurrenceCount + 1 + skippedCount >= it } == true) return null
            if (isSkippedOccurrence(reminder, candidate)) {
                skippedCount++
                cursor = candidate
                guard++
            } else {
                return OccurrenceProgress(candidate, skippedCount)
            }
        }
        return null
    }

    private fun nextCandidate(reminder: ReminderEntity, afterMillis: Long): Long? {
        val base = Instant.ofEpochMilli(afterMillis).atZone(ZoneId.of(reminder.timezone)).toLocalDateTime()

        val candidate = when (reminder.recurrenceType) {
            "DAILY" -> base.plusDays(reminder.interval.toLong())
            "WEEKLY" -> nextWeekly(reminder, base, afterMillis) ?: return null
            "MONTHLY" -> if (reminder.monthlyDaySet) addMonthsWithDay(base, reminder.interval.toLong(), reminder.monthlyDay) else base.plusMonths(reminder.interval.toLong())
            "YEARLY" -> if (reminder.yearlyDateSet) addYearsWithDate(base, reminder.interval.toLong(), reminder.yearlyMonth, reminder.yearlyDay) else base.plusYears(reminder.interval.toLong())
            "CUSTOM_DAYS" -> base.plusDays(reminder.interval.toLong())
            "CUSTOM_WEEKS" -> nextWeekly(reminder, base, afterMillis) ?: return null
            "CUSTOM_MONTHS" -> if (reminder.monthlyDaySet) addMonthsWithDay(base, reminder.interval.toLong(), reminder.monthlyDay) else base.plusMonths(reminder.interval.toLong())
            "CUSTOM_YEARS" -> if (reminder.yearlyDateSet) addYearsWithDate(base, reminder.interval.toLong(), reminder.yearlyMonth, reminder.yearlyDay) else base.plusYears(reminder.interval.toLong())
            else -> return null
        }

        val candidateMillis = candidate.atZone(ZoneId.of(reminder.timezone)).toInstant().toEpochMilli()
        if (!isWithinRepeatEnd(reminder, candidateMillis)) return null
        return candidateMillis
    }

    private fun skippedOccurrenceDates(reminder: ReminderEntity): Set<String> =
        reminder.skippedOccurrenceDates.split(',').filter(String::isNotBlank).toSet()

    private fun isSkippedOccurrence(reminder: ReminderEntity, occurrenceMillis: Long): Boolean {
        if (reminder.skippedOccurrenceDates.isBlank()) return false
        val date = Instant.ofEpochMilli(occurrenceMillis)
            .atZone(ZoneId.of(reminder.timezone))
            .toLocalDate()
            .toString()
        return date in skippedOccurrenceDates(reminder)
    }

    fun isSelectedWeeklyOccurrence(reminder: ReminderEntity, occurrenceMillis: Long): Boolean {
        if (reminder.recurrenceType != "WEEKLY" && reminder.recurrenceType != "CUSTOM_WEEKS") return true
        val selectedDays = selectedWeekdays(reminder)
        if (selectedDays.isEmpty()) return false
        return Instant.ofEpochMilli(occurrenceMillis).atZone(ZoneId.of(reminder.timezone)).dayOfWeek in selectedDays
    }

    fun nextSelectedWeekday(date: LocalDate, selectedDays: Set<DayOfWeek>): LocalDate {
        val offset = (0L..6L).firstOrNull { date.plusDays(it).dayOfWeek in selectedDays } ?: return date
        return date.plusDays(offset)
    }

    private fun selectedWeekdays(reminder: ReminderEntity): Set<DayOfWeek> =
        reminder.weekdays.split(',').mapNotNull { value ->
            runCatching { DayOfWeek.valueOf(value.trim().uppercase()) }.getOrNull()
        }.toSet()

    fun isWithinRepeatEnd(reminder: ReminderEntity, occurrenceMillis: Long): Boolean {
        val repeatUntil = reminder.repeatUntil ?: return true
        val zone = ZoneId.of(reminder.timezone)
        val occurrenceDate = Instant.ofEpochMilli(occurrenceMillis).atZone(zone).toLocalDate()
        val endDate = Instant.ofEpochMilli(repeatUntil).atZone(zone).toLocalDate()
        return !occurrenceDate.isAfter(endDate)
    }

    private fun addMonthsWithDay(base: LocalDateTime, interval: Long, requestedDay: Int): LocalDateTime {
        val targetMonth = base.plusMonths(interval)
        val maxDay = targetMonth.toLocalDate().lengthOfMonth()
        return targetMonth.withDayOfMonth(requestedDay.coerceIn(1, maxDay))
    }

    private fun addYearsWithDate(base: LocalDateTime, interval: Long, month: Int, requestedDay: Int): LocalDateTime {
        val targetYear = base.plusYears(interval).year
        val targetMonth = month.coerceIn(1, 12)
        val maxDay = java.time.YearMonth.of(targetYear, targetMonth).lengthOfMonth()
        return base.withYear(targetYear).withMonth(targetMonth).withDayOfMonth(requestedDay.coerceIn(1, maxDay))
    }

    private fun nextWeekly(reminder: ReminderEntity, base: LocalDateTime, afterMillis: Long): LocalDateTime? {
        val selectedDays = selectedWeekdays(reminder)
        if (selectedDays.isEmpty()) return base.plusWeeks(reminder.interval.toLong())

        val zone = ZoneId.of(reminder.timezone)
        val anchorWeek = Instant.ofEpochMilli(reminder.scheduledAt).atZone(zone).toLocalDate()
            .with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
        val baseDate = base.toLocalDate()
        for (dayOffset in 1..(reminder.interval.coerceAtLeast(1) * 7 + 7)) {
            val date = baseDate.plusDays(dayOffset.toLong())
            val candidateWeek = date.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
            val weeksFromAnchor = ChronoUnit.DAYS.between(anchorWeek, candidateWeek) / 7
            if (weeksFromAnchor >= 0 && weeksFromAnchor % reminder.interval.coerceAtLeast(1).toLong() == 0L && date.dayOfWeek in selectedDays) {
                val candidate = date.atTime(base.toLocalTime())
                if (candidate.atZone(zone).toInstant().toEpochMilli() > afterMillis) return candidate
            }
        }
        return null
    }

    fun occurrencesInRange(reminder: ReminderEntity, rangeStart: Long, rangeEnd: Long): List<Long> {
        if (!reminder.active || rangeEnd < rangeStart) return emptyList()
        if (reminder.recurrenceType == "WEEKLY" || reminder.recurrenceType == "CUSTOM_WEEKS") {
            val zone = ZoneId.of(reminder.timezone)
            val selectedDays = selectedWeekdays(reminder)
            if (selectedDays.isEmpty()) return emptyList()
            val startDate = Instant.ofEpochMilli(rangeStart).atZone(zone).toLocalDate()
            val endDate = Instant.ofEpochMilli(rangeEnd).atZone(zone).toLocalDate().minusDays(1)
            val firstDate = Instant.ofEpochMilli(reminder.scheduledAt).atZone(zone).toLocalDate()
            val anchorWeek = firstDate.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
            val scheduledTime = Instant.ofEpochMilli(reminder.scheduledAt).atZone(zone).toLocalTime()
            val interval = reminder.interval.coerceAtLeast(1).toLong()
            val occurrences = mutableListOf<Long>()
            var date = if (startDate.isBefore(firstDate)) firstDate else startDate
            while (!date.isAfter(endDate)) {
                val candidateWeek = date.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
                val weeksFromAnchor = ChronoUnit.DAYS.between(anchorWeek, candidateWeek) / 7
                if (date.dayOfWeek in selectedDays && weeksFromAnchor >= 0 && weeksFromAnchor % interval == 0L) {
                    val candidateMillis = date.atTime(scheduledTime).atZone(zone).toInstant().toEpochMilli()
                    if (candidateMillis in rangeStart until rangeEnd && isWithinRepeatEnd(reminder, candidateMillis) &&
                        !isSkippedOccurrence(reminder, candidateMillis)) occurrences.add(candidateMillis)
                }
                date = date.plusDays(1)
            }
            return occurrences
        }
        val occurrences = mutableListOf<Long>()
        var current = reminder.scheduledAt
        var occurrenceCount = reminder.occurrenceCount
        var guard = 0
        while (guard < 3660) {
            if (current in rangeStart until rangeEnd && isWithinRepeatEnd(reminder, current) &&
                !isSkippedOccurrence(reminder, current)) occurrences.add(current)
            if (!isWithinRepeatEnd(reminder, current)) break
            if (current >= rangeEnd) break
            val progress = findNextOccurrenceProgress(reminder.copy(occurrenceCount = occurrenceCount), current) ?: break
            if (progress.scheduledAt <= current) break
            occurrenceCount += 1 + progress.skippedCount
            current = progress.scheduledAt
            guard++
        }
        return occurrences
    }

    fun missedSince(reminder: ReminderEntity, now: Long): Boolean = reminder.active && !reminder.completed && reminder.scheduledAt < now
}
