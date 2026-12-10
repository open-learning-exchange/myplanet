package org.ole.planet.myplanet.services.upload

import android.content.Context
import androidx.room.withTransaction
import dagger.Lazy
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import org.ole.planet.myplanet.data.room.AppDatabase
import org.ole.planet.myplanet.model.ApkLog
import org.ole.planet.myplanet.model.CourseActivity
import org.ole.planet.myplanet.model.Meetup
import org.ole.planet.myplanet.model.MyLibrary
import org.ole.planet.myplanet.model.NewsLog
import org.ole.planet.myplanet.model.StepExam
import org.ole.planet.myplanet.model.Submission
import org.ole.planet.myplanet.model.UserEntity
import org.ole.planet.myplanet.repository.ActivitiesRepository
import org.ole.planet.myplanet.repository.ApkLogUpload
import org.ole.planet.myplanet.repository.DiagnosticsRepository
import org.ole.planet.myplanet.repository.EventsRepository
import org.ole.planet.myplanet.repository.FeedbackRepository
import org.ole.planet.myplanet.repository.ProgressRepository
import org.ole.planet.myplanet.repository.RatingsRepository
import org.ole.planet.myplanet.repository.ResourcesRepository
import org.ole.planet.myplanet.repository.SubmissionsRepository
import org.ole.planet.myplanet.repository.SurveysRepository
import org.ole.planet.myplanet.repository.TeamsSyncRepository
import org.ole.planet.myplanet.repository.UserRepository
import org.ole.planet.myplanet.repository.VoicesRepository
import org.ole.planet.myplanet.services.SharedPrefManager
import org.ole.planet.myplanet.utils.VersionUtils

@Singleton
class UploadConfigs @Inject constructor(
    @ApplicationContext private val context: Context,
    private val appDatabase: AppDatabase,
    private val voicesRepository: VoicesRepository,
    private val submissionsRepository: SubmissionsRepository,
    private val activitiesRepository: ActivitiesRepository,
    private val teamsSyncRepository: Lazy<TeamsSyncRepository>,
    private val sharedPrefManager: SharedPrefManager,
    private val userRepository: UserRepository,
    private val surveysRepository: SurveysRepository,
    private val feedbackRepository: FeedbackRepository,
    private val ratingsRepository: RatingsRepository,
    private val eventsRepository: EventsRepository,
    private val resourcesRepository: ResourcesRepository,
    private val diagnosticsRepository: DiagnosticsRepository,
    private val progressRepository: ProgressRepository
) {
    private val androidId: String? get() = VersionUtils.getAndroidId(context)
    private val customDeviceName: String get() = sharedPrefManager.getCustomDeviceName()

    private suspend fun <T> inTransaction(block: suspend () -> T): T = appDatabase.withTransaction { block() }

    val NewsActivities = RoomUploadConfig(
        endpoint = "myplanet_activities",
        modelClassName = "NewsLog",
        fetchPendingItems = { voicesRepository.getPendingNewsLogUploads() },
        serializer = PayloadSerializer.Simple { log -> NewsLog.serialize(log, customDeviceName) },
        idExtractor = { it.id },
        markUploaded = { results ->
            inTransaction {
                results.filter { result ->
                    !voicesRepository.markNewsLogUploaded(result.localId, result.remoteId, result.remoteRev)
                }
            }
        }
    )

    val CourseProgress = RoomUploadConfig(
        endpoint = "courses_progress",
        modelClassName = "CourseProgress",
        fetchPendingItems = { progressRepository.getPendingCourseProgressUploads() },
        serializer = PayloadSerializer.Simple(org.ole.planet.myplanet.model.CourseProgress::serializeProgress),
        idExtractor = { it.id },
        clientDocId = true,
        markUploaded = { results ->
            inTransaction {
                results.filter { result ->
                    !progressRepository.markCourseProgressUploaded(result.localId, result.remoteId, result.remoteRev)
                }
            }
        }
    )

    val TeamTask = RoomUploadConfig(
        endpoint = "tasks",
        modelClassName = "TeamTask",
        fetchPendingItems = { teamsSyncRepository.get().getPendingTaskUploads() },
        serializer = PayloadSerializer.Async { task ->
            val user = userRepository.getUserById(task.assignee ?: "")
            org.ole.planet.myplanet.model.TeamTask.serialize(task, user)
        },
        idExtractor = { it.id },
        markUploaded = { results ->
            inTransaction {
                results.filter { result ->
                    !teamsSyncRepository.get().markTaskUploaded(result.localId, result.remoteId, result.remoteRev)
                }
            }
        }
    )

    val TeamActivities = RoomUploadConfig(
        endpoint = "team_activities",
        modelClassName = "TeamLog",
        fetchPendingItems = { teamsSyncRepository.get().getPendingTeamLogUploads() },
        serializer = PayloadSerializer.Simple { log -> teamsSyncRepository.get().serializeTeamActivities(log) },
        idExtractor = { it.id },
        clientDocId = true,
        markUploaded = { results ->
            inTransaction {
                results.filter { result ->
                    !teamsSyncRepository.get().markTeamLogUploaded(result.localId, result.remoteId, result.remoteRev)
                }
            }
        }
    )

    val SearchActivity = RoomUploadConfig(
        endpoint = "search_activities",
        modelClassName = "SearchActivity",
        fetchPendingItems = { activitiesRepository.getPendingSearchActivityUploads() },
        serializer = PayloadSerializer.Simple { it.serialize(androidId, customDeviceName) },
        idExtractor = { it.id },
        markUploaded = { results ->
            inTransaction {
                results.filter { result ->
                    !activitiesRepository.markSearchActivityUploaded(
                        localId = result.localId,
                        remoteId = result.remoteId,
                        rev = result.remoteRev
                    )
                }
            }
        }
    )

    val ResourceActivities = RoomUploadConfig(
        endpoint = "resource_activities",
        modelClassName = "ResourceActivity",
        fetchPendingItems = { activitiesRepository.getPendingResourceActivityUploads() },
        serializer = PayloadSerializer.Simple { org.ole.planet.myplanet.repository.serializeResourceActivities(it) },
        idExtractor = { it.id },
        markUploaded = { results ->
            inTransaction {
                results.filter { result ->
                    !activitiesRepository.markResourceActivityUploaded(result.localId, result.remoteId, result.remoteRev)
                }
            }
        }
    )

    val ResourceActivitiesSync = RoomUploadConfig(
        endpoint = "admin_activities",
        modelClassName = "ResourceActivity",
        fetchPendingItems = { activitiesRepository.getPendingResourceActivitySyncUploads() },
        serializer = PayloadSerializer.Simple { org.ole.planet.myplanet.repository.serializeResourceActivities(it) },
        idExtractor = { it.id },
        markUploaded = { results ->
            inTransaction {
                results.filter { result ->
                    !activitiesRepository.markResourceActivityUploaded(result.localId, result.remoteId, result.remoteRev)
                }
            }
        }
    )

    val CourseActivities = RoomUploadConfig(
        endpoint = "course_activities",
        modelClassName = "CourseActivity",
        fetchPendingItems = { activitiesRepository.getPendingCourseActivityUploads() },
        serializer = PayloadSerializer.Simple(CourseActivity::serialize),
        idExtractor = { it.id },
        markUploaded = { results ->
            inTransaction {
                results.filter { result ->
                    !activitiesRepository.markCourseActivityUploaded(
                        localId = result.localId,
                        remoteId = result.remoteId,
                        rev = result.remoteRev
                    )
                }
            }
        }
    )

    // Migrated to Room: uses the database-agnostic RoomUploadConfig path in UploadCoordinator.
    val Meetups = RoomUploadConfig(
        endpoint = "meetups",
        modelClassName = "Meetup",
        fetchPendingItems = { eventsRepository.getPendingMeetupUploads() },
        serializer = PayloadSerializer.Simple(Meetup::serialize),
        idExtractor = { it.id },
        responseHandler = ResponseHandler.Custom("id", "rev"),
        markUploaded = { results ->
            inTransaction {
                results.filter { result ->
                    !eventsRepository.markMeetupUploaded(result.localId, result.remoteId, result.remoteRev)
                }
            }
        }
    )

    val AdoptedSurveys = UploadConfig(
        modelClass = StepExam::class,
        endpoint = "exams",
        fetchPendingItems = { surveysRepository.getPendingAdoptedSurveys() },
        serializer = PayloadSerializer.Async { exam ->
            val questions = surveysRepository.getExamQuestions(exam.id)
            StepExam.serializeExam(exam, questions)
        },
        idExtractor = { it.id },
        markUploaded = { surveysRepository.markExamsUploaded(it) }
    )

    // Migrated to Room: uses the database-agnostic RoomUploadConfig path in UploadCoordinator.
    val Feedback = RoomUploadConfig(
        endpoint = "feedback",
        modelClassName = "Feedback",
        fetchPendingItems = { feedbackRepository.getPendingFeedback() },
        serializer = PayloadSerializer.Simple(org.ole.planet.myplanet.model.Feedback::serializeFeedback),
        idExtractor = { it.id },
        mergeConflict = org.ole.planet.myplanet.model.Feedback::mergeConflict,
        markUploaded = { results ->
            inTransaction {
                // Mark each uploaded feedback; rows that no longer exist are reported as failures.
                results.filter { result -> !feedbackRepository.markFeedbackUploaded(result.localId, result.remoteId, result.remoteRev) }
            }
        }
    )

    // Migrated to Room: uses the database-agnostic RoomUploadConfig path in UploadCoordinator.
    val CrashLog = RoomUploadConfig(
        endpoint = "apk_logs",
        modelClassName = "ApkLog",
        fetchPendingItems = { diagnosticsRepository.getPendingApkLogs() },
        serializer = PayloadSerializer.Simple { log -> ApkLog.serialize(log, customDeviceName) },
        idExtractor = { it.id },
        markUploaded = { results ->
            if (results.isEmpty()) return@RoomUploadConfig emptyList()
            val updates = results.map { ApkLogUpload(it.localId, it.remoteRev) }
            val unappliedIds = diagnosticsRepository.markApkLogsUploaded(updates)
            results.filter { it.localId in unappliedIds }
        }
    )

    val SubmitPhotos = RoomUploadConfig(
        endpoint = "submissions",
        modelClassName = "SubmitPhotos",
        fetchPendingItems = { submissionsRepository.getPendingSubmitPhotosUploads() },
        serializer = PayloadSerializer.Simple(org.ole.planet.myplanet.model.SubmitPhotos::serialize),
        idExtractor = { it.id },
        markUploaded = { results ->
            inTransaction {
                results.filter { result ->
                    !submissionsRepository.markSubmitPhotosUploaded(result.localId, result.remoteId, result.remoteRev)
                }
            }
        }
    )

    // POST/PUT Methods (Phase 4)

    val ExamResults = UploadConfig(
        modelClass = Submission::class,
        endpoint = "submissions",
        fetchPendingItems = { submissionsRepository.getPendingExamResults() },
        serializer = PayloadSerializer.Async { submission ->
            val user = submission.userId?.let { userRepository.getUserById(it) }
            submissionsRepository.getExamUploadPayload(submission, user)
        },
        idExtractor = { it.id },
        dbIdExtractor = { it._id },
        clientDocId = true,
        filterGuests = true,
        guestUserIdExtractor = { it.userId },
        markUploaded = { submissionsRepository.markSubmissionsUploaded(it) }
    )

    val Submissions = UploadConfig(
        modelClass = Submission::class,
        endpoint = "submissions",
        fetchPendingItems = { submissionsRepository.getPendingSubmissionsForUpload() },
        serializer = PayloadSerializer.Async { submission ->
            val user = submission.userId?.let { userRepository.getUserById(it) }
            submissionsRepository.serializeSubmission(submission, sharedPrefManager.getPlanetCode(), sharedPrefManager.getParentCode(), user)
        },
        idExtractor = { it.id },
        dbIdExtractor = { it._id },
        clientDocId = true,
        markUploaded = { submissionsRepository.markSubmissionsUploaded(it) }
    )

    // Migrated to Room: uses the database-agnostic RoomUploadConfig path in UploadCoordinator.
    // The private-resource team-link creation moves into the repository's markResourceUploaded.
    fun getResourcesConfig(user: UserEntity?): RoomUploadConfig<MyLibrary> {
        return RoomUploadConfig(
            endpoint = "resources",
            modelClassName = "MyLibrary",
            fetchPendingItems = { resourcesRepository.getPendingResourceUploads() },
            serializer = PayloadSerializer.Simple { library ->
                resourcesRepository.serializeForUpload(library, user)
            },
            idExtractor = { it.id },
            markUploaded = { results ->
                results.filter { result ->
                    !resourcesRepository.markResourceUploaded(
                        result.localId,
                        result.remoteId,
                        result.remoteRev,
                        user?.planetCode
                    )
                }
            }
        )
    }

    // Migrated to Room: uses the database-agnostic RoomUploadConfig path in UploadCoordinator.
    // Guest filtering is folded into getPendingRatingUploads()'s DAO query.
    val Rating = RoomUploadConfig(
        endpoint = "ratings",
        modelClassName = "Rating",
        fetchPendingItems = { ratingsRepository.getPendingRatingUploads() },
        serializer = PayloadSerializer.Simple { rating -> org.ole.planet.myplanet.model.Rating.serializeRating(rating, customDeviceName) },
        idExtractor = { it.id },
        dbIdExtractor = { it._id }, // Enables POST/PUT logic
        clientDocId = true,
        markUploaded = { results ->
            inTransaction {
                results.filter { result ->
                    !ratingsRepository.markRatingUploaded(result.localId, result.remoteId, result.remoteRev)
                }
            }
        }
    )
}
