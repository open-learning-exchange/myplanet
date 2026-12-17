package org.ole.planet.myplanet.utils

import io.mockk.every
import io.mockk.mockk
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.ole.planet.myplanet.model.ExamQuestion

class ExamAnswerUtilsTest {

    private fun createQuestion(questionType: String?, choices: List<String>): ExamQuestion {
        val mockQuestion = mockk<ExamQuestion>()
        every { mockQuestion.type } returns questionType
        every { mockQuestion.getCorrectChoice() } returns choices.toMutableList()
        return mockQuestion
    }

    @Test
    fun testCheckCorrectAnswer_Select() {
        val question = createQuestion("select", listOf("correct answer"))

        assertTrue(ExamAnswerUtils.checkCorrectAnswer("correct answer", null, question))
        assertFalse(ExamAnswerUtils.checkCorrectAnswer("wrong answer", null, question))
        assertTrue(ExamAnswerUtils.checkCorrectAnswer("CoRrEcT aNsWeR", null, question))
    }

    @Test
    fun testCheckCorrectAnswer_SelectMultiple() {
        val question = createQuestion("selectMultiple", listOf("A", "B"))

        val matchingSet = mapOf("0" to "A", "1" to "B")
        assertTrue(ExamAnswerUtils.checkCorrectAnswer("", matchingSet, question))

        val subset = mapOf("0" to "A")
        assertFalse(ExamAnswerUtils.checkCorrectAnswer("", subset, question))

        val superset = mapOf("0" to "A", "1" to "B", "2" to "C")
        assertFalse(ExamAnswerUtils.checkCorrectAnswer("", superset, question))

        val emptySet = emptyMap<String, String>()
        assertFalse(ExamAnswerUtils.checkCorrectAnswer("", emptySet, question))
    }

    @Test
    fun testCheckMultipleSelectAnswer_SizeMismatchAndSemantics() {
        val question = createQuestion("selectMultiple", listOf("Alpha", "Beta"))

        // Size mismatch returns false without checking content
        val sizeMismatchDiffContent = mapOf("0" to "X", "1" to "Y", "2" to "Z")
        assertFalse(ExamAnswerUtils.checkCorrectAnswer("", sizeMismatchDiffContent, question))

        // Equal-size correct match returns true
        val correctMatch = mapOf("0" to "Alpha", "1" to "Beta")
        assertTrue(ExamAnswerUtils.checkCorrectAnswer("", correctMatch, question))

        val correctMatchReordered = mapOf("0" to "Beta", "1" to "Alpha")
        assertTrue(ExamAnswerUtils.checkCorrectAnswer("", correctMatchReordered, question))

        // Same-size set of answers differing only in case still matches
        val caseMatch = mapOf("0" to "aLpHa", "1" to "bEtA")
        assertTrue(ExamAnswerUtils.checkCorrectAnswer("", caseMatch, question))

        // Duplicate values assert duplicate semantics are preserved
        val dupQuestion = createQuestion("selectMultiple", listOf("A", "A", "B"))
        val matchingDup = mapOf("0" to "A", "1" to "B", "2" to "A")
        assertTrue(ExamAnswerUtils.checkCorrectAnswer("", matchingDup, dupQuestion))

        // Same size (3 items), same set of unique elements ("A", "B"), but different duplicate counts
        val differingDupCounts = mapOf("0" to "A", "1" to "B", "2" to "B")
        assertFalse(ExamAnswerUtils.checkCorrectAnswer("", differingDupCounts, dupQuestion))
    }

    @Test
    fun testCheckCorrectAnswer_InputText() {
        val question = createQuestion("input", listOf("expected word"))

        assertTrue(ExamAnswerUtils.checkCorrectAnswer("the expected word is here", null, question))
        assertFalse(ExamAnswerUtils.checkCorrectAnswer("something else entirely", null, question))
        assertTrue(ExamAnswerUtils.checkCorrectAnswer("the EXPECTED WORD is here", null, question))

        val multiQuestion = createQuestion("input", listOf("first choice", "second choice"))
        assertTrue(ExamAnswerUtils.checkCorrectAnswer("this is the SECOND choice", null, multiQuestion))
        assertTrue(ExamAnswerUtils.checkCorrectAnswer("FIRST choice here", null, multiQuestion))
        assertFalse(ExamAnswerUtils.checkCorrectAnswer("third choice is missing", null, multiQuestion))
    }

    @Test
    fun testCheckCorrectAnswer_EdgeCases() {
        val question = createQuestion("select", listOf("A"))

        assertFalse(ExamAnswerUtils.checkCorrectAnswer("A", null, null))
        assertFalse(ExamAnswerUtils.checkCorrectAnswer("", null, question))

        val inputQuestion = createQuestion("input", listOf("A"))
        assertFalse(ExamAnswerUtils.checkCorrectAnswer("", null, inputQuestion))
    }

    @Test
    fun testChoiceCachingAndChangedJson() {
        val json1 = "[{\"id\":\"1\",\"text\":\"Choice A\"},{\"id\":\"2\",\"text\":\"Choice B\"}]"
        val mockQuestion1 = mockk<ExamQuestion>()
        every { mockQuestion1.choices } returns json1

        // First call populates cache
        val text1 = ExamAnswerUtils.getChoiceTextById(mockQuestion1, "1")
        assertEquals("Choice A", text1)

        // Second call hits cache (returns same value)
        val text2 = ExamAnswerUtils.getChoiceTextById(mockQuestion1, "2")
        assertEquals("Choice B", text2)

        val json2 = "[{\"id\":\"1\",\"text\":\"Updated Choice A\"},{\"id\":\"3\",\"text\":\"Choice C\"}]"
        val mockQuestion2 = mockk<ExamQuestion>()
        every { mockQuestion2.choices } returns json2

        // Different JSON populates a new map in cache, should get updated text
        val text3 = ExamAnswerUtils.getChoiceTextById(mockQuestion2, "1")
        assertEquals("Updated Choice A", text3)
        val text4 = ExamAnswerUtils.getChoiceTextById(mockQuestion2, "3")
        assertEquals("Choice C", text4)
    }

    @Test
    fun testMissingIdsFallback() {
        val json = "[{\"id\":\"1\",\"text\":\"Choice A\"}]"
        val mockQuestion = mockk<ExamQuestion>()
        every { mockQuestion.choices } returns json

        // Known ID
        val text1 = ExamAnswerUtils.getChoiceTextById(mockQuestion, "1")
        assertEquals("Choice A", text1)

        // Missing ID should fallback to ID itself
        val text2 = ExamAnswerUtils.getChoiceTextById(mockQuestion, "999")
        assertEquals("999", text2)

        // Null choices should fallback to ID itself
        val mockQuestionNullChoices = mockk<ExamQuestion>()
        every { mockQuestionNullChoices.choices } returns null
        val text3 = ExamAnswerUtils.getChoiceTextById(mockQuestionNullChoices, "123")
        assertEquals("123", text3)
    }

    @Test
    fun testEvictionOrder() {
        // We will insert 105 distinct choices JSONs to force eviction of the first 5
        for (i in 1..105) {
            val json = "[{\"id\":\"$i\",\"text\":\"Choice $i\"}]"
            val mockQuestion = mockk<ExamQuestion>()
            every { mockQuestion.choices } returns json

            // This will parse and cache it
            ExamAnswerUtils.getChoiceTextById(mockQuestion, "$i")
        }

        // Verify that the cache size is strictly bounded to 100
        assertEquals(100, ExamAnswerUtils.cacheSize())

        // Let's request item 105 again to ensure it's still accessible.
        val json105 = "[{\"id\":\"105\",\"text\":\"Choice 105\"}]"
        val mockQuestion105 = mockk<ExamQuestion>()
        every { mockQuestion105.choices } returns json105
        assertEquals("Choice 105", ExamAnswerUtils.getChoiceTextById(mockQuestion105, "105"))
    }

    private val featuresQuestion = ExamQuestion(
        id = "q3",
        type = "selectMultiple",
        body = "What specific features would you like to see?",
        choices = """[{"text":"Discussion forums","id":"_forums"},{"text":"Others (please specify)","id":"_others"}]"""
    )

    private fun textQuestion(body: String, type: String = "textarea") =
        ExamQuestion(id = "q4", type = type, body = body)

    @Test
    fun isOtherFollowUp_detectsIfOtherAfterAnOtherChoice() {
        assertTrue(ExamAnswerUtils.isOtherFollowUp(textQuestion("If other, please specify"), featuresQuestion))
        assertTrue(ExamAnswerUtils.isOtherFollowUp(textQuestion("**If others**, please specify", "input"), featuresQuestion))
    }

    @Test
    fun isOtherFollowUp_acceptsBuiltInOtherOption() {
        val previous = ExamQuestion(id = "q1", type = "select", choices = """[{"text":"Yes","id":"_y"}]""", hasOtherOption = true)
        assertTrue(ExamAnswerUtils.isOtherFollowUp(textQuestion("If other, please specify"), previous))
    }

    @Test
    fun isOtherFollowUp_rejectsUnrelatedQuestions() {
        val noOther = ExamQuestion(id = "q1", type = "select", choices = """[{"text":"Yes","id":"_y"},{"text":"No","id":"_n"}]""")
        assertFalse(ExamAnswerUtils.isOtherFollowUp(textQuestion("If other, please specify"), null))
        assertFalse(ExamAnswerUtils.isOtherFollowUp(textQuestion("If other, please specify"), noOther))
        assertFalse(ExamAnswerUtils.isOtherFollowUp(textQuestion("If yes, please specify"), featuresQuestion))
        assertFalse(ExamAnswerUtils.isOtherFollowUp(textQuestion("Tell us about another idea"), featuresQuestion))
        assertFalse(ExamAnswerUtils.isOtherFollowUp(textQuestion("If other, please specify", "select"), featuresQuestion))
    }

    @Test
    fun isOtherChoiceSelected_matchesCheckboxTextOrId() {
        assertTrue(ExamAnswerUtils.isOtherChoiceSelected(featuresQuestion, "", mapOf("Others (please specify)" to "_others")))
        assertTrue(ExamAnswerUtils.isOtherChoiceSelected(featuresQuestion, "", mapOf("x" to "_others")))
        assertFalse(ExamAnswerUtils.isOtherChoiceSelected(featuresQuestion, "", mapOf("Discussion forums" to "_forums")))
        assertFalse(ExamAnswerUtils.isOtherChoiceSelected(featuresQuestion, "", emptyMap()))
    }

    @Test
    fun isOtherChoiceSelected_matchesRadioIdAndBuiltInOther() {
        val radio = ExamQuestion(id = "q1", type = "select", choices = """[{"text":"Yes","id":"_y"},{"text":"Other","id":"_o"}]""")
        assertTrue(ExamAnswerUtils.isOtherChoiceSelected(radio, "_o", emptyMap()))
        assertFalse(ExamAnswerUtils.isOtherChoiceSelected(radio, "_y", emptyMap()))

        val builtIn = ExamQuestion(id = "q2", type = "select", choices = """[{"text":"Yes","id":"_y"}]""", hasOtherOption = true)
        assertTrue(ExamAnswerUtils.isOtherChoiceSelected(builtIn, "other", emptyMap()))
        assertFalse(ExamAnswerUtils.isOtherChoiceSelected(builtIn, "_y", emptyMap()))
    }

    private val yesNoQuestion = ExamQuestion(
        id = "q5",
        type = "select",
        body = "Are there any specific features that you found difficult to use?",
        choices = """[{"text":"Yes","id":"_y"},{"text":"No","id":"_n"},{"text":"Not sure","id":"_ns"}]"""
    )

    @Test
    fun isSkippableFollowUp_ifYesIsOptionalUnlessYesWasPicked() {
        val ifYes = textQuestion("If yes, please specify")
        assertTrue(ExamAnswerUtils.isSkippableFollowUp(ifYes, yesNoQuestion, "_n", emptyMap()))
        assertTrue(ExamAnswerUtils.isSkippableFollowUp(ifYes, yesNoQuestion, "_ns", emptyMap()))
        assertTrue(ExamAnswerUtils.isSkippableFollowUp(ifYes, yesNoQuestion, "", emptyMap()))
        assertFalse(ExamAnswerUtils.isSkippableFollowUp(ifYes, yesNoQuestion, "_y", emptyMap()))
        assertFalse(ExamAnswerUtils.isSkippableFollowUp(ifYes, yesNoQuestion, "Yes", emptyMap()))
        assertFalse(ExamAnswerUtils.isSkippableFollowUp(textQuestion("**If so**, which ones?", "input"), yesNoQuestion, "_y", emptyMap()))
    }

    @Test
    fun isSkippableFollowUp_ifNoIsOptionalUnlessNoWasPicked() {
        val ifNot = textQuestion("If not, why not?")
        assertTrue(ExamAnswerUtils.isSkippableFollowUp(ifNot, yesNoQuestion, "_y", emptyMap()))
        assertFalse(ExamAnswerUtils.isSkippableFollowUp(ifNot, yesNoQuestion, "_n", emptyMap()))
        // "Not sure" is not the No choice
        assertTrue(ExamAnswerUtils.isSkippableFollowUp(textQuestion("If no, please explain"), yesNoQuestion, "_ns", emptyMap()))
    }

    @Test
    fun isSkippableFollowUp_keepsTheOtherRuleAndCheckboxAnswers() {
        val ifOther = textQuestion("If other, please specify")
        assertTrue(ExamAnswerUtils.isSkippableFollowUp(ifOther, featuresQuestion, "", mapOf("Discussion forums" to "_forums")))
        assertFalse(ExamAnswerUtils.isSkippableFollowUp(ifOther, featuresQuestion, "", mapOf("Others (please specify)" to "_others")))
        val yesCheckbox = ExamQuestion(id = "q6", type = "selectMultiple", choices = yesNoQuestion.choices)
        assertFalse(ExamAnswerUtils.isSkippableFollowUp(textQuestion("If yes, please specify"), yesCheckbox, "", mapOf("Yes" to "_y")))
    }

    @Test
    fun isSkippableFollowUp_leavesOrdinaryQuestionsRequired() {
        val noYesChoice = ExamQuestion(id = "q1", type = "select", choices = """[{"text":"Daily","id":"_d"},{"text":"Weekly","id":"_w"}]""")
        assertFalse(ExamAnswerUtils.isSkippableFollowUp(textQuestion("If yes, please specify"), noYesChoice, "_d", emptyMap()))
        assertFalse(ExamAnswerUtils.isSkippableFollowUp(textQuestion("If yes, please specify"), null, "", emptyMap()))
        assertFalse(ExamAnswerUtils.isSkippableFollowUp(textQuestion("Yes or no, tell us more"), yesNoQuestion, "_n", emptyMap()))
        assertFalse(ExamAnswerUtils.isSkippableFollowUp(textQuestion("If yes, pick one", "select"), yesNoQuestion, "_n", emptyMap()))
        assertFalse(ExamAnswerUtils.isSkippableFollowUp(textQuestion("Ifyes please specify"), yesNoQuestion, "_n", emptyMap()))
    }
}
