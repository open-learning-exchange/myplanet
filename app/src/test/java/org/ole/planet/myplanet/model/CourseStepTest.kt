package org.ole.planet.myplanet.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class CourseStepTest {

    @Test
    fun `idFor is stable and stays short however long the step is`() {
        val json = """{"stepTitle":"Step 1","description":"${"x".repeat(50_000)}"}"""

        assertEquals(CourseStep.idFor("c1", json), CourseStep.idFor("c1", json))
        assertEquals(64, CourseStep.idFor("c1", json).length)
    }

    @Test
    fun `idFor changes with the step content`() {
        assertNotEquals(CourseStep.idFor("c1", """{"stepTitle":"A"}"""), CourseStep.idFor("c1", """{"stepTitle":"B"}"""))
    }

    @Test
    fun `idFor keeps identical steps of two courses apart`() {
        assertNotEquals(CourseStep.idFor("c1", "{}"), CourseStep.idFor("c2", "{}"))
    }
}
