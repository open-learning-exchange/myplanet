package org.ole.planet.myplanet.data.room.dao

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Upsert
import org.ole.planet.myplanet.model.CourseStep

data class CourseStepCount(val courseId: String?, val count: Int)

data class CourseStepTask(val courseId: String?, val stepNum: Int, val examId: String)

@Dao
interface CourseStepDao {
    @Query("SELECT * FROM course_steps WHERE courseId = :courseId ORDER BY stepIndex, rowid") suspend fun getByCourseId(courseId: String): List<CourseStep>
    @Query("SELECT * FROM course_steps WHERE courseId IN (:courseIds) ORDER BY courseId, stepIndex, rowid") suspend fun getByCourseIdsInternal(courseIds: List<String>): List<CourseStep>
    suspend fun getByCourseIds(courseIds: List<String>): List<CourseStep> {
        if (courseIds.isEmpty()) return emptyList()
        return courseIds.distinct().chunked(900).flatMap { getByCourseIdsInternal(it) }
    }
    @Query("SELECT courseId, COUNT(*) AS count FROM course_steps WHERE courseId IN (:courseIds) GROUP BY courseId")
    suspend fun countByCourseIdsInternal(courseIds: List<String>): List<CourseStepCount>
    suspend fun countByCourseIds(courseIds: List<String>): Map<String, Int> {
        if (courseIds.isEmpty()) return emptyMap()
        return courseIds.distinct().chunked(900)
            .flatMap { countByCourseIdsInternal(it) }
            .mapNotNull { count -> count.courseId?.let { it to count.count } }
            .toMap()
    }
    @Query(
        "SELECT s.courseId AS courseId, " +
            "(SELECT COUNT(*) FROM course_steps s2 WHERE s2.courseId = s.courseId AND " +
            "(s2.stepIndex < s.stepIndex OR (s2.stepIndex = s.stepIndex AND s2.rowid <= s.rowid))) AS stepNum, " +
            "e.id AS examId " +
            "FROM course_steps s JOIN exams e ON e.stepId = s.id AND e.noOfQuestions > 0 " +
            "WHERE s.courseId IN (:courseIds)"
    )
    suspend fun getTasksByCourseIdsInternal(courseIds: List<String>): List<CourseStepTask>
    suspend fun getTasksByCourseIds(courseIds: List<String>): List<CourseStepTask> {
        if (courseIds.isEmpty()) return emptyList()
        return courseIds.distinct().chunked(900).flatMap { getTasksByCourseIdsInternal(it) }
    }
    @Query("SELECT * FROM course_steps WHERE id = :id LIMIT 1") suspend fun getById(id: String): CourseStep?
    @Upsert suspend fun upsertAll(items: List<CourseStep>)
    @Query("SELECT id FROM course_steps WHERE courseId = :courseId") suspend fun getIdsByCourseId(courseId: String): List<String>
    @Query("DELETE FROM course_steps WHERE courseId = :courseId AND id IN (:ids)") suspend fun deleteByIdsInCourse(courseId: String, ids: List<String>)
    @Query("DELETE FROM course_steps WHERE courseId = :courseId") suspend fun deleteByCourseId(courseId: String)

    @Transaction
    suspend fun deleteStaleSteps(courseId: String, keepIds: List<String>) {
        if (keepIds.isEmpty()) {
            deleteByCourseId(courseId)
        } else {
            val stale = getIdsByCourseId(courseId) - keepIds.toSet()
            if (stale.isNotEmpty()) {
                stale.chunked(900).forEach { deleteByIdsInCourse(courseId, it) }
            }
        }
    }
}
