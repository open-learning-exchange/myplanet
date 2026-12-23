package org.ole.planet.myplanet.ui

import android.app.Application
import android.view.LayoutInflater
import android.widget.TextView
import androidx.appcompat.view.ContextThemeWrapper
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.ole.planet.myplanet.R
import org.ole.planet.myplanet.databinding.FragmentLibraryDetailBinding
import org.ole.planet.myplanet.databinding.FragmentTakeCourseBinding
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class TitleCasingLayoutTest {

    private fun inflater(): LayoutInflater =
        LayoutInflater.from(
            ContextThemeWrapper(ApplicationProvider.getApplicationContext<Application>(), R.style.AppTheme)
        )

    private fun assertPreservesOriginalCasing(textView: TextView, title: String) {
        textView.text = title
        assertNull(textView.transformationMethod)
        val displayed = textView.transformationMethod
            ?.getTransformation(title, textView)
            ?: textView.text
        assertEquals(title, displayed.toString())
    }

    @Test
    fun courseTitle_preservesOriginalCasing() {
        val binding = FragmentTakeCourseBinding.inflate(inflater())
        assertPreservesOriginalCasing(binding.tvCourseTitle, "Challenge course")
    }

    @Test
    fun resourceTitle_preservesOriginalCasing() {
        val binding = FragmentLibraryDetailBinding.inflate(inflater())
        assertPreservesOriginalCasing(binding.tvTitle, "Solar Energy Guide")
    }
}
