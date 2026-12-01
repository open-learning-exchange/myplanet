package org.ole.planet.myplanet.ui.health

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.ole.planet.myplanet.ui.health.HealthExaminationActivity.Companion.diagnosisMatches

class DiagnosisSearchTest {

    @Test
    fun `blank search matches everything`() {
        assertTrue(diagnosisMatches("Dengue", ""))
        assertTrue(diagnosisMatches("Dengue", "   "))
    }

    @Test
    fun `search is a case-insensitive contains`() {
        assertTrue(diagnosisMatches("Hepatitis B", "hepa"))
        assertTrue(diagnosisMatches("Iron-Deficiency Anemia", "ANEMIA"))
        assertFalse(diagnosisMatches("Dengue", "malaria"))
    }

    @Test
    fun `accents are ignored on both sides`() {
        assertTrue(diagnosisMatches("Fièvre typhoïde", "fievre typhoide"))
        assertTrue(diagnosisMatches("Diarrhea", "diárrhea"))
    }

    @Test
    fun `a missing label never matches a real search`() {
        assertFalse(diagnosisMatches(null, "dengue"))
    }
}
