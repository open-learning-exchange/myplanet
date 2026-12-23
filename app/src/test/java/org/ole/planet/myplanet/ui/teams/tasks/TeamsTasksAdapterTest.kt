package org.ole.planet.myplanet.ui.teams.tasks

import android.content.Context
import android.widget.FrameLayout
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.ole.planet.myplanet.R
import org.ole.planet.myplanet.model.TeamTask
import org.ole.planet.myplanet.utils.TestTimeProvider
import org.ole.planet.myplanet.utils.TimeUtils.formatDate
import org.ole.planet.myplanet.utils.TimeUtils.getFormattedDateWithTime

@RunWith(AndroidJUnit4::class)
class TeamsTasksAdapterTest {

    private lateinit var context: Context
    private lateinit var adapter: TeamsTasksAdapter
    private val timeProvider = TestTimeProvider(currentTime = 1_800_000_000_000L)

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        adapter = TeamsTasksAdapter(context, nonTeamMember = false, timeProvider = timeProvider)
    }

    private fun bindDeadlineText(task: TeamTask): String {
        adapter.submitList(listOf(task))
        val holder = adapter.onCreateViewHolder(FrameLayout(context), 0)
        adapter.onBindViewHolder(holder, 0)
        return holder.binding.deadline.text.toString()
    }

    @Test
    fun completedTask_showsCompletedTimeNotDeadline() {
        val deadline = 1_700_000_000_000L
        val completedTime = 1_705_000_000_000L
        val task = TeamTask().apply {
            id = "t1"
            title = "Task"
            this.deadline = deadline
            this.completedTime = completedTime
            completed = true
        }

        val expected = context.getString(R.string.deadline_colon, getFormattedDateWithTime(deadline)) +
            context.getString(R.string.completed_colon, formatDate(completedTime))
        assertEquals(expected, bindDeadlineText(task))
    }

    @Test
    fun completedTask_putsCompletedOnItsOwnUnindentedLine() {
        val deadline = 1_700_000_000_000L
        val completedTime = 1_705_000_000_000L
        val task = TeamTask().apply {
            id = "t1"
            title = "Task"
            this.deadline = deadline
            this.completedTime = completedTime
            completed = true
        }

        assertEquals(
            "Deadline: ${getFormattedDateWithTime(deadline)}\nCompleted: ${formatDate(completedTime)}",
            bindDeadlineText(task)
        )
    }

    @Test
    fun completedTaskWithoutCompletedTime_showsOnlyDeadline() {
        val deadline = 1_700_000_000_000L
        val task = TeamTask().apply {
            id = "t1"
            title = "Task"
            this.deadline = deadline
            completedTime = 0
            completed = true
        }

        assertEquals(context.getString(R.string.deadline_colon, getFormattedDateWithTime(deadline)), bindDeadlineText(task))
    }

    @Test
    fun openTaskPastDeadline_isMarkedOverdue() {
        val deadline = timeProvider.currentTime - 60_000L
        val task = TeamTask().apply { id = "t1"; title = "Task"; this.deadline = deadline }

        assertEquals(context.getString(R.string.deadline_overdue, getFormattedDateWithTime(deadline)), bindDeadlineText(task))
    }

    @Test
    fun openTaskBeforeDeadline_isNotMarkedOverdue() {
        val deadline = timeProvider.currentTime + 60_000L
        val task = TeamTask().apply { id = "t1"; title = "Task"; this.deadline = deadline }

        assertEquals(context.getString(R.string.deadline_colon, getFormattedDateWithTime(deadline)), bindDeadlineText(task))
    }

    @Test
    fun completedTaskPastDeadline_isNotMarkedOverdue() {
        val deadline = timeProvider.currentTime - 60_000L
        val task = TeamTask().apply {
            id = "t1"; title = "Task"; this.deadline = deadline
            completed = true; completedTime = 0
        }

        assertEquals(context.getString(R.string.deadline_colon, getFormattedDateWithTime(deadline)), bindDeadlineText(task))
    }

    @Test
    fun rowBoundForNonMember_isUnlockedWhenReboundAfterJoining() {
        val task = TeamTask().apply { id = "t1"; title = "Task" }
        val lockedAdapter = TeamsTasksAdapter(context, nonTeamMember = true, timeProvider = timeProvider)
        lockedAdapter.submitList(listOf(task))
        val holder = lockedAdapter.onCreateViewHolder(FrameLayout(context), 0)
        lockedAdapter.onBindViewHolder(holder, 0)
        assertEquals(android.view.View.GONE, holder.binding.editTask.visibility)

        lockedAdapter.nonTeamMember = false
        lockedAdapter.onBindViewHolder(holder, 0)

        assertEquals(android.view.View.VISIBLE, holder.binding.editTask.visibility)
        assertEquals(android.view.View.VISIBLE, holder.binding.deleteTask.visibility)
        assertEquals(android.view.View.VISIBLE, holder.binding.icMore.visibility)
        assertEquals(true, holder.binding.statusBadge.isClickable)
    }

    @Test
    fun changingMembership_notifiesRowsToRebind() {
        adapter.submitList(listOf(TeamTask().apply { id = "t1" }, TeamTask().apply { id = "t2" }))
        var changedCount = 0
        adapter.registerAdapterDataObserver(object : androidx.recyclerview.widget.RecyclerView.AdapterDataObserver() {
            override fun onItemRangeChanged(positionStart: Int, itemCount: Int, payload: Any?) {
                changedCount += itemCount
            }
        })

        adapter.nonTeamMember = true
        adapter.nonTeamMember = true

        assertEquals(2, changedCount)
    }
}
