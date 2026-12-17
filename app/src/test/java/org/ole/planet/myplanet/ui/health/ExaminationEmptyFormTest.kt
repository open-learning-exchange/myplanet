package org.ole.planet.myplanet.ui.health

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.ole.planet.myplanet.ui.health.HealthExaminationActivity.Companion.isFormEmpty

class ExaminationEmptyFormTest {

    @Test
    fun `a form with only blank fields is empty`() {
        assertTrue(isFormEmpty(listOf("", "", "  ")))
        assertTrue(isFormEmpty(emptyList()))
    }

    @Test
    fun `one reading, ticked condition or diagnosis makes the form non-empty`() {
        assertFalse(isFormEmpty(listOf("", "37.0", "")))
        assertFalse(isFormEmpty(listOf("", "", "condition:Asthma")))
        assertFalse(isFormEmpty(listOf("diagnosis:Dengue")))
    }
}
