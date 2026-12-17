package org.ole.planet.myplanet.ui.components

import android.app.Application
import android.view.LayoutInflater
import androidx.appcompat.view.ContextThemeWrapper
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.junit.runner.RunWith
import org.ole.planet.myplanet.R
import org.ole.planet.myplanet.databinding.ActivityAddResourceBinding
import org.ole.planet.myplanet.databinding.AlertMyPersonalBinding
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class MarkdownToolbarInflationTest {

    @Test
    fun addResourceLayout_inflatesUnderAppTheme() {
        val context = ContextThemeWrapper(ApplicationProvider.getApplicationContext<Application>(), R.style.AppTheme)
        val binding = ActivityAddResourceBinding.inflate(LayoutInflater.from(context))
        MarkdownToolbar.attach(binding.markdownToolbar, binding.etDescription)
        assertNotNull(binding.markdownToolbar.btnBold)
    }

    @Test
    fun myPersonalDialog_inflatesUnderAppTheme() {
        val context = ContextThemeWrapper(ApplicationProvider.getApplicationContext<Application>(), R.style.AppTheme)
        val binding = AlertMyPersonalBinding.inflate(LayoutInflater.from(context))
        MarkdownToolbar.attach(binding.markdownToolbar, binding.etDescription)
        assertNotNull(binding.markdownToolbar.btnLink)
    }
}
