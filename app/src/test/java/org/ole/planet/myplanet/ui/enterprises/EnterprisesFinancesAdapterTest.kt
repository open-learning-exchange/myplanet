package org.ole.planet.myplanet.ui.enterprises

import android.content.Context
import android.view.LayoutInflater
import android.view.View
import androidx.appcompat.R as AppCompatR
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.mockk.every
import io.mockk.just
import io.mockk.mockkObject
import io.mockk.runs
import io.mockk.unmockkObject
import io.mockk.verify
import java.io.File
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.ole.planet.myplanet.databinding.RowFinanceBinding
import org.ole.planet.myplanet.model.Transaction
import org.ole.planet.myplanet.utils.FileUtils
import org.ole.planet.myplanet.utils.ImageViewerUtils

@RunWith(AndroidJUnit4::class)
class EnterprisesFinancesAdapterTest {

    private lateinit var context: Context
    private lateinit var tempDir: File

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        context.setTheme(AppCompatR.style.Theme_AppCompat)
        tempDir = File(context.cacheDir, "test_ole_${System.currentTimeMillis()}").apply { mkdirs() }
        mockkObject(FileUtils)
        every { FileUtils.getOlePath(any()) } returns "${tempDir.absolutePath}/"
    }

    @After
    fun tearDown() {
        unmockkObject(FileUtils)
        tempDir.deleteRecursively()
    }

    private fun bind(imageNames: List<String>): RowFinanceBinding {
        val adapter = EnterprisesFinancesAdapter(context)
        adapter.submitList(listOf(Transaction("tx1", 1L, "rent", "debit", 100.0, 500.0, imageNames)))
        val holder = EnterprisesFinancesAdapter.FinanceViewHolder(RowFinanceBinding.inflate(LayoutInflater.from(context)))
        adapter.onBindViewHolder(holder, 0)
        return holder.binding
    }

    @Test
    fun `row shows how many receipts it has`() {
        assertEquals(View.GONE, bind(emptyList()).receiptCount.visibility)
        assertEquals("1 receipt", bind(listOf("a.jpg")).receiptCount.text.toString())
        val two = bind(listOf("a.jpg", "b.jpg")).receiptCount
        assertEquals("2 receipts", two.text.toString())
        assertEquals(View.VISIBLE, two.visibility)
    }

    @Test
    fun `receipt count opens only the images that are on the device`() {
        mockkObject(ImageViewerUtils)
        every { ImageViewerUtils.showImages(any(), any()) } just runs
        val file = File(tempDir, "team_attachments/tx1/a.jpg").apply { parentFile!!.mkdirs(); createNewFile() }

        bind(listOf("a.jpg", "missing.jpg")).receiptCount.performClick()

        verify { ImageViewerUtils.showImages(any(), listOf(file.absolutePath)) }
        unmockkObject(ImageViewerUtils)
    }

    @Test
    fun `edit button shows only when editing is allowed`() {
        val transaction = Transaction("tx1", 1L, "rent", "debit", 30.0, -30.0)
        val edited = mutableListOf<Transaction>()
        val editable = EnterprisesFinancesAdapter(context, onEdit = { edited.add(it) })
        editable.submitList(listOf(transaction))
        val holder = EnterprisesFinancesAdapter.FinanceViewHolder(RowFinanceBinding.inflate(LayoutInflater.from(context)))

        editable.onBindViewHolder(holder, 0)
        assertEquals(View.GONE, holder.binding.editTransaction.visibility)

        editable.setCanEdit(true)
        editable.onBindViewHolder(holder, 0)
        assertEquals(View.VISIBLE, holder.binding.editTransaction.visibility)
        holder.binding.editTransaction.performClick()
        assertEquals(listOf(transaction), edited)
    }
}
