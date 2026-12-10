package org.ole.planet.myplanet.ui.teams

import android.graphics.PorterDuff
import android.graphics.Typeface
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import org.ole.planet.myplanet.R
import org.ole.planet.myplanet.databinding.ItemTeamListBinding
import org.ole.planet.myplanet.model.TeamDetails
import org.ole.planet.myplanet.model.TeamStatus
import org.ole.planet.myplanet.utils.DiffUtils
import org.ole.planet.myplanet.utils.StableIdGenerator
import org.ole.planet.myplanet.utils.TimeUtils

class TeamsAdapter(
    private val isGuestUser: Boolean,
    private val onItemClick: (TeamDetails) -> Unit,
    private val onFeedbackClick: (TeamDetails) -> Unit,
    private val onEditTeamClick: (TeamDetails) -> Unit,
    private val onLeaveTeamClick: (TeamDetails) -> Unit,
    private val onRequestToJoinClick: (TeamDetails) -> Unit,
    private val onWithdrawRequestClick: (TeamDetails) -> Unit
) : ListAdapter<TeamDetails, TeamsAdapter.TeamsViewHolder>(DIFF_CALLBACK) {
    private var type: String? = ""
    private val dateCache = mutableMapOf<Long, String>()
    private var actionEditString: String? = null
    private var actionLeaveString: String? = null
    private var actionRequestedString: String? = null
    private var actionRequestToJoinString: String? = null
    private var feedbackString: String? = null
    private var pendingColor: Int = 0
    private var visitCountsSyncing = false

    fun setVisitCountsSyncing(syncing: Boolean) {
        if (visitCountsSyncing == syncing) return
        visitCountsSyncing = syncing
        notifyItemRangeChanged(0, itemCount)
    }

    init {
        setHasStableIds(true)
    }

    override fun getItemId(position: Int): Long {
        val item = getItem(position)
        val id = StableIdGenerator.generateStringId(item._id)
        return if (id != RecyclerView.NO_ID) id else StableIdGenerator.generateFallbackId(item)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): TeamsViewHolder {
        if (actionEditString == null) {
            val context = parent.context
            actionEditString = context.getString(R.string.edit)
            actionLeaveString = context.getString(R.string.leave)
            actionRequestedString = context.getString(R.string.requested)
            actionRequestToJoinString = context.getString(R.string.request_to_join)
            feedbackString = context.getString(R.string.feedback)
            pendingColor = ContextCompat.getColor(context, R.color.pending_request_indicator)
        }
        val binding = ItemTeamListBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        return TeamsViewHolder(binding)
    }

    override fun onBindViewHolder(holder: TeamsViewHolder, position: Int) {
        val team = getItem(position)

        with(holder.binding) {
            created.text = dateCache.getOrPut(team.createdDate ?: 0L) { TimeUtils.getFormattedDate(team.createdDate ?: 0) }
            type.text = team.teamType
            type.visibility = if (team.teamType == null) View.GONE else View.VISIBLE
            name.text = team.name
            noOfVisits.text = root.context.getString(R.string.number_placeholder, team.visitCount)
            val visitCountPending = visitCountsSyncing && team.visitCount == 0L
            noOfVisits.visibility = if (visitCountPending) View.INVISIBLE else View.VISIBLE
            visitsLoading.visibility = if (visitCountPending) View.VISIBLE else View.GONE

            val teamStatus = team.teamStatus ?: TeamStatus(
                isMember = false,
                isLeader = false,
                hasPendingRequest = false
            )

            showActionButton(teamStatus.isMember, teamStatus.isLeader, teamStatus.hasPendingRequest, team)

            root.setOnClickListener {
                onItemClick(team)
            }

            btnFeedback.contentDescription = "$feedbackString ${team.name}"
            btnFeedback.setOnClickListener {
                onFeedbackClick(team)
            }

            joinLeave.setOnClickListener {
                handleJoinLeaveClick(team)
            }
        }
    }

    private fun ItemTeamListBinding.showActionButton(
        isMyTeam: Boolean,
        isTeamLeader: Boolean,
        hasPendingRequest: Boolean,
        team: TeamDetails,
    ) {
        if (isMyTeam) {
            name.setTypeface(null, Typeface.BOLD)
        } else {
            name.setTypeface(null, Typeface.NORMAL)
        }
        when {
            isGuestUser -> joinLeave.visibility = View.GONE

            isTeamLeader -> {
                joinLeave.apply {
                    isEnabled = true
                    contentDescription = "$actionEditString ${team.name}"
                    visibility = View.VISIBLE
                    setImageResource(R.drawable.ic_edit)
                    clearColorFilter()
                }
            }

            isMyTeam && !isTeamLeader -> {
                joinLeave.apply {
                    isEnabled = true
                    contentDescription = "$actionLeaveString ${team.name}"
                    visibility = View.VISIBLE
                    setImageResource(R.drawable.logout)
                    clearColorFilter()
                }
            }

            !isMyTeam && hasPendingRequest -> {
                joinLeave.apply {
                    isEnabled = true
                    contentDescription = "$actionRequestedString ${team.name}"
                    visibility = View.VISIBLE
                    setImageResource(R.drawable.baseline_hourglass_top_24)
                    setColorFilter(pendingColor, PorterDuff.Mode.SRC_IN)
                }
            }

            !isMyTeam -> {
                joinLeave.apply {
                    isEnabled = true
                    contentDescription = "$actionRequestToJoinString ${team.name}"
                    visibility = View.VISIBLE
                    setImageResource(R.drawable.ic_join_request)
                    clearColorFilter()
                }
            }

            else -> joinLeave.visibility = View.GONE
        }
    }

    private fun handleJoinLeaveClick(team: TeamDetails) {
        val teamStatus = team.teamStatus ?: return
        when {
            teamStatus.isLeader -> onEditTeamClick(team)
            teamStatus.isMember -> {
                onLeaveTeamClick(team)
            }
            teamStatus.hasPendingRequest -> onWithdrawRequestClick(team)
            else -> onRequestToJoinClick(team)
        }
    }

    fun setType(type: String?) {
        this.type = type
    }

    class TeamsViewHolder(val binding: ItemTeamListBinding) : RecyclerView.ViewHolder(binding.root)

    companion object {
        private val DIFF_CALLBACK = DiffUtils.itemCallback<TeamDetails>(
            areItemsTheSame = { oldItem, newItem -> oldItem._id == newItem._id },
            areContentsTheSame = { oldItem, newItem -> oldItem == newItem }
        )
    }
}
