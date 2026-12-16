package org.ole.planet.myplanet.ui.submissions

import android.app.Application
import android.widget.FrameLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.ole.planet.myplanet.R
import org.ole.planet.myplanet.model.QuestionAnswer
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class QuestionAnswerAdapterTest {

    private fun bind(qa: QuestionAnswer): QuestionAnswerAdapter.ViewHolder {
        val activity = Robolectric.buildActivity(AppCompatActivity::class.java).setup().get()
        activity.setTheme(com.google.android.material.R.style.Theme_MaterialComponents)
        val adapter = QuestionAnswerAdapter()
        adapter.submitList(listOf(qa))
        val holder = adapter.onCreateViewHolder(FrameLayout(activity), 0)
        holder.bind(qa)
        return holder
    }

    private fun answer(body: String?, answer: String?) =
        QuestionAnswer("q1", null, body, "input", answer, null, false)

    @Test
    fun questionBodyRendersMarkdown() {
        val holder = bind(answer("What do you **need** for *\$400*?", "rent"))

        val body = holder.itemView.findViewById<TextView>(R.id.tv_question_body).text.toString()

        assertEquals("What do you need for \$400?", body.trim())
    }

    @Test
    fun answerStaysAsTyped() {
        val holder = bind(answer("Multiply", "2*3*4"))

        val answer = holder.itemView.findViewById<TextView>(R.id.tv_answer_value).text.toString()

        assertEquals("2*3*4", answer)
    }

    @Test
    fun missingQuestionBodyShowsPlaceholder() {
        val holder = bind(answer(null, "x"))

        val body = holder.itemView.findViewById<TextView>(R.id.tv_question_body).text.toString()

        assertEquals("No question text", body)
    }
}
