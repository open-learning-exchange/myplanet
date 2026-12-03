package org.ole.planet.myplanet.ui.feedback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FeedbackStateResolverTest {

    @Test
    fun `screens map to the Planet section they belong to`() {
        assertEquals("courses", FeedbackStateResolver.stateForClassName("org.ole.planet.myplanet.ui.courses.CourseStepFragment"))
        assertEquals("resources", FeedbackStateResolver.stateForClassName("org.ole.planet.myplanet.ui.resources.ResourceDetailFragment"))
        assertEquals("resources", FeedbackStateResolver.stateForClassName("org.ole.planet.myplanet.ui.viewer.ResourceViewerFragment"))
        assertEquals("teams", FeedbackStateResolver.stateForClassName("org.ole.planet.myplanet.ui.teams.TeamDetailFragment"))
        assertEquals("community", FeedbackStateResolver.stateForClassName("org.ole.planet.myplanet.ui.voices.VoicesFragment"))
        assertEquals("surveys", FeedbackStateResolver.stateForClassName("org.ole.planet.myplanet.ui.surveys.SurveyFragment"))
    }

    @Test
    fun `screens outside a known section keep the root`() {
        assertNull(FeedbackStateResolver.stateForClassName("org.ole.planet.myplanet.ui.dashboard.BellDashboardFragment"))
        assertNull(FeedbackStateResolver.stateForClassName("org.ole.planet.myplanet.base.BaseRecyclerFragment"))
        assertNull(FeedbackStateResolver.stateForClassName(null))
        assertNull(FeedbackStateResolver.stateFor(null))
    }
}
