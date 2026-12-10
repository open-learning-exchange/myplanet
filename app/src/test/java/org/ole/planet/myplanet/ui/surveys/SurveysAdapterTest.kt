package org.ole.planet.myplanet.ui.surveys

import android.app.Application
import android.content.Context
import android.view.View
import android.widget.FrameLayout
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import io.mockk.mockk
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.ole.planet.myplanet.R
import org.ole.planet.myplanet.model.StepExam
import org.ole.planet.myplanet.model.SurveyRow
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class SurveysAdapterTest {

    private lateinit var context: Context
    private lateinit var adapter: SurveysAdapter

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        context.setTheme(com.google.android.material.R.style.Theme_MaterialComponents)
        adapter = SurveysAdapter(context, "user1", isTeam = false, teamId = null, onAdoptSurveyListener = mockk(relaxed = true))
    }

    private fun row(id: String, description: String?) =
        SurveyRow(StepExam(id = id, name = "Survey $id").apply { this.description = description }, null, null)

    @Test
    fun `recycled row without a description hides the previous survey's description`() {
        val holder = adapter.onCreateViewHolder(FrameLayout(context), 0)
        val tvDescription = holder.itemView.findViewById<TextView>(R.id.tv_description)

        holder.bind(row("s1", "First survey description"))
        assertEquals(View.VISIBLE, tvDescription.visibility)
        assertEquals("First survey description", tvDescription.text.toString())

        holder.bind(row("s2", null))
        assertEquals(View.GONE, tvDescription.visibility)
        assertEquals("", tvDescription.text.toString())
    }

    @Test
    fun `description markdown is rendered instead of shown raw`() {
        val holder = adapter.onCreateViewHolder(FrameLayout(context), 0)
        val tvDescription = holder.itemView.findViewById<TextView>(R.id.tv_description)

        holder.bind(row("s1", "This survey is **anonymous**."))

        val text = tvDescription.text.toString()
        assertFalse(text.contains("**"))
        assertTrue(text.contains("anonymous"))
        assertEquals(4, tvDescription.maxLines)
    }

    private fun laidOut(text: String): TextView = TextView(context).apply {
        maxLines = 4
        ellipsize = android.text.TextUtils.TruncateAt.END
        this.text = text
        val width = View.MeasureSpec.makeMeasureSpec(300, View.MeasureSpec.EXACTLY)
        val height = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        measure(width, height)
        layout(0, 0, measuredWidth, measuredHeight)
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun `a description longer than four lines counts as truncated`() {
        assertTrue(SurveysAdapter.isTruncated(laidOut((1..40).joinToString(" ") { "sentence$it" })))
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun `a short description is not truncated`() {
        assertFalse(SurveysAdapter.isTruncated(laidOut("Short")))
    }

    @Test
    fun `a newly bound row starts collapsed with its toggle hidden until measured`() {
        val holder = adapter.onCreateViewHolder(FrameLayout(context), 0)
        holder.bind(row("s1", (1..40).joinToString(" ") { "sentence$it" }))

        assertEquals(4, holder.itemView.findViewById<TextView>(R.id.tv_description).maxLines)
        assertEquals(View.GONE, holder.itemView.findViewById<TextView>(R.id.tv_description_toggle).visibility)
    }
}
