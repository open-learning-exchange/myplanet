package org.ole.planet.myplanet.data.room.dao

import androidx.room.Dao
import androidx.room.Query
import androidx.room.RawQuery
import androidx.room.Transaction
import androidx.room.Upsert
import androidx.sqlite.db.SimpleSQLiteQuery
import androidx.sqlite.db.SupportSQLiteQuery
import org.ole.planet.myplanet.model.CourseProgress

@Dao
interface CourseProgressDao {
    @Query("SELECT * FROM course_progress WHERE userId IS :userId AND courseId IN (:courseIds)")
    suspend fun getByUserAndCourseIdsInternal(userId: String?, courseIds: List<String>): List<CourseProgress>

    suspend fun getByUserAndCourseIds(userId: String?, courseIds: List<String>): List<CourseProgress> {
        if (courseIds.isEmpty()) return emptyList()
        return courseIds.distinct().chunked(899).flatMap { getByUserAndCourseIdsInternal(userId, it) }
    }

    @Query("SELECT * FROM course_progress WHERE userId IS :userId AND courseId IS :courseId")
    suspend fun getByUserAndCourse(userId: String?, courseId: String?): List<CourseProgress>

    @Query("SELECT * FROM course_progress WHERE userId IS :userId")
    suspend fun getByUser(userId: String?): List<CourseProgress>

    @Query("SELECT * FROM course_progress WHERE courseId IS :courseId AND userId IS :userId AND stepNum = :stepNum LIMIT 1")
    suspend fun findByCourseUserAndStep(courseId: String?, userId: String?, stepNum: Int): CourseProgress?

    @Query("SELECT * FROM course_progress WHERE id IN (:ids)")
    suspend fun getByIds(ids: List<String>): List<CourseProgress>

    @RawQuery
    suspend fun getByExactKeysRaw(query: SupportSQLiteQuery): List<CourseProgress>

    suspend fun getByCourseUsersAndSteps(tuples: List<Triple<String, String, Int>>): List<CourseProgress> {
        if (tuples.isEmpty()) return emptyList()
        val distinctTuples = tuples.distinct()
        val results = ArrayList<CourseProgress>()
        distinctTuples.chunked(250).forEach { chunk ->
            val clauses = chunk.joinToString(" OR ") { "(courseId IS ? AND userId IS ? AND stepNum = ?)" }
            val sql = "SELECT * FROM course_progress WHERE $clauses"
            val bindArgs = ArrayList<Any?>(chunk.size * 3)
            for ((courseId, userId, stepNum) in chunk) {
                bindArgs.add(courseId)
                bindArgs.add(userId)
                bindArgs.add(stepNum)
            }
            results.addAll(getByExactKeysRaw(SimpleSQLiteQuery(sql, bindArgs.toTypedArray())))
        }
        return results
    }

    @Query("SELECT * FROM course_progress WHERE (_id IS NULL OR isUpdated = 1) AND userId NOT LIKE 'guest%'")
    suspend fun getPendingUploads(): List<CourseProgress>

    @Query("UPDATE course_progress SET _id = :remoteId, _rev = :rev, isUpdated = 0 WHERE id = :localId")
    suspend fun markUploaded(localId: String, remoteId: String, rev: String): Int

    @Query("UPDATE course_progress SET isUpdated = CASE WHEN _id IS NOT NULL AND passed != :passed THEN 1 ELSE isUpdated END, passed = :passed WHERE courseId = :courseId AND stepNum = :stepNum AND userId IS :userId")
    suspend fun updatePassedByCourseAndStep(courseId: String, stepNum: Int, passed: Boolean, userId: String?): Int

    @Upsert
    suspend fun upsert(progress: CourseProgress)

    @Upsert
    suspend fun upsertAll(progress: List<CourseProgress>)

    @Query("DELETE FROM course_progress WHERE id IN (:ids)")
    suspend fun deleteByIdsInternal(ids: List<String>): Int

    suspend fun deleteByIds(ids: List<String>) {
        ids.distinct().chunked(899).forEach { deleteByIdsInternal(it) }
    }

    @Query(
        "UPDATE course_progress SET isUpdated = CASE WHEN passed = 0 THEN 1 ELSE isUpdated END, passed = 1 " +
            "WHERE id IN (SELECT d._id FROM course_progress d WHERE d._id IN (:docIds) AND d.id != d._id AND d.passed = 1)"
    )
    suspend fun carryPassedFromSupersededRows(docIds: List<String>): Int

    @Query("DELETE FROM course_progress WHERE _id IN (:docIds) AND id != _id AND _id IN (SELECT id FROM course_progress)")
    suspend fun deleteSupersededRows(docIds: List<String>): Int

    @Transaction
    suspend fun upsertFromSync(progress: List<CourseProgress>, replacedIds: List<String>) {
        if (replacedIds.isNotEmpty()) deleteByIds(replacedIds)
        if (progress.isNotEmpty()) upsertAll(progress)
        progress.mapNotNull { it._id }.distinct().chunked(899).forEach { docIds ->
            carryPassedFromSupersededRows(docIds)
            deleteSupersededRows(docIds)
        }
    }
}
