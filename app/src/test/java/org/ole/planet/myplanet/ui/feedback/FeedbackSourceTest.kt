package org.ole.planet.myplanet.ui.feedback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FeedbackSourceTest {

    @Test
    fun `screens map to the Planet section they belong to`() {
        assertEquals("courses", FeedbackSource.stateForClassName("org.ole.planet.myplanet.ui.courses.CourseStepFragment"))
        assertEquals("resources", FeedbackSource.stateForClassName("org.ole.planet.myplanet.ui.resources.ResourceDetailFragment"))
        assertEquals("resources", FeedbackSource.stateForClassName("org.ole.planet.myplanet.ui.viewer.ResourceViewerFragment"))
        assertEquals("teams", FeedbackSource.stateForClassName("org.ole.planet.myplanet.ui.teams.TeamDetailFragment"))
        assertEquals("community", FeedbackSource.stateForClassName("org.ole.planet.myplanet.ui.voices.VoicesFragment"))
        assertEquals("surveys", FeedbackSource.stateForClassName("org.ole.planet.myplanet.ui.surveys.SurveyFragment"))
    }

    @Test
    fun `screens outside a known section keep the root`() {
        assertNull(FeedbackSource.stateForClassName("org.ole.planet.myplanet.ui.dashboard.BellDashboardFragment"))
        assertNull(FeedbackSource.stateForClassName("org.ole.planet.myplanet.base.BaseRecyclerFragment"))
        assertNull(FeedbackSource.stateForClassName(null))
        assertNull(FeedbackSource.stateFor(null))
    }
}
