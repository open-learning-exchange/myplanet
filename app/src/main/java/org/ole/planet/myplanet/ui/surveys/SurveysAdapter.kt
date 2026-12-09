package org.ole.planet.myplanet.ui.surveys

import android.content.Context
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import org.ole.planet.myplanet.R
import org.ole.planet.myplanet.callback.OnHomeItemClickListener
import org.ole.planet.myplanet.callback.OnSurveyAdoptListener
import org.ole.planet.myplanet.databinding.RowSurveyBinding
import org.ole.planet.myplanet.model.SurveyRow
import org.ole.planet.myplanet.ui.submissions.SubmissionsAdapter
import org.ole.planet.myplanet.utils.DiffUtils
import org.ole.planet.myplanet.utils.MarkdownUtils
import org.ole.planet.myplanet.utils.StableIdGenerator

class SurveysAdapter(
    private val context: Context,
    private val userId: String?,
    private val isTeam: Boolean,
    val teamId: String?,
    private val onAdoptSurveyListener: OnSurveyAdoptListener
) : ListAdapter<SurveyRow, SurveysAdapter.SurveysViewHolder>(DiffUtils.itemCallback(
    { oldItem, newItem -> oldItem.exam.id == newItem.exam.id },
    { oldItem, newItem ->
        oldItem.exam.name == newItem.exam.name &&
                oldItem.exam.description == newItem.exam.description &&
                oldItem.exam.isTeamShareAllowed == newItem.exam.isTeamShareAllowed &&
                oldItem.exam.isFromNation == newItem.exam.isFromNation &&
                oldItem.surveyInfo == newItem.surveyInfo &&
                oldItem.formState == newItem.formState
    }
)) {
    private var listener: OnHomeItemClickListener? = null
    private val expandedDescriptions = mutableSetOf<String>()

    init {
        if (context is OnHomeItemClickListener) {
            listener = context
        }
        setHasStableIds(true)
    }

    override fun getItemId(position: Int): Long {
        val item = getItem(position)
        val id = StableIdGenerator.generateStringId(item.exam.id)
        return if (id != RecyclerView.NO_ID) id else StableIdGenerator.generateFallbackId(item)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): SurveysViewHolder {
        val binding = RowSurveyBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        return SurveysViewHolder(binding)
    }

    override fun onBindViewHolder(holder: SurveysViewHolder, position: Int) {
        holder.bind(getItem(position))
    }

    inner class SurveysViewHolder(private val binding: RowSurveyBinding) : RecyclerView.ViewHolder(binding.root) {
        init {
            binding.startSurvey.visibility = View.VISIBLE
            binding.sendSurvey.visibility = View.GONE
            binding.sendSurvey.setOnClickListener {
                val pos = bindingAdapterPosition
                if (pos != RecyclerView.NO_POSITION) {
                    val current = getItem(pos)
                    listener?.sendSurvey(current.exam)
                }
            }
            binding.tvDescriptionToggle.setOnClickListener {
                val pos = bindingAdapterPosition
                if (pos == RecyclerView.NO_POSITION) return@setOnClickListener
                val key = getItem(pos).exam.id ?: return@setOnClickListener
                if (!expandedDescriptions.remove(key)) expandedDescriptions.add(key)
                notifyItemChanged(pos)
            }
            binding.startSurvey.setOnClickListener {
                val pos = bindingAdapterPosition
                if (pos == RecyclerView.NO_POSITION) return@setOnClickListener
                val row = getItem(pos)
                val exam = row.exam
                val teamSubmission = row.formState?.teamSubmission
                val shouldAdopt = exam.isTeamShareAllowed && teamSubmission == null
                if (shouldAdopt) {
                    onAdoptSurveyListener.onAdoptSurvey(exam.id.orEmpty())
                } else {
                    SubmissionsAdapter.openSurvey(listener, exam.id, false, isTeam, teamId)
                }
            }
        }

        private fun bindDescription(examId: String?, description: String?) {
            val tvDescription = binding.tvDescription
            val toggle = binding.tvDescriptionToggle
            toggle.visibility = View.GONE
            if (description.isNullOrEmpty()) {
                tvDescription.visibility = View.GONE
                tvDescription.text = null
                return
            }
            val expanded = examId != null && examId in expandedDescriptions
            tvDescription.visibility = View.VISIBLE
            tvDescription.maxLines = if (expanded) Int.MAX_VALUE else COLLAPSED_DESCRIPTION_LINES
            MarkdownUtils.setMarkdownText(tvDescription, description)
            toggle.setText(if (expanded) R.string.show_less else R.string.show_more)
            if (expanded) {
                toggle.visibility = View.VISIBLE
                return
            }
            tvDescription.post {
                if (bindingAdapterPosition == RecyclerView.NO_POSITION || getItem(bindingAdapterPosition).exam.id != examId) return@post
                if (isTruncated(tvDescription)) toggle.visibility = View.VISIBLE
            }
        }

        fun bind(row: SurveyRow) {
            val exam = row.exam
            binding.apply {
                startSurvey.visibility = View.VISIBLE
                tvTitle.text = exam.name
                bindDescription(exam.id, exam.description)

                val bindingData = row.formState
                val teamSubmission = bindingData?.teamSubmission
                val questionCount = bindingData?.questionCount ?: 0

                if (questionCount == 0) {
                    sendSurvey.visibility = View.GONE
                    startSurvey.visibility = View.GONE
                }

                val shouldShowAdopt = exam.isTeamShareAllowed && teamSubmission == null

                startSurvey.text = when {
                    shouldShowAdopt -> context.getString(R.string.adopt_survey)
                    exam.isFromNation -> context.getString(R.string.take_survey)
                    else -> context.getString(R.string.record_survey)
                }

                if (userId?.startsWith("guest") == true) {
                    startSurvey.visibility = View.GONE
                }

                val surveyInfo = row.surveyInfo
                tvNoSubmissions.text = surveyInfo?.submissionCount ?: ""
                tvDateCompleted.text = surveyInfo?.lastSubmissionDate ?: ""
                tvDate.text = surveyInfo?.creationDate ?: ""
            }
        }
    }

    companion object {
        private const val COLLAPSED_DESCRIPTION_LINES = 4
        
        internal fun isTruncated(textView: TextView): Boolean {
            val layout = textView.layout ?: return false
            if (layout.lineCount > textView.maxLines) return true
            return layout.lineCount > 0 && layout.getEllipsisCount(layout.lineCount - 1) > 0
        }
    }
}
