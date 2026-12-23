package org.ole.planet.myplanet.di

import android.content.Context
import androidx.room.Room
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton
import org.ole.planet.myplanet.data.room.AppDatabase
import org.ole.planet.myplanet.data.room.dao.AchievementDao
import org.ole.planet.myplanet.data.room.dao.AnswerDao
import org.ole.planet.myplanet.data.room.dao.ApkLogDao
import org.ole.planet.myplanet.data.room.dao.CertificationDao
import org.ole.planet.myplanet.data.room.dao.ChatDao
import org.ole.planet.myplanet.data.room.dao.CommunityDao
import org.ole.planet.myplanet.data.room.dao.CourseActivityDao
import org.ole.planet.myplanet.data.room.dao.CourseDao
import org.ole.planet.myplanet.data.room.dao.CourseProgressDao
import org.ole.planet.myplanet.data.room.dao.CourseStepDao
import org.ole.planet.myplanet.data.room.dao.DictionaryDao
import org.ole.planet.myplanet.data.room.dao.ExamDao
import org.ole.planet.myplanet.data.room.dao.FeedbackDao
import org.ole.planet.myplanet.data.room.dao.HealthExaminationDao
import org.ole.planet.myplanet.data.room.dao.MeetupDao
import org.ole.planet.myplanet.data.room.dao.MyLibraryDao
import org.ole.planet.myplanet.data.room.dao.MyLifeDao
import org.ole.planet.myplanet.data.room.dao.NewsDao
import org.ole.planet.myplanet.data.room.dao.NewsLogDao
import org.ole.planet.myplanet.data.room.dao.NotificationDao
import org.ole.planet.myplanet.data.room.dao.OfflineActivityDao
import org.ole.planet.myplanet.data.room.dao.PersonalDao
import org.ole.planet.myplanet.data.room.dao.QuestionDao
import org.ole.planet.myplanet.data.room.dao.RatingDao
import org.ole.planet.myplanet.data.room.dao.RemovedLogDao
import org.ole.planet.myplanet.data.room.dao.ResourceActivityDao
import org.ole.planet.myplanet.data.room.dao.RetryDao
import org.ole.planet.myplanet.data.room.dao.SearchActivityDao
import org.ole.planet.myplanet.data.room.dao.SubmissionDao
import org.ole.planet.myplanet.data.room.dao.SubmitPhotosDao
import org.ole.planet.myplanet.data.room.dao.TagDao
import org.ole.planet.myplanet.data.room.dao.TeamDao
import org.ole.planet.myplanet.data.room.dao.TeamLogDao
import org.ole.planet.myplanet.data.room.dao.TeamNotificationDao
import org.ole.planet.myplanet.data.room.dao.TeamTaskDao
import org.ole.planet.myplanet.data.room.dao.UserChallengeActionsDao
import org.ole.planet.myplanet.data.room.dao.UserDao
import org.ole.planet.myplanet.services.sync.DatabaseResetSyncCheckpointCallback

@Module
@InstallIn(SingletonComponent::class)
object RoomModule {

    @Provides
    @Singleton
    fun provideAppDatabase(@ApplicationContext context: Context): AppDatabase {
        return Room.databaseBuilder(context, AppDatabase::class.java, "myplanet_room.db")
            // Drop-and-resync migration strategy: on any schema change the local Room store is
            // rebuilt and repopulated from the server. Index-only and added-column changes get a small
            // in-place migration instead, so they don't wipe rows that haven't been uploaded yet.
            .addMigrations(AppDatabase.MIGRATION_20_21, AppDatabase.MIGRATION_21_22, AppDatabase.MIGRATION_22_23)
            .fallbackToDestructiveMigration(true)
            .addCallback(DatabaseResetSyncCheckpointCallback(context))
            .build()
    }

    @Provides
    fun provideDictionaryDao(database: AppDatabase): DictionaryDao {
        return database.dictionaryDao()
    }

    @Provides
    fun provideMyLifeDao(database: AppDatabase): MyLifeDao {
        return database.myLifeDao()
    }

    @Provides
    fun providePersonalDao(database: AppDatabase): PersonalDao {
        return database.personalDao()
    }

    @Provides
    fun provideRetryDao(database: AppDatabase): RetryDao {
        return database.retryDao()
    }

    @Provides
    fun provideCommunityDao(database: AppDatabase): CommunityDao {
        return database.communityDao()
    }

    @Provides
    fun provideApkLogDao(database: AppDatabase): ApkLogDao {
        return database.apkLogDao()
    }


    @Provides
    fun provideUserChallengeActionsDao(database: AppDatabase): UserChallengeActionsDao {
        return database.userChallengeActionsDao()
    }

    @Provides
    fun provideTeamNotificationDao(database: AppDatabase): TeamNotificationDao {
        return database.teamNotificationDao()
    }

    @Provides
    fun provideCertificationDao(database: AppDatabase): CertificationDao {
        return database.certificationDao()
    }

    @Provides
    fun provideChatDao(database: AppDatabase): ChatDao {
        return database.chatDao()
    }

    @Provides
    fun provideFeedbackDao(database: AppDatabase): FeedbackDao {
        return database.feedbackDao()
    }

    @Provides
    fun provideRatingDao(database: AppDatabase): RatingDao {
        return database.ratingDao()
    }

    @Provides
    fun provideTagDao(database: AppDatabase): TagDao {
        return database.tagDao()
    }

    @Provides
    fun provideMeetupDao(database: AppDatabase): MeetupDao {
        return database.meetupDao()
    }

    @Provides
    fun provideNewsDao(database: AppDatabase): NewsDao {
        return database.newsDao()
    }

    @Provides
    fun provideMyLibraryDao(database: AppDatabase): MyLibraryDao {
        return database.myLibraryDao()
    }

    @Provides
    fun provideSearchActivityDao(database: AppDatabase): SearchActivityDao {
        return database.searchActivityDao()
    }

    @Provides
    fun provideCourseActivityDao(database: AppDatabase): CourseActivityDao {
        return database.courseActivityDao()
    }

    @Provides
    fun provideResourceActivityDao(database: AppDatabase): ResourceActivityDao {
        return database.resourceActivityDao()
    }

    @Provides
    fun provideSubmitPhotosDao(database: AppDatabase): SubmitPhotosDao {
        return database.submitPhotosDao()
    }

    @Provides
    fun provideNewsLogDao(database: AppDatabase): NewsLogDao {
        return database.newsLogDao()
    }

    @Provides
    fun provideTeamLogDao(database: AppDatabase): TeamLogDao {
        return database.teamLogDao()
    }

    @Provides
    fun provideOfflineActivityDao(database: AppDatabase): OfflineActivityDao {
        return database.offlineActivityDao()
    }

    @Provides
    fun provideCourseProgressDao(database: AppDatabase): CourseProgressDao {
        return database.courseProgressDao()
    }

    @Provides
    fun provideRemovedLogDao(database: AppDatabase): RemovedLogDao {
        return database.removedLogDao()
    }

    @Provides
    fun provideTeamTaskDao(database: AppDatabase): TeamTaskDao {
        return database.teamTaskDao()
    }

    @Provides
    fun provideNotificationDao(database: AppDatabase): NotificationDao {
        return database.notificationDao()
    }

    @Provides
    fun provideAchievementDao(database: AppDatabase): AchievementDao {
        return database.achievementDao()
    }

    @Provides
    fun provideHealthExaminationDao(database: AppDatabase): HealthExaminationDao {
        return database.healthExaminationDao()
    }

    @Provides
    fun provideUserDao(database: AppDatabase): UserDao {
        return database.userDao()
    }

    @Provides
    fun provideCourseDao(database: AppDatabase): CourseDao {
        return database.courseDao()
    }

    @Provides
    fun provideCourseStepDao(database: AppDatabase): CourseStepDao {
        return database.courseStepDao()
    }

    @Provides
    fun provideExamDao(database: AppDatabase): ExamDao {
        return database.examDao()
    }

    @Provides
    fun provideQuestionDao(database: AppDatabase): QuestionDao {
        return database.questionDao()
    }

    @Provides
    fun provideSubmissionDao(database: AppDatabase): SubmissionDao {
        return database.submissionDao()
    }

    @Provides
    fun provideAnswerDao(database: AppDatabase): AnswerDao {
        return database.answerDao()
    }

    @Provides
    fun provideTeamDao(database: AppDatabase): TeamDao {
        return database.teamDao()
    }
}

