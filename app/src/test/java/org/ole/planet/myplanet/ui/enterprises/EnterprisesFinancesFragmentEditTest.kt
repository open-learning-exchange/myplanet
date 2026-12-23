package org.ole.planet.myplanet.ui.enterprises

import android.net.Uri
import android.os.Looper
import android.view.View
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.Spinner
import androidx.appcompat.app.AlertDialog
import androidx.core.os.bundleOf
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.textfield.TextInputLayout
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import javax.inject.Inject
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.ole.planet.myplanet.R
import org.ole.planet.myplanet.data.room.dao.TeamDao
import org.ole.planet.myplanet.model.MyTeam
import org.ole.planet.myplanet.services.SharedPrefManager
import org.ole.planet.myplanet.ui.dashboard.TestDashboardElementActivity
import org.ole.planet.myplanet.utils.UrlUtils
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog

@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class)
class EnterprisesFinancesFragmentEditTest {
    @get:Rule
    val hiltRule = HiltAndroidRule(this)

    @Inject
    lateinit var teamDao: TeamDao

    @Inject
    lateinit var sharedPrefManager: SharedPrefManager

    @Before
    fun setUp() {
        hiltRule.inject()
        UrlUtils.init(sharedPrefManager)
    }

    private fun waitFor(condition: () -> Boolean) {
        val deadline = System.nanoTime() + 10_000_000_000L
        while (!condition() && System.nanoTime() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(20)
        }
        assertTrue("condition was not met in time", condition())
    }

    @Test
    fun `edit dialog is prefilled and saves the change`() {
        runBlocking {
            teamDao.upsert(MyTeam().apply {
                _id = "tx1"; _rev = "1-a"; teamId = "team"; docType = "transaction"; status = "active"
                type = "debit"; description = "rent"; amount = 1250.75; date = 1000L; imageNames = listOf("a.jpg", "b.jpg")
            })
        }
        val controller = Robolectric.buildActivity(TestDashboardElementActivity::class.java).setup()
        val fragment = EnterprisesFinancesFragment().apply { arguments = bundleOf("id" to "team") }
        controller.get().supportFragmentManager.beginTransaction().add(R.id.fragment_container, fragment).commitNow()
        val list = fragment.requireView().findViewById<RecyclerView>(R.id.rv_finance)
        waitFor { list.adapter?.itemCount == 2 }
        val holder = list.adapter!!.createViewHolder(FrameLayout(controller.get()), list.adapter!!.getItemViewType(1))
        @Suppress("UNCHECKED_CAST")
        (list.adapter as RecyclerView.Adapter<RecyclerView.ViewHolder>).bindViewHolder(holder, 1)

        holder.itemView.findViewById<View>(R.id.editTransaction).performClick()
        shadowOf(Looper.getMainLooper()).idle()

        val dialog = ShadowDialog.getLatestDialog() as AlertDialog
        val note: EditText = dialog.findViewById<TextInputLayout>(R.id.tl_note)!!.editText!!
        assertEquals("rent", note.text.toString())
        assertEquals("1250.75", dialog.findViewById<TextInputLayout>(R.id.tl_amount)!!.editText!!.text.toString())
        assertEquals(1, dialog.findViewById<Spinner>(R.id.spn_type)!!.selectedItemPosition)

        val receipts = dialog.findViewById<LinearLayout>(R.id.receipts)!!
        assertEquals(2, receipts.childCount)
        assertEquals(View.GONE, dialog.findViewById<View>(R.id.btn_add_image)!!.visibility)
        receipts.getChildAt(0).performClick()
        (ShadowDialog.getLatestDialog() as AlertDialog).getButton(AlertDialog.BUTTON_NEGATIVE).performClick()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(1, receipts.childCount)
        assertEquals(View.VISIBLE, dialog.findViewById<View>(R.id.btn_add_image)!!.visibility)

        note.setText("rent for May")
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
        waitFor { runBlocking { teamDao.getById("tx1")!!.updated } }

        val saved = runBlocking { teamDao.getById("tx1")!! }
        assertEquals("rent for May", saved.description)
        assertEquals("debit", saved.type)
        assertEquals(listOf("b.jpg"), saved.receiptNames())
        assertEquals(listOf("a.jpg"), saved.removedImageNames)
        assertEquals(1000L, saved.date)
        assertEquals(1250.75, saved.amount, 0.0)
        controller.pause().stop().destroy()
    }

    @Test
    fun `only jpeg png and webp are accepted as receipts`() {
        val types = listOf("image/jpeg", "image/png", "image/webp", "image/gif", "application/pdf", null)
            .withIndex().associate { (index, type) -> Uri.parse("content://receipts/$index") to type }

        val accepted = EnterprisesFinancesFragment.supportedReceipts(types.keys.toList()) { types[it] }

        assertEquals(types.keys.take(3), accepted)
    }
}
