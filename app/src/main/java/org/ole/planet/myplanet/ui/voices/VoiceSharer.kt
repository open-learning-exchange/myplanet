package org.ole.planet.myplanet.ui.voices

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Log
import androidx.core.content.FileProvider
import java.io.File
import java.io.IOException
import java.util.UUID
import javax.inject.Inject
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.ole.planet.myplanet.R
import org.ole.planet.myplanet.model.DownloadResult
import org.ole.planet.myplanet.model.News
import org.ole.planet.myplanet.repository.DownloadRepository
import org.ole.planet.myplanet.services.SharedPrefManager
import org.ole.planet.myplanet.utils.DispatcherProvider
import org.ole.planet.myplanet.utils.FileUtils
import org.ole.planet.myplanet.utils.GsonUtils
import org.ole.planet.myplanet.utils.TimeProvider
import org.ole.planet.myplanet.utils.UrlUtils
import org.ole.planet.myplanet.utils.Utilities

class VoiceSharer @Inject constructor(
    private val downloadRepository: DownloadRepository,
    private val sharedPrefManager: SharedPrefManager,
    private val dispatcherProvider: DispatcherProvider,
    private val timeProvider: TimeProvider
) {
    private data class SharedImage(val name: String, val localFile: File?, val url: String?)

    suspend fun share(context: Context, news: News, author: String?) {
        val images = withContext(dispatcherProvider.io) { findImages(context, news) }
        if (images.any { it.localFile == null }) {
            Utilities.toast(context, context.getString(R.string.please_wait))
        }
        val uris = prepareImages(context, images)
        if (uris.size < images.size) {
            Utilities.toast(context, context.getString(R.string.share_voice_images_missing))
        }
        val intent = buildSendIntent(context, news, author, uris)
        context.startActivity(Intent.createChooser(intent, context.getString(R.string.share_voice)))
    }

    private fun buildSendIntent(context: Context, news: News, author: String?, images: List<Uri>): Intent {
        val serverName = sharedPrefManager.getCommunityName()
            .ifBlank { sharedPrefManager.getPlanetCode() }
            .ifBlank { context.getString(R.string.app_project_name) }
        val title = context.getString(R.string.share_voice_title, serverName)
        val linkLabel = context.getString(R.string.share_voice_link_label)
        val link = UrlUtils.getVoiceUrl(sharedPrefManager, news._id)

        return Intent(if (images.size > 1) Intent.ACTION_SEND_MULTIPLE else Intent.ACTION_SEND).apply {
            type = if (images.isEmpty()) "text/plain" else "image/*"
            putExtra(Intent.EXTRA_SUBJECT, title)
            putExtra(Intent.EXTRA_TITLE, title)
            putExtra(Intent.EXTRA_TEXT, VoiceShareFormatter.plainText(title, author, news.message, linkLabel, link))
            putExtra(Intent.EXTRA_HTML_TEXT, VoiceShareFormatter.html(title, author, news.message, linkLabel, link))
            if (images.isNotEmpty()) {
                if (images.size > 1) {
                    putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(images))
                } else {
                    putExtra(Intent.EXTRA_STREAM, images.first())
                }
                clipData = ClipData.newUri(context.contentResolver, title, images.first()).apply {
                    images.drop(1).forEach { addItem(ClipData.Item(it)) }
                }
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
        }
    }

    private fun findImages(context: Context, news: News): List<SharedImage> {
        news.preParse()
        val notUploaded = news.parsedImageUrls.orEmpty()
            .map { File(GsonUtils.getString("imageUrl", it)) }
            .filter { it.isFile }
            .map { SharedImage(it.name, it, null) }

        val attached = news.imagesArray.filter { it.isJsonObject }.map {
            GsonUtils.getString("resourceId", it.asJsonObject) to GsonUtils.getString("filename", it.asJsonObject)
        }
        val inline = VoicesAdapterHelper.inlineResourcePaths(news.message).map {
            it.substringBefore('/') to Uri.decode(it.substringAfter('/', ""))
        }
        val uploaded = (attached + inline).distinct()
            .filter { (resourceId, filename) -> isSafeName(resourceId) && isSafeName(filename) }
            .map { (resourceId, filename) ->
                val file = FileUtils.getExternalFilesDir(context)
                    ?.let { FileUtils.getLibraryFile(it, resourceId, filename) }
                    ?.takeIf { it.isFile && it.length() > 0 }
                SharedImage(filename, file, UrlUtils.getUrl(resourceId, Uri.encode(filename)))
            }
        return notUploaded + uploaded
    }

    private fun isSafeName(name: String): Boolean =
        name.isNotBlank() && name != "." && name != ".." && name.none { it == '/' || it == '\\' }

    private suspend fun prepareImages(context: Context, images: List<SharedImage>): List<Uri> {
        if (images.isEmpty()) return emptyList()
        return withContext(dispatcherProvider.io) {
            val root = File(context.cacheDir, SHARE_DIR)
            deleteOldShares(root)
            val shareDir = File(root, UUID.randomUUID().toString())
            coroutineScope {
                images.mapIndexed { index, image ->
                    async { prepareImage(image, File(shareDir, "$index/${image.name}")) }
                }.awaitAll()
            }.filterNotNull().map {
                FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", it)
            }
        }
    }

    private suspend fun prepareImage(image: SharedImage, target: File): File? {
        return try {
            target.parentFile?.mkdirs()
            if (image.localFile != null) {
                image.localFile.copyTo(target, overwrite = true)
            } else {
                withTimeoutOrNull(DOWNLOAD_TIMEOUT) { download(image.url.orEmpty(), target) }
            }
        } catch (e: IOException) {
            Log.w(TAG, "Could not attach ${image.name}", e)
            null
        }
    }

    private suspend fun download(url: String, target: File): File? {
        val result = downloadRepository.downloadFileResponse(url, UrlUtils.header, retryNetworkErrors = false)
        if (result !is DownloadResult.Success) return null
        runInterruptible {
            result.body.use { body ->
                target.outputStream().use { output -> body.byteStream().copyTo(output) }
            }
        }
        return target.takeIf { it.length() > 0 }
    }

    private fun deleteOldShares(root: File) {
        val cutoff = timeProvider.now() - SHARE_LIFETIME.inWholeMilliseconds
        root.listFiles()?.filter { it.lastModified() < cutoff }?.forEach { it.deleteRecursively() }
    }

    companion object {
        private const val TAG = "VoiceSharer"
        private const val SHARE_DIR = "shared_images"
        private val DOWNLOAD_TIMEOUT = 20.seconds
        private val SHARE_LIFETIME = 24.hours
    }
}
