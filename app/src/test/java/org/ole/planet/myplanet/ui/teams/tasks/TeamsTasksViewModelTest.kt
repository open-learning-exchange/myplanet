package org.ole.planet.myplanet.ui.teams.tasks

import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import java.util.Calendar
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.yield
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.ole.planet.myplanet.model.TeamTask
import org.ole.planet.myplanet.model.UserEntity
import org.ole.planet.myplanet.repository.TeamsRepository
import org.ole.planet.myplanet.repository.UserRepository
import org.ole.planet.myplanet.utils.TestDispatcherProvider
import org.ole.planet.myplanet.utils.TestTimeProvider

@ExperimentalCoroutinesApi
class TeamsTasksViewModelTest {

    private val testDispatcher = UnconfinedTestDispatcher()
    private val dispatcherProvider = TestDispatcherProvider(testDispatcher)
    private val timeProvider = TestTimeProvider()

    private val mockTeamsRepository = mockk<TeamsRepository>(relaxed = true)
    private val mockUserRepository = mockk<UserRepository>(relaxed = true)

    private lateinit var viewModel: TeamsTasksViewModel

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        viewModel = TeamsTasksViewModel(mockTeamsRepository, mockUserRepository, timeProvider)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `initial state is null and getFormattedDeadlineWithTime uses current time fallback`() {
        assertNull(viewModel.deadline.value)

        val beforeMillis = Calendar.getInstance().timeInMillis
        val formattedTime = viewModel.getFormattedDeadlineWithTime()

        val deadlineMillis = viewModel.getDeadlineMillis()
        val afterMillis = Calendar.getInstance().timeInMillis
        assertTrue(deadlineMillis in beforeMillis..afterMillis)

        assertNotNull(formattedTime)
    }

    private fun at(year: Int, month: Int, day: Int, hour: Int, minute: Int, second: Int = 0): Long =
        Calendar.getInstance().apply { clear(); set(year, month, day, hour, minute, second) }.timeInMillis

    @Test
    fun `setDeadline commits the picked date and time at the start of the minute`() {
        viewModel.setDeadline(2025, 5, 15, 14, 30)

        assertEquals(at(2025, 5, 15, 14, 30), viewModel.deadline.value?.timeInMillis)
    }

    @Test
    fun `isDeadlineInPast is true for an earlier time and for the current minute`() {
        timeProvider.currentTime = at(2026, 11, 9, 18, 33, 20)

        assertTrue(viewModel.isDeadlineInPast(2026, 11, 9, 18, 32))
        assertTrue(viewModel.isDeadlineInPast(2026, 11, 9, 18, 33))
    }

    @Test
    fun `isDeadlineInPast is false for a later minute and for an earlier hour on a later day`() {
        timeProvider.currentTime = at(2026, 11, 9, 18, 33, 20)

        assertFalse(viewModel.isDeadlineInPast(2026, 11, 9, 18, 34))
        assertFalse(viewModel.isDeadlineInPast(2026, 11, 10, 8, 0))
    }

    @Test
    fun `checking a time leaves the stored deadline unchanged`() {
        timeProvider.currentTime = at(2026, 11, 9, 18, 33, 20)
        viewModel.setDeadline(2026, 11, 10, 9, 15)

        viewModel.isDeadlineInPast(2026, 11, 9, 7, 0)
        viewModel.suggestedDeadlineTime(2026, 11, 9)

        assertEquals(at(2026, 11, 10, 9, 15), viewModel.deadline.value?.timeInMillis)
    }

    @Test
    fun `suggestedDeadlineTime opens an hour ahead today instead of at the current minute`() {
        timeProvider.currentTime = at(2026, 11, 9, 18, 33, 20)

        assertEquals(19 to 33, viewModel.suggestedDeadlineTime(2026, 11, 9))
    }

    @Test
    fun `suggestedDeadlineTime keeps the deadline's own time while it is still ahead`() {
        timeProvider.currentTime = at(2026, 11, 9, 18, 33, 20)
        viewModel.setDeadline(2026, 11, 12, 9, 15)

        assertEquals(9 to 15, viewModel.suggestedDeadlineTime(2026, 11, 20))
        assertEquals(19 to 33, viewModel.suggestedDeadlineTime(2026, 11, 9))
    }

    @Test
    fun `suggestedDeadlineTime falls back to the last minute of today late in the evening`() {
        timeProvider.currentTime = at(2026, 11, 9, 23, 20)

        assertEquals(23 to 59, viewModel.suggestedDeadlineTime(2026, 11, 9))
    }

    @Test
    fun `isDeadlineSavable rejects a missing or past deadline`() {
        timeProvider.currentTime = at(2026, 11, 9, 18, 33, 20)
        assertFalse(viewModel.isDeadlineSavable(null))

        viewModel.setDeadline(2026, 11, 9, 18, 0)
        assertFalse(viewModel.isDeadlineSavable(null))

        viewModel.setDeadline(2026, 11, 9, 19, 0)
        assertTrue(viewModel.isDeadlineSavable(null))
    }

    @Test
    fun `isDeadlineSavable lets an overdue task keep its untouched deadline but not move to another past one`() {
        timeProvider.currentTime = at(2026, 11, 9, 18, 33, 20)
        val original = at(2026, 11, 1, 10, 0)

        viewModel.setDeadline(original)
        assertTrue(viewModel.isDeadlineSavable(original))

        viewModel.setDeadline(2026, 11, 2, 10, 0)
        assertFalse(viewModel.isDeadlineSavable(original))
    }

    @Test
    fun `clearDeadline resets the state to null`() {
        viewModel.setDeadline(2025, 5, 15, 14, 30)
        assertNotNull(viewModel.deadline.value)

        viewModel.clearDeadline()
        assertNull(viewModel.deadline.value)
    }

    @Test
    fun `setDeadline updates from long timestamp`() {
        val calendar = Calendar.getInstance()
        calendar.set(2026, 1, 1, 12, 0, 0)
        val millis = calendar.timeInMillis

        viewModel.setDeadline(millis)

        val deadline = viewModel.deadline.value
        assertNotNull(deadline)
        assertEquals(millis, deadline?.timeInMillis)
    }

    @Test
    fun `createOrUpdateTask creates task when teamTask is null`() = runTest(testDispatcher) {
        val title = "New Task"
        val desc = "Task Description"
        val teamId = "team123"
        val assigneeId = "user1"
        viewModel.setDeadline(1000L)

        val events = mutableListOf<TaskActionEvent>()
        val job = backgroundScope.launch(testDispatcher) { viewModel.taskActionEvents.collect { events.add(it) } }

        viewModel.createOrUpdateTask(title, desc, null, teamId, assigneeId)
        yield()

        coVerify { mockTeamsRepository.createTask(title, desc, viewModel.getDeadlineMillis(), teamId, assigneeId) }
        val event = events.lastOrNull()
        assertTrue(event is TaskActionEvent.TaskCreatedOrUpdated && event.isCreated && event.assigneeId == assigneeId)
        job.cancel()
    }

    @Test
    fun `createOrUpdateTask updates task when teamTask is not null`() = runTest(testDispatcher) {
        val title = "Updated Task"
        val desc = "Updated Description"
        val teamId = "team123"
        val assigneeId = "user2"
        val mockTeamTask = TeamTask()
        mockTeamTask.id = "task1"
        mockTeamTask._id = "task1"
        viewModel.setDeadline(2000L)

        val events = mutableListOf<TaskActionEvent>()
        val job = backgroundScope.launch(testDispatcher) { viewModel.taskActionEvents.collect { events.add(it) } }

        viewModel.createOrUpdateTask(title, desc, mockTeamTask, teamId, assigneeId)
        yield()

        coVerify { mockTeamsRepository.updateTask("task1", title, desc, viewModel.getDeadlineMillis(), assigneeId) }
        val event = events.lastOrNull()
        assertTrue(event is TaskActionEvent.TaskCreatedOrUpdated && !event.isCreated && event.assigneeId == assigneeId)
        job.cancel()
    }

    @Test
    fun `deleteTask calls repository and emits event`() = runTest(testDispatcher) {
        val events = mutableListOf<TaskActionEvent>()
        val job = backgroundScope.launch(testDispatcher) { viewModel.taskActionEvents.collect { events.add(it) } }

        viewModel.deleteTask("task1")
        yield()

        coVerify { mockTeamsRepository.deleteTask("task1") }
        val event = events.lastOrNull()
        assertTrue(event is TaskActionEvent.TaskDeleted)
        job.cancel()
    }

    @Test
    fun `setTaskStatus calls repository`() = runTest(testDispatcher) {
        viewModel.setTaskStatus("task1", "in_progress")
        yield()

        coVerify { mockTeamsRepository.setTaskStatus("task1", "in_progress") }
    }

    @Test
    fun `getJoinedMembers returns list from repository`() = runTest(testDispatcher) {
        val mockList = listOf(mockk<UserEntity>())
        coEvery { mockTeamsRepository.getJoinedMembers("team1") } returns mockList

        val result = viewModel.getJoinedMembers("team1")

        assertEquals(mockList, result)
        coVerify { mockTeamsRepository.getJoinedMembers("team1") }
    }

    @Test
    fun `assignTask calls repository and emits event`() = runTest(testDispatcher) {
        val mockUser = UserEntity()
        mockUser.id = "user1"
        mockUser.name = "John Doe"

        val events = mutableListOf<TaskActionEvent>()
        val job = backgroundScope.launch(testDispatcher) { viewModel.taskActionEvents.collect { events.add(it) } }

        viewModel.assignTask("task1", mockUser)
        yield()

        coVerify { mockTeamsRepository.assignTask("task1", "user1") }
        val event = events.lastOrNull()
        assertTrue(event is TaskActionEvent.TaskAssigned && event.userName == "John Doe")
        job.cancel()
    }

    @Test
    fun `getAssignee returns user from userRepository`() = runTest(testDispatcher) {
        val mockUser = mockk<UserEntity>()
        coEvery { mockUserRepository.getUserById("user1") } returns mockUser

        val result = viewModel.getAssignee("user1")

        assertEquals(mockUser, result)
        coVerify { mockUserRepository.getUserById("user1") }
    }

    @Test
    fun `fetchAssigneeNames uses batch api`() = runTest(testDispatcher) {
        val mockUser1 = UserEntity().apply {
            id = "1"
            name = "Name1"
        }
        val mockUser2 = UserEntity().apply {
            id = "2"
            name = "Name2"
        }

        coEvery { mockUserRepository.getUsersByIds(listOf("1", "2")) } returns listOf(mockUser1, mockUser2)

        val result = viewModel.fetchAssigneeNames(listOf("1", "2"))

        assertEquals(mapOf("1" to "Name1", "2" to "Name2"), result)
        coVerify { mockUserRepository.getUsersByIds(listOf("1", "2")) }
    }
}
