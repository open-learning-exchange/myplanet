package org.ole.planet.myplanet.ui.teams.resources

import android.content.Context
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.AsyncDifferConfig
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.ole.planet.myplanet.R
import org.ole.planet.myplanet.callback.OnHomeItemClickListener
import org.ole.planet.myplanet.callback.OnResourcesUpdateListener
import org.ole.planet.myplanet.databinding.RowTeamResourceBinding
import org.ole.planet.myplanet.model.MyLibrary
import org.ole.planet.myplanet.ui.resources.CoverBindParams
import org.ole.planet.myplanet.ui.resources.ResourcesCardBinder
import org.ole.planet.myplanet.ui.resources.ResourcesMediaType
import org.ole.planet.myplanet.utils.DiffUtils
import org.ole.planet.myplanet.utils.DispatcherProvider
import org.ole.planet.myplanet.utils.FileUtils

class TeamResourcesAdapter(
    private val context: Context,
    canRemoveResources: Boolean,
    private val updateListener: OnResourcesUpdateListener,
    private val dispatcherProvider: DispatcherProvider,
    private val onRemoveResource: (MyLibrary, Int) -> Unit,
    diffConfig: AsyncDifferConfig<MyLibrary>? = null,
) : ListAdapter<MyLibrary, TeamResourcesAdapter.ViewHolderTeamResources>(
    diffConfig ?: AsyncDifferConfig.Builder(ITEM_CALLBACK).build()
) {

    constructor(
        context: Context,
        canRemoveResources: Boolean,
        updateListener: OnResourcesUpdateListener,
        dispatcherProvider: DispatcherProvider,
        onRemoveResource: (MyLibrary, Int) -> Unit
    ) : this(
        context = context,
        canRemoveResources = canRemoveResources,
        updateListener = updateListener,
        dispatcherProvider = dispatcherProvider,
        onRemoveResource = onRemoveResource,
        diffConfig = null
    )

    var canRemoveResources: Boolean = canRemoveResources
        set(value) {
            if (field == value) return
            field = value
            notifyItemRangeChanged(0, itemCount)
        }

    private var listener: OnHomeItemClickListener? = null
    private val externalFilesDir: File? by lazy { FileUtils.getExternalFilesDir(context) }
    private var adapterScope = CoroutineScope(SupervisorJob() + dispatcherProvider.main)
    private val htmlCoverCache = mutableMapOf<String, File?>()
    private val fileLengthCache = mutableMapOf<String, Long?>()

    init {
        if (context is OnHomeItemClickListener) {
            listener = context
        }
    }

    override fun onAttachedToRecyclerView(recyclerView: RecyclerView) {
        super.onAttachedToRecyclerView(recyclerView)
        if (!adapterScope.isActive) {
            adapterScope = CoroutineScope(SupervisorJob() + dispatcherProvider.main)
        }
    }

    override fun onDetachedFromRecyclerView(recyclerView: RecyclerView) {
        super.onDetachedFromRecyclerView(recyclerView)
        adapterScope.cancel()
        htmlCoverCache.clear()
        fileLengthCache.clear()
    }

    override fun onViewRecycled(holder: ViewHolderTeamResources) {
        super.onViewRecycled(holder)
        holder.cancelPreviewJob()
        ResourcesCardBinder.showTypeIconOnly(context, holder.binding.ivCoverPreview, holder.binding.ivTypeIcon)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolderTeamResources {
        val binding = RowTeamResourceBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        return ViewHolderTeamResources(binding)
    }

    override fun onBindViewHolder(
        holder: ViewHolderTeamResources,
        position: Int
    ) {
        val adapterPosition = holder.bindingAdapterPosition
        if (adapterPosition == RecyclerView.NO_POSITION) return

        val resource = getItem(adapterPosition)
        val type = ResourcesMediaType.classify(resource)

        holder.cancelPreviewJob()
        ResourcesCardBinder.showTypeIconOnly(
            context,
            holder.binding.ivCoverPreview,
            holder.binding.ivTypeIcon
        )

        holder.binding.apply {
            tvTitle.text = resource.title
            tvMeta.text = ResourcesCardBinder.buildMetaLine(
                context,
                type,
                resource.language,
                mediaType = resource.mediaType
            )

            ResourcesCardBinder.setCoverColor(coverContainer, type)
            ivTypeIcon.setImageResource(ResourcesCardBinder.typeIconRes(type))

            val libraryId = resource.id
                .takeIf { it.isNotBlank() }
                ?: resource.resourceId

            holder.setPreviewJob(
                adapterScope.launch {
                    ResourcesCardBinder.bindCover(
                        CoverBindParams(
                            context = context,
                            ivPreview = ivCoverPreview,
                            ivTypeIcon = ivTypeIcon,
                            isOffline = true,
                            address = resource.resourceLocalAddress,
                            libraryId = libraryId,
                            externalFilesDir = externalFilesDir,
                            coverWidthDp = COVER_WIDTH_DP,
                            dispatcherProvider = dispatcherProvider,
                            htmlCoverCache = htmlCoverCache,
                            fileLengthCache = fileLengthCache
                        )
                    )
                }
            )

            root.setOnClickListener {
                listener?.openLibraryDetailFragment(resource)
            }

            flRemoveContainer.visibility =
                if (canRemoveResources) View.VISIBLE else View.GONE

            flRemoveContainer.contentDescription =
                context.getString(R.string.remove_item_format, resource.title.orEmpty())

            flRemoveContainer.setOnClickListener {
                val currentPosition = holder.bindingAdapterPosition
                if (currentPosition != RecyclerView.NO_POSITION) {
                    onRemoveResource(
                        getItem(currentPosition),
                        currentPosition
                    )
                }
            }
        }
    }

    fun removeResourceAt(
        position: Int,
        onComplete: (() -> Unit)? = null
    ) {
        if (position !in currentList.indices) return

        val newList = currentList.toMutableList()
        newList.removeAt(position)

        submitList(newList) {
            updateListener.onResourceListUpdated()
            onComplete?.invoke()
        }
    }

    class ViewHolderTeamResources(val binding: RowTeamResourceBinding) : RecyclerView.ViewHolder(binding.root) {
        private var previewJob: Job? = null

        fun setPreviewJob(job: Job?) {
            previewJob?.cancel()
            previewJob = job
        }

        fun cancelPreviewJob() = setPreviewJob(null)
    }

    companion object {
        private const val COVER_WIDTH_DP = 84
        internal val ITEM_CALLBACK = DiffUtils.itemCallback<MyLibrary>(
            areItemsTheSame = { oldItem, newItem -> oldItem.id == newItem.id },
            areContentsTheSame = { oldItem, newItem ->
                oldItem.title == newItem.title &&
                        oldItem.mediaType == newItem.mediaType &&
                        oldItem.language == newItem.language &&
                        oldItem.resourceLocalAddress == newItem.resourceLocalAddress
            }
        )
    }
}
