package org.ole.planet.myplanet.ui.submissions

import android.content.Context
import android.os.Bundle
import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.fragment.app.Fragment
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import org.ole.planet.myplanet.callback.OnHomeItemClickListener
import org.ole.planet.myplanet.databinding.ItemSubmissionBinding
import org.ole.planet.myplanet.model.SubmissionItem
import org.ole.planet.myplanet.utils.DiffUtils
import org.ole.planet.myplanet.utils.StringUtils
import org.ole.planet.myplanet.utils.TimeUtils

class SubmissionsListAdapter(
    private val context: Context,
    private val listener: OnHomeItemClickListener?,
    private val onGeneratePdf: (String?) -> Unit
) : ListAdapter<SubmissionItem, SubmissionsListAdapter.ViewHolder>(USER_COMPARATOR) {
    private val dateCache = HashMap<Long, String>()

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val binding = ItemSubmissionBinding.inflate(LayoutInflater.from(context), parent, false)
        return ViewHolder(binding)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        val submission = getItem(position)
        holder.bind(submission, position + 1)
    }

    inner class ViewHolder(private val binding: ItemSubmissionBinding) : RecyclerView.ViewHolder(binding.root) {
        init {
            binding.btnViewDetails.setOnClickListener {
                val pos = bindingAdapterPosition
                if (pos == RecyclerView.NO_POSITION) return@setOnClickListener
                openSubmissionDetail(getItem(pos).id)
            }

            binding.btnDownloadPdf.setOnClickListener {
                val pos = bindingAdapterPosition
                if (pos == RecyclerView.NO_POSITION) return@setOnClickListener
                onGeneratePdf(getItem(pos).id)
            }
        }

        fun bind(submission: SubmissionItem, number: Int) {
            binding.tvSubmissionNumber.text = "#$number"
            binding.tvSubmissionDate.text = dateCache.getOrPut(submission.lastUpdateTime) { TimeUtils.getFormattedDateWithTime(submission.lastUpdateTime) }
            binding.tvSubmissionStatus.text = StringUtils.capitalizeFirst(submission.status)

            binding.tvSyncStatus.text = if (submission.uploaded) "✅" else "❌"
        }

        private fun openSubmissionDetail(id: String?) {
            val b = Bundle()
            b.putString("id", id)
            val fragment: Fragment = SubmissionDetailFragment()
            fragment.arguments = b
            listener?.openCallFragment(fragment)
        }
    }

    companion object {
        private val USER_COMPARATOR = DiffUtils.itemCallback<SubmissionItem>(
            areItemsTheSame = { oldItem, newItem -> oldItem.id == newItem.id },
            areContentsTheSame = { oldItem, newItem -> oldItem == newItem }
        )
    }
}
