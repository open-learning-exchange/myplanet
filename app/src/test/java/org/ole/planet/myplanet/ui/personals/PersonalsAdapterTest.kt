package org.ole.planet.myplanet.ui.personals

import android.app.Application
import android.content.Context
import android.os.Looper
import android.widget.LinearLayout
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ApplicationProvider
import io.mockk.every
import io.mockk.mockkObject
import io.mockk.unmockkObject
import io.mockk.verify
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.ole.planet.myplanet.model.Personal
import org.ole.planet.myplanet.ui.viewer.ResourceViewerActivity
import org.ole.planet.myplanet.utils.TimeUtils
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class PersonalsAdapterTest {

    private lateinit var adapter: PersonalsAdapter
    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        context.setTheme(com.google.android.material.R.style.Theme_MaterialComponents)
        adapter = PersonalsAdapter(context)
        mockkObject(TimeUtils)
    }

    @After
    fun tearDown() {
        unmockkObject(TimeUtils)
    }

    @Test
    fun `onBindViewHolder caches formatted date when binding same item twice`() {
        val timestamp = 1600000000000L
        val personalItem = Personal().apply {
            id = "1"
            _id = "1"
            title = "Test Personal"
            description = "Test Description"
            date = timestamp
        }

        every { TimeUtils.getFormattedDate(timestamp) } returns "Formatted Date String"

        adapter.submitList(listOf(personalItem))

        val parent = LinearLayout(context)
        val holder = adapter.onCreateViewHolder(parent, 0)

        adapter.onBindViewHolder(holder, 0)
        assertEquals("Formatted Date String", holder.binding.date.text.toString())

        adapter.onBindViewHolder(holder, 0)
        assertEquals("Formatted Date String", holder.binding.date.text.toString())

        verify(exactly = 1) { TimeUtils.getFormattedDate(timestamp) }
    }

    @Test
    fun `tapping an audio recording opens the player under its title`() {
        val activity = Robolectric.buildActivity(AppCompatActivity::class.java).setup().get()
        activity.setTheme(com.google.android.material.R.style.Theme_MaterialComponents)
        val activityAdapter = PersonalsAdapter(activity)
        every { TimeUtils.getFormattedDate(any()) } returns ""
        val recording = Personal().apply {
            id = "1"
            _id = "1"
            title = "Morning reflection"
            path = "/storage/emulated/0/ole/audio/1f081691-855b.aac"
        }
        val recyclerView = RecyclerView(activity).apply {
            layoutManager = LinearLayoutManager(activity)
            adapter = activityAdapter
        }
        activity.setContentView(recyclerView)
        activityAdapter.submitList(listOf(recording))
        shadowOf(Looper.getMainLooper()).idle()
        recyclerView.measure(0, 0)
        recyclerView.layout(0, 0, 1000, 1000)

        recyclerView.findViewHolderForAdapterPosition(0)!!.itemView.performClick()

        val started = shadowOf(activity).nextStartedActivity
        assertEquals(ResourceViewerActivity::class.java.name, started.component?.className)
        assertEquals("Morning reflection", started.getStringExtra("RESOURCE_TITLE"))
    }

    @Test
    fun `upload icon shows only until the item is uploaded and row icons are labelled`() {
        every { TimeUtils.getFormattedDate(any()) } returns ""
        val local = Personal().apply { id = "a"; title = "Local" }
        val uploaded = Personal().apply { id = "b"; _id = "srv"; title = "Uploaded"; isUploaded = true }
        adapter.submitList(listOf(local, uploaded))
        shadowOf(Looper.getMainLooper()).idle()

        val parent = LinearLayout(context)
        val localHolder = adapter.onCreateViewHolder(parent, 0)
        adapter.onBindViewHolder(localHolder, 0)
        val uploadedHolder = adapter.onCreateViewHolder(parent, 0)
        adapter.onBindViewHolder(uploadedHolder, 1)

        assertTrue(localHolder.binding.imgUpload.isShown || localHolder.binding.imgUpload.visibility == android.view.View.VISIBLE)
        assertFalse(uploadedHolder.binding.imgUpload.visibility == android.view.View.VISIBLE)
        assertEquals(context.getString(org.ole.planet.myplanet.R.string.upload), localHolder.binding.imgUpload.contentDescription)
        assertEquals(context.getString(org.ole.planet.myplanet.R.string.edit), localHolder.binding.imgEdit.contentDescription)
        assertEquals(context.getString(org.ole.planet.myplanet.R.string.delete), localHolder.binding.imgDelete.contentDescription)
    }

    @Test
    fun `upload icon hides when the same item is resubmitted as uploaded`() {
        val activity = Robolectric.buildActivity(AppCompatActivity::class.java).setup().get()
        activity.setTheme(com.google.android.material.R.style.Theme_MaterialComponents)
        val activityAdapter = PersonalsAdapter(activity)
        every { TimeUtils.getFormattedDate(any()) } returns ""
        val recyclerView = RecyclerView(activity).apply {
            layoutManager = LinearLayoutManager(activity)
            adapter = activityAdapter
            itemAnimator = null
        }
        activity.setContentView(recyclerView)
        fun submitAndLayout(item: Personal) {
            var committed = false
            activityAdapter.submitList(listOf(item)) { committed = true }
            val deadline = System.currentTimeMillis() + 5_000
            while (!committed && System.currentTimeMillis() < deadline) {
                shadowOf(Looper.getMainLooper()).idle()
                Thread.sleep(10)
            }
            assertTrue("list diff never committed", committed)
            recyclerView.measure(0, 0)
            recyclerView.layout(0, 0, 1000, 1000)
        }
        fun uploadIcon() =
            (recyclerView.findViewHolderForAdapterPosition(0) as PersonalsAdapter.PersonalsViewHolder).binding.imgUpload

        submitAndLayout(Personal().apply { id = "a"; title = "Note"; isUploaded = false })
        assertEquals(android.view.View.VISIBLE, uploadIcon().visibility)

        submitAndLayout(Personal().apply { id = "a"; title = "Note"; isUploaded = true })
        assertEquals(android.view.View.GONE, uploadIcon().visibility)
    }
}
