package org.ole.planet.myplanet.ui.exam

import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.os.Bundle
import android.text.Editable
import android.text.TextUtils
import android.text.TextWatcher
import android.util.Log
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.CompoundButton
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.Toast
import androidx.annotation.StringRes
import androidx.core.content.ContextCompat
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import com.google.android.material.snackbar.Snackbar
import com.google.gson.JsonObject
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import kotlin.coroutines.resume
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import org.ole.planet.myplanet.R
import org.ole.planet.myplanet.base.BaseExamFragment
import org.ole.planet.myplanet.databinding.FragmentExamTakingBinding
import org.ole.planet.myplanet.di.ApplicationScope
import org.ole.planet.myplanet.model.CreateExamSubmissionRequest
import org.ole.planet.myplanet.model.ExamAnswerData
import org.ole.planet.myplanet.model.ExamQuestion
import org.ole.planet.myplanet.model.Submission
import org.ole.planet.myplanet.repository.CoursesRepository
import org.ole.planet.myplanet.repository.SubmissionsRepository
import org.ole.planet.myplanet.repository.SurveysRepository
import org.ole.planet.myplanet.services.UserSessionManager
import org.ole.planet.myplanet.utils.CameraUtils.ImageCaptureCallback
import org.ole.planet.myplanet.utils.CameraUtils.capturePhoto
import org.ole.planet.myplanet.utils.DialogUtils.confirmDialog
import org.ole.planet.myplanet.utils.DispatcherProvider
import org.ole.planet.myplanet.utils.ExamAnswerUtils
import org.ole.planet.myplanet.utils.GsonUtils
import org.ole.planet.myplanet.utils.GsonUtils.getString
import org.ole.planet.myplanet.utils.GsonUtils.getStringAsJsonArray
import org.ole.planet.myplanet.utils.KeyboardUtils.hideSoftKeyboard
import org.ole.planet.myplanet.utils.MarkdownUtils.setMarkdownText
import org.ole.planet.myplanet.utils.Utilities.toast

@AndroidEntryPoint
class ExamTakingFragment : BaseExamFragment(), View.OnClickListener, CompoundButton.OnCheckedChangeListener, ImageCaptureCallback {
    private var _binding: FragmentExamTakingBinding? = null
    private val binding get() = _binding!!
    private var isCertified = false
    private var isExplicitSubmission = false
    private var isSavingAnswer = false
    private var awaitingResumeChoice = false
    private var ownedDraftId: String? = null
    private var examTakingTextWatcher: TextWatcher? = null
    private val answerCache = mutableMapOf<String, AnswerData>()
    @Inject
    lateinit var submissionsRepository: SubmissionsRepository
    @Inject
    lateinit var userSessionManager: UserSessionManager
    @Inject
    lateinit var coursesRepository: CoursesRepository
    @Inject
    lateinit var surveysRepository: SurveysRepository
    @Inject
    lateinit var dispatcherProvider: DispatcherProvider
    @Inject
    @ApplicationScope
    lateinit var appScope: CoroutineScope

    data class AnswerData(
        var singleAnswer: String = "",
        var multipleAnswers: HashMap<String, String> = HashMap(),
        var otherText: String = ""
    )

    override fun onCreateView(inflater: LayoutInflater, parent: ViewGroup?, savedInstanceState: Bundle?): View {
        _binding = FragmentExamTakingBinding.inflate(inflater, parent, false)
        listAns = HashMap()
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        savedInstanceState?.let { currentIndex = it.getInt(KEY_CURRENT_INDEX, currentIndex) }
        if (savedInstanceState?.getBoolean(KEY_FINISHED) == true) {
            restoreFinishedState()
            return
        }
        val restoredSubmissionId = savedInstanceState?.getString(KEY_SUBMISSION_ID)
        ownedDraftId = savedInstanceState?.getString(KEY_OWNED_DRAFT_ID)
        val resumeSubmissionId = restoredSubmissionId ?: sub?.id
        initializeExamData(resumeSubmissionId, restoredSubmissionId)
        setupListeners()
    }

    fun isAttemptInProgress(): Boolean = _binding != null && sub != null && !isFinished
    
    fun discardAbandonedAttempt() {
        if (type == "exam") return
        val draftId = ownedDraftId?.takeIf { it == sub?.id } ?: return
        appScope.launch(dispatcherProvider.io) {
            try {
                submissionsRepository.discardAbandonedSurveyRedo(draftId)
            } catch (e: Exception) {
                Log.e(TAG, "discardAbandonedSurveyRedo failed", e)
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(KEY_SUBMISSION_ID, submissionIdToSave(sub?.id, awaitingResumeChoice))
        outState.putString(KEY_OWNED_DRAFT_ID, ownedDraftId)
        outState.putInt(KEY_CURRENT_INDEX, currentIndex)
        outState.putBoolean(KEY_FINISHED, isFinished)
    }

    private fun restoreFinishedState() {
        isFinished = true
        binding.container.visibility = View.GONE
        binding.btnSubmit.visibility = View.GONE
        
        val isTeamSurvey = isTeam && type?.startsWith("survey") == true
        if (!isTeamSurvey) {
            showFinishDialog()
        }
    }

    private fun computeParentId(): String? {
        return if (!TextUtils.isEmpty(exam?.courseId)) {
            "$id@${exam?.courseId}"
        } else {
            id
        }
    }

    private fun initializeExamData(resumeSubmissionId: String?, restoredSubmissionId: String?) {
        viewLifecycleOwner.lifecycleScope.launch {
            user = userSessionManager.getUserModel()
            initExam()
            questions = surveysRepository.getExamQuestions(exam?.id ?: "")
            binding.tvQuestionCount.text = getString(R.string.Q1, questions?.size)
            val parentId = computeParentId()
            if (type != "exam" && sub == null) {
                val submissions = submissionsRepository.getSubmissionsByParentId(
                    parentId, user?.id, "pending"
                )
                sub = submissions.firstOrNull()
            }
            val courseId = exam?.courseId
            isCertified = if (!courseId.isNullOrEmpty()) {
                coursesRepository.isCourseCertified(courseId)
            } else {
                false
            }

            if (!questions.isNullOrEmpty()) {
                if (type == "exam") {
                    val currentExam = exam
                    val resumed = resumeSubmissionId?.let { submissionsRepository.getSubmissionById(it) }
                        ?.takeIf { it.status == "pending" }
                    if (resumed != null) {
                        sub = resumed
                        answerCache.clear()
                        populateCacheFromSavedAnswers(resumed)
                        currentIndex = currentIndex.coerceIn(0, (questions?.size ?: 1) - 1)
                        startExam(questions?.get(currentIndex))
                        updateNavButtons()
                    } else if (currentExam != null) {
                        viewLifecycleOwner.lifecycleScope.launch(dispatcherProvider.io) {
                            try {
                                val request = CreateExamSubmissionRequest(
                                    user?.id, user?.dob, user?.gender, currentExam, type, if (isTeam) teamId else null
                                )
                                val newSub = submissionsRepository.startExamSession(currentExam.id, parentId, user?.id, request, recreate = true)

                                withContext(dispatcherProvider.main) {
                                    answerCache.clear()
                                    clearAnswer()
                                    ans = ""
                                    listAns?.clear()
                                    sub = newSub
                                    startExam(questions?.get(currentIndex))
                                    updateNavButtons()
                                }
                            } catch (e: Exception) {
                                Log.e(TAG, "startExamSession (recreate) failed", e)
                                withContext(dispatcherProvider.main) {
                                    toast(requireContext(), getString(R.string.failed_to_start_exam_session))
                                }
                            }
                        }
                    }
                } else {
                    val currentExam = exam
                    if (currentExam != null) {
                        try {
                            val restored = restoredSubmissionId
                                ?.let { submissionsRepository.getSubmissionById(it) }
                                ?.takeIf { it.status == "pending" }
                            when (surveyStart(restored, sub, isTeam)) {
                                SurveyStart.CONTINUE_RESTORED -> {
                                    sub = restored
                                    answerCache.clear()
                                    populateCacheFromSavedAnswers(restored)
                                    currentIndex = currentIndex.coerceIn(0, (questions?.size ?: 1) - 1)
                                }
                                SurveyStart.START_SESSION -> {
                                    val request = CreateExamSubmissionRequest(
                                        user?.id, user?.dob, user?.gender, currentExam, type, if (isTeam) teamId else null
                                    )
                                    sub = submissionsRepository.startExamSession(currentExam.id, parentId, user?.id, request, recreate = isTeam, deleteStale = false)
                                    ownedDraftId = sub?.id
                                }
                                SurveyStart.ASK_RESUME -> {
                                    awaitingResumeChoice = true
                                    val resume = try {
                                        askResumeOrRestart()
                                    } finally {
                                        awaitingResumeChoice = false
                                    }
                                    if (resume) {
                                        populateCacheFromSavedAnswers(sub)
                                        currentIndex = findFirstUnansweredIndex()
                                    } else {
                                        answerCache.clear()
                                        currentIndex = 0
                                        val request = CreateExamSubmissionRequest(
                                            user?.id, user?.dob, user?.gender, currentExam, type, null
                                        )
                                        sub = submissionsRepository.startExamSession(
                                            currentExam.id, parentId, user?.id, request, recreate = true
                                        )
                                        ownedDraftId = sub?.id
                                    }
                                }
                            }
                            startExam(questions?.get(currentIndex))
                            updateNavButtons()
                        } catch (e: Exception) {
                            Log.e(TAG, "startExamSession failed", e)
                            toast(requireContext(), getString(R.string.failed_to_start_exam_session))
                        }
                    }
                }
            } else {
                binding.container.visibility = View.GONE
                binding.btnSubmit.visibility = View.GONE
                binding.tvQuestionCount.setText(R.string.no_questions)
                Snackbar.make(binding.tvQuestionCount, R.string.no_questions_available, Snackbar.LENGTH_LONG).show()
            }
        }
    }

    private fun setupListeners() {
        binding.btnBack.setOnClickListener {
            if (isSavingAnswer) return@setOnClickListener
            isSavingAnswer = true
            saveCurrentAnswer()
            viewLifecycleOwner.lifecycleScope.launch {
                try {
                    updateAnsDb()
                    goToPreviousQuestion()
                } finally {
                    isSavingAnswer = false
                }
            }
        }
        binding.btnNext.setOnClickListener {
            if (isSavingAnswer) return@setOnClickListener
            isSavingAnswer = true
            saveCurrentAnswer()
            viewLifecycleOwner.lifecycleScope.launch {
                try {
                    val cont = updateAnsDb()
                    if (this@ExamTakingFragment.type == "exam" && !cont) {
                        Snackbar.make(binding.root, getString(R.string.incorrect_ans), Snackbar.LENGTH_LONG).show()
                        return@launch
                    }
                    goToNextQuestion()
                } finally {
                    isSavingAnswer = false
                }
            }
        }


        examTakingTextWatcher = object : TextWatcher {
            @Suppress("EmptyMethod")
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            @Suppress("EmptyMethod")
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                val questionsSize = questions?.size ?: 0
                if (currentIndex !in 0..<questionsSize) return

                val currentQuestion = questions?.get(currentIndex)
                currentQuestion?.id?.let { questionId ->
                    val answerData = answerCache.getOrPut(questionId) { AnswerData() }
                    when (currentQuestion.type) {
                        "input", "textarea" -> {
                            answerData.singleAnswer = s.toString()
                        }
                        else -> {
                            answerData.otherText = s.toString()
                        }
                    }
                }
                updateNavButtons()
            }
        }
        examTakingTextWatcher?.let { binding.etAnswer.addTextChangedListener(it) }
    }

    private fun saveCurrentAnswer() {
        val questionsSize = questions?.size ?: 0
        if (currentIndex !in 0..<questionsSize) return

        val currentQuestion = questions?.get(currentIndex) ?: return
        val questionId = currentQuestion.id
        val answerData = answerCache.getOrPut(questionId) { AnswerData() }


        when (currentQuestion.type) {
            "select", "ratingScale" -> {
                answerData.singleAnswer = ans
                if (binding.etAnswer.isVisible) {
                    answerData.otherText = binding.etAnswer.text.toString()
                }
            }
            "selectMultiple" -> {
                answerData.multipleAnswers.clear()
                listAns?.let { answerData.multipleAnswers.putAll(it) }
                if (binding.etAnswer.isVisible) {
                    answerData.otherText = binding.etAnswer.text.toString()
                }
            }
            "input", "textarea" -> {
                answerData.singleAnswer = binding.etAnswer.text.toString()
            }
        }
    }

    private fun goToPreviousQuestion() {
        if (currentIndex > 0) {
            currentIndex--
            startExam(questions?.get(currentIndex))
            updateNavButtons()
        }
    }

    private fun goToNextQuestion() {
        if (currentIndex < (questions?.size ?: 0) - 1) {
            currentIndex++
            startExam(questions?.get(currentIndex))
            updateNavButtons()
        }
    }

    private fun updateNavButtons() {
        binding.btnBack.visibility = if (currentIndex == 0) View.GONE else View.VISIBLE
        val isLastQuestion = currentIndex == (questions?.size ?: 0) - 1
        val isCurrentQuestionAnswered = isQuestionAnswered() || isSkippableOtherFollowUp(currentIndex)
        binding.btnNext.visibility = if (isLastQuestion || !isCurrentQuestionAnswered) View.GONE else View.VISIBLE
        setButtonText()
    }

    private fun isSkippableOtherFollowUp(index: Int): Boolean {
        if (type?.startsWith("survey") != true) return false
        val questionsList = questions ?: return false
        val question = questionsList.getOrNull(index) ?: return false
        val previous = questionsList.getOrNull(index - 1) ?: return false
        if (!ExamAnswerUtils.isOtherFollowUp(question, previous)) return false
        val previousAnswer = answerCache[previous.id]
        return !ExamAnswerUtils.isOtherChoiceSelected(
            previous,
            previousAnswer?.singleAnswer.orEmpty(),
            previousAnswer?.multipleAnswers.orEmpty()
        )
    }

    private fun isQuestionAnswered(): Boolean {
        val questionsSize = questions?.size ?: 0
        if (currentIndex !in 0..<questionsSize) return false

        val currentQuestion = questions?.get(currentIndex)
        val questionId = currentQuestion?.id ?: return false
        val answerData = answerCache[questionId]

        val singleOtherOptionSelected = ans.equals("other", ignoreCase = true) ||
                answerData?.singleAnswer.equals("other", ignoreCase = true)
        val multipleOtherOptionSelected = listAns?.containsKey("Other") == true ||
                answerData?.multipleAnswers?.containsKey("Other") == true
        val otherOptionSelected = singleOtherOptionSelected || multipleOtherOptionSelected
        val otherText = answerData?.otherText ?: binding.etAnswer.text.toString()

        if (currentQuestion.hasOtherOption && otherOptionSelected && otherText.isEmpty()) {
            return false
        }

        return when (currentQuestion.type) {
            "select" -> {
                ans.isNotEmpty() || answerData?.singleAnswer?.isNotEmpty() == true
            }
            "selectMultiple" -> {
                listAns?.isNotEmpty() == true || answerData?.multipleAnswers?.isNotEmpty() == true
            }
            "input", "textarea" -> {
                binding.etAnswer.text.toString().isNotEmpty() || answerData?.singleAnswer?.isNotEmpty() == true
            }
            "ratingScale" -> {
                ans.isNotEmpty() || answerData?.singleAnswer?.isNotEmpty() == true
            }
            else -> false
        }
    }

    override fun startExam(question: ExamQuestion?) {
        binding.tvQuestionCount.text = getString(R.string.Q, currentIndex + 1, questions?.size)
        binding.progressBar.max = questions?.size ?: 1
        binding.progressBar.progress = currentIndex + 1
        setButtonText()
        binding.groupChoices.removeAllViews()
        binding.llCheckbox.removeAllViews()
        binding.etAnswer.visibility = View.GONE
        binding.groupChoices.visibility = View.GONE
        binding.llCheckbox.visibility = View.GONE
        binding.llRatingScale.visibility = View.GONE

        loadSavedAnswer(question)

        when {
            question?.type.equals("select", ignoreCase = true) -> {
                binding.groupChoices.visibility = View.VISIBLE
                selectQuestion(question, ans)
            }
            question?.type.equals("input", ignoreCase = true) || question?.type.equals("textarea", ignoreCase = true) -> {
                question?.type?.let {
                    setMarkdownViewAndShowInput(binding.etAnswer, it, ans)
                    val questionId = question.id
                    val answerData = answerCache[questionId]
                    if (answerData != null && answerData.singleAnswer.isNotEmpty()) {
                        binding.etAnswer.setText(answerData.singleAnswer)
                    }
                }
            }
            question?.type.equals("selectMultiple", ignoreCase = true) -> {
                binding.llCheckbox.visibility = View.VISIBLE
                showCheckBoxes(question, ans)
            }
            question?.type.equals("ratingScale", ignoreCase = true) -> {
                binding.llRatingScale.visibility = View.VISIBLE
                setupRatingScale(question, ans)
            }
        }
        binding.tvHeader.text = question?.header
        binding.tvHeader.isVisible = !question?.header.isNullOrBlank()
        question?.body?.let { setMarkdownText(binding.tvBody, it) }
        binding.btnSubmit.setOnClickListener(this)

        updateNavButtons()
    }

    private fun loadSavedAnswer(question: ExamQuestion?) {
        val questionId = question?.id ?: return
        val answerData = answerCache[questionId]

        ans = ""
        listAns?.clear()
        selectedRatingButton?.isSelected = false
        selectedRatingButton = null

        if (answerData != null) {
            when (question.type) {
                "select", "ratingScale" -> {
                    ans = answerData.singleAnswer
                    if (answerData.otherText.isNotEmpty()) {
                        binding.etAnswer.setText(answerData.otherText)
                        if (ans.equals("other", ignoreCase = true)) {
                            binding.etAnswer.visibility = View.VISIBLE
                        }
                    }
                }
                "selectMultiple" -> {
                    listAns?.putAll(answerData.multipleAnswers)
                    if (answerData.otherText.isNotEmpty()) {
                        binding.etAnswer.setText(answerData.otherText)
                        if (listAns?.containsKey("Other") == true) {
                            binding.etAnswer.visibility = View.VISIBLE
                        }
                    }
                }
                "input", "textarea" -> {
                    ans = answerData.singleAnswer
                    binding.etAnswer.setText(ans)
                }
            }
        } else {
            binding.etAnswer.setText("")
        }
    }

    private var selectedRatingButton: Button? = null
    private var dynamicRatingButtons: List<Button> = emptyList()

    private fun setupRatingScale(question: ExamQuestion?, oldAnswer: String) {
        val scaleMax = (question?.scaleMax ?: 0).let { if (it <= 0) 9 else it }
        binding.llRatingScale.removeAllViews()
        dynamicRatingButtons = emptyList()

        val buttonSizePx = (60 * resources.displayMetrics.density).toInt()
        val marginPx = (8 * resources.displayMetrics.density).toInt()
        val buttonsPerRow = 3
        val buttons = mutableListOf<Button>()
        var currentRow: LinearLayout? = null

        val useGradient = scaleMax == 9

        for (i in 1..scaleMax) {
            val positionInRow = (i - 1) % buttonsPerRow
            if (positionInRow == 0) {
                currentRow = LinearLayout(requireContext()).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).also { it.bottomMargin = marginPx }
                }
                binding.llRatingScale.addView(currentRow)
            }
            val isLastInRow = positionInRow == buttonsPerRow - 1 || i == scaleMax
            val ratio = if (scaleMax > 1) (i - 1).toFloat() / (scaleMax - 1) else 0f
            val button = createRatingButton(i, ratio, buttonSizePx, if (isLastInRow) 0 else marginPx, useGradient)
            currentRow?.addView(button)
            buttons.add(button)
        }

        dynamicRatingButtons = buttons

        buttons.forEachIndexed { index, button ->
            button.setOnClickListener {
                selectedRatingButton?.isSelected = false
                button.isSelected = true
                selectedRatingButton = button
                ans = (index + 1).toString()
                updateNavButtons()
            }
        }

        if (oldAnswer.isNotEmpty()) {
            selectRatingValue(oldAnswer.toIntOrNull() ?: 1)
        }
    }

    private fun createRatingButton(number: Int, colorRatio: Float, sizePx: Int, marginEndPx: Int, useGradient: Boolean): Button {
        val selectedColor = ContextCompat.getColor(requireContext(), R.color.colorPrimary)
        val cornerPx = 8 * resources.displayMetrics.density
        val strokePx = (2 * resources.displayMetrics.density).toInt()

        val unselectedBg: Int
        val unselectedStroke: Int
        if (useGradient) {
            unselectedBg = interpolateColor(0xFFFFE9EA.toInt(), 0xFFE9FBE9.toInt(), colorRatio)
            unselectedStroke = unselectedBg
        } else {
            unselectedBg = ContextCompat.getColor(requireContext(), R.color.card_bg)
            unselectedStroke = ContextCompat.getColor(requireContext(), R.color.daynight_textColor)
        }

        fun makeShape(fillColor: Int, strokeColor: Int) = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = cornerPx
            setColor(fillColor)
            setStroke(strokePx, strokeColor)
        }

        val stateList = StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_selected), makeShape(selectedColor, selectedColor))
            addState(intArrayOf(android.R.attr.state_pressed), makeShape(selectedColor, selectedColor))
            addState(intArrayOf(), makeShape(unselectedBg, unselectedStroke))
        }

        return Button(requireContext()).apply {
            text = number.toString()
            textSize = 16f
            setTypeface(null, Typeface.BOLD)
            setTextColor(ContextCompat.getColorStateList(requireContext(), R.color.rating_button_text_color))
            background = stateList
            minHeight = 0
            minWidth = 0
            setPadding(0, 0, 0, 0)
            layoutParams = LinearLayout.LayoutParams(sizePx, sizePx).apply {
                marginEnd = marginEndPx
            }
        }
    }

    private fun interpolateColor(start: Int, end: Int, ratio: Float): Int {
        val r = (Color.red(start) + (Color.red(end) - Color.red(start)) * ratio).toInt()
        val g = (Color.green(start) + (Color.green(end) - Color.green(start)) * ratio).toInt()
        val b = (Color.blue(start) + (Color.blue(end) - Color.blue(start)) * ratio).toInt()
        return Color.rgb(r, g, b)
    }

    private fun selectRatingValue(value: Int) {
        selectedRatingButton?.isSelected = false
        val buttons = dynamicRatingButtons
        if (value in 1..buttons.size) {
            val button = buttons[value - 1]
            button.isSelected = true
            selectedRatingButton = button
        }
    }

    private fun clearAnswer() {
        ans = ""
        binding.etAnswer.setText("")
        listAns?.clear()
        selectedRatingButton?.isSelected = false
        selectedRatingButton = null
    }

    private fun setButtonText() {
        val isLastQuestion = currentIndex == (questions?.size?.minus(1) ?: 0)
        binding.btnSubmit.setText(submitButtonLabel(isLastQuestion, type))
    }

    private fun otherChoice(): JsonObject =
        GsonUtils.gson.fromJson("""{"text":"Other","id":"other"}""", JsonObject::class.java)

    private fun showCheckBoxes(question: ExamQuestion?, oldAnswer: String) {
        val choices = getStringAsJsonArray(question?.choices)

        for (i in 0 until choices.size()) {
            addCompoundButton(choices[i].asJsonObject, false, oldAnswer)
        }

        if (question?.hasOtherOption == true) {
            addCompoundButton(otherChoice(), false, oldAnswer)
        }
    }

    private fun selectQuestion(question: ExamQuestion?, oldAnswer: String) {
        val choices = getStringAsJsonArray(question?.choices)
        val isRadio = question?.type != "multiple"

        for (i in 0 until choices.size()) {
            if (choices[i].isJsonObject) {
                addCompoundButton(choices[i].asJsonObject, isRadio, oldAnswer)
            } else {
                addRadioButton(getString(choices, i), oldAnswer)
            }
        }

        if (question?.hasOtherOption == true) {
            if (!choices.isEmpty && choices[0].isJsonObject) {
                addCompoundButton(otherChoice(), isRadio, oldAnswer)
            } else {
                addRadioButton("Other", oldAnswer)
            }
        }
    }

    private fun addRadioButton(choice: String, oldAnswer: String) {
        val inflater = LayoutInflater.from(binding.root.context)
        val rdBtn = inflater.inflate(R.layout.item_radio_btn, binding.groupChoices, false) as RadioButton
        rdBtn.text = choice
        rdBtn.isChecked = choice == oldAnswer
        rdBtn.setOnCheckedChangeListener(this)
        binding.groupChoices.addView(rdBtn)

        if (choice.equals("Other", ignoreCase = true) && choice == oldAnswer) {
            binding.etAnswer.visibility = View.VISIBLE
            val questionId = questions?.getOrNull(currentIndex)?.id
            binding.etAnswer.setText(questionId?.let { answerCache[it]?.otherText }.orEmpty())
        }
    }

    private fun addCompoundButton(choice: JsonObject?, isRadio: Boolean, oldAnswer: String) {
        val rdBtn = if (isRadio) {
            LayoutInflater.from(activity)
                .inflate(
                    R.layout.item_radio_btn,
                    binding.groupChoices, false
                ) as RadioButton
        } else {
            LayoutInflater.from(activity)
                .inflate(R.layout.item_checkbox, null) as CompoundButton
        }
        val choiceText = getString("text", choice)
        val choiceId = getString("id", choice)

        rdBtn.text = choiceText
        rdBtn.tag = choiceId

        if (isRadio) {
            rdBtn.isChecked = choiceId == oldAnswer
        } else {
            rdBtn.isChecked = listAns?.get(choiceText) == choiceId
        }

        rdBtn.setOnCheckedChangeListener(this)
        if (isRadio) {
            rdBtn.id = View.generateViewId()
            binding.groupChoices.addView(rdBtn)
        } else {
            rdBtn.setTextColor(ContextCompat.getColor(requireContext(), R.color.daynight_textColor))
            rdBtn.buttonTintList = ContextCompat.getColorStateList(requireContext(), R.color.daynight_textColor)
            binding.llCheckbox.addView(rdBtn)
        }

        if (choiceText.equals("Other", ignoreCase = true) && rdBtn.isChecked) {
            binding.etAnswer.visibility = View.VISIBLE
        }
    }

    override fun onClick(view: View) {
        if (view.id == R.id.btn_submit) {
            if (isSavingAnswer) return
            if (questions != null && currentIndex in 0 until (questions?.size ?: 0)) {
                val isLastQuestion = currentIndex == (questions?.size?.minus(1) ?: 0)
                if (isLastQuestion) {
                    isExplicitSubmission = true
                }

                saveCurrentAnswer()
                if (!isQuestionAnswered() && !isSkippableOtherFollowUp(currentIndex)) {
                    toast(activity, getString(R.string.please_select_write_your_answer_to_continue), Toast.LENGTH_SHORT)
                    return
                }

                isSavingAnswer = true
                viewLifecycleOwner.lifecycleScope.launch {
                    try {
                        val cont = updateAnsDb()
                        if (this@ExamTakingFragment.type == "exam" && !cont) {
                            Snackbar.make(binding.root, getString(R.string.incorrect_ans), Snackbar.LENGTH_LONG).show()
                            return@launch
                        }

                        capturePhoto()
                        hideSoftKeyboard(requireActivity())
                        checkAnsAndContinue(cont)
                    } finally {
                        isSavingAnswer = false
                    }
                }
            }
        }
    }

    private fun capturePhoto() {
        try {
            if (isCertified && !isMySurvey) {
                capturePhoto(viewLifecycleOwner.lifecycleScope, this, dispatcherProvider)
            }
        } catch (e: Exception) {
            Log.e(TAG, "capturePhoto failed", e)
        }
    }


    private suspend fun updateAnsDb(): Boolean {
        val questionsSize = questions?.size ?: 0
        if (currentIndex !in 0..<questionsSize) return true

        val currentQuestion = questions?.get(currentIndex) ?: return true
        val otherText = if (binding.etAnswer.isVisible) {
            binding.etAnswer.text.toString()
        } else {
            null
        }

        val result = submissionsRepository.saveExamAnswer(
            ExamAnswerData(
                sub, currentQuestion, ans, listAns, otherText,
                binding.etAnswer.isVisible, type ?: "exam", currentIndex,
                questions?.size ?: 0, isExplicitSubmission,
                user?.id
            )
        )
        return result
    }

    override fun onCheckedChanged(compoundButton: CompoundButton, isChecked: Boolean) {
        if (isChecked) {
            handleChecked(compoundButton)
        } else {
            handleUnchecked(compoundButton)
        }

        val questionsSize = questions?.size ?: 0
        if (currentIndex !in 0..<questionsSize) return

        val currentQuestion = questions?.get(currentIndex)
        currentQuestion?.id?.let { questionId ->
            val answerData = answerCache.getOrPut(questionId) { AnswerData() }

            if (currentQuestion.type == "selectMultiple") {
                answerData.multipleAnswers.clear()
                listAns?.let { answerData.multipleAnswers.putAll(it) }
            } else if (currentQuestion.type == "select") {
                answerData.singleAnswer = ans
            }
        }

        updateNavButtons()
    }

    private fun handleChecked(compoundButton: CompoundButton) {
        val selectedText = "${compoundButton.text}"

        if (selectedText.equals("Other", ignoreCase = true)) {
            binding.etAnswer.visibility = View.VISIBLE
            binding.etAnswer.requestFocus()
        } else if (!isOtherOptionSelected()) {
            binding.etAnswer.visibility = View.GONE
            binding.etAnswer.text.clear()
        }

        val choiceId = compoundButton.tag as? String
        if (compoundButton is RadioButton) {
            ans = choiceId ?: selectedText
        } else {
            listAns?.put(selectedText, choiceId ?: selectedText)
        }
    }

    private fun handleUnchecked(compoundButton: CompoundButton) {
        if (compoundButton.tag != null && compoundButton !is RadioButton) {
            val selectedText = "${compoundButton.text}"

            if (selectedText.equals("Other", ignoreCase = true)) {
                binding.etAnswer.visibility = View.GONE
                binding.etAnswer.text.clear()
            }

            listAns?.remove("${compoundButton.text}")
        }
    }

    private fun isOtherOptionSelected(): Boolean {
        for (i in 0 until binding.llCheckbox.childCount) {
            val child = binding.llCheckbox.getChildAt(i)
            if (child is CompoundButton &&
                child.text.toString().equals("Other", ignoreCase = true) &&
                child.isChecked) {
                return true
            }
        }
        return false
    }

    private suspend fun askResumeOrRestart(): Boolean = suspendCancellableCoroutine { cont ->
        val dialog = requireContext().confirmDialog(
            title = getString(R.string.resume_survey),
            message = getString(R.string.resume_survey_message),
            cancelable = false,
            positiveText = getString(R.string.continuation),
            onPositive = { if (cont.isActive) cont.resume(true) },
            negativeText = getString(R.string.start_over),
            onNegative = { if (cont.isActive) cont.resume(false) }
        )
        cont.invokeOnCancellation { dialog.dismiss() }
    }

    private fun populateCacheFromSavedAnswers(sub: Submission?) {
        val answers = sub?.answers ?: return
        val questionMap = questions?.associateBy { it.id } ?: emptyMap()
        answers.forEach { answer ->
            val questionId = answer.questionId ?: return@forEach
            val question = questionMap[questionId] ?: return@forEach
            val answerData = AnswerData()
            when (question.type) {
                "select" -> {
                    val choices = answer.valueChoices
                    if (!choices.isNullOrEmpty()) {
                        try {
                            val choiceJson = GsonUtils.gson.fromJson(choices[0], JsonObject::class.java)
                            val choiceId = getString("id", choiceJson)
                            if (choiceId == "other") {
                                answerData.singleAnswer = "other"
                                answerData.otherText = answer.value ?: ""
                            } else {
                                answerData.singleAnswer = choiceId
                            }
                        } catch (_: Exception) {
                            answerData.singleAnswer = answer.value ?: ""
                        }
                    }
                }
                "selectMultiple" -> {
                    answer.valueChoices?.forEach { choiceStr ->
                        try {
                            val choiceJson = GsonUtils.gson.fromJson(choiceStr, JsonObject::class.java)
                            val choiceId = getString("id", choiceJson)
                            val choiceText = getString("text", choiceJson)
                            if (choiceId == "other") {
                                answerData.multipleAnswers["Other"] = "other"
                                answerData.otherText = choiceText
                            } else {
                                answerData.multipleAnswers[choiceText] = choiceId
                            }
                        } catch (e: Exception) {
                            Log.e("ExamTakingFragment", "Error parsing saved answer", e)
                        }
                    }
                }
                "ratingScale", "input", "textarea" -> {
                    answerData.singleAnswer = answer.value ?: ""
                }
            }
            answerCache[questionId] = answerData
        }
    }

    private fun findFirstUnansweredIndex(): Int {
        val questionsList = questions ?: return 0
        val idx = questionsList.indices.indexOfFirst { index ->
            val question = questionsList[index]
            val cached = answerCache[question.id]
            if (isSkippableOtherFollowUp(index)) return@indexOfFirst false
            when (question.type) {
                "selectMultiple" -> cached?.multipleAnswers?.isNotEmpty() != true
                else -> cached?.singleAnswer?.isNotEmpty() != true
            }
        }
        return if (idx < 0) (questionsList.size - 1).coerceAtLeast(0) else idx
    }

    override fun onDestroyView() {
        super.onDestroyView()
        saveCurrentAnswer()
        val hasAnswer = ans.isNotEmpty() || !listAns.isNullOrEmpty() || binding.etAnswer.text.isNotBlank()
        if (hasAnswer) {
            lifecycleScope.launch {
                withContext(NonCancellable) {
                    updateAnsDb()
                }
            }
        }
        examTakingTextWatcher?.let { binding.etAnswer.removeTextChangedListener(it) }
        examTakingTextWatcher = null
        selectedRatingButton = null
        dynamicRatingButtons = emptyList()
        _binding = null
    }

    override fun saveCourseProgress(courseId: String?, stepNum: Int, isGraded: Boolean, userId: String?) {
        viewLifecycleOwner.lifecycleScope.launch {
            coursesRepository.updateCourseProgress(courseId, stepNum, isGraded || type == "survey", userId)
        }
    }

    internal enum class SurveyStart { CONTINUE_RESTORED, START_SESSION, ASK_RESUME }

    internal companion object {
        @StringRes
        internal fun submitButtonLabel(isLastQuestion: Boolean, type: String?): Int = when {
            isLastQuestion -> R.string.finish
            type == "exam" -> R.string.submit
            else -> R.string.next
        }

        internal fun surveyStart(restored: Submission?, existing: Submission?, isTeam: Boolean): SurveyStart = when {
            restored != null -> SurveyStart.CONTINUE_RESTORED
            existing == null || isTeam -> SurveyStart.START_SESSION
            else -> SurveyStart.ASK_RESUME
        }
        
        internal fun submissionIdToSave(submissionId: String?, awaitingResumeChoice: Boolean): String? =
            if (awaitingResumeChoice) null else submissionId

        const val TAG = "ExamTakingFragment"
        const val KEY_SUBMISSION_ID = "exam_submission_id"
        const val KEY_CURRENT_INDEX = "exam_current_index"
        const val KEY_FINISHED = "exam_finished"
        const val KEY_OWNED_DRAFT_ID = "exam_owned_draft_id"
    }
}
