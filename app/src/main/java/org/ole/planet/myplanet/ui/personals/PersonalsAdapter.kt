package org.ole.planet.myplanet.ui.personals

import android.content.Context
import android.content.Intent
import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.core.view.isVisible
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import org.ole.planet.myplanet.callback.OnPersonalSelectedListener
import org.ole.planet.myplanet.databinding.RowMyPersonalBinding
import org.ole.planet.myplanet.model.Personal
import org.ole.planet.myplanet.ui.personals.PersonalsAdapter.PersonalsViewHolder
import org.ole.planet.myplanet.ui.viewer.ResourceViewerActivity
import org.ole.planet.myplanet.ui.viewer.ResourceViewerFragment
import org.ole.planet.myplanet.utils.DiffUtils
import org.ole.planet.myplanet.utils.IntentUtils.openAudioFile
import org.ole.planet.myplanet.utils.TimeUtils.getFormattedDate

class PersonalsAdapter(private val context: Context) : ListAdapter<Personal, PersonalsViewHolder>(DIFF_CALLBACK) {
    private var listener: OnPersonalSelectedListener? = null
    private val dateCache = HashMap<Long, String>()

    fun setListener(listener: OnPersonalSelectedListener?) {
        this.listener = listener
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): PersonalsViewHolder {
        val binding = RowMyPersonalBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        val holder = PersonalsViewHolder(binding)
        binding.imgDelete.setOnClickListener {
            val adapterPosition = holder.bindingAdapterPosition
            if (adapterPosition != RecyclerView.NO_POSITION) {
                listener?.onDeletePersonal(getItem(adapterPosition))
            }
        }
        binding.imgEdit.setOnClickListener {
            val adapterPosition = holder.bindingAdapterPosition
            if (adapterPosition != RecyclerView.NO_POSITION) {
                listener?.onEditPersonal(getItem(adapterPosition))
            }
        }
        holder.itemView.setOnClickListener {
            val adapterPosition = holder.bindingAdapterPosition
            if (adapterPosition != RecyclerView.NO_POSITION) {
                val item = getItem(adapterPosition)
                openResource(item.path, item.title)
            }
        }
        binding.imgUpload.setOnClickListener {
            val adapterPosition = holder.bindingAdapterPosition
            if (adapterPosition != RecyclerView.NO_POSITION && listener != null) {
                listener?.onUpload(getItem(adapterPosition))
            }
        }
        return holder
    }

    override fun onBindViewHolder(holder: PersonalsViewHolder, position: Int) {
        val binding = holder.binding
        val item = getItem(position)
        binding.title.text = item.title
        binding.description.text = item.description
        binding.date.text = dateCache.getOrPut(item.date) { getFormattedDate(item.date) }
        binding.imgUpload.isVisible = !item.isUploaded
    }

    private fun openResource(path: String?, title: String?) {
        val extension = path?.substringAfterLast('.', "")?.lowercase()
        when (extension) {
            "pdf" -> context.startActivity(
                Intent(context, ResourceViewerActivity::class.java)
                    .putExtra("TOUCHED_FILE", path)
                    .putExtra("isFullPath", true)
                    .putExtra("resourceType", ResourceViewerFragment.ResourceType.PDF.name)
            )
            "bmp", "gif", "jpg", "png", "webp" -> context.startActivity(
                Intent(context, ResourceViewerActivity::class.java)
                    .putExtra("TOUCHED_FILE", path)
                    .putExtra("isFullPath", true)
                    .putExtra("resourceType", ResourceViewerFragment.ResourceType.IMAGE.name)
            )
            "aac", "mp3" -> openAudioFile(context, path, title)
            "mp4" -> context.startActivity(
                Intent(context, ResourceViewerActivity::class.java)
                    .putExtra("TOUCHED_FILE", path)
                    .putExtra("isFullPath", true)
                    .putExtra("resourceType", ResourceViewerFragment.ResourceType.VIDEO.name)
            )
        }
    }

    class PersonalsViewHolder(val binding: RowMyPersonalBinding) : RecyclerView.ViewHolder(binding.root)

    companion object {
        private val DIFF_CALLBACK =
            DiffUtils.itemCallback<Personal>(
                areItemsTheSame = { old, new -> old.id == new.id },
                areContentsTheSame = { old, new ->
                    old.title == new.title &&
                            old.description == new.description &&
                            old.date == new.date &&
                            old.path == new.path &&
                            old.isUploaded == new.isUploaded
                }
            )
    }
}
