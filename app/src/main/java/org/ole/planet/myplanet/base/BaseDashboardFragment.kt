package org.ole.planet.myplanet.base

import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.widget.TooltipCompat
import androidx.core.content.ContextCompat
import androidx.fragment.app.viewModels
import androidx.lifecycle.lifecycleScope
import com.bumptech.glide.Glide
import com.bumptech.glide.load.DataSource
import com.bumptech.glide.load.engine.DiskCacheStrategy
import com.bumptech.glide.load.engine.GlideException
import com.bumptech.glide.request.RequestListener
import com.bumptech.glide.request.target.Target
import com.bumptech.glide.signature.ObjectKey
import com.google.android.flexbox.FlexDirection
import com.google.android.flexbox.FlexboxLayout
import dagger.hilt.android.AndroidEntryPoint
import java.util.Locale
import javax.inject.Inject
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.ole.planet.myplanet.R
import org.ole.planet.myplanet.databinding.ItemLibraryHomeBinding
import org.ole.planet.myplanet.model.MyCourse
import org.ole.planet.myplanet.model.MyLibrary
import org.ole.planet.myplanet.model.MyTeam
import org.ole.planet.myplanet.model.TeamNotificationInfo
import org.ole.planet.myplanet.repository.LifeRepository
import org.ole.planet.myplanet.repository.SyncUiState
import org.ole.planet.myplanet.ui.courses.CoursesFragment
import org.ole.planet.myplanet.ui.dashboard.DashboardItem
import org.ole.planet.myplanet.ui.dashboard.DashboardPluginFragment
import org.ole.planet.myplanet.ui.dashboard.DashboardViewModel
import org.ole.planet.myplanet.ui.dashboard.ItemType
import org.ole.planet.myplanet.ui.exam.UserInformationFragment
import org.ole.planet.myplanet.ui.life.LifeFragment
import org.ole.planet.myplanet.ui.resources.ResourcesFragment
import org.ole.planet.myplanet.ui.teams.TeamCoverImage
import org.ole.planet.myplanet.ui.teams.TeamDetailFragment
import org.ole.planet.myplanet.ui.teams.TeamFragment
import org.ole.planet.myplanet.ui.user.UserProfileFragment
import org.ole.planet.myplanet.ui.voices.NewsViewModel
import org.ole.planet.myplanet.utils.DialogUtils
import org.ole.planet.myplanet.utils.DownloadUtils
import org.ole.planet.myplanet.utils.ImageUtils
import org.ole.planet.myplanet.utils.Utilities
import org.ole.planet.myplanet.utils.collectWhenStarted

@AndroidEntryPoint
open class BaseDashboardFragment : DashboardPluginFragment() {
    private val viewModel: DashboardViewModel by viewModels()
    private val newsViewModel: NewsViewModel by viewModels()
    protected var userLibrary: List<MyLibrary> = emptyList()
    protected var userCourses: List<MyCourse> = emptyList()
    protected var userTeams: List<MyTeam> = emptyList()
    private var fullName: String? = null
    private fun createChipLayoutParams(): FlexboxLayout.LayoutParams =
        FlexboxLayout.LayoutParams(
            resources.getDimensionPixelSize(R.dimen.dashboard_chip_width),
            ViewGroup.LayoutParams.MATCH_PARENT
        ).apply {
            flexShrink = 0f
            marginEnd = resources.getDimensionPixelSize(R.dimen.dashboard_chip_gap)
        }
    private var di: DialogUtils.CustomProgressDialog? = null
    private var myLifeJob: Job? = null

    @Inject
    lateinit var lifeRepository: LifeRepository

    fun onLoaded(v: View) {
        val llPrompt = v.findViewById<LinearLayout>(R.id.ll_prompt)
        val icClose = v.findViewById<ImageView>(R.id.ic_close)

        icClose.setOnClickListener {
            llPrompt.visibility = View.GONE
        }

        childFragmentManager.setFragmentResultListener(
            UserInformationFragment.PROFILE_UPDATE_REQUEST_KEY, viewLifecycleOwner
        ) { _, _ ->
            refreshProfilePrompt(v)
        }

        refreshProfilePrompt(v)
    }

    private fun refreshProfilePrompt(v: View) {
        val llPrompt = v.findViewById<LinearLayout>(R.id.ll_prompt)
        val imageView = v.findViewById<ImageView>(R.id.imageView)

        viewLifecycleOwner.lifecycleScope.launch {
            model = userRepository.getUserProfile()
            fullName = model?.getFullName()
            if (fullName?.trim().isNullOrBlank()) {
                fullName = model?.name
                llPrompt.visibility = View.VISIBLE
                llPrompt.setOnClickListener {
                    if (!childFragmentManager.isStateSaved) {
                        UserInformationFragment.getInstance("", "", false)
                            .show(childFragmentManager, "")
                    }
                }
            } else {
                llPrompt.visibility = View.GONE
            }
            ImageUtils.loadProfileImage(model?.userImage, imageView, 200)

            v.findViewById<TextView>(R.id.txtRole).text = model?.getRoleAsString().orEmpty()
                .split(",").map { it.trim() }.filter { it.isNotEmpty() }
                .joinToString(", ") { role -> role.replaceFirstChar { it.titlecase(Locale.getDefault()) } }
        }
    }

    private fun observeUiState() {
        collectWhenStarted(viewModel.uiState.map { it.library }.distinctUntilChanged()) { library ->
            renderMyLibrary(library)
        }
        collectWhenStarted(viewModel.uiState.map { it.courses }.distinctUntilChanged()) { courses ->
            renderMyCourses(courses)
        }
        collectWhenStarted(viewModel.uiState.map { it.teams }.distinctUntilChanged()) { teams ->
            renderMyTeams(teams)
        }
        collectWhenStarted(viewModel.uiState.map { it.fullName to it.offlineLogins }.distinctUntilChanged()) { (fullName, offlineLogins) ->
            view?.findViewById<TextView>(R.id.txtFullName)?.text =
                getString(R.string.user_name, fullName, offlineLogins)
        }
        collectWhenStarted(viewModel.uiState.map { it.surveyCount }.distinctUntilChanged()) { count ->
            updateSurveyBadgeCount(count)
        }
        collectWhenStarted(newsViewModel.privateImageUrls) { urls ->
            if (urls.isNotEmpty()) {
                Utilities.toast(activity, getString(R.string.downloading_images_please_check_notification))
                val ctx = activity
                withContext(dispatcherProvider.io) {
                    DownloadUtils.openDownloadService(ctx, ArrayList(urls), false)
                }
            } else {
                Utilities.toast(activity, getString(R.string.no_images_to_download))
            }
        }
    }

    private fun renderPlaceholder(
        flexboxLayout: FlexboxLayout,
        message: String,
        onClick: (() -> Unit)? = null
    ) {
        val itemLibraryHomeBinding =
            ItemLibraryHomeBinding.inflate(LayoutInflater.from(activity))
        val v = itemLibraryHomeBinding.root
        itemLibraryHomeBinding.title.text = message
        itemLibraryHomeBinding.title.setTextColor(
            ContextCompat.getColor(requireContext(), R.color.hint_color)
        )
        itemLibraryHomeBinding.chipIcon.visibility = View.GONE
        itemLibraryHomeBinding.detail.visibility = View.GONE
        if (onClick != null) {
            v.setOnClickListener { onClick() }
        }
        flexboxLayout.addView(v, createChipLayoutParams())
    }

    private fun renderMyLibrary(dbMylibrary: List<MyLibrary>) {
        userLibrary = dbMylibrary
        val flexboxLayout = view?.findViewById<FlexboxLayout>(R.id.flexboxLayout)
        flexboxLayout?.flexDirection = FlexDirection.ROW
        val countView = view?.findViewById<TextView>(R.id.count_library)
        if (dbMylibrary.isEmpty()) {
            countView?.visibility = View.GONE
        } else {
            countView?.visibility = View.VISIBLE
            countView?.text = getString(R.string.number_placeholder, dbMylibrary.size)
        }
        if (flexboxLayout == null || flexboxLayout.isRenderedWith(dbMylibrary.map { it.id to it.title })) return
        flexboxLayout.removeAllViews()
        if (dbMylibrary.isEmpty()) {
            renderPlaceholder(flexboxLayout, getString(R.string.no_resources_added_yet)) {
                if (model?.id?.startsWith("guest") == true) {
                    DialogUtils.guestDialog(requireContext())
                } else {
                    homeItemClickListener?.openCallFragment(ResourcesFragment())
                }
            }
            return
        }
        for (items in dbMylibrary) {
            val itemLibraryHomeBinding =
                ItemLibraryHomeBinding.inflate(LayoutInflater.from(activity))
            val v = itemLibraryHomeBinding.root

            itemLibraryHomeBinding.title.text = items.title
            itemLibraryHomeBinding.detail.setOnClickListener {
                if (homeItemClickListener != null) {
                    homeItemClickListener?.openLibraryDetailFragment(currentLibrary(items))
                }
            }

            myLibraryItemClickAction(itemLibraryHomeBinding.title, items)
            flexboxLayout.addView(v, createChipLayoutParams())
        }
    }

    private fun currentLibrary(item: MyLibrary): MyLibrary =
        userLibrary.firstOrNull { it.id == item.id } ?: item

    private fun renderMyCourses(courses: List<MyCourse>) {
        val flexboxLayout: FlexboxLayout = view?.findViewById(R.id.flexboxLayoutCourse) ?: return
        val filteredCourses = courses.filter { !it.courseTitle.isNullOrBlank() }
        userCourses = filteredCourses
        setCountText(filteredCourses.size, MyCourse::class.java, requireView())
        if (flexboxLayout.isRenderedWith(filteredCourses.map { listOf(it.courseId, it.courseTitle, it.coverFileName, it.courseRev) })) return
        flexboxLayout.removeAllViews()
        if (filteredCourses.isEmpty()) {
            renderPlaceholder(flexboxLayout, getString(R.string.no_courses_joined_yet)) {
                if (model?.id?.startsWith("guest") == true) {
                    DialogUtils.guestDialog(requireContext())
                } else {
                    homeItemClickListener?.openMyFragment(CoursesFragment())
                }
            }
            return
        }
        for (items in filteredCourses) {
            flexboxLayout.addView(createCourseChip(items), createChipLayoutParams())
        }
    }

    private suspend fun renderMyTeams(teams: List<MyTeam>) {
        userTeams = teams
        val flexboxLayout: FlexboxLayout = view?.findViewById(R.id.flexboxLayoutTeams) ?: return
        setCountText(teams.size, MyTeam::class.java, requireView())
        if (!flexboxLayout.isRenderedWith(teams.map { listOf(it._id, it.name, it.teamType, it.imageName, it._rev) })) {
            flexboxLayout.removeAllViews()
            if (teams.isEmpty()) {
                renderPlaceholder(flexboxLayout, getString(R.string.no_teams_joined_yet)) {
                    homeItemClickListener?.openCallFragment(TeamFragment())
                }
                return
            }

            for (ob in teams) {
                val v = LayoutInflater.from(activity).inflate(R.layout.item_home_my_team, flexboxLayout, false)
                val name = v.findViewById<TextView>(R.id.tv_name)
                if (ob.teamType == "sync") {
                    name.setTypeface(null, Typeface.BOLD)
                }
                handleClick(ob._id, ob.name, TeamDetailFragment(), name)
                name.text = ob.name
                loadTeamCover(v, ob)
                v.tag = ob._id
                flexboxLayout.addView(v, createChipLayoutParams())
            }
        }
        if (teams.isEmpty()) return

        val userId = userRepository.getUserModel()?.id
        val teamIds = teams.map { it._id }
        if (userId != null && teamIds.isNotEmpty()) {
            viewLifecycleOwner.lifecycleScope.launch {
                val notificationInfoMap = viewModel.getTeamNotifications(teamIds, userId)
                updateTeamNotifications(flexboxLayout, notificationInfoMap)
            }
        }
    }

    private fun loadTeamCover(chip: View, team: MyTeam) {
        val (model, signature) = TeamCoverImage.model(chip.context, team._id, team.imageName, team._rev) ?: return
        val cover = chip.findViewById<ImageView>(R.id.cover)
        val content = chip.findViewById<View>(R.id.content)
        val name = chip.findViewById<TextView>(R.id.tv_name)
        val coverTitle = chip.findViewById<TextView>(R.id.coverTitle)
        chip.clipToOutline = true
        Glide.with(cover)
            .load(model)
            .diskCacheStrategy(DiskCacheStrategy.ALL)
            .signature(ObjectKey(signature))
            .listener(object : RequestListener<Drawable> {
                override fun onLoadFailed(
                    e: GlideException?,
                    model: Any?,
                    target: Target<Drawable>,
                    isFirstResource: Boolean
                ): Boolean = true

                override fun onResourceReady(
                    resource: Drawable,
                    model: Any,
                    target: Target<Drawable>?,
                    dataSource: DataSource,
                    isFirstResource: Boolean
                ): Boolean {
                    cover.visibility = View.VISIBLE
                    content.visibility = View.INVISIBLE
                    coverTitle.text = name.text
                    coverTitle.typeface = name.typeface
                    coverTitle.visibility = View.VISIBLE
                    chip.setOnClickListener { name.performClick() }
                    return false
                }
            })
            .into(cover)
    }

    private fun updateTeamNotifications(
        flexboxLayout: FlexboxLayout,
        notificationInfoMap: Map<String, TeamNotificationInfo>
    ) {
        for (i in 0 until flexboxLayout.childCount) {
            val child = flexboxLayout.getChildAt(i)
            val teamId = child.tag as? String ?: continue
            val info = notificationInfoMap[teamId] ?: continue
            showNotificationIcons(child, info)
        }
    }

    private fun showNotificationIcons(v: View, info: TeamNotificationInfo) {
        val taskDue = v.findViewById<TextView>(R.id.tv_task_due)
        val imgChat = v.findViewById<ImageView>(R.id.img_chat)
        imgChat.visibility = if (info.hasChat) View.VISIBLE else View.GONE
        taskDue.visibility = if (info.hasTask) View.VISIBLE else View.GONE
        TooltipCompat.setTooltipText(taskDue, if (info.hasTask) getString(R.string.task_due_within_a_day) else null)
    }

    override fun onResume() {
        super.onResume()
        refreshMyLifeList()
    }

    protected fun refreshMyLifeList(view: View? = this.view) {
        val v = view ?: return
        val myLifeFlex = v.findViewById<FlexboxLayout>(R.id.flexboxLayoutMyLife) ?: return
        myLifeJob?.cancel()
        myLifeJob = viewLifecycleOwner.lifecycleScope.launch {
            myLifeListInit(myLifeFlex)
        }
    }

    private suspend fun myLifeListInit(flexboxLayout: FlexboxLayout) {
        val userId = prefData.getUserId().ifEmpty { "--" }
        val visibleItems = lifeRepository.getMyLifeForDashboard(userId, getMyLifeListBase(userId))
        flexboxLayout.removeAllViews()
        if (visibleItems.isEmpty()) {
            renderPlaceholder(flexboxLayout, getString(R.string.no_data_available)) {
                homeItemClickListener?.openCallFragment(LifeFragment())
            }
            return
        }
        val surveyCount = viewModel.uiState.value.surveyCount
        for (items in visibleItems) {
            val dashboardItem = DashboardItem(items._id, items.title, items.imageId, ItemType.LIFE)
            flexboxLayout.addView(getLayout(dashboardItem, surveyCount), createChipLayoutParams())
        }

    }

    private fun updateSurveyBadgeCount(count: Int) {
        val flexboxLayout =
            view?.findViewById<FlexboxLayout>(R.id.flexboxLayoutMyLife) ?: return
        val surveyTitle = getString(R.string.my_survey)
        for (i in 0 until flexboxLayout.childCount) {
            val child = flexboxLayout.getChildAt(i)
            val tvName = child.findViewById<TextView>(R.id.tv_name)
            if (tvName?.text == surveyTitle) {
                val tvCount = child.findViewById<TextView>(R.id.tv_count)
                if (tvCount != null) {
                    tvCount.visibility = View.VISIBLE
                    tvCount.text = count.toString()
                }
                break
            }
        }
    }

    private fun myLibraryItemClickAction(textView: TextView, items: MyLibrary?) {
        textView.setOnClickListener {
            items?.let {
                openResource(currentLibrary(it))
            }
        }
    }

    private fun setCountText(countText: Int, c: Class<*>, v: View) {
        when (c) {
            MyCourse::class.java -> {
                updateCountText(countText, v.findViewById(R.id.count_course))
            }
            MyTeam::class.java -> {
                updateCountText(countText, v.findViewById(R.id.count_team))
            }
        }
    }

    private fun updateCountText(countText: Int, tv: TextView) {
        tv.text = getString(R.string.number_placeholder, countText)
        hideCountIfZero(tv, countText)
    }

    private fun hideCountIfZero(v: View, count: Int) {
        v.visibility = if (count == 0) View.GONE else View.VISIBLE
    }

    fun initView(view: View) {
        view.findViewById<View>(R.id.imageView).setOnClickListener {
            homeItemClickListener?.openCallFragment(UserProfileFragment())
        }
        view.findViewById<View>(R.id.txtFullName).setOnClickListener {
            homeItemClickListener?.openCallFragment(UserProfileFragment())
        }

        val userId = prefData.getUserId().ifEmpty { "--" }
        viewModel.loadUserContent(userId)
        observeUiState()

        view.findViewById<FlexboxLayout>(R.id.flexboxLayoutCourse)?.flexDirection = FlexDirection.ROW
        view.findViewById<FlexboxLayout>(R.id.flexboxLayoutTeams)?.flexDirection = FlexDirection.ROW
        view.findViewById<FlexboxLayout>(R.id.flexboxLayoutMyLife)?.flexDirection = FlexDirection.ROW

        collectWhenStarted(viewModel.syncKeyIdEvent) { state ->
            when (state) {
                is SyncUiState.Loading -> onSyncStarted()
                is SyncUiState.Success -> onSyncComplete()
                is SyncUiState.Error -> onSyncFailed(state.message)
                else -> {}
            }
        }
    }

    fun syncKeyId() {
        viewModel.syncKeyId(model?.getRoleAsString())
    }

    fun onSyncStarted() {
        di?.show()
    }

    fun onSyncComplete() {
        di?.dismiss()
    }

    fun onSyncFailed(msg: String?) {
        di?.dismiss()
    }
}

internal fun FlexboxLayout.isRenderedWith(keys: List<Any?>): Boolean {
    val rendered = keys.size to keys.toHashSet()
    if (tag == rendered) return true
    tag = rendered
    return false
}
