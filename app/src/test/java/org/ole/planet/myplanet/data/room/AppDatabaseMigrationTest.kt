package org.ole.planet.myplanet.data.room

import android.app.Application
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.ole.planet.myplanet.model.CourseStep
import org.ole.planet.myplanet.model.MyLibrary
import org.ole.planet.myplanet.model.MyTeam
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class AppDatabaseMigrationTest {

    private val context = RuntimeEnvironment.getApplication()
    private val dbName = "migration-test.db"

    @After
    fun tearDown() {
        context.deleteDatabase(dbName)
    }

    private fun build() = Room.databaseBuilder(context, AppDatabase::class.java, dbName)
        .addMigrations(AppDatabase.MIGRATION_20_21, AppDatabase.MIGRATION_21_22, AppDatabase.MIGRATION_22_23)
        .fallbackToDestructiveMigration(true)
        .allowMainThreadQueries()
        .build()

    @Test
    fun `in-place migrations chain up to the current database version`() {
        assertEquals(AppDatabase.MIGRATION_21_22.startVersion, AppDatabase.MIGRATION_20_21.endVersion)
        assertEquals(AppDatabase.MIGRATION_22_23.startVersion, AppDatabase.MIGRATION_21_22.endVersion)
        assertEquals(AppDatabase.VERSION, AppDatabase.MIGRATION_22_23.endVersion)
    }

    private fun revertReceipts(raw: SQLiteDatabase) {
        raw.execSQL("ALTER TABLE `teams` DROP COLUMN `imageNames`")
        raw.execSQL("ALTER TABLE `teams` DROP COLUMN `removedImageNames`")
    }

    private fun revertCourseSteps(raw: SQLiteDatabase) {
        val columns = "`id`, `courseId`, `stepTitle`, `description`, `noOfResources`, `passingRequired`"
        raw.execSQL("ALTER TABLE `course_steps` RENAME TO `course_steps_new`")
        raw.execSQL("DROP INDEX `index_course_steps_courseId`")
        raw.execSQL(
            "CREATE TABLE `course_steps` (`id` TEXT NOT NULL, `courseId` TEXT, `stepTitle` TEXT, `description` TEXT, " +
                "`noOfResources` INTEGER, `passingRequired` INTEGER NOT NULL, PRIMARY KEY(`id`))"
        )
        raw.execSQL("INSERT INTO `course_steps` ($columns) SELECT $columns FROM `course_steps_new` ORDER BY rowid")
        raw.execSQL("DROP TABLE `course_steps_new`")
        raw.execSQL("CREATE INDEX `index_course_steps_courseId` ON `course_steps` (`courseId`)")
    }

    @Test
    fun `upgrading from 21 adds the step order and keeps unsynced rows`() = runBlocking {
        build().apply {
            myLibraryDao().upsertAll(listOf(MyLibrary().apply { id = "pending"; title = "Not uploaded yet" }))
            courseStepDao().upsertAll(listOf(CourseStep(id = "z", courseId = "c1"), CourseStep(id = "a", courseId = "c1")))
            close()
        }
        SQLiteDatabase.openDatabase(context.getDatabasePath(dbName).path, null, SQLiteDatabase.OPEN_READWRITE).use { raw ->
            revertCourseSteps(raw)
            revertReceipts(raw)
            raw.version = 21
        }

        val db = build()
        val row = db.myLibraryDao().getById("pending")
        val steps = db.courseStepDao().getByCourseId("c1").map { it.id }
        db.close()

        assertEquals("Not uploaded yet", row?.title)
        assertEquals("steps keep their stored order until the next sync", listOf("z", "a"), steps)
    }

    @Test
    fun `upgrading from 20 adds the my_library indices and keeps unsynced rows`() = runBlocking {
        build().apply {
            myLibraryDao().upsertAll(listOf(MyLibrary().apply { id = "pending"; title = "Not uploaded yet" }))
            close()
        }
        SQLiteDatabase.openDatabase(context.getDatabasePath(dbName).path, null, SQLiteDatabase.OPEN_READWRITE).use { raw ->
            listOf("courseId", "stepId", "resourceLocalAddress").forEach {
                raw.execSQL("DROP INDEX `index_my_library_$it`")
            }
            revertCourseSteps(raw)
            revertReceipts(raw)
            raw.version = 20
        }

        val db = build()
        val row = db.myLibraryDao().getById("pending")
        val indices = db.openHelper.readableDatabase
            .query("SELECT name FROM sqlite_master WHERE type = 'index' AND tbl_name = 'my_library'")
            .use { c -> buildList { while (c.moveToNext()) add(c.getString(0)) } }
        db.close()

        assertEquals("Not uploaded yet", row?.title)
        assertTrue(indices.containsAll(listOf(
            "index_my_library_courseId",
            "index_my_library_stepId",
            "index_my_library_resourceLocalAddress"
        )))
    }

    @Test
    fun `upgrading from 22 keeps unsynced transactions and their receipt`() = runBlocking {
        build().apply {
            teamDao().upsert(MyTeam().apply { _id = "tx"; docType = "transaction"; amount = 12.5; imageName = "a.jpg"; updated = true })
            close()
        }
        SQLiteDatabase.openDatabase(context.getDatabasePath(dbName).path, null, SQLiteDatabase.OPEN_READWRITE).use { raw ->
            revertReceipts(raw)
            raw.version = 22
        }

        val db = build()
        val row = db.teamDao().getById("tx")
        db.close()

        assertEquals(12.5, row!!.amount, 0.0)
        assertTrue(row.updated)
        assertEquals(listOf("a.jpg"), row.receiptNames())
    }
}
