package org.ole.planet.myplanet.ui.submissions

import android.os.Bundle
import android.view.View
import androidx.fragment.app.viewModels
import androidx.recyclerview.widget.LinearLayoutManager
import dagger.hilt.android.AndroidEntryPoint
import org.ole.planet.myplanet.base.BaseBindingFragment
import org.ole.planet.myplanet.databinding.FragmentSubmissionDetailBinding
import org.ole.planet.myplanet.utils.StringUtils
import org.ole.planet.myplanet.utils.collectWhenStarted

@AndroidEntryPoint
class SubmissionDetailFragment : BaseBindingFragment<FragmentSubmissionDetailBinding>(FragmentSubmissionDetailBinding::inflate) {
    private val viewModel: SubmissionDetailViewModel by viewModels()
    private lateinit var adapter: QuestionAnswerAdapter

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        setupRecyclerView()
        observeViewModel()
    }

    private fun setupRecyclerView() {
        adapter = QuestionAnswerAdapter()

        val layoutManager = object : LinearLayoutManager(context) {
            override fun canScrollVertically(): Boolean {
                return false
            }
        }

        binding.rvQuestionsAnswers.layoutManager = layoutManager
        binding.rvQuestionsAnswers.adapter = adapter
        binding.rvQuestionsAnswers.setHasFixedSize(false)
        binding.rvQuestionsAnswers.isNestedScrollingEnabled = false
    }

    private fun observeViewModel() {
        collectWhenStarted(viewModel.uiState) { uiState ->
            adapter.submitList(uiState.questionAnswers)
            binding.tvSubmissionTitle.text = uiState.title
            binding.tvSubmissionStatus.text = StringUtils.capitalizeFirst(uiState.status)
            binding.tvSubmissionDate.text = uiState.date
            binding.tvSubmittedBy.text = uiState.submittedBy
        }
    }
}
