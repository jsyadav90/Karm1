package com.offline.reminder

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import com.offline.reminder.data.ReminderDatabase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class ReminderMigrationTest {
    @Test
    fun migrateVersion1To5PreservesReminder() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val file = File(context.cacheDir, "migration-test.db")
        file.delete()
        val callback = object : SupportSQLiteOpenHelper.Callback(1) {
            override fun onCreate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                db.execSQL("CREATE TABLE reminders (id INTEGER NOT NULL PRIMARY KEY, title TEXT NOT NULL, description TEXT NOT NULL, scheduledAt INTEGER NOT NULL, timezone TEXT NOT NULL, alarmType TEXT NOT NULL, notificationEnabled INTEGER NOT NULL, soundEnabled INTEGER NOT NULL, vibrationEnabled INTEGER NOT NULL, priority TEXT NOT NULL, recurrenceType TEXT NOT NULL, interval INTEGER NOT NULL, weekdays TEXT NOT NULL, repeatUntil INTEGER, maxOccurrences INTEGER, occurrenceCount INTEGER NOT NULL, snoozeMinutes INTEGER NOT NULL, snoozedUntil INTEGER, active INTEGER NOT NULL, completed INTEGER NOT NULL, completedAt INTEGER, dismissed INTEGER NOT NULL, createdAt INTEGER NOT NULL, updatedAt INTEGER NOT NULL)")
                db.execSQL("CREATE INDEX index_reminders_scheduledAt ON reminders(scheduledAt)")
                db.execSQL("CREATE INDEX index_reminders_completed ON reminders(completed)")
                db.execSQL("CREATE INDEX index_reminders_active ON reminders(active)")
                db.execSQL("INSERT INTO reminders (id,title,description,scheduledAt,timezone,alarmType,notificationEnabled,soundEnabled,vibrationEnabled,priority,recurrenceType,interval,weekdays,repeatUntil,maxOccurrences,occurrenceCount,snoozeMinutes,snoozedUntil,active,completed,completedAt,dismissed,createdAt,updatedAt) VALUES (7,'Migration','Preserved',123,'UTC','NOTIFICATION',1,1,1,'DEFAULT','NONE',1,'',NULL,NULL,0,10,NULL,1,0,NULL,0,456,789)")
            }
            override fun onUpgrade(db: androidx.sqlite.db.SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
        }
        val config = SupportSQLiteOpenHelper.Configuration.builder(context)
            .name(file.absolutePath)
            .callback(callback)
            .build()
        val supportDb = FrameworkSQLiteOpenHelperFactory().create(config).writableDatabase
        ReminderDatabase.MIGRATIONS.forEach { it.migrate(supportDb) }

        val cursor = supportDb.query("SELECT title,dueAt,ringtoneUri,completedOccurrenceCount,snoozeCount,skippedOccurrenceDates FROM reminders WHERE id=7")
        assertTrue(cursor.moveToFirst())
        assertEquals("Migration", cursor.getString(0))
        assertTrue(cursor.isNull(1))
        assertTrue(cursor.isNull(2))
        assertEquals(0, cursor.getInt(3))
        assertEquals(0, cursor.getInt(4))
        assertEquals("", cursor.getString(5))
        cursor.close()
        supportDb.close()
        file.delete()
    }
}
