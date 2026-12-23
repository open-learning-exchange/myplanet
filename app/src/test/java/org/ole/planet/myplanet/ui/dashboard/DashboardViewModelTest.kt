package org.ole.planet.myplanet.ui.dashboard

import android.app.Application
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.ole.planet.myplanet.R
import org.ole.planet.myplanet.model.DashboardProfile
import org.ole.planet.myplanet.model.MyCourse
import org.ole.planet.myplanet.model.MyLibrary
import org.ole.planet.myplanet.model.MyTeam
import org.ole.planet.myplanet.model.News
import org.ole.planet.myplanet.repository.ActivitiesRepository
import org.ole.planet.myplanet.repository.CoursesRepository
import org.ole.planet.myplanet.repository.NotificationsRepository
import org.ole.planet.myplanet.repository.ProgressRepository
import org.ole.planet.myplanet.repository.ResourcesRepository
import org.ole.planet.myplanet.repository.SubmissionsRepository
import org.ole.planet.myplanet.repository.SurveysRepository
import org.ole.planet.myplanet.repository.SyncRepository
import org.ole.planet.myplanet.repository.SyncUiState
import org.ole.planet.myplanet.repository.TeamsRepository
import org.ole.planet.myplanet.repository.UserRepository
import org.ole.planet.myplanet.repository.VoicesRepository
import org.ole.planet.myplanet.utils.DispatcherProvider

@OptIn(ExperimentalCoroutinesApi::class)
class DashboardViewModelTest {

    private lateinit var viewModel: DashboardViewModel
    private val application = mockk<Application>()
    private val userRepository = mockk<UserRepository>()
    private val resourcesRepository = mockk<ResourcesRepository>()
    private val coursesRepository = mockk<CoursesRepository>()
    private val teamsRepository = mockk<TeamsRepository>()
    private val submissionsRepository = mockk<SubmissionsRepository>()
    private val notificationsRepository = mockk<NotificationsRepository>()
    private val surveysRepository = mockk<SurveysRepository>()
    private val progressRepository = mockk<ProgressRepository>()
    private val voicesRepository = mockk<VoicesRepository>()
    private val activitiesRepository = mockk<ActivitiesRepository>()
    private val syncRepository = mockk<SyncRepository>()
    private val dispatcherProvider = mockk<DispatcherProvider>(relaxed = true)

    private val testDispatcher = StandardTestDispatcher()

    @Before
    fun setup() {
        Dispatchers.setMain(testDispatcher)
        every { dispatcherProvider.main } returns testDispatcher
        every { dispatcherProvider.io } returns testDispatcher
        every { dispatcherProvider.default } returns testDispatcher
        every { dispatcherProvider.unconfined } returns testDispatcher

        viewModel = DashboardViewModel(
            application,
            userRepository,
            resourcesRepository,
            coursesRepository,
            teamsRepository,
            submissionsRepository,
            notificationsRepository,
            surveysRepository,
            progressRepository,
            voicesRepository,
            activitiesRepository,
            dispatcherProvider,
            syncRepository
        )
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }


    @Test
    fun testSyncKeyId_preventOverlappingCalls() = runTest {
        coEvery { syncRepository.syncDashboardKeyId(any()) } coAnswers {
            kotlinx.coroutines.delay(100.milliseconds)
            SyncUiState.Success(null)
        }

        val events = mutableListOf<SyncUiState>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            viewModel.syncKeyIdEvent.collect { events.add(it) }
        }

        viewModel.syncKeyId("role")
        viewModel.syncKeyId("role") // Should be ignored

        advanceUntilIdle()

        assertEquals(2, events.size)
        assertEquals(SyncUiState.Loading, events[0])
        assertEquals(SyncUiState.Success(null), events[1])
    }
    @Test
    fun `loadUserContent replaces existing collectors when called multiple times`() = runTest(testDispatcher) {
        val userId = "user1"

        val firstCoursesFlow = MutableSharedFlow<List<MyCourse>>()
        val secondCoursesFlow = MutableSharedFlow<List<MyCourse>>()

        coEvery { userRepository.getDashboardProfile(userId) } returns DashboardProfile("John Doe", 0)
        coEvery { resourcesRepository.getMyLibraryFlow(userId) } returns kotlinx.coroutines.flow.flowOf(emptyList())
        coEvery { teamsRepository.getMyTeamsFlow(userId) } returns flowOf(emptyList())

        // First call
        coEvery { coursesRepository.getMyCoursesFlow(userId) } returns firstCoursesFlow
        viewModel.loadUserContent(userId)
        advanceUntilIdle()

        // Second call
        coEvery { coursesRepository.getMyCoursesFlow(userId) } returns secondCoursesFlow
        viewModel.loadUserContent(userId)
        advanceUntilIdle()

        // Emit to the first flow - should be ignored because the job was cancelled
        firstCoursesFlow.emit(listOf(MyCourse().apply { courseTitle = "Old Course" }))
        advanceUntilIdle()

        val stateAfterFirstEmit = viewModel.uiState.value
        assertEquals(0, stateAfterFirstEmit.courses.size)

        // Emit to the second flow - should update state
        secondCoursesFlow.emit(listOf(MyCourse().apply { courseTitle = "New Course" }))
        advanceUntilIdle()

        val stateAfterSecondEmit = viewModel.uiState.value
        assertEquals(1, stateAfterSecondEmit.courses.size)
        assertEquals("New Course", (stateAfterSecondEmit.courses[0] as MyCourse).courseTitle)
    }

    @Test
    fun `constituent jobs are independent and cancellation of one does not cancel others`() = runTest(testDispatcher) {
        val userId = "user1"

        val coursesFlow = MutableSharedFlow<List<MyCourse>>()

        coEvery { userRepository.getDashboardProfile(userId) } returns DashboardProfile("John Doe", 0)
        coEvery { teamsRepository.getMyTeamsFlow(userId) } returns flowOf(emptyList())

        // Library throws CancellationException, simulating its job being cancelled
        coEvery { resourcesRepository.getMyLibraryFlow(userId) } throws CancellationException("Test cancel")
        coEvery { coursesRepository.getMyCoursesFlow(userId) } returns coursesFlow

        viewModel.loadUserContent(userId)
        advanceUntilIdle()

        // Even though library job was cancelled, courses flow should still be active and receive updates
        coursesFlow.emit(listOf(MyCourse().apply { courseTitle = "Active Course" }))
        advanceUntilIdle()

        val state = viewModel.uiState.value
        assertEquals(1, state.courses.size)
        assertEquals("Active Course", (state.courses[0] as MyCourse).courseTitle)
    }

    @Test
    fun `loadUserContent updates uiState for users, teams, courses, and offline logins`() = runTest(testDispatcher) {
        val userId = "user1"

        coEvery { resourcesRepository.getMyLibraryFlow(userId) } returns kotlinx.coroutines.flow.flowOf(listOf(MyLibrary().apply { title = "Lib1" }))
        coEvery { coursesRepository.getMyCoursesFlow(userId) } returns flowOf(listOf(MyCourse().apply { courseTitle = "Course1" }))
        coEvery { teamsRepository.getMyTeamsFlow(userId) } returns flowOf(listOf(MyTeam().apply { name = "Team1" }))
        coEvery { userRepository.getDashboardProfile(userId) } returns DashboardProfile("John Doe", 2)

        viewModel.loadUserContent(userId)

        advanceUntilIdle()

        val state = viewModel.uiState.value
        assertEquals("John Doe", state.fullName)
        assertEquals(2, state.offlineLogins)
        assertEquals(1, state.courses.size)
        assertEquals("Course1", (state.courses[0] as MyCourse).courseTitle)
        assertEquals(1, state.teams.size)
        assertEquals("Team1", (state.teams[0] as MyTeam).name)
        assertEquals(1, state.library.size)
        assertEquals("Lib1", (state.library[0] as MyLibrary).title)
    }

    @Test
    fun `loadUserContent with null userId exits early`() = runTest(testDispatcher) {
        viewModel.loadUserContent(null)
        advanceUntilIdle()

        val state = viewModel.uiState.value
        assertEquals(null, state.fullName)
        assertEquals(0, state.offlineLogins)
        assertEquals(0, state.courses.size)
        assertEquals(0, state.teams.size)
        assertEquals(0, state.library.size)
    }

    @Test
    fun `evaluateChallengeDialog outside window makes zero repository calls and emits no event`() = runTest(testDispatcher) {
        val userId = "user1"
        val validUrl = "https://example.org"

        val events = mutableListOf<ChallengeDialogData>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            viewModel.challengeDialogEvent.collect { events.add(it) }
        }

        viewModel.evaluateChallengeDialog(userId, isGuest = false, validUrls = listOf(validUrl), serverUrl = validUrl)

        advanceUntilIdle()

        assertEquals(0, events.size)
        coVerify(exactly = 0) { progressRepository.fetchCourseData(any()) }
        coVerify(exactly = 0) { voicesRepository.getCommunityVoiceDateCount(any(), any(), any()) }
        coVerify(exactly = 0) { coursesRepository.getCourseTitleById(any()) }
        coVerify(exactly = 0) { submissionsRepository.hasPendingSurvey(any(), any()) }
    }

    @Test
    fun `isChallengeWindowOpen respects date window boundaries, guest status, and server url`() {
        val validUrls = listOf("https://valid.planet.org")
        val validUrl = "https://valid.planet.org"
        val invalidUrl = "https://other.planet.org"

        val insideDate = java.time.LocalDate.of(2024, 12, 15)
        val startBoundary = java.time.LocalDate.of(2024, 11, 30)
        val dayAfterStart = java.time.LocalDate.of(2024, 12, 1)
        val endBoundary = java.time.LocalDate.of(2025, 1, 16)
        val dayBeforeEnd = java.time.LocalDate.of(2025, 1, 15)
        val afterEnd = java.time.LocalDate.of(2025, 1, 17)

        // Inside window
        assertEquals(true, viewModel.isChallengeWindowOpen(isGuest = false, serverUrl = validUrl, validUrls = validUrls, today = insideDate))
        assertEquals(true, viewModel.isChallengeWindowOpen(isGuest = false, serverUrl = validUrl, validUrls = validUrls, today = dayAfterStart))
        assertEquals(true, viewModel.isChallengeWindowOpen(isGuest = false, serverUrl = validUrl, validUrls = validUrls, today = dayBeforeEnd))

        // Boundary days (exclusive: strictly after 2024-11-30, strictly before 2025-01-16)
        assertEquals(false, viewModel.isChallengeWindowOpen(isGuest = false, serverUrl = validUrl, validUrls = validUrls, today = startBoundary))
        assertEquals(false, viewModel.isChallengeWindowOpen(isGuest = false, serverUrl = validUrl, validUrls = validUrls, today = endBoundary))
        assertEquals(false, viewModel.isChallengeWindowOpen(isGuest = false, serverUrl = validUrl, validUrls = validUrls, today = afterEnd))

        // Guest user inside window
        assertEquals(false, viewModel.isChallengeWindowOpen(isGuest = true, serverUrl = validUrl, validUrls = validUrls, today = insideDate))

        // Invalid server URL inside window
        assertEquals(false, viewModel.isChallengeWindowOpen(isGuest = false, serverUrl = invalidUrl, validUrls = validUrls, today = insideDate))
    }

    @Test
    fun `getGuestVisitState fetches the offline visit count once and memoizes it`() = runTest(testDispatcher) {
        val userId = "guest-123"
        coEvery { activitiesRepository.getOfflineVisitCount(userId) } returns 3

        val first = viewModel.getGuestVisitState(userId).await()
        val second = viewModel.getGuestVisitState(userId).await()

        assertEquals(3, first.offlineVisits)
        assertEquals(true, first.isGuest)
        assertEquals(first, second)
        coVerify(exactly = 1) { activitiesRepository.getOfflineVisitCount(userId) }
    }

    @Test
    fun `getGuestVisitState never queries the repository for a non-guest user`() = runTest(testDispatcher) {
        val userId = "member-456"

        val state = viewModel.getGuestVisitState(userId).await()

        assertEquals(0, state.offlineVisits)
        assertEquals(false, state.isGuest)
        assertEquals(null, state.bannerMessageRes)
        assertEquals(false, state.shouldShowTrialEndedDialog)
        assertEquals(false, state.shouldAutoOpenDrawer)
        coVerify(exactly = 0) { activitiesRepository.getOfflineVisitCount(any()) }
    }

    @Test
    fun `GuestVisitState derives banner, dialog and auto-open decisions from visit thresholds`() {
        assertEquals(R.string.guest_visit_limit_warning, GuestVisitState(offlineVisits = 2, isGuest = true).bannerMessageRes)
        assertEquals(R.string.last_login_message, GuestVisitState(offlineVisits = 3, isGuest = true).bannerMessageRes)
        assertEquals(null, GuestVisitState(offlineVisits = 1, isGuest = true).bannerMessageRes)

        assertEquals(false, GuestVisitState(offlineVisits = 3, isGuest = true).shouldShowTrialEndedDialog)
        assertEquals(true, GuestVisitState(offlineVisits = 4, isGuest = true).shouldShowTrialEndedDialog)

        assertEquals(true, GuestVisitState(offlineVisits = 2, isGuest = true).shouldAutoOpenDrawer)
        assertEquals(false, GuestVisitState(offlineVisits = 3, isGuest = true).shouldAutoOpenDrawer)
        assertEquals(false, GuestVisitState(offlineVisits = 0, isGuest = false).shouldAutoOpenDrawer)
        assertEquals(false, GuestVisitState(offlineVisits = 10, isGuest = false).shouldAutoOpenDrawer)
    }

    @Test
    fun `findLinkedVoice returns null when the voice is not on this device`() = runTest(testDispatcher) {
        coEvery { voicesRepository.getNewsByRemoteId("remote") } returns null

        assertEquals(null, viewModel.findLinkedVoice("remote", "user"))
    }

    @Test
    fun `findLinkedVoice uses the local id and lets anyone take part in a community voice`() = runTest(testDispatcher) {
        coEvery { voicesRepository.getNewsByRemoteId("remote") } returns News().apply {
            id = "local"
            viewIn = """[{"_id":"team","section":"teams"},{"_id":"a@b","section":"community"}]"""
        }

        assertEquals(LinkedVoice("local", nonTeamMember = false), viewModel.findLinkedVoice("remote", "user"))
    }

    @Test
    fun `findLinkedVoice marks readers outside the team as non members`() = runTest(testDispatcher) {
        coEvery { voicesRepository.getNewsByRemoteId("remote") } returns News().apply {
            id = "local"
            viewIn = """[{"_id":"team","section":"teams"}]"""
        }
        coEvery { teamsRepository.isMember("outsider", "team") } returns false
        coEvery { teamsRepository.isMember("member", "team") } returns true

        assertEquals(LinkedVoice("local", nonTeamMember = true), viewModel.findLinkedVoice("remote", "outsider"))
        assertEquals(LinkedVoice("local", nonTeamMember = false), viewModel.findLinkedVoice("remote", "member"))
    }
}
