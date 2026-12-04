package org.ole.planet.myplanet.ui.user

import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.view.View
import android.widget.EditText
import com.google.android.material.textfield.TextInputLayout
import androidx.test.core.app.ApplicationProvider
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.ole.planet.myplanet.R
import org.ole.planet.myplanet.databinding.FragmentEditAchievementBinding
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE)
class EditAchievementFragmentTest {

    @Test
    fun testToolbarNavigationIconAndContentDescription() {
        val baseContext = ApplicationProvider.getApplicationContext<android.content.Context>()
        val themedContext = ContextThemeWrapper(baseContext, com.google.android.material.R.style.Theme_MaterialComponents)
        val inflater = LayoutInflater.from(themedContext)
        val binding = FragmentEditAchievementBinding.inflate(inflater, null, false)

        assertNotNull(binding.toolbar)
        assertNotNull(binding.toolbar.navigationIcon)
        assertEquals(baseContext.getString(R.string.btn_back), binding.toolbar.navigationContentDescription)
    }

    @Test
    fun `the fields save requires are marked with an asterisk`() {
        val baseContext = ApplicationProvider.getApplicationContext<android.content.Context>()
        val themedContext = ContextThemeWrapper(baseContext, com.google.android.material.R.style.Theme_MaterialComponents)
        val binding = FragmentEditAchievementBinding.inflate(LayoutInflater.from(themedContext), null, false)

        // TextInputLayout takes the hint over from its EditText
        fun EditText.label() = generateSequence(parent) { it.parent }
            .filterIsInstance<TextInputLayout>().first().hint.toString()
        assertEquals(baseContext.getString(R.string.first_name_asterisk), binding.etFname.label())
        assertEquals(baseContext.getString(R.string.last_name_asterisk), binding.etLname.label())
        assertEquals(baseContext.getString(R.string.birth_date_asterisk), binding.txtDob.text.toString())
        assertTrue(binding.txtDob.text.endsWith("*"))
        // the label that carries the asterisk once a date replaces the placeholder
        assertEquals(baseContext.getString(R.string.birth_date_asterisk), binding.tvDobLabel.text.toString())
        assertEquals(View.GONE, binding.tvDobLabel.visibility)
    }

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `copyCvFile writes the picked file`() {
        val dest = File(tempFolder.root, "ach1/cv.pdf")

        EditAchievementFragment.copyCvFile({ ByteArrayInputStream("new cv".toByteArray()) }, dest)

        assertEquals("new cv", dest.readText())
        assertFalse(File(dest.path + ".part").exists())
    }

    @Test
    fun `copyCvFile throws and keeps the existing CV when the source can't be opened`() {
        val dest = tempFolder.newFile("cv.pdf").apply { writeText("old cv") }

        assertThrows(IOException::class.java) {
            EditAchievementFragment.copyCvFile({ null }, dest)
        }
        assertEquals("old cv", dest.readText())
    }

    @Test
    fun `copyCvFile throws and keeps the existing CV when reading fails midway`() {
        val dest = tempFolder.newFile("cv.pdf").apply { writeText("old cv") }
        val failing = object : InputStream() {
            private var sent = 0
            override fun read(): Int = if (sent++ < 3) 'x'.code else throw IOException("stream broke")
        }

        assertThrows(IOException::class.java) {
            EditAchievementFragment.copyCvFile({ failing }, dest)
        }
        assertEquals("old cv", dest.readText())
        assertFalse(File(dest.path + ".part").exists())
    }
}
