package org.ole.planet.myplanet.ui.teams.tasks

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import java.util.Calendar
import java.util.Date
import javax.inject.Inject
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import org.ole.planet.myplanet.model.TaskStatus
import org.ole.planet.myplanet.model.TeamTask
import org.ole.planet.myplanet.model.UserEntity
import org.ole.planet.myplanet.model.effectiveStatus
import org.ole.planet.myplanet.repository.TeamsRepository
import org.ole.planet.myplanet.repository.UserRepository
import org.ole.planet.myplanet.utils.TimeProvider
import org.ole.planet.myplanet.utils.TimeUtils

enum class TaskTab { ALL, TODO, IN_PROGRESS, COMPLETED, MINE }

sealed class TaskActionEvent {
    data class TaskCreatedOrUpdated(val isCreated: Boolean, val assigneeId: String?) : TaskActionEvent()
    data object TaskDeleted : TaskActionEvent()
    data class TaskAssigned(val userName: String) : TaskActionEvent()
}

@HiltViewModel
class TeamsTasksViewModel @Inject constructor(
    private val teamsRepository: TeamsRepository,
    private val userRepository: UserRepository,
    private val timeProvider: TimeProvider
) : ViewModel() {

    private val _deadline = MutableStateFlow<Calendar?>(null)
    val deadline: StateFlow<Calendar?> = _deadline.asStateFlow()

    private val _taskActionEvents = Channel<TaskActionEvent>(Channel.BUFFERED)
    val taskActionEvents: Flow<TaskActionEvent> = _taskActionEvents.receiveAsFlow()

    fun setDeadline(year: Int, monthOfYear: Int, dayOfMonth: Int, hourOfDay: Int, minute: Int) {
        _deadline.value = deadlineAt(year, monthOfYear, dayOfMonth, hourOfDay, minute)
    }

    fun isDeadlineInPast(year: Int, monthOfYear: Int, dayOfMonth: Int, hourOfDay: Int, minute: Int): Boolean =
        deadlineAt(year, monthOfYear, dayOfMonth, hourOfDay, minute).timeInMillis <= timeProvider.now()

    fun suggestedDeadlineTime(year: Int, monthOfYear: Int, dayOfMonth: Int): Pair<Int, Int> {
        val soon = Calendar.getInstance().apply { timeInMillis = timeProvider.now() + SUGGESTED_LEAD_MILLIS }
        val base = _deadline.value ?: soon
        val baseTime = base[Calendar.HOUR_OF_DAY] to base[Calendar.MINUTE]
        if (!isDeadlineInPast(year, monthOfYear, dayOfMonth, baseTime.first, baseTime.second)) return baseTime
        val soonIsSameDay = soon[Calendar.YEAR] == year && soon[Calendar.MONTH] == monthOfYear && soon[Calendar.DAY_OF_MONTH] == dayOfMonth
        return if (soonIsSameDay) soon[Calendar.HOUR_OF_DAY] to soon[Calendar.MINUTE] else LAST_HOUR to LAST_MINUTE
    }
    
    fun isDeadlineSavable(originalDeadline: Long?): Boolean {
        val millis = _deadline.value?.timeInMillis ?: return false
        return millis == originalDeadline || millis > timeProvider.now()
    }

    private fun deadlineAt(year: Int, monthOfYear: Int, dayOfMonth: Int, hourOfDay: Int, minute: Int): Calendar =
        Calendar.getInstance().apply {
            clear()
            set(year, monthOfYear, dayOfMonth, hourOfDay, minute, 0)
        }

    fun setDeadline(dateLong: Long) {
        val newDeadline = Calendar.getInstance()
        newDeadline.time = Date(dateLong)
        _deadline.value = newDeadline
    }

    fun getFormattedDeadlineWithTime(): String {
        val currentDeadline = _deadline.value ?: Calendar.getInstance()
        return TimeUtils.getFormattedDateWithTime(currentDeadline.timeInMillis)
    }

    fun getDeadlineMillis(): Long {
        return (_deadline.value ?: Calendar.getInstance()).timeInMillis
    }

    fun clearDeadline() {
        _deadline.value = null
    }

    fun getDeadlineCalendar(): Calendar {
        return _deadline.value ?: Calendar.getInstance()
    }

    fun createOrUpdateTask(task: String, desc: String, teamTask: TeamTask?, teamId: String, assigneeId: String?) {
        viewModelScope.launch {
            val deadlineMillis = getDeadlineMillis()
            if (teamTask == null) {
                teamsRepository.createTask(task, desc, deadlineMillis, teamId, assigneeId)
                _taskActionEvents.send(TaskActionEvent.TaskCreatedOrUpdated(true, assigneeId))
            } else {
                teamTask.id?.let {
                    teamsRepository.updateTask(it, task, desc, deadlineMillis, assigneeId)
                    _taskActionEvents.send(TaskActionEvent.TaskCreatedOrUpdated(false, assigneeId))
                }
            }
        }
    }

    fun deleteTask(taskId: String) {
        viewModelScope.launch {
            teamsRepository.deleteTask(taskId)
            _taskActionEvents.send(TaskActionEvent.TaskDeleted)
        }
    }

    fun setTaskStatus(taskId: String, status: String) {
        viewModelScope.launch {
            teamsRepository.setTaskStatus(taskId, status)
        }
    }

    suspend fun getJoinedMembers(teamId: String): List<UserEntity> {
        return teamsRepository.getJoinedMembers(teamId)
    }

    suspend fun getAssignableMembers(teamId: String): List<UserEntity> {
        return getJoinedMembers(teamId).filter { user -> user.getFullName().isNotBlank() || !user.name.isNullOrBlank() }
    }

    fun assignTask(taskId: String, user: UserEntity) {
        viewModelScope.launch {
            teamsRepository.assignTask(taskId, user.id)
            _taskActionEvents.send(TaskActionEvent.TaskAssigned(user.name ?: ""))
        }
    }

    suspend fun getAssignee(userId: String): UserEntity? {
        return userRepository.getUserById(userId)
    }

    suspend fun fetchAssigneeNames(assigneesToFetch: Collection<String>): Map<String, String> {
        return userRepository.getUsersByIds(assigneesToFetch.toList()).mapNotNull { user ->
            user.getFullName().ifBlank { user.name.orEmpty() }.takeIf { it.isNotBlank() }?.let { user.id to it }
        }.toMap()
    }

    companion object {
        private const val SUGGESTED_LEAD_MILLIS = 60 * 60 * 1000L
        private const val LAST_HOUR = 23
        private const val LAST_MINUTE = 59

        fun filterAllTasks(tasks: List<TeamTask>): List<TeamTask> {
            return tasks.sortedWith(compareBy<TeamTask> { it.effectiveStatus() == TaskStatus.COMPLETED.value }.thenByDescending { it.deadline })
        }

        fun filterTodoTasks(tasks: List<TeamTask>): List<TeamTask> {
            return tasks.filter { it.effectiveStatus() == TaskStatus.TODO.value }.sortedByDescending { it.deadline }
        }

        fun filterInProgressTasks(tasks: List<TeamTask>): List<TeamTask> {
            return tasks.filter { it.effectiveStatus() == TaskStatus.IN_PROGRESS.value }.sortedByDescending { it.deadline }
        }

        fun filterCompletedTasks(tasks: List<TeamTask>): List<TeamTask> {
            return tasks.filter { it.effectiveStatus() == TaskStatus.COMPLETED.value }.sortedByDescending { it.deadline }
        }

        fun filterMyTasks(tasks: List<TeamTask>, userId: String?): List<TeamTask> {
            return tasks.filter { it.effectiveStatus() != TaskStatus.COMPLETED.value && it.assignee == userId }.sortedByDescending { it.deadline }
        }

        fun filterTasks(tasks: List<TeamTask>, tab: TaskTab, userId: String?): List<TeamTask> {
            return when (tab) {
                TaskTab.ALL -> filterAllTasks(tasks)
                TaskTab.TODO -> filterTodoTasks(tasks)
                TaskTab.IN_PROGRESS -> filterInProgressTasks(tasks)
                TaskTab.COMPLETED -> filterCompletedTasks(tasks)
                TaskTab.MINE -> filterMyTasks(tasks, userId)
            }
        }
    }
}
