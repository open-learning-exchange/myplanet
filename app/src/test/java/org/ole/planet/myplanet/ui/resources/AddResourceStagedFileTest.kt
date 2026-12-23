package org.ole.planet.myplanet.ui.resources

import android.content.Context
import android.content.Intent
import android.widget.Spinner
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.ole.planet.myplanet.R
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class)
class AddResourceStagedFileTest {

    @get:Rule
    val hiltRule = HiltAndroidRule(this)

    private val context: Context get() = ApplicationProvider.getApplicationContext()

    @Before
    fun setUp() {
        hiltRule.inject()
    }

    private fun stagedPhoto(): File =
        File(AddResourceActivity.newStagingDir(context), "photo.jpg").apply { writeText("jpeg") }

    private fun intentFor(path: String) =
        Intent(context, AddResourceActivity::class.java).putExtra("resource_local_url", path)

    @Test
    fun `a camera photo is staged outside the cache`() {
        val photo = stagedPhoto()

        assertFalse(photo.canonicalPath.startsWith(context.cacheDir.canonicalPath))
        assertTrue(photo.canonicalPath.startsWith(context.filesDir.canonicalPath))
    }

    @Test
    fun `the form shows the file name and picks the picture media type`() {
        val photo = stagedPhoto()
        val controller = Robolectric.buildActivity(AddResourceActivity::class.java, intentFor(photo.absolutePath)).setup()
        val activity = controller.get()

        assertEquals(activity.getString(R.string.file, "photo.jpg"), activity.findViewById<TextView>(R.id.file_url).text.toString())
        val pictures = activity.resources.getStringArray(R.array.media).indexOf("Graphic/Pictures") + 1
        assertEquals(pictures, activity.findViewById<Spinner>(R.id.spn_media).selectedItemPosition)

        controller.pause().stop().destroy()
    }

    @Test
    fun `closing the form removes the staged copy but never a file it did not stage`() {
        val photo = stagedPhoto()
        val outside = File(context.filesDir, "keep.jpg").apply { writeText("jpeg") }

        val staged = Robolectric.buildActivity(AddResourceActivity::class.java, intentFor(photo.absolutePath)).setup()
        staged.get().finish()
        staged.pause().stop().destroy()
        val notStaged = Robolectric.buildActivity(AddResourceActivity::class.java, intentFor(outside.absolutePath)).setup()
        notStaged.get().finish()
        notStaged.pause().stop().destroy()

        assertFalse(photo.parentFile!!.exists())
        assertTrue(outside.exists())
    }

    @Test
    fun `the form takes the editor's title and leaves its file alone`() {
        val clip = File(AddResourceActivity.newStagingDir(context), "clip.mp4").apply { writeText("mp4") }
        val intent = intentFor(clip.absolutePath)
            .putExtra(AddResourceActivity.EXTRA_TITLE, "Water cycle")
            .putExtra(AddResourceActivity.EXTRA_DESCRIPTION, "Field trip")
            .putExtra(AddResourceActivity.EXTRA_KEEP_FILE, true)
        val controller = Robolectric.buildActivity(AddResourceActivity::class.java, intent).setup()

        assertEquals("Water cycle", controller.get().findViewById<TextView>(R.id.et_title).text.toString())
        assertEquals("Field trip", controller.get().findViewById<TextView>(R.id.et_description).text.toString())
        controller.get().finish()
        controller.pause().stop().destroy()

        assertTrue(clip.exists())
    }

    @Test
    fun `defaultMediaFor tells pictures, videos and audio apart and leaves the rest unset`() {
        assertEquals("Graphic/Pictures", AddResourceActivity.defaultMediaFor("/x/IMG_1.JPG"))
        assertEquals("Video", AddResourceActivity.defaultMediaFor("/x/clip.mp4"))
        assertEquals("Audio/Music/Book", AddResourceActivity.defaultMediaFor("/x/note.m4a"))
        assertNull(AddResourceActivity.defaultMediaFor("/x/book.pdf"))
        assertNull(AddResourceActivity.defaultMediaFor(null))
    }
}
