package org.ole.planet.myplanet.ui.teams

import android.app.DatePickerDialog
import android.app.TimePickerDialog
import android.content.Context
import android.content.res.Resources
import android.os.Bundle
import android.util.TypedValue
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.fragment.app.viewModels
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.applandeo.materialcalendarview.CalendarDay
import com.applandeo.materialcalendarview.CalendarView
import com.applandeo.materialcalendarview.listeners.OnCalendarDayClickListener
import dagger.hilt.android.AndroidEntryPoint
import java.net.MalformedURLException
import java.net.URL
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId
import java.util.Calendar
import java.util.Locale
import kotlinx.coroutines.launch
import org.ole.planet.myplanet.R
import org.ole.planet.myplanet.base.BaseTeamFragment
import org.ole.planet.myplanet.databinding.AddMeetupBinding
import org.ole.planet.myplanet.databinding.FragmentEnterpriseCalendarBinding
import org.ole.planet.myplanet.model.Meetup
import org.ole.planet.myplanet.model.MeetupCreationParams
import org.ole.planet.myplanet.model.News
import org.ole.planet.myplanet.ui.events.EventsAdapter
import org.ole.planet.myplanet.utils.TimeUtils
import org.ole.planet.myplanet.utils.Utilities
import org.ole.planet.myplanet.utils.collectWhenStarted

@AndroidEntryPoint
class TeamCalendarFragment : BaseTeamFragment() {
    private var _binding: FragmentEnterpriseCalendarBinding? = null
    private val binding get() = _binding!!
    private val selectedDates: MutableList<Calendar> = mutableListOf()
    private lateinit var calendar: CalendarView
    private lateinit var list: List<Calendar>
    private lateinit var start: Calendar
    private lateinit var end: Calendar
    private lateinit var clickedCalendar: Calendar
    private lateinit var calendarEventsMap: MutableMap<CalendarDay, Meetup>
    private val eventDates: MutableList<Calendar> = mutableListOf()
    private var addMeetupDialog: AlertDialog? = null
    private var meetupDialog: AlertDialog? = null
    private var meetupAdapter: EventsAdapter? = null
    private var pendingSaveButton: Button? = null
    private val viewModel: TeamCalendarViewModel by viewModels()
    private var cachedCardHeight: Int? = null
    private var lastWidthPixels: Int? = null

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _binding = FragmentEnterpriseCalendarBinding.inflate(inflater, container, false)
        start = Calendar.getInstance()
        end = Calendar.getInstance()
        return binding.root
    }

    fun String.isValidWebLink(): Boolean {
        val toCheck = when {
            startsWith("http://",  ignoreCase = true) || startsWith("https://", ignoreCase = true) -> this
            else -> "http://$this"
        }
        return try {
            val url = URL(toCheck)
            url.host.contains(".")
        } catch (_: MalformedURLException) {
            false
        }
    }

    private fun showMeetupAlert() {
        if (addMeetupDialog?.isShowing == true) return
        val addMeetupBinding = AddMeetupBinding.inflate(layoutInflater)
        setupMeetupDialogPickers(addMeetupBinding)

        if (!::clickedCalendar.isInitialized) {
            clickedCalendar = Calendar.getInstance()
        }
        addMeetupDialog = AlertDialog.Builder(requireActivity()).setView(addMeetupBinding.root).create()

        setupMeetupDialogButtons(addMeetupBinding)

        addMeetupDialog?.show()
        addMeetupDialog?.window?.setBackgroundDrawableResource(R.color.card_bg)
    }

    private fun setupMeetupDialogPickers(addMeetupBinding: AddMeetupBinding) {
        setDatePickerListener(addMeetupBinding.tvStartDate, start, end)
        setDatePickerListener(addMeetupBinding.tvEndDate, end, null)
        setTimePicker(addMeetupBinding.tvStartTime)
        setTimePicker(addMeetupBinding.tvEndTime)
    }

    private fun setupMeetupDialogButtons(addMeetupBinding: AddMeetupBinding) {
        addMeetupBinding.btnSave.setOnClickListener {
            handleMeetupSave(addMeetupBinding)
        }

        addMeetupBinding.btnCancel.setOnClickListener {
            addMeetupDialog?.dismiss()
        }

        addMeetupDialog?.setOnDismissListener {
            pendingSaveButton = null
            if (selectedDates.contains(clickedCalendar)) {
                selectedDates.remove(clickedCalendar)
            }
            binding.calendarView.selectedDates = eventDates.toList()
        }
    }

    private fun handleMeetupSave(addMeetupBinding: AddMeetupBinding) {
        val title = "${addMeetupBinding.etTitle.text.trim()}"
        val link = "${addMeetupBinding.etLink.text.trim()}"
        val description = "${addMeetupBinding.etDescription.text.trim()}"
        val location = "${addMeetupBinding.etLocation.text.trim()}"

        if (title.isEmpty()) {
            Utilities.toast(activity, getString(R.string.title_is_required))
        } else if (description.isEmpty()) {
            Utilities.toast(activity, getString(R.string.description_is_required))
        } else if (!link.isValidWebLink() && link.isNotEmpty()) {
            Utilities.toast(activity, getString(R.string.invalid_url))
        } else if (pickedTimeOrEmpty(addMeetupBinding.tvStartTime.text).isEmpty()) {
            Utilities.toast(activity, getString(R.string.meetup_start_time_required))
        } else {
            if ("${addMeetupBinding.tvEndDate.text}" == getString(R.string.click_here_to_pick_date)) {
                end = start.clone() as Calendar
            }
            if (endsBeforeStart(
                    start.timeInMillis, end.timeInMillis,
                    pickedTimeOrEmpty(addMeetupBinding.tvStartTime.text),
                    pickedTimeOrEmpty(addMeetupBinding.tvEndTime.text)
                )
            ) {
                Utilities.toast(activity, getString(R.string.meetup_end_before_start))
                return
            }
            saveMeetupToDatabase(addMeetupBinding, title, link, description, location)
        }
    }

    private fun saveMeetupToDatabase(
        addMeetupBinding: AddMeetupBinding,
        title: String,
        link: String,
        description: String,
        location: String
    ) {
        val startTimeText = "${addMeetupBinding.tvStartTime.text}"
        val endTimeText = "${addMeetupBinding.tvEndTime.text}"

        val recurringText = when (addMeetupBinding.rgRecuring.checkedRadioButtonId) {
            R.id.rb_daily -> "daily"
            R.id.rb_weekly -> "weekly"
            R.id.rb_none -> "none"
            else -> null
        }
        val teamPlanetCode = team?.teamPlanetCode
        val userName = user?.name
        val startMillis = start.timeInMillis
        val endMillis = end.timeInMillis
        val currentTeamId = teamId

        val startTime = pickedTimeOrEmpty(startTimeText)
        val endTime = pickedTimeOrEmpty(endTimeText)

        val params = MeetupCreationParams(
            title = title,
            meetupLink = link,
            description = description,
            location = location,
            startTime = startTime,
            endTime = endTime,
            recurringText = recurringText,
            teamPlanetCode = teamPlanetCode,
            userName = userName,
            startMillis = startMillis,
            endMillis = endMillis,
            teamId = currentTeamId
        )
        addMeetupBinding.btnSave.isEnabled = false
        pendingSaveButton = addMeetupBinding.btnSave
        viewModel.createMeetup(params)
    }

    private fun pickedTimeOrEmpty(text: CharSequence?): String {
        val value = text?.toString().orEmpty()
        return if (value == getString(R.string.click_here_to_pick_time)) "" else value
    }

    private fun setDatePickerListener(view: TextView, date: Calendar?, endDate: Calendar?) {
        val initCal = date ?: Calendar.getInstance()
        if (date != null && endDate != null) {
            view.text = date.timeInMillis.let { it1 -> TimeUtils.formatDate(it1) }
        }
        view.setOnClickListener {
            DatePickerDialog(requireActivity(), { _, year, monthOfYear, dayOfMonth ->
                date?.set(Calendar.YEAR, year)
                date?.set(Calendar.MONTH, monthOfYear)
                date?.set(Calendar.DAY_OF_MONTH, dayOfMonth)
                view.text = date?.timeInMillis?.let { it1 -> TimeUtils.formatDate(it1) }
            }, initCal.get(Calendar.YEAR),
                initCal.get(Calendar.MONTH),
                initCal.get(Calendar.DAY_OF_MONTH)).show()
        }
    }

    private fun setTimePicker(time: TextView) {
        val c = Calendar.getInstance()
        time.setOnClickListener {
            val timePickerDialog = TimePickerDialog(
                activity, { _, hourOfDay, minute ->
                    time.text = String.format(Locale.US, "%02d:%02d", hourOfDay, minute) },
                c.get(Calendar.HOUR_OF_DAY), c.get(Calendar.MINUTE), true)
            timePickerDialog.show()
        }
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        list = mutableListOf()
        calendar = binding.calendarView
        calendarEventsMap = mutableMapOf()

        collectWhenStarted(viewModel.meetups) { meetups ->
            val newDates = meetups.mapTo(mutableListOf()) { meetup ->
                val calendarInstance = Calendar.getInstance()
                calendarInstance.timeInMillis = meetup.startDate
                calendarInstance
            }

            if (isAdded && activity != null) {
                eventDates.clear()
                eventDates.addAll(newDates)
                val calendarDays = newDates.map { CalendarDay(it).apply {
                    imageResource = R.drawable.ic_calendar
                } }
                binding.calendarView.setCalendarDays(calendarDays)
                binding.calendarView.selectedDates = ArrayList(newDates)
            }

            if (::clickedCalendar.isInitialized && meetupDialog?.isShowing == true) {
                val clickedDateInMillis = clickedCalendar.timeInMillis
                val clickedDate = Instant.ofEpochMilli(clickedDateInMillis)
                    .atZone(ZoneId.systemDefault())
                    .toLocalDate()

                val filteredMeetups = meetups.filter { meetup ->
                    val meetupDate = Instant.ofEpochMilli(meetup.startDate)
                        .atZone(ZoneId.systemDefault())
                        .toLocalDate()
                    meetupDate == clickedDate
                }

                meetupAdapter?.submitList(filteredMeetups)
            }
        }
        collectWhenStarted(viewModel.createMeetupResult) { success ->
            pendingSaveButton?.isEnabled = true
            pendingSaveButton = null
            if (success) {
                Utilities.toast(activity, getString(R.string.meetup_added))
                addMeetupDialog?.dismiss()
            } else {
                Utilities.toast(activity, getString(R.string.meetup_not_added))
            }
        }

        viewModel.fetchMeetups(teamId)
        setupCalendarClickListener()
    }

    override fun onResume() {
        super.onResume()
        setupCalendarClickListener()
    }

    private fun showEditMeetupDialog(meetup: Meetup) {
        val dialogBinding = AddMeetupBinding.inflate(layoutInflater)
        dialogBinding.tvTitle.text = getString(R.string.edit_meetup)
        dialogBinding.etTitle.setText(meetup.title)
        dialogBinding.etDescription.setText(meetup.description)
        dialogBinding.etLocation.setText(meetup.meetupLocation)
        dialogBinding.etLink.setText(meetup.meetupLink)

        val editStart = Calendar.getInstance().apply { timeInMillis = meetup.startDate }
        val editEnd = Calendar.getInstance().apply { timeInMillis = meetup.endDate }

        dialogBinding.tvStartDate.text = TimeUtils.formatDate(meetup.startDate)
        dialogBinding.tvEndDate.text = TimeUtils.formatDate(meetup.endDate)
        dialogBinding.tvStartTime.text = meetup.startTime?.ifEmpty { getString(R.string.click_here_to_pick_time) } ?: getString(R.string.click_here_to_pick_time)
        dialogBinding.tvEndTime.text = meetup.endTime?.ifEmpty { getString(R.string.click_here_to_pick_time) } ?: getString(R.string.click_here_to_pick_time)

        when (meetup.recurring?.lowercase(Locale.ROOT)) {
            "daily" -> dialogBinding.rgRecuring.check(R.id.rb_daily)
            "weekly" -> dialogBinding.rgRecuring.check(R.id.rb_weekly)
            else -> dialogBinding.rgRecuring.check(R.id.rb_none)
        }

        dialogBinding.tvStartDate.setOnClickListener {
            DatePickerDialog(requireActivity(), { _, year, month, day ->
                editStart.set(year, month, day)
                dialogBinding.tvStartDate.text = TimeUtils.formatDate(editStart.timeInMillis)
            }, editStart.get(Calendar.YEAR), editStart.get(Calendar.MONTH), editStart.get(Calendar.DAY_OF_MONTH)).show()
        }
        dialogBinding.tvEndDate.setOnClickListener {
            DatePickerDialog(requireActivity(), { _, year, month, day ->
                editEnd.set(year, month, day)
                dialogBinding.tvEndDate.text = TimeUtils.formatDate(editEnd.timeInMillis)
            }, editEnd.get(Calendar.YEAR), editEnd.get(Calendar.MONTH), editEnd.get(Calendar.DAY_OF_MONTH)).show()
        }
        setTimePicker(dialogBinding.tvStartTime)
        setTimePicker(dialogBinding.tvEndTime)

        val dialog = AlertDialog.Builder(requireActivity())
            .setView(dialogBinding.root)
            .create()

        dialogBinding.btnCancel.setOnClickListener { dialog.dismiss() }
        dialogBinding.btnSave.setOnClickListener {
            val newTitle = dialogBinding.etTitle.text.toString().trim()
            if (newTitle.isEmpty()) {
                Utilities.toast(activity, getString(R.string.title_is_required))
                return@setOnClickListener
            }
            if (pickedTimeOrEmpty(dialogBinding.tvStartTime.text).isEmpty()) {
                Utilities.toast(activity, getString(R.string.meetup_start_time_required))
                return@setOnClickListener
            }
            if (endsBeforeStart(
                    editStart.timeInMillis, editEnd.timeInMillis,
                    pickedTimeOrEmpty(dialogBinding.tvStartTime.text),
                    pickedTimeOrEmpty(dialogBinding.tvEndTime.text)
                )
            ) {
                Utilities.toast(activity, getString(R.string.meetup_end_before_start))
                return@setOnClickListener
            }

            val recurring = when (dialogBinding.rgRecuring.checkedRadioButtonId) {
                R.id.rb_daily -> "daily"
                R.id.rb_weekly -> "weekly"
                else -> "none"
            }

            val meetupId = meetup.id

            dialogBinding.btnSave.isEnabled = false
            viewLifecycleOwner.lifecycleScope.launch {
                val success = viewModel.updateMeetup(
                    meetupId = meetupId,
                    title = newTitle,
                    description = dialogBinding.etDescription.text.toString().trim(),
                    startDate = editStart.timeInMillis,
                    endDate = editEnd.timeInMillis,
                    startTime = pickedTimeOrEmpty(dialogBinding.tvStartTime.text),
                    endTime = pickedTimeOrEmpty(dialogBinding.tvEndTime.text),
                    meetupLocation = dialogBinding.etLocation.text.toString().trim(),
                    meetupLink = dialogBinding.etLink.text.toString().trim(),
                    recurring = recurring
                )
                if (success) {
                    Utilities.toast(activity, getString(R.string.meetup_updated))
                    dialog.dismiss()
                    meetupDialog?.dismiss()
                    viewModel.fetchMeetups(teamId)
                } else {
                    dialogBinding.btnSave.isEnabled = true
                    Utilities.toast(activity, getString(R.string.meetup_not_updated))
                }
            }
        }
        dialog.show()
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }

    private fun setupCalendarClickListener(){
        binding.calendarView.setOnCalendarDayClickListener(object : OnCalendarDayClickListener {
            override fun onClick(calendarDay: CalendarDay) {
                viewLifecycleOwner.lifecycleScope.launch {
                    val meetups = viewModel.meetups.value
                    clickedCalendar = calendarDay.calendar
                    val clickedDateInMillis = clickedCalendar.timeInMillis
                    val clickedDate = Instant.ofEpochMilli(clickedDateInMillis)
                        .atZone(ZoneId.systemDefault())
                        .toLocalDate()

                    val markedDates = meetups.filter { meetup ->
                        val meetupDate = Instant.ofEpochMilli(meetup.startDate)
                            .atZone(ZoneId.systemDefault())
                            .toLocalDate()
                        meetupDate == clickedDate
                    }

                    if (markedDates.isNotEmpty()) {
                        showMeetupDialog(markedDates)
                    } else {
                        if(arguments?.getBoolean("fromLogin", false) != false || user?.id?.startsWith("guest") == true){
                            binding.calendarView.selectedDates = eventDates
                        } else{
                            start = clickedCalendar.clone() as Calendar
                            end = clickedCalendar.clone() as Calendar
                            showMeetupAlert()
                        }
                    }
                    if (!selectedDates.contains(clickedCalendar)) {
                        selectedDates.add(clickedCalendar)
                    } else {
                        selectedDates.remove(clickedCalendar)
                    }
                }
            }
        })
    }

    override fun onNewsItemClick(news: News?) {}
    override fun clearImages() {
        imageList.clear()
        llImage?.removeAllViews()
    }


    private fun getCardViewHeight(context: Context): Int {
        val currentWidth = Resources.getSystem().displayMetrics.widthPixels
        val cachedHeight = cachedCardHeight
        if (cachedHeight != null && lastWidthPixels == currentWidth) {
            return cachedHeight
        }
        val view = LayoutInflater.from(context).inflate(R.layout.item_meetup, null)
        view.measure(
            View.MeasureSpec.makeMeasureSpec(currentWidth, View.MeasureSpec.AT_MOST),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        )
        return view.measuredHeight.also {
            cachedCardHeight = it
            lastWidthPixels = currentWidth
        }
    }

    private fun showMeetupDialog(meetupList: List<Meetup>) {
        val dialogView = LayoutInflater.from(requireContext()).inflate(R.layout.meetup_dialog, null)
        val recyclerView = dialogView.findViewById<RecyclerView>(R.id.rvMeetups)
        recyclerView.setHasFixedSize(true)
        val dialogTitle = dialogView.findViewById< TextView>(R.id.tvTitle)
        dialogTitle.text = TimeUtils.formatDate(clickedCalendar.timeInMillis)
        val extraHeight = TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP, 12f, resources.displayMetrics
        ).toInt()
        val cardHeight = getCardViewHeight(requireContext())
        recyclerView.layoutParams.height = cardHeight + extraHeight
        recyclerView.requestLayout()
        recyclerView.layoutManager = LinearLayoutManager(requireContext())
        val isNonMember = arguments?.getBoolean("fromLogin", false) == true || user?.id?.startsWith("guest") == true
        meetupAdapter = EventsAdapter(nonTeamMember = isNonMember, onMeetupClick = { meetup ->
            showEditMeetupDialog(meetup)
        })
        meetupAdapter?.setOnCommentActions(
            onSend = { meetupId, message ->
                viewModel.addComment(meetupId, teamId, message)
            },
            onDelete = { comment ->
                AlertDialog.Builder(requireContext())
                    .setTitle(R.string.delete)
                    .setMessage(R.string.delete_comment_confirm)
                    .setPositiveButton(R.string.delete) { _, _ ->
                        comment.id?.let { viewModel.deleteComment(it) }
                    }
                    .setNegativeButton(R.string.cancel, null)
                    .show()
            }
        )

        viewLifecycleOwner.lifecycleScope.launch {
            val currentUser = viewModel.getCurrentUser()
            val isLeader = viewModel.isTeamLeader(teamId, currentUser?.id)
            meetupAdapter?.setCurrentUser(currentUser?.id, isLeader)
        }

        val meetupIds = meetupList.mapNotNull { it.id }.filter { it.isNotBlank() }
        if (meetupIds.isNotEmpty()) {
            viewLifecycleOwner.lifecycleScope.launch {
                viewModel.getCommentsForMeetupsFlow(meetupIds).collect { comments ->
                    val commentsMap = comments.groupBy { it.replyTo ?: "" }
                    meetupAdapter?.updateComments(commentsMap)
                }
            }
        }

        recyclerView.adapter = meetupAdapter
        meetupAdapter?.submitList(meetupList)

        meetupDialog = AlertDialog.Builder(requireContext())
            .setView(dialogView)
            .create()
        val btnAdd = dialogView.findViewById<Button>(R.id.btnadd)
        if (arguments?.getBoolean("fromLogin", false) != true) {
            btnAdd.visibility = View.VISIBLE
        } else {
            btnAdd.visibility = View.GONE
        }
        dialogView.findViewById<Button>(R.id.btnClose).setOnClickListener {
            meetupDialog?.dismiss()
        }
        btnAdd.setOnClickListener {
            if(arguments?.getBoolean("fromLogin", false) != true){
                start = clickedCalendar.clone() as Calendar
                end = clickedCalendar.clone() as Calendar
                showMeetupAlert()
            }
        }

        meetupDialog?.setOnDismissListener {
            eventDates.add(clickedCalendar)
            viewLifecycleOwner.lifecycleScope.launch {
                val calendarDays = eventDates.map { CalendarDay(it).apply {
                    imageResource = R.drawable.ic_calendar
                } }
                binding.calendarView.setCalendarDays(calendarDays)
                binding.calendarView.selectedDates = emptyList()
                binding.calendarView.selectedDates = eventDates.toList()
            }
            binding.calendarView.selectedDates = eventDates
        }

        meetupDialog?.show()
    }

}

internal fun endsBeforeStart(
    startMillis: Long,
    endMillis: Long,
    startTime: String,
    endTime: String,
    zone: ZoneId = ZoneId.systemDefault()
): Boolean {
    val startDay = Instant.ofEpochMilli(startMillis).atZone(zone).toLocalDate()
    val endDay = Instant.ofEpochMilli(endMillis).atZone(zone).toLocalDate()
    if (endDay != startDay) return endDay.isBefore(startDay)
    val start = runCatching { LocalTime.parse(startTime) }.getOrNull() ?: return false
    val end = runCatching { LocalTime.parse(endTime) }.getOrNull() ?: return false
    return end.isBefore(start)
}
