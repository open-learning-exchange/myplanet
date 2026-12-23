package org.ole.planet.myplanet.ui.voices

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.util.Log
import android.view.LayoutInflater
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.Toast
import androidx.activity.result.ActivityResult
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import com.bumptech.glide.Glide
import com.google.gson.JsonObject
import dagger.hilt.android.AndroidEntryPoint
import java.io.File
import javax.inject.Inject
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.ole.planet.myplanet.R
import org.ole.planet.myplanet.callback.OnNewsItemClickListener
import org.ole.planet.myplanet.databinding.ActivityReplyBinding
import org.ole.planet.myplanet.model.News
import org.ole.planet.myplanet.model.UserEntity
import org.ole.planet.myplanet.repository.VoicesEditor
import org.ole.planet.myplanet.services.BroadcastService
import org.ole.planet.myplanet.services.UserSessionManager
import org.ole.planet.myplanet.services.VoicesLabelManager
import org.ole.planet.myplanet.ui.components.FragmentNavigator
import org.ole.planet.myplanet.utils.DispatcherProvider
import org.ole.planet.myplanet.utils.EdgeToEdgeUtils
import org.ole.planet.myplanet.utils.GsonUtils
import org.ole.planet.myplanet.utils.GsonUtils.getString
import org.ole.planet.myplanet.utils.TimeProvider
import org.ole.planet.myplanet.utils.VoiceImagePreparer

@AndroidEntryPoint
open class ReplyActivity : AppCompatActivity(), OnNewsItemClickListener {
    private lateinit var activityReplyBinding: ActivityReplyBinding
    var id: String? = null
    private lateinit var newsAdapter: VoicesAdapter
    var user: UserEntity? = null

    private val viewModel: ReplyViewModel by viewModels()
    private val voicesViewModel: VoicesViewModel by viewModels()
    
    @Inject
    lateinit var userSessionManager: UserSessionManager

    @Inject
    lateinit var dispatcherProvider: DispatcherProvider
    @Inject
    lateinit var timeProvider: TimeProvider
    @Inject
    lateinit var voicesEditor: VoicesEditor
    @Inject
    lateinit var broadcastService: BroadcastService
    @Inject
    lateinit var voiceSharer: VoiceSharer

    private lateinit var imageList: MutableList<String>
    private var llImage: ViewGroup? = null
    private var shareJob: Job? = null
    private lateinit var openFolderLauncher: ActivityResultLauncher<Intent>

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        activityReplyBinding = ActivityReplyBinding.inflate(layoutInflater)
        setContentView(activityReplyBinding.root)
        EdgeToEdgeUtils.setupEdgeToEdgeWithKeyboard(this, activityReplyBinding.root)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        supportActionBar?.setHomeButtonEnabled(true)
        title = "Reply"
        imageList = mutableListOf()
        id = intent.getStringExtra("id")
        activityReplyBinding.rvReply.layoutManager = LinearLayoutManager(this)
        activityReplyBinding.rvReply.isNestedScrollingEnabled = false
        showData(id)
        openFolderLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result: ActivityResult ->
            if (result.resultCode == RESULT_OK && result.data != null) {
                val url = result.data?.data
                handleImageSelection(url)
            }
        }
        val resultIntent = Intent().putExtra("newsId", id)
        setResult(Activity.RESULT_OK, resultIntent)
    }

    private fun showData(id: String?) {
        id ?: return
        lifecycleScope.launch {
            if (user == null) {
                user = userSessionManager.getUserModel()
            }
            val (news, list) = viewModel.getNewsWithReplies(id)
            viewModel.downloadReferencedResources(listOf(news) + list)
            if (!::newsAdapter.isInitialized) {
                val labelManager = VoicesLabelManager(
                    context = this@ReplyActivity,
                    scope = lifecycleScope,
                    dispatcherProvider = dispatcherProvider,
                    addLabelFn = { newsId, label -> voicesViewModel.addLabel(newsId, label) },
                    removeLabelFn = { newsId, label -> voicesViewModel.removeLabel(newsId, label) }
                )
                newsAdapter = VoicesAdapter(
                    context = this@ReplyActivity,
                    currentUser = user,
                    parentNews = news,
                    teamName = "",
                    teamId = null,
                    isTeamLeaderFn = { onResult -> onResult(false) },
                    getUserFn = { userId, onResult ->
                        lifecycleScope.launch {
                            val result = voicesViewModel.getUserById(userId)
                            onResult(result)
                        }
                    },
                    getReplyCountFn = { newsId, onResult ->
                        val job = lifecycleScope.launch {
                            val result = voicesViewModel.getReplyCount(newsId)
                            onResult(result)
                        }
                        return@VoicesAdapter { job.cancel() }
                    },
                    deletePostFn = { newsId ->
                        voicesViewModel.deletePost(newsId, "") {
                            newsAdapter.removePost(newsId)
                        }
                    },
                    shareNewsFn = { newsId, userId, planetCode, parentCode, teamName ->
                        voicesViewModel.shareNewsToCommunity(newsId, userId, planetCode, parentCode, teamName) { result ->
                            VoicesAdapterHelper.handleShareNewsResult(this@ReplyActivity, result)
                        }
                    },
                    getLibraryResourceFn = { resourceId, onResult ->
                        lifecycleScope.launch {
                            val result = voicesViewModel.getLibraryResource(resourceId)
                            onResult(result)
                        }
                    },
                    onEditAction = { action ->
                        lifecycleScope.launch { action() }
                    },
                    onAnimateTyping = VoicesAdapterHelper.createOnAnimateTyping(lifecycleScope, dispatcherProvider),
                    labelManager = labelManager,
                    voicesEditor = voicesEditor,
                    leadersList = voicesViewModel.getCommunityLeaders()
                )
                newsAdapter.setListener(this@ReplyActivity)
                newsAdapter.setFromLogin(intent.getBooleanExtra("fromLogin", false))
                newsAdapter.setNonTeamMember(intent.getBooleanExtra("nonTeamMember", false))
                newsAdapter.setImageList(imageList)
                activityReplyBinding.rvReply.adapter = newsAdapter
                VoicesAdapterHelper.refreshOnImageDownloads(this@ReplyActivity, broadcastService.events) { newsAdapter }
            } else {
                newsAdapter.updateParentNews(news)
            }
            newsAdapter.submitList(list)
        }
    }

    override fun onResume() {
        super.onResume()
        refreshData()

    }
    private fun refreshData() {
        id?.let { showData(it) }
    }

    override fun onDataChanged() {
        refreshData()
    }

    override fun showReply(news: News?, fromLogin: Boolean, nonTeamMember: Boolean) {
        startActivity(
            Intent(this, ReplyActivity::class.java).putExtra("id", news?.id)
                .putExtra("fromLogin", fromLogin)
                .putExtra("nonTeamMember", nonTeamMember)
        )
    }

    override fun addImage(llImage: ViewGroup?) {
        this.llImage = llImage
        val intent = Intent(Intent.ACTION_GET_CONTENT)
        intent.type = "image/*"
        openFolderLauncher.launch(Intent.createChooser(intent, "Select Image"))
    }

    override fun onNewsItemClick(news: News?) {}

    override fun onShareVoice(news: News, author: String?) {
        if (shareJob?.isActive == true) return
        shareJob = lifecycleScope.launch {
            voiceSharer.share(this@ReplyActivity, news, author)
        }
    }

    override fun onMemberSelected(userModel: UserEntity?) {
        lifecycleScope.launch {
            val fragment = VoicesActions.showMemberDetails(userModel) ?: return@launch
            FragmentNavigator.replaceFragment(
                supportFragmentManager,
                R.id.fragment_container,
                fragment,
                addToBackStack = true
            )
        }
    }

    override fun clearImages() {
        imageList.clear()
        llImage?.removeAllViews()
    }

    override fun getCurrentImageList(): List<String> {
        return imageList
    }

    override fun restoreImages(snapshot: List<String>) {
        imageList.retainAll(snapshot.toSet())
    }

    private fun handleImageSelection(url: Uri?) {
        if (url == null) {
            return
        }
        val appContext = applicationContext
        lifecycleScope.launch {
            val prepared = withContext(dispatcherProvider.io) {
                VoiceImagePreparer.prepare(appContext, url, timeProvider)
            }
            val path = when (prepared) {
                is VoiceImagePreparer.Result.Ready -> prepared.path
                VoiceImagePreparer.Result.GifTooLarge -> {
                    Toast.makeText(this@ReplyActivity, R.string.voice_image_gif_too_large, Toast.LENGTH_SHORT).show()
                    return@launch
                }
                VoiceImagePreparer.Result.Unreadable -> {
                    Toast.makeText(this@ReplyActivity, R.string.voice_image_unreadable, Toast.LENGTH_SHORT).show()
                    return@launch
                }
            }

            if (News.containsImagePath(imageList, path)) {
                Toast.makeText(this@ReplyActivity, R.string.image_already_added, Toast.LENGTH_SHORT).show()
                return@launch
            }

            imageList.add(News.createImageListEntry(path))

            try {
                showSelectedImages()
            } catch (e: Exception) {
                Log.w(TAG, "handleImageSelection failed", e)
            }
        }
    }

    private fun showSelectedImages() {
        llImage?.removeAllViews()
        llImage?.visibility = View.VISIBLE
        for (img in imageList) {
            val ob = GsonUtils.gson.fromJson(img, JsonObject::class.java)
            val inflater = LayoutInflater.from(this).inflate(R.layout.image_thumb, llImage, false)
            val imgView = inflater.findViewById<ImageView>(R.id.thumb)
            Glide.with(this)
                .load(File(getString("imageUrl", ob)))
                .placeholder(R.drawable.ic_loading)
                .error(R.drawable.ic_loading)
                .into(imgView)
            llImage?.addView(inflater)
        }
        newsAdapter.setImageList(imageList)
    }


    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        if (item.itemId == android.R.id.home) finish()
        return super.onOptionsItemSelected(item)
    }

    override fun onDestroy() {
        super.onDestroy()
    }

    companion object {
        private const val TAG = "ReplyActivity"
    }
}
