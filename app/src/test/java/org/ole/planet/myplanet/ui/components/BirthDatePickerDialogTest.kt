package org.ole.planet.myplanet.ui.components

import android.app.Application
import android.os.Looper
import android.view.View
import android.widget.NumberPicker
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.ole.planet.myplanet.R
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import org.robolectric.shadows.ShadowDialog

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class)
@LooperMode(LooperMode.Mode.PAUSED)
class BirthDatePickerDialogTest {

    private fun open(current: String?, onPicked: (Int, Int, Int) -> Unit = { _, _, _ -> }): AlertDialog {
        val activity = Robolectric.buildActivity(AppCompatActivity::class.java).setup().get()
        BirthDatePicker.show(activity, current, onPicked)
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        return ShadowDialog.getLatestDialog() as AlertDialog
    }

    private fun NumberPicker.userStep() {
        NumberPicker::class.java
            .getDeclaredMethod("setValueInternal", Int::class.javaPrimitiveType, Boolean::class.javaPrimitiveType)
            .apply { isAccessible = true }
            .invoke(this, value + 1, true)
        Shadows.shadowOf(Looper.getMainLooper()).idle()
    }

    @Test
    fun `with no saved date, Set is off and the hint shows until a wheel is moved`() {
        var picked: Triple<Int, Int, Int>? = null
        val dialog = open(null) { y, m, d -> picked = Triple(y, m, d) }
        val set = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
        val year = dialog.findViewById<NumberPicker>(R.id.np_year)!!

        assertFalse(set.isEnabled)
        assertEquals(View.VISIBLE, dialog.findViewById<TextView>(R.id.tv_hint)!!.visibility)
        assertEquals(LocalDate.now().year - 20, year.value)

        set.performClick()
        assertNull(picked)

        year.userStep()
        assertTrue(set.isEnabled)
        set.performClick()
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        assertEquals(Triple(LocalDate.now().year - 19, 0, 1), picked)
    }

    @Test
    fun `a saved date opens on that date with Set ready and no hint`() {
        val dialog = open("1990-05-12")

        assertTrue(dialog.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled)
        assertEquals(View.GONE, dialog.findViewById<TextView>(R.id.tv_hint)!!.visibility)
        assertEquals(1990, dialog.findViewById<NumberPicker>(R.id.np_year)!!.value)
        assertEquals(5, dialog.findViewById<NumberPicker>(R.id.np_month)!!.value)
        assertEquals(12, dialog.findViewById<NumberPicker>(R.id.np_day)!!.value)
    }

    @Test
    fun `Set looks faded while it is off and full colour once a wheel moves`() {
        val dialog = open(null)
        val set = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
        val cancel = dialog.getButton(AlertDialog.BUTTON_NEGATIVE)

        assertNotEquals(cancel.currentTextColor, set.currentTextColor)

        dialog.findViewById<NumberPicker>(R.id.np_year)!!.userStep()

        assertEquals(cancel.currentTextColor, set.currentTextColor)
    }
}
