package org.ole.planet.myplanet.ui.settings

import android.os.Looper
import android.widget.AutoCompleteTextView
import android.widget.EditText
import android.widget.Spinner
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.preference.Preference
import androidx.preference.PreferenceFragmentCompat
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import javax.inject.Inject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.ole.planet.myplanet.R
import org.ole.planet.myplanet.services.SharedPrefManager
import org.ole.planet.myplanet.utils.CurrencyFormat
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config

@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class)
class CurrencyFormatDialogFragmentTest {
    @get:Rule
    val hiltRule = HiltAndroidRule(this)

    @Inject
    lateinit var sharedPrefManager: SharedPrefManager
    private lateinit var controller: ActivityController<SettingsActivity>

    @Before
    fun setUp() {
        hiltRule.inject()
        sharedPrefManager.setCurrencyFormat(null)
        controller = Robolectric.buildActivity(SettingsActivity::class.java).setup()
        idle()
    }

    @After
    fun tearDown() {
        controller.pause().stop().destroy()
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private fun preference(): Preference {
        val fragment = controller.get().supportFragmentManager.findFragmentById(android.R.id.content) as PreferenceFragmentCompat
        return fragment.findPreference("currency_format")!!
    }

    private fun openDialog(): AlertDialog {
        preference().performClick()
        idle()
        return currentDialog()!!
    }

    private fun currentDialog(): AlertDialog? {
        val fragment = controller.get().supportFragmentManager.findFragmentByTag(CurrencyFormatDialogFragment.TAG)
        return (fragment as? CurrencyFormatDialogFragment)?.dialog as? AlertDialog
    }

    private fun AlertDialog.fill(currency: String, symbol: String, thousands: Int, decimal: Int) {
        findViewById<AutoCompleteTextView>(R.id.et_currency)!!.setText(currency, false)
        findViewById<EditText>(R.id.et_symbol)!!.setText(symbol)
        findViewById<Spinner>(R.id.spn_thousands)!!.setSelection(thousands)
        findViewById<Spinner>(R.id.spn_decimal)!!.setSelection(decimal)
        idle()
    }

    private fun AlertDialog.click(button: Int) {
        getButton(button).performClick()
        idle()
    }

    @Test
    fun `saving stores the format and updates the settings summary`() {
        val dialog = openDialog()
        dialog.fill("GTQ", "Q", 0, 0)
        assertTrue(dialog.findViewById<TextView>(R.id.tv_preview)!!.text.contains("Q1,250.75"))

        dialog.click(AlertDialog.BUTTON_POSITIVE)

        assertEquals(CurrencyFormat("GTQ", "Q"), sharedPrefManager.getCurrencyFormat())
        assertEquals("GTQ · Q1,250.75", preference().summary)
        assertNull(currentDialog())
    }

    @Test
    fun `matching separators keep the dialog open and save nothing`() {
        val dialog = openDialog()
        dialog.fill("GTQ", "Q", 0, 1)

        dialog.click(AlertDialog.BUTTON_POSITIVE)

        assertTrue(currentDialog()!!.isShowing)
        assertNull(sharedPrefManager.getCurrencyFormat())
    }

    @Test
    fun `an unknown currency saves nothing`() {
        val dialog = openDialog()
        dialog.fill("not a currency", "Q", 0, 0)

        dialog.click(AlertDialog.BUTTON_POSITIVE)

        assertTrue(currentDialog()!!.isShowing)
        assertNull(sharedPrefManager.getCurrencyFormat())
    }

    @Test
    fun `rotation keeps unsaved choices`() {
        openDialog().fill("EUR", "€", 1, 1)

        controller.recreate()
        idle()
        currentDialog()!!.click(AlertDialog.BUTTON_POSITIVE)

        assertEquals(CurrencyFormat("EUR", "€", ".", ","), sharedPrefManager.getCurrencyFormat())
        assertEquals("EUR · €1.250,75", preference().summary)
    }

    @Test
    fun `clear goes back to plain numbers`() {
        sharedPrefManager.setCurrencyFormat(CurrencyFormat("GTQ", "Q"))

        openDialog().click(AlertDialog.BUTTON_NEUTRAL)

        assertNull(sharedPrefManager.getCurrencyFormat())
        assertEquals(controller.get().getString(R.string.currency_not_set), preference().summary)
    }
}
