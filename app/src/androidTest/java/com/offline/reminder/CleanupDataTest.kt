package com.offline.reminder

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.offline.reminder.data.ReminderDatabase
import com.offline.reminder.data.ReminderEntity
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class CleanupDataTest {
    @Test
    fun deletesOnlyOldCompletedReminders() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val dao = ReminderDatabase.get(context).reminderDao()
        val now = System.currentTimeMillis()
        val old = ReminderEntity(910001L, "Old completed", "", now - 10_000L, "UTC", completed = true, completedAt = now - 10_000L, createdAt = now, updatedAt = now)
        val recent = ReminderEntity(910002L, "Recent completed", "", now - 5_000L, "UTC", completed = true, completedAt = now - 5_000L, createdAt = now, updatedAt = now)
        val pending = ReminderEntity(910003L, "Pending", "", now + 60_000L, "UTC", createdAt = now, updatedAt = now)
        val addedAfterCleanup = ReminderEntity(910004L, "Added after cleanup", "", now + 120_000L, "UTC", createdAt = now, updatedAt = now)
        runBlocking {
            dao.insert(old)
            dao.insert(recent)
            dao.insert(pending)
            dao.deleteCompletedBefore(now - 7_000L)
            dao.insert(addedAfterCleanup)
        }
        runBlocking {
            assertNull(dao.getById(old.id))
            assertNotNull(dao.getById(recent.id))
            assertNotNull(dao.getById(pending.id))
            assertNotNull(dao.getById(addedAfterCleanup.id))
        }
    }
}
