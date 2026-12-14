package com.offline.reminder.data

import androidx.room.*
import kotlinx.coroutines.flow.Flow

@Dao
interface ReminderDao {
    @Query("SELECT * FROM reminders ORDER BY scheduledAt ASC")
    fun observeAll(): Flow<List<ReminderEntity>>

    @Query("SELECT * FROM reminders WHERE id = :id")
    suspend fun getById(id: Long): ReminderEntity?

    @Query("SELECT * FROM reminders WHERE active = 1 AND dismissed = 0 ORDER BY scheduledAt ASC")
    suspend fun getActive(): List<ReminderEntity>

    @Query("SELECT * FROM reminders WHERE (:query = '' OR title LIKE '%' || :query || '%' OR description LIKE '%' || :query || '%') AND (:completedOnly = 0 OR completed = :completed) AND scheduledAt BETWEEN :from AND :to ORDER BY scheduledAt DESC")
    fun search(query: String, completedOnly: Int, completed: Boolean, from: Long, to: Long): Flow<List<ReminderEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(reminder: ReminderEntity): Long

    @Update
    suspend fun update(reminder: ReminderEntity)

    @Delete
    suspend fun delete(reminder: ReminderEntity)

    @Query("UPDATE reminders SET completed = :completed, active = CASE WHEN :completed = 1 THEN 0 ELSE 1 END, completedAt = :completedAt, snoozedUntil = NULL, snoozeCount = CASE WHEN :completed = 0 THEN 0 ELSE snoozeCount END, updatedAt = :updatedAt WHERE id = :id")
    suspend fun setCompleted(id: Long, completed: Boolean, completedAt: Long?, updatedAt: Long)

    @Query("UPDATE reminders SET completedAt = :completedAt, completedOccurrenceCount = completedOccurrenceCount + 1, updatedAt = :updatedAt WHERE id = :id")
    suspend fun completeOccurrence(id: Long, completedAt: Long, updatedAt: Long)

    @Query("UPDATE reminders SET active = :active, updatedAt = :updatedAt WHERE id = :id")
    suspend fun setActive(id: Long, active: Boolean, updatedAt: Long)

    @Query("UPDATE reminders SET snoozedUntil = :until, snoozeCount = :count, updatedAt = :updatedAt WHERE id = :id")
    suspend fun snooze(id: Long, until: Long?, count: Int, updatedAt: Long)

    @Query("DELETE FROM reminders WHERE completed = 1 AND completedAt IS NOT NULL AND completedAt < :cutoff")
    suspend fun deleteCompletedBefore(cutoff: Long)
}
