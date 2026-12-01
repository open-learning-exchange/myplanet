package org.ole.planet.myplanet.repository

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.reflect.TypeToken
import java.util.Date
import java.util.UUID
import javax.inject.Inject
import kotlinx.coroutines.withContext
import org.ole.planet.myplanet.data.room.dao.CourseProgressDao
import org.ole.planet.myplanet.data.room.dao.CourseStepDao
import org.ole.planet.myplanet.data.room.dao.CourseStepTask
import org.ole.planet.myplanet.data.room.dao.ExamDao
import org.ole.planet.myplanet.data.room.dao.QuestionDao
import org.ole.planet.myplanet.model.Answer
import org.ole.planet.myplanet.model.CourseCompletion
import org.ole.planet.myplanet.model.CourseProgress
import org.ole.planet.myplanet.model.CourseProgressState
import org.ole.planet.myplanet.model.CourseStep
import org.ole.planet.myplanet.model.CoursesProgressRow
import org.ole.planet.myplanet.model.ExamQuestion
import org.ole.planet.myplanet.model.StepExam
import org.ole.planet.myplanet.model.Submission
import org.ole.planet.myplanet.utils.DispatcherProvider
import org.ole.planet.myplanet.utils.GsonUtils

class ProgressRepositoryImpl @Inject constructor(
    private val dispatcherProvider: DispatcherProvider,
    private val coursesRepositoryLazy: dagger.Lazy<CoursesRepository>,
    private val activitiesRepositoryLazy: dagger.Lazy<ActivitiesRepository>,
    private val submissionsRepositoryLazy: dagger.Lazy<SubmissionsRepository>,
    private val courseProgressDao: CourseProgressDao,
    private val courseStepDao: CourseStepDao,
    private val examDao: ExamDao,
    private val questionDao: QuestionDao
) : ProgressRepository {
    override suspend fun getCourseProgress(courseIds: List<String>, userId: String?): Map<String, CourseProgressState> = withContext(dispatcherProvider.default) {
        val allCounts = if (courseIds.isEmpty()) {
            emptyMap()
        } else {
            courseStepDao.countByCourseIds(courseIds)
        }
        val allProgresses = if (courseIds.isEmpty()) emptyList() else courseProgressDao.getByUserAndCourseIds(userId, courseIds)

        val progressesByCourseId = allProgresses.groupBy { it.courseId }
        val tasksByCourseId = if (courseIds.isEmpty()) emptyMap() else courseStepDao.getTasksByCourseIds(courseIds).groupBy { it.courseId }
        val finishedParentIds = if (courseIds.isEmpty()) emptySet() else finishedParentIds(userId)

        val map = HashMap<String, CourseProgressState>()
        for (courseId in courseIds) {
            val count = allCounts[courseId] ?: 0
            val progresses = progressesByCourseId[courseId] ?: emptyList()
            map[courseId] = CourseProgressState(
                max = count,
                current = calculateCurrentProgress(count, courseId, progresses, tasksByCourseId[courseId].orEmpty(), finishedParentIds)
            )
        }
        map
    }

    private suspend fun finishedParentIds(userId: String?): Set<String> =
        submissionsRepositoryLazy.get().getFinishedSubmissionParentIds(userId).toHashSet()

    override suspend fun fetchCourseData(userId: String?): JsonArray {
        val mycourses = coursesRepositoryLazy.get().getMyCourses(userId ?: "")
        val arr = JsonArray()
        val courseIds = mycourses.mapNotNull { it.courseId }
        val courseProgress = getCourseProgress(courseIds, userId)

        val allExams = if (courseIds.isEmpty()) {
            emptyList()
        } else {
            examDao.getByCourseIds(courseIds)
        }
        val examsByCourseId = allExams.groupBy { it.courseId }
        // Same row order the course step screen numbers its steps by.
        val stepsByCourseId = courseStepDao.getByCourseIds(courseIds).groupBy { it.courseId }
        val courseIdsSet = courseIds.toHashSet()
        val submissionsByCourseId = submissionsRepositoryLazy.get().getExamSubmissionsByUser(userId)
            .groupBy { submission ->
                val parentId = submission.parentId
                if (parentId != null) {
                    val parts = parentId.split("@")
                    parts.lastOrNull { courseIdsSet.contains(it) }
                } else {
                    null
                }
            }
        
        val allSubmissionIds = submissionsByCourseId.filterKeys { it != null }.values.flatten().map { it.id }
        val allAnswers = if (allSubmissionIds.isEmpty()) emptyList() else submissionsRepositoryLazy.get().getAnswersBySubmissionIds(allSubmissionIds)
        val answersBySubmissionId = allAnswers.groupBy { it.submissionId }
        val questionIds = allAnswers.mapNotNull { it.questionId }.distinct()
        val questionsMap = if (questionIds.isEmpty()) emptyMap() else questionDao.getByIds(questionIds).associateBy { it.id }

        mycourses.forEach { course ->
            val obj = JsonObject()
            obj.addProperty("courseName", course.courseTitle)
            obj.addProperty("courseId", course.courseId)

            val progressState = courseProgress[course.courseId]
            if (progressState != null) {
                val progressObj = JsonObject()
                progressObj.addProperty("max", progressState.max)
                progressObj.addProperty("current", progressState.current)
                obj.add("progress", progressObj)
            } else {
                obj.add("progress", null)
            }

            val submissions = submissionsByCourseId[course.courseId].orEmpty()

            val exams = examsByCourseId[course.courseId] ?: emptyList()

            if (submissions.isNotEmpty()) {
                val stepIndexById = stepsByCourseId[course.courseId].orEmpty()
                    .withIndex().associate { (index, step) -> step.id to index }
                val stepIndexByExamId = exams.mapNotNull { exam ->
                    stepIndexById[exam.stepId]?.let { exam.id to it }
                }.toMap()
                submissionMap(submissions, exams.mapTo(HashSet()) { it.id }, stepIndexByExamId, answersBySubmissionId, questionsMap, obj)
            }
            arr.add(obj)
        }
        return arr
    }

    override suspend fun getCourseProgressRows(userId: String?): List<CoursesProgressRow> = withContext(dispatcherProvider.default) {
        val jsonArray = fetchCourseData(userId)
        parseCourseProgressRows(jsonArray)
    }

    private fun parseCourseProgressRows(jsonArray: JsonArray): List<CoursesProgressRow> {
        return jsonArray.mapNotNull { element ->
            if (!element.isJsonObject) return@mapNotNull null
            val obj = element.asJsonObject

            val courseId = if (obj.has("courseId") && !obj.get("courseId").isJsonNull) obj.get("courseId").asString else null
            val courseName = if (obj.has("courseName") && !obj.get("courseName").isJsonNull) obj.get("courseName").asString else null
            if (courseId == null || courseName == null) return@mapNotNull null

            val progressObj = obj.get("progress")?.takeIf { it.isJsonObject }?.asJsonObject
            val progressCurrent = progressObj?.get("current")?.takeIf { !it.isJsonNull }?.asInt
            val progressMax = progressObj?.get("max")?.takeIf { !it.isJsonNull }?.asInt

            val mistakes = obj.get("mistakes")?.takeIf { !it.isJsonNull }?.asInt

            val stepMistakeElem = obj.get("stepMistake")
            val stepMistake: Map<String, Int>? = if (stepMistakeElem != null && !stepMistakeElem.isJsonNull) {
                GsonUtils.gson.fromJson(stepMistakeElem, stepMistakeMapType)
            } else {
                null
            }

            CoursesProgressRow(
                courseId = courseId,
                courseName = courseName,
                progressCurrent = progressCurrent,
                progressMax = progressMax,
                mistakes = mistakes,
                stepMistake = stepMistake
            )
        }
    }

    override suspend fun getCurrentProgress(
        steps: List<CourseStep?>?, userId: String?, courseId: String?
    ): Int {
        val progresses = courseProgressDao.getByUserAndCourse(userId, courseId)
        val stepsSize = steps?.size ?: 0
        if (courseId.isNullOrEmpty() || stepsSize == 0) return calculateCurrentProgress(stepsSize, courseId, progresses, emptyList(), emptySet())
        val tasks = courseStepDao.getTasksByCourseIds(listOf(courseId))
        val finished = if (tasks.isEmpty()) emptySet() else finishedParentIds(userId)
        return calculateCurrentProgress(stepsSize, courseId, progresses, tasks, finished)
    }

    override suspend fun saveEarnedExamPasses(
        steps: List<CourseStep?>?,
        userId: String?,
        planetCode: String?,
        parentCode: String?,
        courseId: String?
    ) {
        if (steps.isNullOrEmpty() || userId.isNullOrEmpty() || courseId.isNullOrEmpty()) return
        if (steps.none { it?.passingRequired == true }) return
        val examsByStepId = requiredExamsByStepId(steps, courseId)
        val passedStepNums = passedStepNums(userId, courseId)
        val parentIds = steps.mapIndexedNotNull { index, step ->
            val stepNum = index + 1
            if (stepNum in passedStepNums) return@mapIndexedNotNull null
            val exam = step?.id?.let { examsByStepId[it] } ?: return@mapIndexedNotNull null
            "${exam.id}@$courseId"
        }.toSet()
        if (parentIds.isEmpty()) return

        val submissionsRepository = submissionsRepositoryLazy.get()
        val candidateSubmissions = submissionsRepository.getExamSubmissionsByUser(userId)
            .filter { it.status == "complete" && it.parentId in parentIds }

        val submissionIds = candidateSubmissions.map { it.id }
        val answersBySubId = if (submissionIds.isEmpty()) {
            emptyMap()
        } else {
            submissionsRepository.getAnswersBySubmissionIds(submissionIds).groupBy { it.submissionId }
        }

        candidateSubmissions.forEach { attempt ->
            attempt.answers = answersBySubId[attempt.id].orEmpty().toMutableList()
        }

        val attemptsByParentId = candidateSubmissions.groupBy { it.parentId }

        steps.forEachIndexed { index, step ->
            val stepNum = index + 1
            val exam = step?.id?.let { examsByStepId[it] } ?: return@forEachIndexed
            if (stepNum in passedStepNums) return@forEachIndexed
            val attempts = attemptsByParentId["${exam.id}@$courseId"].orEmpty()
            val passed = attempts.any { attempt ->
                val answers = attempt.answers.orEmpty()
                exam.isPassingAttempt(attempt.grade, answers.isNotEmpty() && answers.all { it.grade == 1 })
            }
            if (passed) {
                saveCourseProgress(userId, planetCode, parentCode, courseId, stepNum, true)
            }
        }
    }

    override suspend fun getBlockingStepIndex(steps: List<CourseStep?>?, userId: String?, courseId: String?): Int {
        if (steps.isNullOrEmpty() || courseId.isNullOrEmpty()) return -1
        if (steps.none { it?.passingRequired == true }) return -1
        val examsByStepId = requiredExamsByStepId(steps, courseId)
        val passedStepNums = passedStepNums(userId, courseId)
        return steps.indices.firstOrNull { index ->
            val stepId = steps[index]?.id
            stepId != null && stepId in examsByStepId && (index + 1) !in passedStepNums
        } ?: -1
    }

    private suspend fun requiredExamsByStepId(steps: List<CourseStep?>, courseId: String): Map<String, StepExam> {
        val requiredStepIds = steps.mapNotNullTo(HashSet()) { step -> step?.id?.takeIf { step.passingRequired } }
        val exams = examDao.getByCourseIdAndType(courseId, "courses")
        val result = LinkedHashMap<String, StepExam>()
        for (exam in exams) {
            val stepId = exam.stepId
            if (stepId != null && stepId in requiredStepIds && exam.noOfQuestions > 0 && !result.containsKey(stepId)) {
                result[stepId] = exam
            }
        }
        return result
    }

    private suspend fun passedStepNums(userId: String?, courseId: String): Set<Int> {
        return courseProgressDao.getByUserAndCourse(userId, courseId)
            .mapNotNullTo(HashSet()) { if (it.passed) it.stepNum else null }
    }

    private fun calculateCurrentProgress(
        stepsSize: Int,
        courseId: String?,
        progresses: List<CourseProgress>,
        tasks: List<CourseStepTask>,
        finishedParentIds: Set<String>
    ): Int {
        val opened = BooleanArray(stepsSize + 1)
        progresses.forEach { progress ->
            val stepNum = progress.stepNum
            if (stepNum in 1..stepsSize) {
                opened[stepNum] = true
            }
        }
        val examIdsByStepNum = tasks.groupBy({ it.stepNum }, { it.examId })
        val completed = BooleanArray(stepsSize + 1) { stepNum ->
            val examIds = examIdsByStepNum[stepNum]
            when {
                stepNum == 0 -> false
                examIds.isNullOrEmpty() -> opened[stepNum]
                else -> examIds.all { "$it@$courseId" in finishedParentIds }
            }
        }

        var i = 1
        while (i <= stepsSize && completed[i]) {
            i++
        }
        return i - 1
    }

    // stepMistake is keyed by the 0-based position of the exam's step in the course, so the
    // progress screen can label each row with the step the learner actually saw.
    private fun submissionMap(
        submissions: List<Submission>,
        examIds: Set<String>,
        stepIndexByExamId: Map<String, Int>,
        answersBySubmissionId: Map<String?, List<Answer>>,
        questionsMap: Map<String, ExamQuestion>,
        obj: JsonObject
    ) {
        var totalMistakes = 0
        val mistakesByStep = sortedMapOf<Int, Int>()
        submissions.forEach { submission ->
            answersBySubmissionId[submission.id].orEmpty().forEach { answer ->
                val examId = answer.questionId?.let { questionsMap[it] }?.examId
                if (examId != null && examId in examIds) {
                    totalMistakes += answer.mistakes
                    stepIndexByExamId[examId]?.let { stepIndex ->
                        mistakesByStep[stepIndex] = (mistakesByStep[stepIndex] ?: 0) + answer.mistakes
                    }
                }
            }
        }
        if (submissions.isNotEmpty()) {
            val stepMistake = mistakesByStep.mapKeys { (stepIndex, _) -> stepIndex.toString() }
            obj.add("stepMistake", GsonUtils.gson.toJsonTree(stepMistake).asJsonObject)
            obj.addProperty("mistakes", totalMistakes)
        }
    }

    override suspend fun getProgressRecords(userId: String?): List<CourseProgress> {
        return courseProgressDao.getByUser(userId)
    }

    override suspend fun getCompletedCourses(userId: String): List<CourseCompletion> {
        val myCourses = coursesRepositoryLazy.get().getMyCourses(userId)
        val allProgressRecords = getProgressRecords(userId)

        val progressByCourse = allProgressRecords.groupBy { it.courseId }

        val completedCourses = mutableListOf<CourseCompletion>()
        myCourses.forEach { course ->
            val hasValidId = !course.courseId.isNullOrBlank()
            val hasValidTitle = !course.courseTitle.isNullOrBlank()
            val courseProgressRecords = progressByCourse[course.courseId].orEmpty()

            val passedSteps = courseProgressRecords
                .mapNotNullTo(HashSet()) { if (it.passed) it.stepNum else null }
                .size
            val totalSteps = course.getNumberOfSteps()

            val allStepsPassed = passedSteps == totalSteps && totalSteps > 0

            if (allStepsPassed && hasValidId && hasValidTitle) {
                completedCourses.add(CourseCompletion(course.courseId, course.courseTitle))
            }
        }
        return completedCourses
    }

    override suspend fun saveCourseProgress(
        userId: String?,
        planetCode: String?,
        parentCode: String?,
        courseId: String?,
        stepNum: Int,
        passed: Boolean?
    ) {
        val now = Date().time
        val courseProgress = courseProgressDao.findByCourseUserAndStep(courseId, userId, stepNum)
            ?: CourseProgress().apply {
                id = UUID.randomUUID().toString()
                createdDate = now
            }
        courseProgress.courseId = courseId
        courseProgress.stepNum = stepNum
        if (passed != null) {
            if (passed != courseProgress.passed && courseProgress._id != null) {
                courseProgress.isUpdated = true
            }
            courseProgress.passed = passed
        }
        courseProgress.createdOn = planetCode
        courseProgress.updatedDate = now
        courseProgress.parentCode = parentCode
        courseProgress.userId = userId
        courseProgressDao.upsert(courseProgress)
    }

    override suspend fun hasUserCompletedSync(userId: String): Boolean = withContext(dispatcherProvider.io) {
        activitiesRepositoryLazy.get().hasUserCompletedSync(userId)
    }

    private fun courseProgressFromJson(
        act: JsonObject,
        existingProgress: CourseProgress?,
        localRecord: CourseProgress?
    ): CourseProgress {
        val docId = GsonUtils.getString("_id", act)
        val localPassed = localRecord?.passed ?: false
        val courseProgress = existingProgress
            ?: localRecord
            ?: CourseProgress().apply { id = docId }

        courseProgress.id = docId
        courseProgress._id = docId
        courseProgress._rev = GsonUtils.getString("_rev", act)
        if (!courseProgress.passed) {
            courseProgress.passed = GsonUtils.getBoolean("passed", act) || localPassed
        }
        if (courseProgress.passed && !GsonUtils.getBoolean("passed", act)) {
            courseProgress.isUpdated = true
        }
        courseProgress.stepNum = GsonUtils.getInt("stepNum", act)
        courseProgress.userId = GsonUtils.getString("userId", act)
        courseProgress.parentCode = GsonUtils.getString("parentCode", act)
        courseProgress.courseId = GsonUtils.getString("courseId", act)
        courseProgress.createdOn = GsonUtils.getString("createdOn", act)
        courseProgress.createdDate = GsonUtils.getLong("createdDate", act)
        courseProgress.updatedDate = GsonUtils.getLong("updatedDate", act)
        return courseProgress
    }

    private data class CourseProgressSyncKeys(
        val doc: JsonObject,
        val docId: String,
        val courseId: String,
        val userId: String,
        val stepNum: Int
    )

    override suspend fun insertCourseProgressFromSync(docs: List<JsonObject>) {
        val syncKeys = docs.map { act ->
            CourseProgressSyncKeys(
                doc = act,
                docId = GsonUtils.getString("_id", act),
                courseId = GsonUtils.getString("courseId", act),
                userId = GsonUtils.getString("userId", act),
                stepNum = GsonUtils.getInt("stepNum", act)
            )
        }

        val docIds = syncKeys.mapNotNullTo(LinkedHashSet()) { keys -> keys.docId.takeIf { it.isNotEmpty() } }.toList()
        val requestedTuples = syncKeys.mapNotNull { keys ->
            if (keys.courseId.isNotEmpty() && keys.userId.isNotEmpty()) {
                Triple(keys.courseId, keys.userId, keys.stepNum)
            } else {
                null
            }
        }.distinct()

        val existingProgresses = if (docIds.isNotEmpty()) {
            courseProgressDao.getByIds(docIds).associateBy { it.id }
        } else {
            emptyMap()
        }

        val localRecords = if (requestedTuples.isNotEmpty()) {
            courseProgressDao.getByCourseUsersAndSteps(requestedTuples)
        } else {
            emptyList()
        }

        val localRecordsByKey = localRecords.groupBy { Triple(it.courseId, it.userId, it.stepNum) }

        val progress = syncKeys.map { keys ->
            val existingProgress = existingProgresses[keys.docId]
            val localRecord = if (existingProgress == null) {
                localRecordsByKey[Triple<String?, String?, Int>(keys.courseId, keys.userId, keys.stepNum)]
                    ?.find { it._id == null || it._id == keys.docId }
            } else {
                null
            }
            courseProgressFromJson(keys.doc, existingProgress, localRecord)
        }

        if (progress.isNotEmpty()) {
            courseProgressDao.upsertAll(progress)
        }
    }

    override fun findProgressForCourse(courseData: JsonArray, courseId: String): JsonObject? {
        courseData.forEach { element ->
            val course = element.asJsonObject
            if (GsonUtils.getString("courseId", course) == courseId) {
                return course.getAsJsonObject("progress")
            }
        }
        return null
    }

    override suspend fun getPendingCourseProgressUploads(): List<CourseProgress> {
        return courseProgressDao.getPendingUploads()
    }

    override suspend fun markCourseProgressUploaded(localId: String, remoteId: String, rev: String): Boolean {
        return courseProgressDao.markUploaded(localId, remoteId, rev) != 0
    }

    companion object {
        private val stepMistakeMapType = object : TypeToken<Map<String, Int>>() {}.type
    }
}
