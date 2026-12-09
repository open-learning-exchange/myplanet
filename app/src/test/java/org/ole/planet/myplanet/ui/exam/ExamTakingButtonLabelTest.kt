package org.ole.planet.myplanet.ui.exam

import org.junit.Assert.assertEquals
import org.junit.Test
import org.ole.planet.myplanet.R

class ExamTakingButtonLabelTest {

    @Test
    fun `a survey question before the last says Next`() {
        assertEquals(R.string.next, ExamTakingFragment.submitButtonLabel(isLastQuestion = false, type = "survey"))
    }

    @Test
    fun `the last survey question says Finish`() {
        assertEquals(R.string.finish, ExamTakingFragment.submitButtonLabel(isLastQuestion = true, type = "survey"))
    }

    @Test
    fun `an exam question before the last still says Submit, since each answer is marked`() {
        assertEquals(R.string.submit, ExamTakingFragment.submitButtonLabel(isLastQuestion = false, type = "exam"))
    }

    @Test
    fun `the last exam question says Finish`() {
        assertEquals(R.string.finish, ExamTakingFragment.submitButtonLabel(isLastQuestion = true, type = "exam"))
    }
}
