package org.ole.planet.myplanet.utils

import android.app.Dialog
import android.content.Context
import android.graphics.Color
import android.view.LayoutInflater
import android.widget.ImageView
import android.widget.LinearLayout
import androidx.appcompat.app.AlertDialog
import androidx.core.graphics.drawable.toDrawable
import com.bumptech.glide.Glide
import com.bumptech.glide.load.engine.DiskCacheStrategy
import java.io.File
import java.lang.ref.WeakReference
import org.ole.planet.myplanet.R
import org.ole.planet.myplanet.databinding.DialogZoomableImageBinding

object ImageViewerUtils {
    private var activeDialog: WeakReference<Dialog>? = null

    private fun dismissActive() {
        runCatching { activeDialog?.get()?.takeIf { it.isShowing }?.dismiss() }
        activeDialog = null
    }

    fun showZoomableImage(context: Context, imagePath: String) {
        dismissActive()

        val dialog = Dialog(context, android.R.style.Theme_Black_NoTitleBar_Fullscreen)
        activeDialog = WeakReference(dialog)

        val binding = DialogZoomableImageBinding.inflate(LayoutInflater.from(context))

        dialog.setContentView(binding.root)
        EdgeToEdgeUtils.keepClearOfSystemBars(binding.closeButton)
        dialog.window?.setBackgroundDrawable(Color.BLACK.toDrawable())

        val request = Glide.with(binding.photoView.context)

        val isUrl = imagePath.startsWith("http://", ignoreCase = true) ||
                    imagePath.startsWith("https://", ignoreCase = true)

        val target = if (isUrl) {
            request.load(imagePath)
        } else {
            val file = File(imagePath)
            if (imagePath.endsWith(".gif", ignoreCase = true)) {
                request.asGif().load(file).error(request.asGif().load(imagePath))
            } else {
                request.load(file).error(request.load(imagePath))
            }
        }

        target.diskCacheStrategy(DiskCacheStrategy.ALL).fitCenter()
            .error(R.drawable.ic_loading).into(binding.photoView)

        binding.closeButton.setOnClickListener {
            dialog.dismiss()
        }

        dialog.setOnDismissListener {
            if (activeDialog?.get() === dialog) activeDialog = null
        }

        dialog.show()
    }

    fun showImages(context: Context, imagePaths: List<String>) {
        if (imagePaths.size == 1) {
            showZoomableImage(context, imagePaths.first())
            return
        }
        val size = (120 * context.resources.displayMetrics.density).toInt()
        val container = LinearLayout(context).apply { setPadding(size / 10, size / 10, size / 10, size / 10) }
        imagePaths.forEach { path ->
            container.addView(createThumbnail(context, path, size) { showZoomableImage(context, path) })
        }
        AlertDialog.Builder(context, R.style.AlertDialogTheme)
            .setTitle(context.resources.getQuantityString(R.plurals.receipt_count, imagePaths.size, imagePaths.size))
            .setView(container)
            .setPositiveButton(R.string.close, null)
            .show()
    }

    fun createThumbnail(context: Context, imagePath: String, size: Int, onClick: () -> Unit): ImageView {
        return ImageView(context).apply {
            layoutParams = LinearLayout.LayoutParams(size, size).apply { marginEnd = size / 10 }
            scaleType = ImageView.ScaleType.CENTER_CROP
            contentDescription = context.getString(R.string.finance_image)
            setOnClickListener { onClick() }
            Glide.with(context).load(imagePath).placeholder(R.drawable.ic_loading).error(R.drawable.ic_loading).into(this)
        }
    }
}
