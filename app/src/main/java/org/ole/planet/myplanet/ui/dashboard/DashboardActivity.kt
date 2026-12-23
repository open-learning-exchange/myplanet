package org.ole.planet.myplanet.ui.dashboard

import android.app.AlertDialog
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.PorterDuff
import android.graphics.drawable.Drawable
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.util.Log
import android.view.LayoutInflater
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.ViewTreeObserver
import android.widget.ImageView
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.activity.viewModels
import androidx.annotation.StringRes
import androidx.core.content.ContextCompat
import androidx.core.content.res.ResourcesCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.drawerlayout.widget.DrawerLayout
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentManager
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.google.android.material.color.MaterialColors
import com.google.android.material.navigation.NavigationBarView
import com.google.android.material.snackbar.Snackbar
import com.google.android.material.tabs.TabLayout
import com.google.android.material.tabs.TabLayout.OnTabSelectedListener
import com.mikepenz.materialdrawer.AccountHeader
import com.mikepenz.materialdrawer.AccountHeaderBuilder
import com.mikepenz.materialdrawer.Drawer
import com.mikepenz.materialdrawer.DrawerBuilder
import com.mikepenz.materialdrawer.holder.DimenHolder
import com.mikepenz.materialdrawer.model.PrimaryDrawerItem
import com.mikepenz.materialdrawer.model.interfaces.IDrawerItem
import com.mikepenz.materialdrawer.model.interfaces.Nameable
import dagger.Lazy
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import kotlin.math.ceil
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.ole.planet.myplanet.R
import org.ole.planet.myplanet.callback.OnHomeItemClickListener
import org.ole.planet.myplanet.callback.OnNotificationsListener
import org.ole.planet.myplanet.databinding.ActivityDashboardBinding
import org.ole.planet.myplanet.databinding.BannerOfflineVisitWarningBinding
import org.ole.planet.myplanet.databinding.CustomTabBinding
import org.ole.planet.myplanet.model.MyLibrary
import org.ole.planet.myplanet.model.StepExam
import org.ole.planet.myplanet.model.UserEntity
import org.ole.planet.myplanet.services.ChallengePrompter
import org.ole.planet.myplanet.services.ThemeManager
import org.ole.planet.myplanet.services.UserSessionManager
import org.ole.planet.myplanet.services.sync.SyncManager
import org.ole.planet.myplanet.ui.chat.ChatHistoryFragment
import org.ole.planet.myplanet.ui.community.CommunityTabFragment
import org.ole.planet.myplanet.ui.components.FragmentNavigator
import org.ole.planet.myplanet.ui.components.showThemeModePicker
import org.ole.planet.myplanet.ui.courses.CoursesFragment
import org.ole.planet.myplanet.ui.courses.TakeCourseFragment
import org.ole.planet.myplanet.ui.feedback.FeedbackListFragment
import org.ole.planet.myplanet.ui.feedback.FeedbackStateResolver
import org.ole.planet.myplanet.ui.notifications.NotificationsFragment
import org.ole.planet.myplanet.ui.onboarding.OnboardingActivity
import org.ole.planet.myplanet.ui.resources.ResourceDetailFragment
import org.ole.planet.myplanet.ui.resources.ResourcesFragment
import org.ole.planet.myplanet.ui.settings.SettingsActivity
import org.ole.planet.myplanet.ui.submissions.SubmissionsAdapter
import org.ole.planet.myplanet.ui.surveys.SendSurveyFragment
import org.ole.planet.myplanet.ui.surveys.SurveyFragment
import org.ole.planet.myplanet.ui.sync.LoginActivity
import org.ole.planet.myplanet.ui.teams.TeamDetailFragment
import org.ole.planet.myplanet.ui.teams.TeamFragment
import org.ole.planet.myplanet.ui.teams.TeamPageConfig.JoinRequestsPage
import org.ole.planet.myplanet.ui.teams.TeamPageConfig.TasksPage
import org.ole.planet.myplanet.ui.user.LearnerRegistrationActivity
import org.ole.planet.myplanet.utils.DialogUtils.guestDialog
import org.ole.planet.myplanet.utils.EdgeToEdgeUtils
import org.ole.planet.myplanet.utils.KeyboardUtils.setupUI
import org.ole.planet.myplanet.utils.LocaleUtils
import org.ole.planet.myplanet.utils.NotificationUtils
import org.ole.planet.myplanet.utils.ServerConfigUtils
import org.ole.planet.myplanet.utils.TimeUtils
import org.ole.planet.myplanet.utils.Utilities.toast
import org.ole.planet.myplanet.utils.collectWhenStarted

@AndroidEntryPoint  
class DashboardActivity : DashboardElementActivity(), OnHomeItemClickListener, NavigationBarView.OnItemSelectedListener, OnNotificationsListener {

    private var isReady = false
    var feedbackState: String? = null
        private set
    private var isFirstLaunch = false
    private var askedForNotifications = false
    private lateinit var binding: ActivityDashboardBinding
    private var backStackListener: FragmentManager.OnBackStackChangedListener? = null
    private var headerResult: AccountHeader? = null
    var user: UserEntity? = null
    var result: Drawer? = null
    private var tl: TabLayout? = null
    private var syncingTopTab = false
    private var topTabIndicator: Drawable? = null
    private var dl: DrawerLayout? = null
    private val dashboardViewModel: DashboardViewModel by viewModels()
    private lateinit var tabSelectedListener: OnTabSelectedListener
    @Inject
    lateinit var userSessionManager: UserSessionManager
    @Inject
    lateinit var themeManager: ThemeManager
    @Inject
    lateinit var notificationManagerProvider: Lazy<NotificationUtils.NotificationManager>
    private val challengeManager: ChallengePrompter by lazy {
        ChallengePrompter(this, prefData)
    }
    private var notificationManager: NotificationUtils.NotificationManager? = null
    private var notificationsShownThisSession = false
    private var lastNotificationCheckTime = 0L
    private val notificationCheckThrottleMs = 5000L
    private var systemNotificationReceiver: BroadcastReceiver? = null
    private var onGlobalLayoutListener: ViewTreeObserver.OnGlobalLayoutListener? = null
    private var exitSnackbar: Snackbar? = null
    private var lastSyncStatus: SyncManager.SyncStatus? = null

    override fun attachBaseContext(base: Context) {
        super.attachBaseContext(LocaleUtils.onAttach(base))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!prefData.isLoggedIn()) {
            startActivity(
                Intent(this, LoginActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
            )
            finish()
            return
        }
        feedbackState = savedInstanceState?.getString(KEY_FEEDBACK_STATE)
        postponeEnterTransition()
        initViews()

        val content: View = findViewById(android.R.id.content)
        content.viewTreeObserver.addOnPreDrawListener(
            object : ViewTreeObserver.OnPreDrawListener {
                override fun onPreDraw(): Boolean {
                    return if (isReady) {
                        content.viewTreeObserver.removeOnPreDrawListener(this)
                        startPostponedEnterTransition()
                        true
                    } else {
                        false
                    }
                }
            }
        )

        isFirstLaunch = savedInstanceState == null
        if (isFirstLaunch) handleInitialFragment()
        addBackPressCallback()
        collectUiState()
        startLastSyncStatusTicker()

        lifecycleScope.launch {
            user = userSessionManager.getUserModel()
            checkUser()
            updateAppTitle()
            if (handleGuestAccess()) {
                isReady = true
                binding.root.invalidate()
                unregisterSystemNotificationReceiver()
                return@launch
            }

            initializeDashboard()
            isReady = true
            binding.root.invalidate()
            if (isFirstLaunch) promptForPermissionsAfterLogin()
            notificationManager = withContext(dispatcherProvider.io) {
                notificationManagerProvider.get()
            }
        }
    }

    private fun initializeDashboard() {
        setupNavigation()
        setupToolbarActions()
        handleNotificationIntent(intent)
        setupDashboardDataObserver()

        binding.root.post {
            registerSystemNotificationReceiver()
            checkIfShouldShowNotifications()

            val validUrls = ServerConfigUtils.getChallengeServerUrls()
            val isGuest = user?.id?.startsWith("guest") == true
            dashboardViewModel.evaluateChallengeDialog(
                user?.id,
                isGuest,
                validUrls,
                prefData.getServerUrl()
            )

            reportFullyDrawn()
        }
    }

    private fun collectUiState() {
        collectWhenStarted(dashboardViewModel.uiState) { state ->
            updateNotificationBadge(state.unreadNotifications) {
                confirmLeavingUnfinishedAttempt { openNotificationsList(user?.id ?: "") }
            }
            if (state.newNotifications.isNotEmpty()) {
                state.newNotifications.forEach { notificationManager?.showNotification(it) }
                dashboardViewModel.clearNewNotifications()
            }
        }

        collectWhenStarted(dashboardViewModel.surveyNavigationEvent) { surveyId ->
            SubmissionsAdapter.openSurvey(this@DashboardActivity, surveyId, false, false, "")
        }

        collectWhenStarted(dashboardViewModel.taskNavigationEvent) { teamData ->
            val f = TeamDetailFragment.newInstance(
                teamId = teamData.first,
                teamName = teamData.second,
                teamType = teamData.third,
                isMyTeam = true,
                navigateToPage = TasksPage
            )
            openCallFragment(f)
        }

        collectWhenStarted(dashboardViewModel.joinRequestNavigationEvent) { teamId ->
            if (teamId.isNotEmpty()) {
                val f = TeamDetailFragment()
                val b = Bundle()
                b.putString("id", teamId)
                b.putBoolean("isMyTeam", true)
                b.putString("navigateToPage", JoinRequestsPage.id)
                f.arguments = b
                openCallFragment(f)
            }
        }

        collectWhenStarted(dashboardViewModel.challengeDialogEvent) { data ->
            challengeManager.showChallengeDialog(data)
        }

        collectWhenStarted(syncManager.syncStatus) { status ->
            if (status == lastSyncStatus) return@collectWhenStarted
            lastSyncStatus = status
            if (status is SyncManager.SyncStatus.Success) {
                updateLastSyncStatus()
            }
        }
    }

    private fun initViews() {
        binding = ActivityDashboardBinding.inflate(layoutInflater)
        setContentView(binding.root)
        EdgeToEdgeUtils.setupEdgeToEdgeWithKeyboard(
            this, window.decorView, lightStatusBar = false,
            statusBarColor = MaterialColors.getColor(binding.myToolbar, androidx.appcompat.R.attr.colorPrimary)
        )
        setupUI(binding.activityDashboardParentLayout, this@DashboardActivity)
        setSupportActionBar(binding.myToolbar)
        supportActionBar?.setDisplayHomeAsUpEnabled(false)
        supportActionBar?.setTitle(R.string.app_project_name)
        binding.myToolbar.setTitleTextColor(Color.WHITE)
        binding.myToolbar.setSubtitleTextColor(Color.WHITE)
        navigationView = binding.topBarNavigation
        navigationView.labelVisibilityMode = NavigationBarView.LABEL_VISIBILITY_LABELED
        binding.appBarBell.bellToolbar.inflateMenu(R.menu.menu_bell_dashboard)
        tl = findViewById(R.id.tab_layout)
        onGlobalLayoutListener = ViewTreeObserver.OnGlobalLayoutListener { topBarVisible() }
        binding.root.viewTreeObserver.addOnGlobalLayoutListener(onGlobalLayoutListener)
        binding.appBarBell.ivSetting.setOnClickListener {
            startActivity(Intent(this, SettingsActivity::class.java))
        }
        binding.dashboardSyncNow.setOnClickListener {
            logSyncInSharedPrefs()
        }
    }

    private fun updateAppTitle() {
        try {
            val userProfileModel = user
            if (userProfileModel != null) {
                val communityName = prefData.getCommunityName()
                binding.appBarBell.appTitleName.text = if (user?.planetCode == "") {
                    "${getString(R.string.planet)} $communityName"
                } else {
                    "${getString(R.string.planet)} ${user?.planetCode}"
                }
            } else {
                binding.appBarBell.appTitleName.text = getString(R.string.app_project_name)
            }
        } catch (err: Exception) {
            throw RuntimeException(err)
        }
    }

    private fun handleGuestAccess(): Boolean {
        if (user != null && user?.rolesList?.isEmpty() == true && user?.userAdmin != true) {
            navigationView.visibility = View.GONE
            openCallFragment(InactiveDashboardFragment(), "Dashboard")
            return true
        }
        navigationView.setOnItemSelectedListener(this)
        val isTopBarVisible = user?.isShowTopbar == true
        navigationView.visibility = if (isTopBarVisible) {
            View.VISIBLE
        } else {
            View.GONE
        }
        return false
    }

    private fun setupNavigation() {
        headerResult = accountHeader
        createDrawer()
        backStackListener = FragmentManager.OnBackStackChangedListener {
            selectDrawerItemForShownFragment()
            syncTopTab()
        }
        
        selectDrawerItemForShownFragment()
        backStackListener?.let { supportFragmentManager.addOnBackStackChangedListener(it) }
        result?.actionBarDrawerToggle?.isDrawerIndicatorEnabled = true
        dl = result?.drawerLayout
        dl?.addDrawerListener(object : DrawerLayout.SimpleDrawerListener() {
            override fun onDrawerStateChanged(newState: Int) {
                super.onDrawerStateChanged(newState)
                result?.recyclerView?.scrollToPosition(0)
            }

            override fun onDrawerClosed(drawerView: View) {
                super.onDrawerClosed(drawerView)
                result?.recyclerView?.scrollToPosition(0)
            }

            override fun onDrawerOpened(drawerView: View) {
                super.onDrawerOpened(drawerView)
                result?.recyclerView?.scrollToPosition(0)
            }
        })
        topbarSetting()

        if (isFirstLaunch) {
            lifecycleScope.launch {
                delay(50.milliseconds)
                val state = dashboardViewModel.getGuestVisitState(user?.id).await()
                if (state.shouldAutoOpenDrawer &&
                    resources.configuration.orientation == Configuration.ORIENTATION_PORTRAIT
                ) {
                    result?.recyclerView?.scrollToPosition(0)
                    result?.openDrawer()
                }
            }
        }
    }

    private fun handleInitialFragment() {
        var fragmentToOpen = intent?.getStringExtra("fragmentToOpen")
        var contentId = intent?.getStringExtra("contentId")

        if (fragmentToOpen == null) {
            val pendingSection = prefData.getRawString(OnboardingActivity.DEEP_LINK_SECTION_KEY)
            if (pendingSection.isNotEmpty()) {
                fragmentToOpen = pendingSection
                contentId = prefData.getRawString(OnboardingActivity.DEEP_LINK_ID_KEY).ifEmpty { null }
                prefData.removeKey(OnboardingActivity.DEEP_LINK_SECTION_KEY)
                prefData.removeKey(OnboardingActivity.DEEP_LINK_ID_KEY)
            }
        }

        when (fragmentToOpen) {
            "feedbackList" -> openMyFragment(FeedbackListFragment())
            "courses" -> openCallFragment(CoursesFragment())
            "resources" -> openCallFragment(ResourcesFragment())
            "teams" -> openCallFragment(TeamFragment())
            "surveys" -> openCallFragment(SurveyFragment())
            else -> {
                openCallFragment(BellDashboardFragment())
                binding.appBarBell.bellToolbar.visibility = View.VISIBLE
            }
        }
    }

    private fun setupToolbarActions() {
        binding.appBarBell.ivSync.setOnClickListener { logSyncInSharedPrefs() }
        binding.appBarBell.imgLogo.setOnClickListener {
            result?.recyclerView?.scrollToPosition(0)
            result?.openDrawer()
        }
        binding.appBarBell.bellToolbar.setOnMenuItemClickListener { item ->
            if (item.itemId in staysOnScreenToolbarActions) {
                handleToolbarMenuItem(item.itemId)
            } else {
                confirmLeavingUnfinishedAttempt { handleToolbarMenuItem(item.itemId) }
            }
            true
        }
    }

    private val staysOnScreenToolbarActions = setOf(
        R.id.action_sync, R.id.action_settings, R.id.change_language, R.id.action_theme
    )

    private fun handleToolbarMenuItem(itemId: Int) {
        when (itemId) {
            R.id.action_chat -> {
                if (user?.id?.startsWith("guest") == false) {
                    openCallFragment(
                        ChatHistoryFragment(),
                        ChatHistoryFragment::class.java.simpleName
                    )
                } else {
                    guestDialog(this)
                }
            }
            R.id.action_sync -> logSyncInSharedPrefs()
            R.id.action_feedback -> {
                if (user?.id?.startsWith("guest") == false) {
                    val current = supportFragmentManager.findFragmentById(R.id.fragment_container)
                    if (current !is FeedbackListFragment) {
                        feedbackState = FeedbackStateResolver.stateFor(current)
                    }
                    openCallFragment(
                        FeedbackListFragment(),
                        FeedbackListFragment::class.java.simpleName
                    )
                } else {
                    guestDialog(this)
                }
            }
            R.id.action_settings -> startActivity(Intent(this@DashboardActivity, SettingsActivity::class.java))
            R.id.action_disclaimer -> openCallFragment(DisclaimerFragment(), DisclaimerFragment::class.java.simpleName)
            R.id.action_about -> openCallFragment(AboutFragment(), AboutFragment::class.java.simpleName)
            R.id.action_logout -> logout()
            R.id.change_language -> SettingsActivity.SettingFragment.languageChanger(this)
            R.id.action_theme -> showThemeModePicker(this, themeManager)
            else -> {}
        }
    }

    internal fun isAtRootDashboard(): Boolean {
        val currentFrag = supportFragmentManager.findFragmentById(R.id.fragment_container)
        return isRootDashboardFragment(currentFrag)
    }

    private fun addBackPressCallback() {
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                when {
                    result?.isDrawerOpen == true -> result?.closeDrawer()
                    supportFragmentManager.backStackEntryCount > 0 && !isAtRootDashboard() ->
                        confirmLeavingUnfinishedAttempt { FragmentNavigator.popBackStack(supportFragmentManager) }
                    else -> promptLogout()
                }
            }
        })
    }

    private fun promptLogout() {
        if (exitSnackbar?.isShown == true) {
            exitSnackbar?.dismiss()
            logout()
            return
        }
        exitSnackbar = Snackbar.make(binding.root, getString(R.string.press_back_again_to_logout), 2000)
            .setAction(getString(R.string.menu_logout)) { logout() }
        exitSnackbar?.show()
    }

    private fun handleNotificationIntent(intent: Intent?) {
        val fromNotification = intent?.getBooleanExtra("from_notification", false) ?: false
        if (fromNotification) {
            val notificationType = intent.getStringExtra("notification_type")
            val notificationId = intent.getStringExtra("notification_id")

            notificationId?.let {
                notificationManager?.clearNotification(it)
                markDatabaseNotificationAsRead(it)
            }

            when (notificationType) {
                NotificationUtils.TYPE_SURVEY -> {
                    val surveyId = intent.getStringExtra("surveyId")
                    if (surveyId != null) {
                        openCallFragment(SurveyFragment().apply {
                            arguments = Bundle().apply {
                                putString("surveyId", surveyId)
                            }
                        })
                    } else {
                        openNotificationsList(user?.id ?: "")
                    }
                }
                NotificationUtils.TYPE_TASK -> {
                    val taskId = intent.getStringExtra("taskId")
                    if (taskId != null) {
                        openMyFragment(TeamFragment().apply {
                            arguments = Bundle().apply {
                                putString("taskId", taskId)
                            }
                        })
                    } else {
                        openNotificationsList(user?.id ?: "")
                    }
                }
                NotificationUtils.TYPE_STORAGE -> {
                    startActivity(SettingsActivity.storageBreakdownIntent(this))
                }
                NotificationUtils.TYPE_JOIN_REQUEST -> {
                    val teamName = intent.getStringExtra("teamName")
                    openMyFragment(TeamFragment().apply {
                        arguments = Bundle().apply {
                            teamName?.let { putString("teamName", it) }
                        }
                    })
                }
                else -> {
                    openNotificationsList(user?.id ?: "")
                }
            }
        }

        if (intent?.getBooleanExtra("auto_navigate", false) == true) {
            isFromNotificationAction = true
            result?.closeDrawer()
            
            val notificationType = intent.getStringExtra("notification_type")
            val relatedId = intent.getStringExtra("related_id")
            
            when (notificationType) {
                NotificationUtils.TYPE_SURVEY -> {
                    lifecycleScope.launch {
                        handleSurveyNavigation(relatedId)
                    }
                }
                NotificationUtils.TYPE_TASK -> {
                    lifecycleScope.launch {
                        handleTaskNavigation(relatedId)
                    }
                }
                NotificationUtils.TYPE_JOIN_REQUEST -> {
                    lifecycleScope.launch {
                        handleJoinRequestNavigation(relatedId)
                    }
                }
                NotificationUtils.TYPE_RESOURCE -> {
                    openCallFragment(ResourcesFragment(), "Resources")
                }
            }

            binding.root.post { isFromNotificationAction = false }
        }
    }
    
    private fun handleSurveyNavigation(surveyId: String?) {
        if (surveyId != null) {
            dashboardViewModel.handleSurveyNavigation(surveyId)
        }
    }
    
    private fun handleTaskNavigation(taskId: String?) {
        if (taskId != null) {
            dashboardViewModel.handleTaskNavigation(taskId)
        }
    }

    private fun handleJoinRequestNavigation(requestId: String?) {
        if (requestId != null) {
            val actualJoinRequestId = if (requestId.startsWith("join_request_")) {
                requestId.removePrefix("join_request_")
            } else {
                requestId
            }

            dashboardViewModel.handleJoinRequestNavigation(actualJoinRequestId)
        }
    }

    private fun refreshNotificationsWithRetry(userId: String, maxRetries: Int = 2) {
        dashboardViewModel.refreshNotificationsWithRetry(userId, maxRetries)
    }

    private fun setupDashboardDataObserver() {
        collectWhenStarted(dashboardViewModel.dashboardDataFlow(user?.id)) {
            onRealmDataChange()
        }
    }

    private fun updateLastSyncStatus() {
        val isLandscape = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        binding.dashboardSyncBanner.visibility = if (isLandscape) View.GONE else View.VISIBLE
        if (isLandscape) return

        val lastSyncMillis = prefData.getLastSync()
        val timeText = if (lastSyncMillis <= 0L) {
            getString(R.string.last_synced_never)
        } else {
            TimeUtils.getRelativeTime(this, lastSyncMillis, timeProvider)
        }
        binding.dashboardLastSyncStatus.text = getString(R.string.dashboard_sync_status, timeText)
    }

    private fun startLastSyncStatusTicker() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.RESUMED) {
                launch { prefData.lastSyncFlow().collect { updateLastSyncStatus() } }
                while (true) {
                    delay(LAST_SYNC_STATUS_REFRESH_INTERVAL_MS.milliseconds)
                    updateLastSyncStatus()
                }
            }
        }
    }

    private fun onRealmDataChange() {
        if (notificationsShownThisSession) {
            val currentTime = SystemClock.elapsedRealtime()
            if (currentTime - lastNotificationCheckTime > notificationCheckThrottleMs) {
                lastNotificationCheckTime = currentTime
                lifecycleScope.launch { dashboardViewModel.checkAndCreateNewNotifications(user?.id, user?.isManager() == true) }
            }
        }
    }

    private fun registerSystemNotificationReceiver() {
        if (systemNotificationReceiver != null) return
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                val pendingResult = goAsync()
                lifecycleScope.launch {
                    try {
                        kotlinx.coroutines.withTimeout(10000.milliseconds) {
                            if (intent?.action == "org.ole.planet.myplanet.NOTIFICATION_READ_FROM_SYSTEM") {
                                val userId = user?.id
                                if (userId != null) {
                                    val fragment = supportFragmentManager.findFragmentById(R.id.fragment_container)
                                    if (fragment is NotificationsFragment) {
                                        withContext(dispatcherProvider.main) {
                                            fragment.view?.post {
                                                fragment.refreshNotificationsList()
                                            }
                                        }
                                    } else {
                                        delay(300.milliseconds)
                                        refreshNotificationsWithRetry(userId)
                                    }
                                } else {
                                    Log.w(TAG, "SystemNotificationReceiver: User ID is null")
                                }
                            }
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Log.w(TAG, "systemNotificationReceiver failed", e)
                    } finally {
                        pendingResult.finish()
                    }
                }
            }
        }

        val filter = IntentFilter("org.ole.planet.myplanet.NOTIFICATION_READ_FROM_SYSTEM")
        try {
            if (Build.VERSION.SDK_INT >= 33) {
                registerReceiver(receiver, filter, RECEIVER_NOT_EXPORTED)
            } else {
                @Suppress("UnspecifiedRegisterReceiverFlag")
                registerReceiver(receiver, filter)
            }
            systemNotificationReceiver = receiver
        } catch (e: IllegalArgumentException) {
            Log.w(TAG, "registerSystemNotificationReceiver failed", e)
        }
    }

    private fun unregisterSystemNotificationReceiver() {
        val receiver = systemNotificationReceiver ?: return
        systemNotificationReceiver = null
        try {
            unregisterReceiver(receiver)
        } catch (e: IllegalArgumentException) {
            Log.w(TAG, "unregisterSystemNotificationReceiver failed", e)
        }
    }

    private fun checkIfShouldShowNotifications() {
        val fromLogin = intent.getBooleanExtra("from_login", false)
        if (fromLogin || !notificationsShownThisSession) {
            notificationsShownThisSession = true
            lifecycleScope.launch {
                delay(1000.milliseconds)
                dashboardViewModel.checkAndCreateNewNotifications(user?.id, user?.isManager() == true)
            }
        }
    }

    private fun markDatabaseNotificationAsRead(notificationId: String) {
        dashboardViewModel.markNotificationAsRead(notificationId, user?.id)
    }

    private fun openNotificationsList(userId: String) {
        val fragment = NotificationsFragment().apply {
            arguments = Bundle().apply {
                putString("userId", userId)
                putBoolean("isAdmin", user?.isManager() == true)
            }
            setNotificationUpdateListener(this@DashboardActivity)
        }
        openCallFragment(fragment)
    }

    override fun onNotificationCountUpdated(unreadCount: Int) {
        dashboardViewModel.setUnreadNotifications(unreadCount)
    }

    private fun updateNotificationBadge(count: Int, onClickListener: View.OnClickListener) {
        val menuItem = binding.appBarBell.bellToolbar.menu.findItem(R.id.action_notifications)
        val actionView = menuItem.actionView
        val smsCountTxt = actionView?.findViewById<TextView>(R.id.notification_badge)
        smsCountTxt?.text = "$count"
        smsCountTxt?.visibility = if (count > 0) View.VISIBLE else View.GONE
        val label = getString(R.string.notifications)
        actionView?.contentDescription = if (count > 0) "$label, $count" else label
        actionView?.setOnClickListener(onClickListener)
    }

    fun refreshChatHistory() {
        val fragment = supportFragmentManager.findFragmentById(R.id.fragment_container)
        if (fragment is ChatHistoryFragment) {
            fragment.refreshChatHistory()
        }
    }

    private fun checkUser() {
        if (user == null) {
            toast(this, getString(R.string.session_expired))
            logout()
            return
        }
        lifecycleScope.launch {
            val state = dashboardViewModel.getGuestVisitState(user?.id).await()
            val bannerMessageRes = state.bannerMessageRes
            when {
                state.shouldShowTrialEndedDialog -> showGuestDialog()
                bannerMessageRes != null -> showBanner(bannerMessageRes)
            }
        }
    }

    private fun showBanner(@StringRes messageRes: Int) {
        val container = binding.bannerContainer
        container.removeAllViews()

        val bannerBinding = BannerOfflineVisitWarningBinding.inflate(layoutInflater, container, true)
        bannerBinding.bannerMessage.text = getString(messageRes)
        bannerBinding.bannerClose.setOnClickListener {
            binding.bannerContainer.removeAllViews()
        }
    }

    private fun showGuestDialog() {
        val builder = AlertDialog.Builder(this, R.style.AlertDialogTheme)
        builder.setTitle(getString(R.string.become_a_member))
            builder.setMessage(getString(R.string.trial_period_ended))
            builder.setCancelable(false)
            builder.setPositiveButton(getString(R.string.become_a_member), null)
            builder.setNegativeButton(getString(R.string.menu_logout), null)
            val dialog = builder.create()
            dialog.show()
            val becomeMember = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
            val logout = dialog.getButton(AlertDialog.BUTTON_NEGATIVE)
            becomeMember.contentDescription = getString(R.string.confirm_membership)
            logout.contentDescription = getString(R.string.menu_logout)
            becomeMember.setOnClickListener {
                lifecycleScope.launch {
                    val intent = Intent(this@DashboardActivity, LearnerRegistrationActivity::class.java)
                    intent.putExtra("username", profileDbHandler.getUserModel()?.name)
                    intent.putExtra("guest", true)
                    setResult(RESULT_OK, intent)
                    startActivity(intent)
                }
            }
            logout.setOnClickListener {
                dialog.dismiss()
                logout()
            }
    }

    private fun topBarVisible() {
        val tabLayout = tl ?: return
        val isLandscape = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE

        tabLayout.visibility = if (isLandscape) {
            View.VISIBLE
        } else {
            View.GONE
        }
        binding.appBarBell.appTitleName.visibility = if (isLandscape) View.GONE else View.VISIBLE
    }

    private fun topbarSetting() {
        UITheme()
        val tabLayout = findViewById<TabLayout>(R.id.tab_layout)
        tabSelectedListener = object : OnTabSelectedListener {
            override fun onTabSelected(tab: TabLayout.Tab) {
                if (!syncingTopTab) onTopTabClicked(tab.position)
            }

            override fun onTabUnselected(tab: TabLayout.Tab) {}
            override fun onTabReselected(tab: TabLayout.Tab) {
                if (!syncingTopTab) onTopTabClicked(tab.position)
            }
        }
        tabLayout.addOnTabSelectedListener(tabSelectedListener)
        for (i in 0 until tabLayout.tabCount) {
            val customTabBinding = CustomTabBinding.inflate(LayoutInflater.from(this))
            val title = customTabBinding.title
            val icon = customTabBinding.icon
            title.text = tabLayout.getTabAt(i)?.text
            icon.setImageResource(R.drawable.ic_home)
            icon.setImageDrawable(tabLayout.getTabAt(i)?.icon)
            tabLayout.getTabAt(i)?.customView = customTabBinding.root
        }
        tabLayout.isTabIndicatorFullWidth = false
    }

    private fun onTopTabClicked(position: Int) {
        confirmLeavingUnfinishedAttempt(onStay = { syncTopTab() }) { onClickTabItems(position) }
    }

    private fun topTabFor(fragment: Fragment?): Int? = when (fragment) {
        is BellDashboardFragment -> 0
        is ResourcesFragment, is ResourceDetailFragment -> 1
        is CoursesFragment, is TakeCourseFragment -> 2
        is TeamFragment -> if (fragment.arguments?.getString("type") == "enterprise") 4 else 3
        is TeamDetailFragment -> if (fragment.arguments?.getString("teamType") == "enterprise") 4 else 3
        is CommunityTabFragment -> 5
        else -> null
    }

    private fun syncTopTab() {
        val tabLayout = tl ?: return
        val tab = topTabFor(supportFragmentManager.findFragmentById(R.id.fragment_container))
            ?.let { tabLayout.getTabAt(it) }

        val indicator = topTabIndicator ?: tabLayout.tabSelectedIndicator.also { topTabIndicator = it }
        tabLayout.setSelectedTabIndicator(if (tab == null) null else indicator)
        if (tab != null && tab.isSelected) return
        syncingTopTab = true
        tabLayout.selectTab(tab)
        syncingTopTab = false
    }

    private fun UITheme() {
        binding.appBarBell.bellToolbar.visibility = View.VISIBLE
        binding.myToolbar.visibility = View.GONE
        navigationView.visibility = View.GONE
    }

    private val accountHeader: AccountHeader
        get() {
            val displayMetrics = resources.displayMetrics
            val density = displayMetrics.density
            val isLandscape = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
            val statusBarHeight = ViewCompat.getRootWindowInsets(binding.root)
                ?.getInsets(WindowInsetsCompat.Type.systemBars())?.top
                ?: ceil(25 * density).toInt()
            val paddingHorizontalDp = 16
            val paddingVerticalDp = if (isLandscape) 8 else 16
            val headerHeightDp = if (isLandscape) 120 else 160
            val header = AccountHeaderBuilder()
                .withActivity(this@DashboardActivity)
                .withTextColor(ContextCompat.getColor(this, R.color.bg_white))
                .withHeaderBackground(R.drawable.ole_logo)
                .withHeaderBackgroundScaleType(ImageView.ScaleType.FIT_CENTER)
                .withDividerBelowHeader(false)
                .withTranslucentStatusBar(false)
                .withHeightDp(headerHeightDp + (statusBarHeight / density).toInt())
                .build()
            val headerBackground = header.headerBackgroundView
            headerBackground.scaleType = ImageView.ScaleType.FIT_CENTER
            headerBackground.setPadding(
                (paddingHorizontalDp * density).toInt(),
                statusBarHeight + (paddingVerticalDp * density).toInt(),
                (paddingHorizontalDp * density).toInt(),
                (paddingVerticalDp * density).toInt()
            )
            val isDarkMode = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
            if (isDarkMode) {
                headerBackground.clearColorFilter()
            } else {
                headerBackground.setColorFilter(
                    ContextCompat.getColor(this, R.color.md_white_1000),
                    PorterDuff.Mode.SRC_IN
                )
            }
            return header
        }

    private fun selectDrawerItemForShownFragment() {
        val frag = supportFragmentManager.findFragmentById(R.id.fragment_container)
        val idToSelect = when (frag) {
            is BellDashboardFragment -> 0L
            is ResourcesFragment -> {
                val isMy = frag.arguments?.getBoolean("isMyCourseLib", false) == true
                if (isMy) 1L else 3L
            }
            is CoursesFragment -> {
                val isMy = frag.arguments?.getBoolean("isMyCourseLib", false) == true
                if (isMy) 2L else 4L
            }
            is TeamFragment -> {
                val isDashboard = frag.arguments?.getBoolean("fromDashboard", false) == true
                val isEnterprise = frag.arguments?.getString("type") == "enterprise"
                if (isDashboard) 0L else if (isEnterprise) 6L else 5L
            }
            is TeamDetailFragment -> if (frag.arguments?.getString("teamType") == "enterprise") 6L else 5L
            is ResourceDetailFragment -> openedFromMyList(MY_LIBRARY_TAGS, myItem = 1L, allItem = 3L)
            is TakeCourseFragment -> openedFromMyList(MY_COURSES_TAGS, myItem = 2L, allItem = 4L)
            is CommunityTabFragment -> 7L
            is SurveyFragment -> 8L
            else -> null
        }
        if (idToSelect != null) result?.setSelection(idToSelect, false) else result?.deselect()
    }

    private fun openedFromMyList(listTags: Pair<Set<String>, Set<String>>, myItem: Long, allItem: Long): Long {
        val (myListTags, allListTags) = listTags
        val fm = supportFragmentManager
        for (i in fm.backStackEntryCount - 1 downTo 0) {
            when (fm.getBackStackEntryAt(i).name) {
                in myListTags -> return myItem
                in allListTags -> return allItem
            }
        }
        return allItem
    }

    private fun createDrawer() {
        val statusBarHeight = ViewCompat.getRootWindowInsets(binding.root)
            ?.getInsets(WindowInsetsCompat.Type.systemBars())?.top
            ?: ceil(25 * resources.displayMetrics.density).toInt()

        val headerHeight = 160 + (statusBarHeight / resources.displayMetrics.density).toInt()
        val dimenHolder = DimenHolder.fromDp(headerHeight)

        result = headerResult?.let {
            DrawerBuilder().withActivity(this).withFullscreen(true).withTranslucentStatusBar(true).withTranslucentNavigationBar(true)
                .withSliderBackgroundColor(ContextCompat.getColor(this, R.color.colorPrimary))
                .withToolbar(binding.myToolbar)
                .withAccountHeader(it).withHeaderHeight(dimenHolder)
                .addDrawerItems(*drawerItems).addStickyDrawerItems(*drawerItemsFooter)
                .withOnDrawerItemClickListener { _: View?, _: Int, drawerItem: IDrawerItem<*, *>? ->
                    if (drawerItem != null) {
                        confirmLeavingUnfinishedAttempt {
                            result?.setSelection(drawerItem.identifier, false)
                            menuAction((drawerItem as Nameable<*>).name.textRes)
                            result?.recyclerView?.scrollToPosition(0)
                        }
                    }
                    false
                }.withDrawerWidthDp(200).build()
        }
        result?.stickyFooter?.setBackgroundColor(ContextCompat.getColor(this, R.color.colorPrimary))
    }

    private fun menuAction(selectedMenuId: Int) {
        handleDrawerSelection(selectedMenuId)
    }

    private fun handleDrawerSelection(selectedMenuId: Int) {
        when (selectedMenuId) {
            R.string.menu_myplanet -> openCallFragment(BellDashboardFragment())
            R.string.menu_library -> openCallFragment(ResourcesFragment())
            R.string.menu_surveys -> openCallFragment(SurveyFragment())
            R.string.menu_courses -> openCallFragment(CoursesFragment())
            R.string.menu_community -> openCallFragment(CommunityTabFragment())
            R.string.txt_myLibrary -> {
                if (user?.id?.startsWith("guest") == true) {
                    guestDialog(this)
                } else {
                    openMyFragment(ResourcesFragment())
                }
            }
            R.string.team -> openMyFragment(TeamFragment().apply {
                arguments = Bundle().apply {
                    putBoolean("fromDashboard", false)
                }
            })
            R.string.txt_myCourses -> {
                if (user?.id?.startsWith("guest") == true) {
                    guestDialog(this)
                } else {
                    openMyFragment(CoursesFragment())
                }
            }
            R.string.enterprises -> openEnterpriseFragment()
            R.string.menu_logout -> logout()
            else -> openCallFragment(BellDashboardFragment())
        }
    }

    override fun openMyFragment(f: Fragment) {
        val fragmentName = f::class.java.simpleName
        var tag = "My$fragmentName"
        val isDashboard = f.arguments?.getBoolean("fromDashboard", false) == true
        if(tag != "MyTeamFragment") {
            val b = Bundle()
            b.putBoolean("isMyCourseLib", true)
            f.arguments = b
        }
        if (isDashboard) {
            tag = "MyTeamDashboardFragment"
        }
        when (tag) {
            "MyCoursesFragment" -> result?.setSelection(2, false)
            "MyResourcesFragment" -> result?.setSelection(1, false)
            "MyTeamDashboardFragment" -> result?.setSelection(0, false)
            "MyTeamFragment" ->  result?.setSelection(5, false)
            else -> {
                result?.setSelection(0, false)
            }
        }
        openCallFragment(f, tag)
    }

    override fun onDestroy() {
        val tabLayout = findViewById<TabLayout>(R.id.tab_layout)
        if (::tabSelectedListener.isInitialized) {
            tabLayout.removeOnTabSelectedListener(tabSelectedListener)
        }

        if (::binding.isInitialized) {
            onGlobalLayoutListener?.let {
                binding.root.viewTreeObserver.removeOnGlobalLayoutListener(it)
            }
        }

        backStackListener?.let { supportFragmentManager.removeOnBackStackChangedListener(it) }

        unregisterSystemNotificationReceiver()

        super.onDestroy()
    }

    override fun openCallFragment(f: Fragment) {
        val id = f.arguments?.getString("id")
        val tag = if (id != null) "${f::class.java.simpleName}_$id" else f::class.java.simpleName
        openCallFragment(f, tag)
    }

    override fun openLibraryDetailFragment(library: MyLibrary?) {
        val f: Fragment = ResourceDetailFragment()
        val b = Bundle()
        b.putString("libraryId", library?.resourceId)
        f.arguments = b
        openCallFragment(f)
    }

    override fun sendSurvey(current: StepExam?) {
        val f = SendSurveyFragment()
        val b = Bundle()
        b.putString("surveyId", current?.id)
        f.arguments = b
        f.show(supportFragmentManager, "")
    }

    private val drawerItems: Array<IDrawerItem<*, *>>
        get() {
            val menuImageList = ArrayList<Drawable>()
            ResourcesCompat.getDrawable(resources, R.drawable.myplanet, null)?.let { menuImageList.add(it) }
            ResourcesCompat.getDrawable(resources, R.drawable.ourlibrary, null)?.let { menuImageList.add(it) }
            ResourcesCompat.getDrawable(resources, R.drawable.ourcourses, null)?.let { menuImageList.add(it) }
            ResourcesCompat.getDrawable(resources, R.drawable.mylibrary, null)?.let { menuImageList.add(it) }
            ResourcesCompat.getDrawable(resources, R.drawable.mycourses, null)?.let { menuImageList.add(it) }
            ResourcesCompat.getDrawable(resources, R.drawable.team, null)?.let { menuImageList.add(it) }
            ResourcesCompat.getDrawable(resources, R.drawable.business, null)?.let { menuImageList.add(it) }
            ResourcesCompat.getDrawable(resources, R.drawable.community, null)?.let { menuImageList.add(it) }
            ResourcesCompat.getDrawable(resources, R.drawable.survey, null)?.let { menuImageList.add(it) }
            return arrayOf(
                changeUX(R.string.menu_myplanet, menuImageList[0]).withIdentifier(0),
                changeUX(R.string.txt_myLibrary, menuImageList[1]).withIdentifier(1),
                changeUX(R.string.txt_myCourses, menuImageList[2]).withIdentifier(2),
                changeUX(R.string.menu_library, menuImageList[3]).withIdentifier(3),
                changeUX(R.string.menu_courses, menuImageList[4]).withIdentifier(4),
                changeUX(R.string.team, menuImageList[5]).withIdentifier(5),
                changeUX(R.string.enterprises, menuImageList[6]).withIdentifier(6),
                changeUX(R.string.menu_community, menuImageList[7]).withIdentifier(7),
                changeUX(R.string.menu_surveys, menuImageList[8]).withIdentifier(8)
            )
        }

    private val drawerItemsFooter: Array<IDrawerItem<*, *>>
        get() {
            val menuImageListFooter = ArrayList<Drawable>()
            ResourcesCompat.getDrawable(resources, R.drawable.logout, null)?.let { menuImageListFooter.add(it) }
            return arrayOf(changeUX(R.string.menu_logout, menuImageListFooter[0]))
        }

    private fun changeUX(iconText: Int, drawable: Drawable?): PrimaryDrawerItem {
        return PrimaryDrawerItem().withName(iconText)
            .withIcon(drawable)
            .withTextColor(ContextCompat.getColor(this, R.color.textColorPrimary))
            .withSelectedTextColor(ContextCompat.getColor(this, R.color.textColorPrimary))
            .withIconColor(ContextCompat.getColor(this, R.color.textColorPrimary))
            .withSelectedIconColor(ContextCompat.getColor(this, R.color.textColorPrimary))
            .withSelectedColor(ContextCompat.getColor(this, R.color.drawer_item_selected_bg))
            .withIconTintingEnabled(true)
    }

    override fun onNavigationItemSelected(item: MenuItem): Boolean {
        var navigatedNow = false
        confirmLeavingUnfinishedAttempt {
            navigatedNow = true
            item.isChecked = true
            navigateToBottomNavItem(item)
        }
        return navigatedNow
    }

    private fun navigateToBottomNavItem(item: MenuItem) {
        when (item.itemId) {
            R.id.menu_library -> {
                openCallFragment(ResourcesFragment())
            }
            R.id.menu_courses -> {
                openCallFragment(CoursesFragment())
            }
            R.id.menu_mycourses -> {
                if (user?.id?.startsWith("guest") == true) {
                    guestDialog(this)
                } else {
                    openMyFragment(CoursesFragment())
                }
            }
            R.id.menu_mylibrary -> {
                if (user?.id?.startsWith("guest") == true) {
                    guestDialog(this)
                } else {
                    openMyFragment(ResourcesFragment())
                }
            }
            R.id.menu_enterprises -> {
                openEnterpriseFragment()
            }
            R.id.menu_home -> {
                openCallFragment(BellDashboardFragment())
            }
        }
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menuInflater.inflate(R.menu.menu_bell_dashboard, menu)
        return super.onCreateOptionsMenu(menu)
    }

    private fun promptForPermissionsAfterLogin() {
        askedForNotifications = requestNotificationPermissionOnce()
        if (!askedForNotifications) checkUsagesPermission()
    }

    override fun onResume() {
        super.onResume()
        if (!askedForNotifications && !isNotificationPromptPending()) checkNotificationPermissionStatus()
        updateLastSyncStatus()
        syncTopTab()
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleNotificationIntent(intent)

        if (intent?.action == "REFRESH_NOTIFICATION_BADGE") {
            val userId = user?.id
            if (userId != null) {
                dashboardViewModel.refreshNotificationsBadge(userId)
            }
        }
    }

    override fun onNotificationPermissionGranted() {
        super.onNotificationPermissionGranted()
        if (notificationsShownThisSession) {
            lifecycleScope.launch { dashboardViewModel.checkAndCreateNewNotifications(user?.id, user?.isManager() == true) }
        }
    }

    override fun onNotificationPermissionChanged(isEnabled: Boolean) {
        super.onNotificationPermissionChanged(isEnabled)
        if (!isEnabled) {
            showNotificationDisabledReminder()
        }
    }

    private fun showNotificationDisabledReminder() {
        if (!::binding.isInitialized) return

        val snackbar = Snackbar.make(binding.root,
            "Notifications are disabled. You might miss important updates.",
            Snackbar.LENGTH_LONG
        )
        snackbar.setAction("Enable") {
            ensureNotificationPermission(true)
        }
        snackbar.show()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(KEY_FEEDBACK_STATE, feedbackState)
    }

    companion object {
        private const val TAG = "DashboardActivity"
        private val DASHBOARD_TAGS = setOf("BellDashboardFragment", "dashboard")
        private val MY_LIBRARY_TAGS = (DASHBOARD_TAGS + "MyResourcesFragment") to setOf("ResourcesFragment", "library")
        private val MY_COURSES_TAGS = (DASHBOARD_TAGS + "MyCoursesFragment") to setOf("CoursesFragment", "course")
        private const val KEY_FEEDBACK_STATE = "feedback_state"
        const val MESSAGE_PROGRESS = "message_progress"
        var isFromNotificationAction = false
        private const val LAST_SYNC_STATUS_REFRESH_INTERVAL_MS = 60_000L

        fun isRootDashboardFragment(fragment: Fragment?): Boolean {
            return fragment == null || fragment is BellDashboardFragment || fragment is InactiveDashboardFragment
        }
    }
}
