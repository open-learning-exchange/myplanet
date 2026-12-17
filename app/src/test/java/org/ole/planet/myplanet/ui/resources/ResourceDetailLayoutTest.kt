package org.ole.planet.myplanet.ui.resources

import android.app.Application
import android.view.LayoutInflater
import androidx.appcompat.view.ContextThemeWrapper
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.ole.planet.myplanet.R
import org.ole.planet.myplanet.databinding.FragmentLibraryDetailBinding
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class ResourceDetailLayoutTest {

    @Test
    fun resourceTitle_preservesOriginalCasing() {
        val context = ContextThemeWrapper(ApplicationProvider.getApplicationContext<Application>(), R.style.AppTheme)
        val binding = FragmentLibraryDetailBinding.inflate(LayoutInflater.from(context))

        val title = "Solar Energy Guide"
        binding.tvTitle.text = title

        assertNull(binding.tvTitle.transformationMethod)
        val displayed = binding.tvTitle.transformationMethod
            ?.getTransformation(title, binding.tvTitle)
            ?: binding.tvTitle.text
        assertEquals(title, displayed.toString())
    }
}
