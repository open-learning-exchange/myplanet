package org.ole.planet.myplanet.ui.user

import android.widget.EditText
import com.google.android.material.textfield.TextInputLayout
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import javax.inject.Inject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.ole.planet.myplanet.R
import org.ole.planet.myplanet.model.LearnerRegistrationInfo
import org.ole.planet.myplanet.services.SharedPrefManager
import org.ole.planet.myplanet.utils.UrlUtils
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config

@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class)
class LearnerRegistrationActivityPasswordErrorTest {

    @get:Rule
    val hiltRule = HiltAndroidRule(this)

    @Inject
    lateinit var sharedPrefManager: SharedPrefManager

    private lateinit var controller: ActivityController<LearnerRegistrationActivity>
    private lateinit var activity: LearnerRegistrationActivity
    private lateinit var password: EditText
    private lateinit var rePassword: EditText
    private lateinit var passwordLayout: TextInputLayout
    private lateinit var rePasswordLayout: TextInputLayout

    @Before
    fun setUp() {
        hiltRule.inject()
        UrlUtils.init(sharedPrefManager)
        controller = Robolectric.buildActivity(LearnerRegistrationActivity::class.java).setup()
        activity = controller.get()
        password = activity.findViewById(R.id.et_password)
        rePassword = activity.findViewById(R.id.et_re_password)
        passwordLayout = activity.findViewById(R.id.til_password)
        rePasswordLayout = activity.findViewById(R.id.til_re_password)
    }

    @After
    fun tearDown() {
        controller.pause().stop().destroy()
    }

    @Test
    fun liveMismatch_showsInlineErrorBelowField_andKeepsEyeToggle() {
        password.setText("secret1")
        rePassword.setText("secret2")

        assertInlineError(rePasswordLayout, rePassword, R.string.passwords_do_not_match)
    }

    @Test
    fun liveMismatch_clearsWhenPasswordsMatch() {
        password.setText("secret1")
        rePassword.setText("secret2")
        rePassword.setText("secret1")

        assertNull(rePasswordLayout.error)
    }

    @Test
    fun continuedMismatch_keepsSameErrorInstance_soItIsNotReannounced() {
        password.setText("secret1")
        rePassword.setText("secret2")
        val first = rePasswordLayout.error

        rePassword.setText("secret22")

        assertSame(first, rePasswordLayout.error)
    }

    @Test
    fun submitWithEmptyPassword_showsInlineErrorOnPassword_andClearsOnTyping() {
        assertFalse(activity.validateRegistrationInfo(info(password = "", rePassword = "")))

        assertInlineError(passwordLayout, password, R.string.please_enter_a_password)
        assertTrue(password.hasFocus())

        password.setText("s")
        assertNull(passwordLayout.error)
    }

    @Test
    fun submitWithMismatch_showsInlineErrorOnRetypedPassword() {
        password.setText("secret1")
        rePassword.setText("secret1")

        assertFalse(activity.validateRegistrationInfo(info(password = "secret1", rePassword = "secret2")))

        assertInlineError(rePasswordLayout, rePassword, R.string.password_doesn_t_match)
        assertTrue(rePassword.hasFocus())
    }

    private fun assertInlineError(layout: TextInputLayout, field: EditText, messageRes: Int) {
        assertEquals(activity.getString(messageRes), layout.error?.toString())
        assertNull("native EditText error popup must not be used", field.error)
        assertNull("trailing error icon must be disabled", layout.errorIconDrawable)
        assertEquals(TextInputLayout.END_ICON_PASSWORD_TOGGLE, layout.endIconMode)
        assertTrue("eye toggle must stay visible", layout.isEndIconVisible)
    }

    private fun info(password: String, rePassword: String) = LearnerRegistrationInfo(
        "newlearner", password, rePassword, "", "", "", "", "English", "", "", "", "male"
    )
}
