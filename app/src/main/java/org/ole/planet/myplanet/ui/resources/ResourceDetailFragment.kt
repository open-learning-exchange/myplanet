package org.ole.planet.myplanet.ui.resources

import android.os.Bundle
import android.text.TextUtils
import android.util.Log
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import android.widget.Toast
import androidx.fragment.app.viewModels
import androidx.lifecycle.lifecycleScope
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.ole.planet.myplanet.R
import org.ole.planet.myplanet.base.BaseContainerFragment
import org.ole.planet.myplanet.callback.OnRatingChangeListener
import org.ole.planet.myplanet.databinding.FragmentLibraryDetailBinding
import org.ole.planet.myplanet.model.MyLibrary
import org.ole.planet.myplanet.model.MyLibrary.Companion.listToString
import org.ole.planet.myplanet.model.UserEntity
import org.ole.planet.myplanet.repository.RatingSummary
import org.ole.planet.myplanet.ui.components.FragmentNavigator
import org.ole.planet.myplanet.utils.FileUtils.getFileExtension
import org.ole.planet.myplanet.utils.NetworkUtils
import org.ole.planet.myplanet.utils.Utilities

@AndroidEntryPoint
class ResourceDetailFragment : BaseContainerFragment(), OnRatingChangeListener {
    private val viewModel: ResourceDetailViewModel by viewModels()
    private var _binding: FragmentLibraryDetailBinding? = null
    private val binding get() = _binding!!
    private var libraryId: String? = null
    private var lastKnownRating: RatingSummary? = null
    private lateinit var library: MyLibrary
    var userModel: UserEntity? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (arguments != null) {
            libraryId = requireArguments().getString("libraryId")
        }
    }

    override fun onDownloadComplete() {
        super.onDownloadComplete()
        if (!::library.isInitialized) {
            return
        }
        val binding = _binding ?: return
        viewLifecycleOwner.lifecycleScope.launch {
            if (!isAdded) {
                return@launch
            }
            val id = libraryId ?: return@launch
            try {
                val updated = viewModel.setUserLibrary(id, true)
                if (updated != null) {
                    val changed = library.userId?.size != updated.userId?.size
                    library = updated
                    if (changed) {
                        Utilities.toast(activity, getString(R.string.added_to_my_library))
                        binding.btnRemove.setImageResource(R.drawable.baseline_close_24)
                        binding.btnRemove.contentDescription = getString(R.string.remove)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "onDownloadComplete failed", e)
            }
            updateDownloadButtonState()
        }
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        super.onCreateView(inflater, container, savedInstanceState)
        _binding = FragmentLibraryDetailBinding.inflate(inflater, container, false)
        setLoadingState(true)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        viewLifecycleOwner.lifecycleScope.launch {
            userModel = viewModel.getUserModel()
            val id = libraryId
            if (id.isNullOrBlank()) {
                handleLibraryNotFound()
                return@launch
            }

            val fetchedLibrary = viewModel.resolveLibraryItem(id)

            if (fetchedLibrary == null) {
                handleLibraryNotFound()
                return@launch
            }

            library = fetchedLibrary
            setLoadingState(false)
            initRatingView("resource", library.resourceId, library.title, this@ResourceDetailFragment)
            setLibraryData()
        }
    }

    private fun setLoadingState(isLoading: Boolean) {
        binding.btnDownload.isEnabled = !isLoading
        binding.btnRemove.isEnabled = !isLoading
        val alpha = if (isLoading) 0.5f else 1f
        binding.btnDownload.alpha = alpha
        binding.btnRemove.alpha = alpha
    }

    private fun handleLibraryNotFound() {
        Toast.makeText(requireContext(), "Resource not found", Toast.LENGTH_LONG).show()
        FragmentNavigator.popBackStack(parentFragmentManager)
    }

    private fun setLibraryData() {
        with(binding) {
            tvTitle.text = library.title
            timesRated.text = requireContext().getString(R.string.num_total, library.timesRated)
            setTextViewVisibility(tvAuthor, llAuthor, library.author)
            setTextViewVisibility(tvPublished, llPublisher, library.publisher)
            setTextViewVisibility(tvMedia, llMedia, library.mediaType)
            setTextViewVisibility(tvSubject, llSubject, library.subjectsAsString)
            setTextViewVisibility(tvLanguage, llLanguage, library.language)
            setTextViewVisibility(tvLicense, llLicense, library.linkToLicense)
            setTextViewVisibility(tvResource, llResource, listToString(library.resourceFor))
            setTextViewVisibility(tvType, llType, library.resourceType)
        }
        viewLifecycleOwner.lifecycleScope.launch {
            if (!isAdded) {
                return@launch
            }
            try {
                onRatingChanged()
            } catch (e: CancellationException) {
                throw e
            } catch (ex: Exception) {
                Log.w(TAG, "setLibraryData failed", ex)
            }
            setupDownloadButton()
            setClickListeners()
        }
    }

    private fun setupDownloadButton() {
        val isHtmlResource = library.mediaType == "HTML"
        val isDownloaded = library.isResourceOffline()
        val shouldShowButton = isHtmlResource || !TextUtils.isEmpty(library.resourceLocalAddress)

        binding.btnDownload.visibility = if (shouldShowButton) View.VISIBLE else View.GONE
        binding.btnShare.visibility = if (isDownloaded) View.VISIBLE else View.GONE
        updateDownloadButtonState()
    }

    private fun updateDownloadButtonState() {
        val isDownloaded = library.isResourceOffline()
        val mediaType = library.mediaType?.lowercase().orEmpty()
        val fileExtension = getFileExtension(library.resourceLocalAddress).lowercase()
        val isVideo = mediaType.startsWith("video") || fileExtension == "mp4"
        val isAudio = mediaType.startsWith("audio") || fileExtension == "mp3" || fileExtension == "aac" || fileExtension == "wav"

        when {
            isVideo -> {
                if (isDownloaded || NetworkUtils.isNetworkConnected) {
                    binding.btnDownload.setImageResource(R.drawable.ic_play)
                    binding.btnDownload.contentDescription = getString(R.string.view)
                } else {
                    binding.btnDownload.setImageResource(R.drawable.ic_download)
                    binding.btnDownload.contentDescription = getString(R.string.download)
                }
            }
            isAudio -> {
                if (isDownloaded) {
                    binding.btnDownload.setImageResource(R.drawable.ic_play)
                    binding.btnDownload.contentDescription = getString(R.string.view)
                } else {
                    binding.btnDownload.setImageResource(R.drawable.ic_download)
                    binding.btnDownload.contentDescription = getString(R.string.download)
                }
            }
            else -> {
                if (isDownloaded) {
                    binding.btnDownload.setImageResource(R.drawable.ic_eye)
                    binding.btnDownload.contentDescription = getString(R.string.view)
                } else {
                    binding.btnDownload.setImageResource(R.drawable.ic_download)
                    binding.btnDownload.contentDescription = getString(R.string.download)
                }
            }
        }
    }

    private fun setTextViewVisibility(textView: TextView, layout: View, text: String?) {
        if (!text.isNullOrEmpty()) {
            textView.text = text
            layout.visibility = View.VISIBLE
        } else {
            layout.visibility = View.GONE
        }
    }

    private fun setClickListeners() {
        binding.btnShare.setOnClickListener {
            val intent = android.content.Intent(requireContext(), P2pTransferActivity::class.java).apply {
                putExtra("resourceId", library.id)
            }
            startActivity(intent)
        }
        binding.btnDownload.setOnClickListener {
            val isHtmlResource = library.mediaType == "HTML"
            if (!isHtmlResource && TextUtils.isEmpty(library.resourceLocalAddress)) {
                Toast.makeText(activity, getString(R.string.link_not_available), Toast.LENGTH_LONG).show()
                return@setOnClickListener
            }
            openResource(library)
        }
        val userId = userModel?.id
        val isAdd = userId?.let { library.userId?.contains(it) } != true
        if (userModel?.isGuest() != true) {
            binding.btnRemove.setImageResource(
                if (isAdd) {
                    R.drawable.ic_add_library
                } else {
                    R.drawable.baseline_close_24
                }
            )
            binding.btnRemove.contentDescription =
                if (isAdd) {
                    getString(R.string.add_to_mylib)
                } else {
                    getString(R.string.remove)
                }
        } else {
            binding.btnRemove.visibility = View.GONE
        }
        binding.btnRemove.setOnClickListener {
            val addOnTap = userId?.let { library.userId?.contains(it) } != true
            viewLifecycleOwner.lifecycleScope.launch {
                val id = libraryId ?: return@launch
                if (!isAdded) {
                    return@launch
                }
                val failureRes = if (addOnTap) R.string.failed_to_add_please_retry else R.string.failed_to_remove_resource
                binding.btnRemove.isEnabled = false
                try {
                    val updated = viewModel.setUserLibrary(id, addOnTap)
                    if (updated != null) {
                        library = updated
                        val formatRes = if (addOnTap) R.string.format_added_to_mylibrary else R.string.format_removed_from_mylibrary
                        Utilities.toast(activity, getString(formatRes, getString(R.string.resources)))
                        setLibraryData()
                    } else {
                        Utilities.toast(activity, getString(failureRes))
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "setClickListeners failed", e)
                    Utilities.toast(activity, getString(failureRes))
                } finally {
                    _binding?.btnRemove?.isEnabled = true
                }
            }
        }
        binding.btnBack.setOnClickListener {
            val activity = requireActivity()
            if (activity is AddResourceActivity) {
                activity.finish()
            } else {
                FragmentNavigator.popBackStack(parentFragmentManager)
            }
        }
    }

    override fun onResume() {
        super.onResume()
        if (::library.isInitialized) {
            onRatingChanged()
            refreshDownloadState()
        }
    }

    private fun refreshDownloadState() {
        val id = libraryId ?: return
        viewLifecycleOwner.lifecycleScope.launch {
            val fresh = try {
                viewModel.resolveLibraryItem(id)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "refreshDownloadState failed", e)
                null
            } ?: return@launch
            library = fresh
            if (_binding != null) updateDownloadButtonState()
        }
    }

    override fun onRatingChanged() {
        lastKnownRating?.let { setRatings(it) }
        if (view == null) return
        viewLifecycleOwner.lifecycleScope.launch {
            if (!isAdded) return@launch
            val resourceId = library.resourceId ?: return@launch
            try {
                val rating = viewModel.getRatingSummary("resource", resourceId, userModel?.id)
                lastKnownRating = rating
                setRatings(rating)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "onRatingChanged failed", e)
            }
        }
    }

    override fun onDestroyView() {
        _binding = null
        super.onDestroyView()
    }

    companion object {
        private const val TAG = "ResourceDetailFragment"
    }
}
