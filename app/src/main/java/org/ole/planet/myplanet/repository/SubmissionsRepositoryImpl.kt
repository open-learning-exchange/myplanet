package org.ole.planet.myplanet.repository

import com.google.gson.Gson
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.io.File
import java.util.Date
import java.util.UUID
import javax.inject.Inject
import javax.inject.Provider
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOf
import org.ole.planet.myplanet.data.room.dao.AnswerDao
import org.ole.planet.myplanet.data.room.dao.ExamDao
import org.ole.planet.myplanet.data.room.dao.QuestionDao
import org.ole.planet.myplanet.data.room.dao.SubmissionDao
import org.ole.planet.myplanet.data.room.dao.SubmitPhotosDao
import org.ole.planet.myplanet.data.room.dao.SubmitPhotosDao.UploadedPhoto
import org.ole.planet.myplanet.di.PlainGson
import org.ole.planet.myplanet.model.Answer
import org.ole.planet.myplanet.model.CreateExamSubmissionRequest
import org.ole.planet.myplanet.model.ExamAnswerData
import org.ole.planet.myplanet.model.MembershipDoc
import org.ole.planet.myplanet.model.QuestionAnswer
import org.ole.planet.myplanet.model.StepExam
import org.ole.planet.myplanet.model.Submission
import org.ole.planet.myplanet.model.SubmissionDetail
import org.ole.planet.myplanet.model.SubmissionItem
import org.ole.planet.myplanet.model.SubmissionRowProjection
import org.ole.planet.myplanet.model.SubmitPhotos
import org.ole.planet.myplanet.model.TeamReference
import org.ole.planet.myplanet.model.UserEntity
import org.ole.planet.myplanet.services.SharedPrefManager
import org.ole.planet.myplanet.utils.DeviceNameProvider
import org.ole.planet.myplanet.utils.ExamAnswerUtils
import org.ole.planet.myplanet.utils.GsonUtils
import org.ole.planet.myplanet.utils.NetworkUtils
import org.ole.planet.myplanet.utils.toSyncDocuments

class SubmissionsRepositoryImpl @Inject internal constructor(
    teamsRepositoryProvider: Provider<TeamsRepository>,
    private val userRepository: UserRepository,
    sharedPrefManager: SharedPrefManager,
    private val exporter: SubmissionsRepositoryExporter,
    private val submitPhotosDao: SubmitPhotosDao,
    private val submissionDao: SubmissionDao,
    private val answerDao: AnswerDao,
    private val examDao: ExamDao,
    private val questionDao: QuestionDao,
    @PlainGson private val gson: Gson,
    deviceNameProvider: DeviceNameProvider
) : SubmissionsRepository {

    override suspend fun generateSubmissionPdf(submissionId: String): File? {
        return exporter.generateSubmissionPdf(submissionId)
    }

    override suspend fun generateMultipleSubmissionsPdf(submissionIds: List<String>, examTitle: String): File? {
        return exporter.generateMultipleSubmissionsPdf(submissionIds, examTitle)
    }

    private suspend fun hydrateSubmissions(rows: List<Submission>): List<Submission> {
        if (rows.isEmpty()) return emptyList()
        val answersBySubmissionId = answerDao.getBySubmissionIds(rows.map { it.id }).groupBy { it.submissionId }
        return rows.map { row -> row.apply { answers = answersBySubmissionId[id].orEmpty().toMutableList(); teamId?.let { membershipDoc = MembershipDoc().apply { this.teamId = it } } } }
    }

    private suspend fun hydrateSubmission(row: Submission?): Submission? {
        return row?.let { hydrateSubmissions(listOf(it)).firstOrNull() }
    }

    override fun getPendingSurveysFlow(userId: String?): Flow<List<Submission>> {
        if (userId.isNullOrEmpty()) return flowOf(emptyList())
        return submissionDao.observePendingSurveys(userId)
    }

    private fun sameSubmissionStamps(old: List<Submission>, new: List<Submission>): Boolean {
        if (old.size != new.size) return false
        for (i in old.indices) {
            val o = old[i]
            val n = new[i]
            if (o.id != n.id || o.lastUpdateTime != n.lastUpdateTime) {
                return false
            }
        }
        return true
    }

    override fun getSubmissionsFlow(userId: String): Flow<List<Submission>> {
        return submissionDao.observeByUserId(userId).distinctUntilChanged { old, new ->
            sameSubmissionStamps(old, new)
        }
    }

    override suspend fun getSubmissionProjections(
        submissions: List<Submission>,
        userId: String,
        type: String,
        query: String,
        examMap: Map<String?, StepExam>,
    ): List<SubmissionRowProjection> {
        var filtered = when (type) {
            "survey" -> submissions.filter { it.userId == userId && it.type == "survey" }
            "survey_submission" -> submissions.filter {
                it.userId == userId && it.type == "survey" && it.status != "pending"
            }
            else -> submissions.filter { it.userId == userId && it.type != "survey" }
        }.sortedByDescending { it.lastUpdateTime }

        val searchQuery = query.trim()
        if (searchQuery.isNotEmpty()) {
            val examIds = examMap.mapNotNullTo(HashSet()) { (id, exam) ->
                if (exam.name?.contains(searchQuery, ignoreCase = true) == true) id else null
            }
            filtered = filtered.filter { examIds.contains(it.parentId) }
        }

        val uniqueRawSubmissions = mutableListOf<Submission>()
        val submissionCountMap = HashMap<String?, Int>()
        for (group in filtered.groupBy { it.parentId }.values) {
            val newest = group.maxByOrNull { it.lastUpdateTime } ?: continue
            uniqueRawSubmissions.add(newest)
            submissionCountMap[newest.id] = group.size
        }

        val userIds = uniqueRawSubmissions.mapNotNull { it.userId }.distinct()
        val fallbackUsersMap = userRepository.getUsersByIds(userIds).associateBy { it.id }

        return uniqueRawSubmissions.map { sub ->
            val name = getNormalizedSubmitterName(sub)
            val fallback = sub.userId?.let { fallbackUsersMap[it]?.name }
            val submitterName = name ?: fallback ?: ""
            val count = submissionCountMap[sub.id] ?: 1
            SubmissionRowProjection(sub, submitterName, count)
        }.sortedByDescending { it.submission.lastUpdateTime }
    }

    override suspend fun getPendingSurveys(userId: String?): List<Submission> {
        if (userId == null) return emptyList()
        return hydrateSubmissions(submissionDao.getPendingSurveys(userId))
    }

    private suspend fun getExamsByIds(examIds: List<String>): List<StepExam> {
        if (examIds.isEmpty()) return emptyList()
        return examDao.getByIds(examIds)
    }

    override suspend fun getUniquePendingSurveys(userId: String?): List<Submission> {
        if (userId == null) return emptyList()

        val candidates = submissionDao.getUniquePendingSurveyCandidates(userId)
        if (candidates.isEmpty()) {
            return emptyList()
        }

        val examIds = candidates.mapNotNullTo(LinkedHashSet()) { it.examIdFromParentId() }.toList()
        if (examIds.isEmpty()) {
            return emptyList()
        }

        val exams = getExamsByIds(examIds)
        val validExamIds = exams.map { it.id }.toSet()

        val uniqueSurveys = linkedMapOf<String, Submission>()
        candidates.forEach { submission ->
            val examId = submission.examIdFromParentId()
            if (examId != null && validExamIds.contains(examId) && !uniqueSurveys.containsKey(examId)) {
                uniqueSurveys[examId] = submission
            }
        }
        return hydrateSubmissions(uniqueSurveys.values.toList())
    }

    override suspend fun getSurveyTitlesFromSubmissions(
        submissions: List<Submission>
    ): List<String> {
        val examIds = submissions.mapNotNull { it.examIdFromParentId() }
        if (examIds.isEmpty()) {
            return emptyList()
        }

        val exams = getExamsByIds(examIds)
        val examMap = exams.associate { it.id to (it.name ?: "") }

        return submissions.map { submission ->
            val examId = submission.examIdFromParentId()
            examMap[examId] ?: ""
        }
    }

    override suspend fun getExamMap(
        submissions: List<Submission>
    ): Map<String?, StepExam> {
        val examIds = submissions.mapNotNull { it.examIdFromParentId() }.distinct()
        if (examIds.isEmpty()) {
            return emptyMap()
        }

        val exams = getExamsByIds(examIds)
        val examMap = exams.associateBy { it.id }

        return submissions.mapNotNull { sub ->
            val parentId = sub.parentId
            val examId = sub.examIdFromParentId()
            examMap[examId]?.let { parentId to it }
        }.toMap()
    }

    override suspend fun getSubmissionById(id: String): Submission? {
        return hydrateSubmission(submissionDao.getByIdOrRemoteId(id))
    }

    override suspend fun getSubmissionsByIds(ids: List<String>): List<Submission> {
        if (ids.isEmpty()) return emptyList()

        return hydrateSubmissions(submissionDao.getByIds(ids))
    }

    override suspend fun hasSubmission(
        stepExamId: String?,
        courseId: String?,
        userId: String?,
        type: String,
        finishedOnly: Boolean,
    ): Boolean {
        if (stepExamId.isNullOrBlank() || courseId.isNullOrBlank() || userId.isNullOrBlank()) {
            return false
        }

        if (questionDao.countByExamId(stepExamId) == 0) {
            return false
        }

        val parentId = "$stepExamId@$courseId"
        val count = if (finishedOnly) {
            submissionDao.countFinishedByUserParentAndType(userId, parentId, type)
        } else {
            submissionDao.countByUserParentAndType(userId, parentId, type)
        }
        return count > 0
    }

    override suspend fun hasPendingOfflineSubmissions(): Boolean {
        return submissionDao.countPendingOfflineSubmissions() > 0
    }

    override suspend fun hasPendingExamResults(): Boolean {
        return submissionDao.countPendingExamResults() > 0
    }

    override suspend fun createBulkSurveySubmissions(examId: String, userIds: List<String>) {
        val courseId = examDao.getById(examId)?.courseId
        val parentId = if (!courseId.isNullOrEmpty()) {
            "$examId@$courseId"
        } else {
            examId
        }

        userIds.chunked(500).forEach { chunk ->
            val existingSubmissions = submissionDao.getPendingByUsersAndParent(chunk, parentId)
            val existingUserIds = existingSubmissions.mapNotNull { it.userId }.toSet()
            val newSubmissions = chunk.mapNotNull { userId ->
                if (userId in existingUserIds) null else Submission().apply {
                    id = UUID.randomUUID().toString()
                    this.userId = userId
                    this.parentId = parentId
                    status = "pending"
                    type = "survey"
                    startTime = Date().time
                    lastUpdateTime = startTime
                    answers = mutableListOf()
                }
            }
            if (newSubmissions.isNotEmpty()) {
                submissionDao.upsertAll(newSubmissions)
            }
        }
    }

    override suspend fun saveSubmission(submission: Submission) {
        val answerEntities = submission.answers.orEmpty()
        submissionDao.upsertAll(listOf(submission))
        if (answerEntities.isNotEmpty()) {
            answerDao.upsertAll(answerEntities)
        }
    }

    override suspend fun markSubmissionComplete(id: String, payload: JsonObject) {
        submissionDao.markComplete(id, payload.toString())
    }

    override suspend fun getSubmissionByRemoteIdOrParentId(submissionId: String): Submission? {
        return hydrateSubmission(submissionDao.getByIdOrRemoteId(submissionId))
            ?: hydrateSubmission(submissionDao.getFirstByParentIdContaining(submissionId))
    }

    override suspend fun getSubmissionDetail(submission: Submission, user: UserEntity?): SubmissionDetail {
        val examId = submission.parentId?.substringBefore('@')
        val exam = examId?.let { getExamById(it) }

        val questions = examId?.let { questionDao.getByExamId(it) } ?: emptyList()

        val answersLookup = mutableMapOf<String, Answer>()
        submission.answers?.forEach { answer ->
            val qId = answer.questionId
            if (qId != null && !answersLookup.containsKey(qId)) {
                answersLookup[qId] = answer
            }
        }

        val questionAnswers = questions.map { question ->
            val answer = answersLookup[question.id]
            val isCorrect = answer != null && question.getCorrectChoice()?.contains(answer.value) == true
            var formattedAnswer: String? = null
            if (answer != null) {
                if (!answer.value.isNullOrEmpty()) {
                    formattedAnswer = answer.value
                } else {
                    val choices = answer.valueChoices
                    if (!choices.isNullOrEmpty()) {
                        val questionChoices = question.choices?.takeIf { it.isNotEmpty() }?.let {
                            runCatching { JsonParser.parseString(it).asJsonArray }.getOrNull()
                        }
                        formattedAnswer = choices.joinToString(", ") { choiceLabel(it, questionChoices) }
                    }
                }
            }

            QuestionAnswer(
                questionId = question.id,
                questionHeader = question.header,
                questionBody = question.body,
                questionType = question.type,
                answer = formattedAnswer,
                answerChoices = answer?.valueChoices?.toList(),
                isCorrect = isCorrect
            )
        }

        return SubmissionDetail(
            title = exam?.name ?: "Submission Details",
            status = "Status: ${submission.status ?: "Unknown"}",
            date = submission.startTime,
            submittedBy = "Submitted by: ${user?.name ?: "Unknown"}",
            questionAnswers = questionAnswers
        )
    }
    
    private fun choiceLabel(stored: String, questionChoices: JsonArray?): String {
        val storedObject = runCatching { JsonParser.parseString(stored) }.getOrNull()
            ?.takeIf { it.isJsonObject }?.asJsonObject
        val id = storedObject?.get("id")?.takeIf { it.isJsonPrimitive }?.asString ?: stored
        storedObject?.get("text")?.takeIf { it.isJsonPrimitive }?.asString?.takeIf { it.isNotBlank() }?.let { return it }
        val match = questionChoices?.firstOrNull {
            it.isJsonObject && it.asJsonObject.get("id")?.takeIf { el -> el.isJsonPrimitive }?.asString == id
        }?.asJsonObject
        return match?.get("text")?.takeIf { it.isJsonPrimitive }?.asString ?: id
    }

    override fun getNormalizedSubmitterName(submission: Submission): String? {
        return runCatching {
            submission.user?.takeIf { it.isNotBlank() }?.let { userJson ->
                val jsonObject = JsonParser.parseString(userJson).asJsonObject
                GsonUtils.getString("name", jsonObject).takeIf { it.isNotBlank() }
            }
        }.getOrNull()
    }

    override suspend fun getSubmissionsByParentId(parentId: String?, userId: String?, status: String?): List<Submission> {
        return hydrateSubmissions(submissionDao.getByParentUserAndStatus(parentId, userId, status))
    }

    override suspend fun getLatestSubmissionByParentId(parentId: String, status: String): Submission? {
        return hydrateSubmission(submissionDao.getLatestByParentIdAndStatus(parentId, status))
    }

    override suspend fun getSubmissionItems(parentId: String?, userId: String?): List<SubmissionItem> {
        return submissionDao.getByParentUserAndStatus(parentId, userId, null).map {
            SubmissionItem(
                id = it.id,
                lastUpdateTime = it.lastUpdateTime,
                status = it.status ?: "",
                uploaded = it.uploaded
            )
        }
    }

    override suspend fun deleteExamSubmissions(examId: String, courseId: String?, userId: String?) {
        val parentIdToSearch = if (!courseId.isNullOrEmpty()) {
            "${examId}@${courseId}"
        } else {
            examId
        }
        val submissions = submissionDao.getByParentUserAndStatus(parentIdToSearch, userId, "pending")
        val submissionIds = submissions.map { it.id }
        if (submissionIds.isNotEmpty()) {
            answerDao.deleteBySubmissionIds(submissionIds)
            submissionDao.deleteByIds(submissionIds)
        }
    }

    override suspend fun isStepCompleted(stepId: String?, userId: String?): Boolean {
        if (stepId == null) return true
        val exam = examDao.getFirstByStepId(stepId)
            ?: examDao.getFirstByStepIdAndType(stepId, "surveys")
            ?: return true
        return exam.id.let {
            submissionDao.countCompletedByUserAndExamId(userId, it) > 0
        }
    }

    private suspend fun getSurveysByCourseId(courseId: String): List<StepExam> {
        return examDao.getByCourseIdAndType(courseId, "survey")
    }

    override suspend fun hasUnfinishedSurveys(courseId: String, userId: String?): Boolean {
        val surveys = getSurveysByCourseId(courseId)
        for (survey in surveys) {
            if (!hasSubmission(survey.id, courseId, userId, "survey")) {
                return true
            }
        }
        return false
    }

    override suspend fun hasPendingSurvey(courseId: String, userId: String?): Boolean {
        val surveys = getSurveysByCourseId(courseId)
        for (survey in surveys) {
            if (!hasSubmission(survey.id, survey.courseId, userId, "survey")) {
                return true
            }
        }
        return false
    }

    override suspend fun addSubmissionPhoto(
        submissionId: String?,
        examId: String?,
        courseId: String?,
        memberId: String?,
        photoPath: String?
    ) {
        submitPhotosDao.insert(
            SubmitPhotos().apply {
                id = UUID.randomUUID().toString()
                this.submissionId = submissionId
                this.examId = examId
                this.courseId = courseId
                this.memberId = memberId
                date = Date().toString()
                uniqueId = NetworkUtils.getUniqueIdentifier()
                photoLocation = photoPath
                uploaded = false
            }
        )
    }

    private suspend fun fetchPendingByUserAndParent(parentId: String?, userId: String?): Submission? =
        submissionDao.getPendingByUserAndParent(parentId, userId)

    override suspend fun startExamSession(examId: String, parentId: String?, userId: String?, request: CreateExamSubmissionRequest, recreate: Boolean, deleteStale: Boolean): Submission {
        if (!recreate) {
            val submission = hydrateSubmission(fetchPendingByUserAndParent(parentId, userId))
            if (submission != null) {
                return submission
            }
        }

        var retries = 0
        var lastException: Exception? = null
        while (retries < 3) {
            try {
                if (deleteStale) {
                    deleteExamSubmissions(examId, request.exam.courseId, userId)
                }
                return createExamSubmission(request)
            } catch (e: Exception) {
                e.printStackTrace()
                lastException = e
                retries++
            }
        }
        throw IllegalStateException("Failed to start exam session after 3 attempts", lastException)
    }

    override suspend fun createExamSubmission(request: CreateExamSubmissionRequest): Submission {
        val (userId, userDob, userGender, exam, type, teamId) = request
        val persistedTeamId = teamId?.takeIf { it.isNotBlank() }
        val team = persistedTeamId?.let { getTeamByIdOrNull(it) }

        val now = Date().time
        val submission = Submission().apply {
            id = UUID.randomUUID().toString()
            parentId = when {
                exam.id.isNotEmpty() -> if (!exam.courseId.isNullOrEmpty()) {
                    "${exam.id}@${exam.courseId}"
                } else {
                    exam.id
                }
                else -> null
            }
            parent = JsonObject().apply {
                addProperty("_id", exam.id)
                addProperty("name", exam.name ?: "")
                addProperty("courseId", exam.courseId ?: "")
                addProperty("sourcePlanet", exam.sourcePlanet ?: "")
                addProperty("teamShareAllowed", exam.isTeamShareAllowed)
                addProperty("noOfQuestions", exam.noOfQuestions)
                addProperty("isFromNation", exam.isFromNation)
            }.toString()
            this.userId = userId
            status = "pending"
            this.type = type
            startTime = now
            lastUpdateTime = now
            answers = mutableListOf()
            this.teamId = persistedTeamId

            if (persistedTeamId != null) {
                teamObject = TeamReference().apply {
                    _id = persistedTeamId
                    name = team?.name
                    this.type = team?.type
                }
                membershipDoc = MembershipDoc().apply { this.teamId = persistedTeamId }
                user = JsonObject().apply {
                    addProperty("age", userDob ?: "")
                    addProperty("gender", userGender ?: "")
                    add("membershipDoc", JsonObject().apply { addProperty("teamId", persistedTeamId) })
                }.toString()
            }
        }
        saveSubmission(submission)
        return submission
    }
    
    private fun choiceJson(id: String, text: String): String =
        JsonObject().apply {
            addProperty("id", id)
            addProperty("text", text)
        }.toString()

    override suspend fun saveExamAnswer(answerData: ExamAnswerData): Boolean {
        val (submission, question, ans, listAns, otherText, otherVisible, type, index, total, isExplicitSubmission, userId) = answerData

        val ansForCheck = ExamAnswerUtils.getChoiceTextById(question, ans)
        val listAnsForCheck = listAns?.keys?.associateWith { it }
        val writtenAnswer = if (otherVisible && !otherText.isNullOrEmpty()) otherText else ans
        val awaitsGrading = type == "exam" && ExamAnswerUtils.needsManualGrading(question)
        val isCorrect = when {
            type != "exam" -> true
            awaitsGrading -> writtenAnswer.isNotBlank()
            ExamAnswerUtils.isTextQuestion(question) ->
                ExamAnswerUtils.checkCorrectAnswer(writtenAnswer, listAnsForCheck, question)
            else -> ExamAnswerUtils.checkCorrectAnswer(ansForCheck, listAnsForCheck, question)
        }

        val submissionRow = submission?.id?.let { submissionDao.getByIdOrRemoteId(it) }
            ?: submission
            ?: run {
                val parentId = question.examId?.let { eId ->
                    val exam = examDao.getById(eId)
                    if (!exam?.courseId.isNullOrEmpty()) "$eId@${exam.courseId}" else eId
                }
                if (parentId != null) {
                    hydrateSubmission(fetchPendingByUserAndParent(parentId, userId))
                } else null
            }
            ?: submissionDao.getLatestPendingByUser(userId)
        val submissionId = submissionRow?.id
        val questionId = question.id

        if (submissionRow != null && questionId.isNotBlank()) {
            val existing = answerDao.getBySubmissionAndQuestion(submissionRow.id, questionId)
            val valueChoices: List<String>?
            val value: String?

            if (question.type.equals("select", ignoreCase = true)) {
                if (otherVisible && !otherText.isNullOrEmpty()) {
                    value = otherText
                    valueChoices = listOf(choiceJson("other", otherText))
                } else {
                    value = ansForCheck
                    valueChoices = if (ans.isNotEmpty()) {
                        listOf(choiceJson(ans, ansForCheck))
                    } else {
                        emptyList()
                    }
                }
            } else if (question.type.equals("selectMultiple", ignoreCase = true)) {
                value = ""
                valueChoices = listAns?.map { (text, id) ->
                    if (id == "other" && otherVisible && !otherText.isNullOrEmpty()) {
                        choiceJson("other", otherText)
                    } else {
                        choiceJson(id, text)
                    }
                }
            } else {
                value = writtenAnswer
                valueChoices = null
            }

            val countMistake = isExplicitSubmission && type == "exam" && !awaitsGrading && !isCorrect
            val isFinal = index == total - 1
            val examQuestions = if (type == "exam" && isFinal && isExplicitSubmission && isCorrect) {
                question.examId?.let { questionDao.getByExamId(it) }.orEmpty()
            } else {
                emptyList()
            }
            val autoGraded = examQuestions.isNotEmpty() && examQuestions.none {
                it.type.equals("input", ignoreCase = true) || it.type.equals("textarea", ignoreCase = true)
            }
            val newStatus = when {
                isFinal && isExplicitSubmission && type == "survey" -> "complete"
                isFinal && isExplicitSubmission && isCorrect -> if (autoGraded) "complete" else "requires grading"
                else -> "pending"
            }
            val now = Date().time
            val answer = Answer(
                id = existing?.id ?: UUID.randomUUID().toString(),
                value = value,
                valueChoices = valueChoices,
                mistakes = (existing?.mistakes ?: 0) + if (countMistake) 1 else 0,
                isPassed = if (type == "exam") isCorrect && !awaitsGrading else existing?.isPassed ?: false,
                grade = when {
                    type != "exam" -> existing?.grade
                    question.type.equals("input", ignoreCase = true) || question.type.equals("textarea", ignoreCase = true) -> null
                    else -> 1
                },
                examId = question.examId,
                questionId = questionId,
                submissionId = submissionId,
            )
            answerDao.upsertAll(listOf(answer))
            if (autoGraded) {
                val grades = answerDao.getBySubmissionId(submissionRow.id).associate { it.questionId to it.grade }
                val grade = examQuestions.sumOf { (it.marks?.toIntOrNull() ?: 1) * (grades[it.id] ?: 0) }.toLong()
                submissionDao.updateStatusGradeAndLastUpdate(submissionRow.id, newStatus, grade, now)
            } else {
                submissionDao.updateStatusAndLastUpdate(submissionRow.id, newStatus, now)
            }

            if (newStatus == "complete") {
                submissionDao.deletePendingSurveyOrphans(submissionRow.parentId, submissionRow.userId)
            }
        }

        return isCorrect
    }

    override suspend fun updateSubmissionStatus(submissionId: String?, status: String) {
        if (submissionId.isNullOrEmpty()) return
        submissionDao.updateStatus(submissionId, status)
    }

    override suspend fun getExamByStepId(stepId: String): StepExam? {
        return examDao.getFirstByStepId(stepId)
    }

    override suspend fun getExamById(id: String): StepExam? {
        return examDao.getById(id)
    }

    override suspend fun getUnuploadedPhotos(): List<Pair<String?, JsonObject>> {
        return submitPhotosDao.getUnuploaded().map { photo ->
            Pair(photo.id, SubmitPhotos.serialize(photo))
        }
    }

    override suspend fun markPhotoUploaded(photoId: String?, rev: String, id: String) {
        photoId?.let { submitPhotosDao.markUploaded(it, rev, id) }
    }

    override suspend fun markPhotosUploadedBatch(uploads: List<PhotoUpload>) {
        if (uploads.isNotEmpty()) {
            val daoUploads = uploads.map { UploadedPhoto(it.photoId, it.rev, it.remoteId) }
            submitPhotosDao.markUploadedBatch(daoUploads)
        }
    }

    override suspend fun recordPhotoRemoteDoc(photoId: String, rev: String, remoteId: String) {
        submitPhotosDao.recordRemoteDoc(photoId, rev, remoteId)
    }

    override suspend fun getPendingSubmitPhotosUploads(): List<SubmitPhotos> {
        return submitPhotosDao.getUnuploaded()
    }

    override suspend fun markSubmitPhotosUploaded(localId: String, remoteId: String, rev: String): Boolean {
        return submitPhotosDao.markUploaded(localId, rev, remoteId) != 0
    }

    override suspend fun getPhotosByIds(ids: Array<String>): List<SubmitPhotos> {
        if (ids.isEmpty()) return emptyList()
        return submitPhotosDao.getByIds(ids)
    }

    override suspend fun getOrCreateSubmission(userId: String?, parentId: String): Submission {
        val existing = hydrateSubmission(submissionDao.getLatestPendingByUserAndParent(userId, parentId))
        if (existing != null) {
            return existing
        }

        val submission = Submission().apply {
            id = UUID.randomUUID().toString()
            this.userId = userId
            this.parentId = parentId
            status = "pending"
            type = "survey"
            startTime = Date().time
            lastUpdateTime = startTime
            answers = mutableListOf()
        }
        saveSubmission(submission)
        return submission
    }

    override suspend fun bulkInsertFromSync(jsonArray: JsonArray) {
        val documentList = jsonArray.toSyncDocuments().map { it.second }
        upsertRoomSubmissionsFromSync(documentList)
    }

    override suspend fun insertSubmission(submission: JsonObject) {
        if (submission.has("_attachments")) return
        upsertRoomSubmissionsFromSync(listOf(submission))
    }

    private suspend fun upsertRoomSubmissionsFromSync(documentList: List<JsonObject>) {
        val submissions = ArrayList<Submission>(documentList.size)
        val answers = ArrayList<Answer>()
        
        val docs = documentList.filterNot { it.has("_attachments") }
        val existingRows = submissionDao.getByRemoteIds(docs.map { GsonUtils.getString("_id", it) }.filter { it.isNotBlank() })
        val existingByRemoteId = existingRows.groupBy { it._id.orEmpty() }
            .mapValues { (_, rows) -> rows.firstOrNull { it.isUpdated } ?: rows.firstOrNull { it.id != it._id } ?: rows.first() }
        val duplicateIds = existingRows.filter { !it.isUpdated && it.id != existingByRemoteId[it._id.orEmpty()]?.id }.map { it.id }
        val pendingIdsByRemoteId = existingRows.filter { it.isUpdated }.groupBy({ it._id.orEmpty() }, { it.id })
        val localAnswersByKey = answerDao.getBySubmissionIds(existingByRemoteId.values.map { it.id })
            .associateBy { "${it.submissionId}|${it.questionId}" }
        val revUpdates = ArrayList<Pair<String, String>>()

        docs.forEach { submission ->
            val remoteId = GsonUtils.getString("_id", submission)
            if (remoteId.isBlank()) return@forEach
            val existing = existingByRemoteId[remoteId]
            val id = existing?.id ?: remoteId
            val rev = GsonUtils.getString("_rev", submission)
            if (existing?.isUpdated == true) {
                if (rev.isNotEmpty()) pendingIdsByRemoteId[remoteId].orEmpty().forEach { revUpdates.add(it to rev) }
                return@forEach
            }
            val serverStatus = GsonUtils.getString("status", submission)
            val parentId = GsonUtils.getString("parentId", submission)
            val userJson = UserEntity.stripCredentials(GsonUtils.getJsonObject("user", submission))
            val membershipJson = GsonUtils.getJsonObject("membershipDoc", userJson)
            userJson.remove("_attachments")
            val teamJson = GsonUtils.getJsonObject("team", submission)
            val userId = normalizeSubmissionUserId(GsonUtils.getString("_id", userJson))
            submissions.add(
                Submission(
                    id = id,
                    _id = remoteId,
                    _rev = rev,
                    parentId = parentId,
                    type = GsonUtils.getString("type", submission),
                    userId = userId,
                    user = gson.toJson(userJson),
                    startTime = GsonUtils.getLong("startTime", submission),
                    lastUpdateTime = GsonUtils.getLong("lastUpdateTime", submission),
                    grade = GsonUtils.getLong("grade", submission),
                    status = serverStatus,
                    uploaded = rev.isNotEmpty(),
                    sender = GsonUtils.getString("sender", submission),
                    source = GsonUtils.getString("source", submission),
                    parentCode = GsonUtils.getString("parentCode", submission),
                    parent = gson.toJson(GsonUtils.getJsonObject("parent", submission)),
                    teamId = GsonUtils.getString("_id", teamJson).ifBlank { GsonUtils.getString("teamId", membershipJson) },
                    isUpdated = false,
                )
            )

            val answersArray = GsonUtils.getJsonArray("answers", submission)
            val examIdPart = parentId.split("@").firstOrNull() ?: parentId
            for (i in 0 until answersArray.size()) {
                val answerJson = answersArray[i].asJsonObject
                val valueElement = answerJson.get("value")
                val valueChoices = if (valueElement != null && valueElement.isJsonArray) {
                    valueElement.asJsonArray.map { it.toString() }
                } else {
                    null
                }
                val questionId = GsonUtils.getString("questionId", answerJson).ifBlank { "$examIdPart-$i" }
                answers.add(
                    Answer(
                        id = localAnswersByKey["$id|$questionId"]?.id ?: "$remoteId-$i",
                        value = valueElement?.let {
                            when {
                                it.isJsonNull || it.isJsonArray -> null
                                it.isJsonPrimitive -> it.asString
                                else -> it.toString()
                            }
                        },
                        valueChoices = valueChoices,
                        mistakes = GsonUtils.getInt("mistakes", answerJson),
                        isPassed = GsonUtils.getBoolean("passed", answerJson),
                        grade = answerJson.get("grade")?.takeUnless { it.isJsonNull }?.let { GsonUtils.getInt("grade", answerJson) },
                        examId = parentId,
                        questionId = questionId,
                        submissionId = id,
                    )
                )
            }
        }

        if (duplicateIds.isNotEmpty()) {
            answerDao.deleteBySubmissionIds(duplicateIds)
            duplicateIds.chunked(900).forEach { submissionDao.deleteByIds(it) }
        }
        if (revUpdates.isNotEmpty()) {
            submissionDao.updateRevs(revUpdates.toMap())
        }
        if (submissions.isEmpty() && answers.isEmpty()) return

        if (submissions.isNotEmpty()) submissionDao.upsertAllBlocking(submissions)
        if (answers.isNotEmpty()) answerDao.upsertAllBlocking(answers)
    }

    private fun normalizeSubmissionUserId(userId: String): String {
        return if (userId.contains("@")) {
            val localUserId = userId.substringBefore("@")
            if (localUserId.startsWith("org.couchdb.user:")) localUserId else "org.couchdb.user:$localUserId"
        } else {
            userId
        }
    }

    private val payloadBuilder = SubmissionsPayloadBuilder(
        teamsRepositoryProvider, sharedPrefManager, examDao, questionDao, gson, deviceNameProvider
    )

    private suspend fun getTeamByIdOrNull(teamId: String) = payloadBuilder.getTeamByIdOrNull(teamId)

    override suspend fun getExamUploadPayload(submission: Submission, user: UserEntity?): JsonObject {
        return payloadBuilder.examUploadPayload(submission, user)
    }

    override suspend fun serializeSubmission(submission: Submission, source: String, parentCode: String, user: UserEntity?): JsonObject {
        return payloadBuilder.submissionPayload(submission, source, parentCode, user)
    }

    override suspend fun getPendingExamResults(): List<Submission> {
        return hydrateSubmissions(submissionDao.getPendingExamResults())
    }

    override suspend fun getPendingSubmissionsForUpload(): List<Submission> {
        return hydrateSubmissions(submissionDao.getPendingSubmissions())
    }

    override suspend fun markSubmissionsUploaded(results: List<UploadedItemResult>): List<UploadedItemResult> =
        if (results.isEmpty()) {
            emptyList()
        } else {
            val daoItems = results.map { SubmissionDao.UploadedSubmission(it.localId, it.remoteId, it.remoteRev) }
            val failedSet = submissionDao.markUploadedBatch(daoItems).toSet()
            results.filter { SubmissionDao.UploadedSubmission(it.localId, it.remoteId, it.remoteRev) in failedSet }
        }

    override suspend fun getExamSubmissionsByUser(userId: String?): List<Submission> {
        return submissionDao.getExamSubmissionsByUser(userId)
    }

    override suspend fun getFinishedSubmissionParentIds(userId: String?): List<String> {
        return submissionDao.getFinishedParentIdsByUser(userId)
    }

    override suspend fun getAnswersBySubmissionIds(ids: List<String>): List<Answer> {
        return answerDao.getBySubmissionIds(ids)
    }

    override suspend fun getUnuploadedNonSurveySubmissionsByParentIds(parentIds: List<String>): List<Submission> {
        return submissionDao.getUnuploadedNonSurveyByParentIds(parentIds)
    }

    override suspend fun deleteSubmissionsWithAnswers(ids: List<String>) {
        answerDao.deleteBySubmissionIds(ids)
        submissionDao.deleteByIds(ids)
    }

    override suspend fun discardAbandonedSurveyRedo(submissionId: String): Boolean {
        val draft = submissionDao.getByIds(listOf(submissionId)).firstOrNull() ?: return false
        val isLocalSurveyDraft = draft.status == "pending" && draft.type == "survey" && draft._id.isNullOrBlank()
        if (!isLocalSurveyDraft) return false
        val alreadyCompleted = submissionDao.getByParentUserAndStatus(draft.parentId, draft.userId, "complete").isNotEmpty()
        if (!alreadyCompleted) return false
        deleteSubmissionsWithAnswers(listOf(submissionId))
        return true
    }
}
