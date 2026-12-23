package org.ole.planet.myplanet.ui.health

import android.app.Application
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class AddHealthEmailValidationTest {

    @Test
    fun `blank email is accepted because the field is optional`() {
        assertTrue(AddHealthActivity.isAcceptableEmail(""))
    }

    @Test
    fun `well formed email is accepted`() {
        assertTrue(AddHealthActivity.isAcceptableEmail("learner@example.org"))
        assertTrue(AddHealthActivity.isAcceptableEmail("learner@www.example.org"))
    }

    @Test
    fun `malformed emails are rejected`() {
        listOf("abc", "abc@", "@example.org", "abc@example", "a b@example.org").forEach {
            assertFalse("expected '$it' to be rejected", AddHealthActivity.isAcceptableEmail(it))
        }
    }
}
