package com.offline.reminder

import com.offline.reminder.data.ReminderDao
import com.offline.reminder.data.ReminderEntity
import kotlinx.coroutines.flow.Flow

class ReminderRepository(private val dao: ReminderDao) {
    fun observeAll(): Flow<List<ReminderEntity>> = dao.observeAll()
    suspend fun get(id: Long) = dao.getById(id)
    suspend fun save(reminder: ReminderEntity) { dao.insert(reminder) }
    suspend fun update(reminder: ReminderEntity) { dao.update(reminder) }
    suspend fun delete(reminder: ReminderEntity) = dao.delete(reminder)
    suspend fun complete(id: Long, completed: Boolean) = dao.setCompleted(id, completed, if (completed) System.currentTimeMillis() else null, System.currentTimeMillis())
    suspend fun skipOccurrence(reminder: ReminderEntity, occurrenceMillis: Long): ReminderEntity? {
        val updated = RecurrenceEngine.skipOccurrence(reminder, occurrenceMillis)
        if (updated == null) {
            dao.delete(reminder)
        } else {
            dao.update(updated)
        }
        return updated
    }

    suspend fun completeOccurrence(reminder: ReminderEntity): ReminderEntity {
        val now = System.currentTimeMillis()
        val progress = RecurrenceEngine.nextOccurrenceProgress(reminder, reminder.scheduledAt)
        val updated = if (progress == null) {
            reminder.copy(
                completed = true,
                active = false,
                completedAt = now,
                completedOccurrenceCount = reminder.completedOccurrenceCount + 1,
                snoozedUntil = null,
                snoozeCount = 0,
                updatedAt = now
            )
        } else {
            val next = progress.scheduledAt
            reminder.copy(
                scheduledAt = next,
                dueAt = reminder.dueAt?.let { it + (next - reminder.scheduledAt) },
                occurrenceCount = reminder.occurrenceCount + 1 + progress.skippedCount,
                completedOccurrenceCount = reminder.completedOccurrenceCount + 1,
                completedAt = now,
                snoozedUntil = null,
                snoozeCount = 0,
                updatedAt = now
            )
        }
        dao.update(updated)
        return updated
    }
    suspend fun pause(id: Long, active: Boolean) = dao.setActive(id, active, System.currentTimeMillis())
    fun search(query: String, completedOnly: Int, completed: Boolean, from: Long, to: Long) = dao.search(query, completedOnly, completed, from, to)
}
