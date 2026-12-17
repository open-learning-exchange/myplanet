package org.ole.planet.myplanet.ui.courses

import android.app.Application
import android.view.LayoutInflater
import androidx.appcompat.view.ContextThemeWrapper
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.ole.planet.myplanet.R
import org.ole.planet.myplanet.databinding.FragmentTakeCourseBinding
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class TakeCourseLayoutTest {

    @Test
    fun courseTitle_preservesOriginalCasing() {
        val context = ContextThemeWrapper(ApplicationProvider.getApplicationContext<Application>(), R.style.AppTheme)
        val binding = FragmentTakeCourseBinding.inflate(LayoutInflater.from(context))

        val title = "Challenge course"
        binding.tvCourseTitle.text = title

        assertNull(binding.tvCourseTitle.transformationMethod)
        val displayed = binding.tvCourseTitle.transformationMethod
            ?.getTransformation(title, binding.tvCourseTitle)
            ?: binding.tvCourseTitle.text
        assertEquals(title, displayed.toString())
    }
}
