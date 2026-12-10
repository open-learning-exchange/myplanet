package org.ole.planet.myplanet.ui.ratings

import android.content.DialogInterface
import android.os.Bundle
import android.view.View
import android.widget.RatingBar
import android.widget.RatingBar.OnRatingBarChangeListener
import androidx.core.view.isVisible
import androidx.fragment.app.viewModels
import dagger.hilt.android.AndroidEntryPoint
import org.ole.planet.myplanet.R
import org.ole.planet.myplanet.base.BaseBindingDialogFragment
import org.ole.planet.myplanet.callback.OnRatingChangeListener
import org.ole.planet.myplanet.databinding.FragmentRatingBinding
import org.ole.planet.myplanet.utils.Utilities
import org.ole.planet.myplanet.utils.collectWhenStarted

@AndroidEntryPoint
class RatingsFragment : BaseBindingDialogFragment<FragmentRatingBinding>(FragmentRatingBinding::inflate) {
    private val viewModel: RatingsViewModel by viewModels()
    var id: String? = ""
    var type: String? = ""
    var title: String? = ""
    private var ratingListener: OnRatingChangeListener? = null
    private var isUserReady = false
    
    private var hasPrefilledRating = false
    private var currentSubmitState: RatingsViewModel.SubmitState = RatingsViewModel.SubmitState.Idle
    fun setListener(listener: OnRatingChangeListener?) {
        this.ratingListener = listener
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(KEY_PREFILLED, hasPrefilledRating)
    }

    override fun onDismiss(dialog: DialogInterface) {
        super.onDismiss(dialog)
        if (!isStateSaved) {
            if (isAdded) {
                parentFragmentManager.setFragmentResult(REQUEST_KEY_DISMISSED, Bundle.EMPTY)
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        hasPrefilledRating = savedInstanceState?.getBoolean(KEY_PREFILLED) ?: false
        setStyle(STYLE_NO_TITLE, R.style.AppTheme_Dialog_NoActionBar_MinWidth)
        if (arguments != null) {
            id = requireArguments().getString("id")
            type = requireArguments().getString("type")
            title = requireArguments().getString("title")
        }
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        setupUI()
        observeViewModel()
        loadRatingData()
    }
    
    private fun setupUI() {
        binding.ratingBar.onRatingBarChangeListener =
            OnRatingBarChangeListener { _: RatingBar?, _: Float, fromUser: Boolean ->
                if (fromUser) {
                    binding.ratingError.visibility = View.GONE
                }
            }
        binding.btnCancel.setOnClickListener { dismiss() }
        binding.userStatusText.text = getString(R.string.loading_user_profile)
        binding.userStatusContainer.isVisible = true
        updateSubmitButtonState()
        binding.btnSubmit.setOnClickListener {
            if (binding.ratingBar.rating.toDouble() == 0.0) {
                binding.ratingError.visibility = View.VISIBLE
                binding.ratingError.text = getString(R.string.kindly_give_a_rating)
            } else {
                submitRating()
            }
        }
    }
    
    private fun observeViewModel() {
        collectWhenStarted(viewModel.ratingState) { state ->
            when (state) {
                is RatingsViewModel.RatingUiState.Loading -> {}
                is RatingsViewModel.RatingUiState.Success -> {
                    if (!hasPrefilledRating) {
                        state.existingRating?.let { rating ->
                            binding.ratingBar.rating = rating.rate.toFloat()
                            binding.etComment.setText(rating.comment)
                        }
                        hasPrefilledRating = true
                    }
                }
                is RatingsViewModel.RatingUiState.Error -> {
                    Utilities.toast(activity, state.message)
                }
            }
        }

        collectWhenStarted(viewModel.userState) { user ->
            isUserReady = user != null
            binding.userStatusContainer.isVisible = !isUserReady
            updateSubmitButtonState()
        }

        collectWhenStarted(viewModel.submitState) { state ->
            currentSubmitState = state
            when (state) {
                is RatingsViewModel.SubmitState.Success -> {
                    Utilities.toast(activity, getString(R.string.rating_submitted_thanks))
                    notifyRatingChanged()
                    dismiss()
                }
                is RatingsViewModel.SubmitState.Error -> {
                    Utilities.toast(activity, state.message)
                }
                RatingsViewModel.SubmitState.Submitting,
                RatingsViewModel.SubmitState.Idle -> Unit
            }
            updateSubmitButtonState()
        }
    }
    
    internal fun notifyRatingChanged() {
        val listener = ratingListener ?: parentFragment as? OnRatingChangeListener ?: return
        val t = type
        val i = id
        if (t != null && i != null) {
            listener.onRatingChanged(t, i)
        } else {
            listener.onRatingChanged()
        }
    }

    private fun loadRatingData() {
        val t = type ?: return
        val i = id ?: return
        viewModel.loadRatingData(t, i)
    }

    private fun submitRating() {
        val comment = binding.etComment.text.toString()
        val rating = binding.ratingBar.rating

        val t = type ?: return
        val i = id ?: return
        val ttl = title ?: return
        viewModel.submitRating(
            type = t,
            itemId = i,
            title = ttl,
            rating = rating,
            comment = comment
        )
    }

    private fun updateSubmitButtonState() {
        val isSubmitting = currentSubmitState is RatingsViewModel.SubmitState.Submitting
        binding.btnSubmit.isEnabled = isUserReady && !isSubmitting
        binding.submitProgress.isVisible = isSubmitting
    }

    companion object {
        private const val KEY_PREFILLED = "rating_prefilled"
        const val TAG = "RatingsFragment"
        const val REQUEST_KEY_DISMISSED = "RatingsFragment.dismissed"

        fun newInstance(type: String?, id: String?, title: String?): RatingsFragment {
            val fragment = RatingsFragment()
            val b = Bundle()
            b.putString("id", id)
            b.putString("title", title)
            b.putString("type", type)
            fragment.arguments = b
            return fragment
        }
    }
}
