package org.ole.planet.myplanet.utils

import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.widget.EditText
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ViewExtensionsTest {

    @Test
    fun textChanges_emitsInitialValue() = runTest {
        val editText = mockk<EditText>(relaxed = true)
        val mockEditable = mockk<Editable>(relaxed = true)
        every { mockEditable.toString() } returns "Initial"
        every { editText.text } returns mockEditable

        val initialText = editText.textChanges().first()
        assertEquals("Initial", initialText.toString())
    }

    @Test
    fun textChanges_emitsOnTextChanged() = runTest {
        val editText = mockk<EditText>(relaxed = true)
        val mockEditable = mockk<Editable>(relaxed = true)
        every { mockEditable.toString() } returns "Initial"
        every { editText.text } returns mockEditable

        val listenerSlot = slot<TextWatcher>()
        every { editText.addTextChangedListener(capture(listenerSlot)) } returns Unit

        val emittedValues = mutableListOf<String>()
        val job = launch(UnconfinedTestDispatcher(testScheduler)) {
            editText.textChanges().take(3).toList().forEach {
                emittedValues.add(it?.toString() ?: "")
            }
        }

        val listener = listenerSlot.captured
        listener.onTextChanged("First", 0, 0, 5)
        listener.onTextChanged("Second", 0, 0, 6)

        assertEquals(listOf("Initial", "First", "Second"), emittedValues)

        job.cancel()
        verify { editText.removeTextChangedListener(listener) }
    }

    @Test
    fun debounceDistinct_collapsesBurstWithinTimeout() = runTest {
        val result = flow {
            emit("a")
            delay(100.milliseconds)
            emit("ab")
            delay(100.milliseconds)
            emit("abc")
            delay(400.milliseconds)
        }.debounceDistinct(300).toList()

        assertEquals(listOf("abc"), result)
    }

    @Test
    fun debounceDistinct_dropsRepeatAfterDebounce() = runTest {
        val result = flow {
            emit("a")
            delay(400.milliseconds)
            emit("b")
            delay(100.milliseconds)
            emit("a")
            delay(400.milliseconds)
        }.debounceDistinct(300).toList()

        assertEquals(listOf("a"), result)
    }

    @Test
    fun debounceDistinct_emitsDistinctValuesSeparatedByTimeout() = runTest {
        val result = flow {
            emit("a")
            delay(400.milliseconds)
            emit("b")
            delay(400.milliseconds)
        }.debounceDistinct(300).toList()

        assertEquals(listOf("a", "b"), result)
    }

    @Test
    fun bindClearButton_showsOnlyWithTextAndClearsOnTap() {
        val editText = mockk<EditText>(relaxed = true)
        val editable = mockk<Editable>(relaxed = true)
        every { editable.length } returns 0
        every { editText.text } returns editable
        val clearButton = mockk<View>(relaxed = true)
        val watcher = slot<TextWatcher>()
        every { editText.addTextChangedListener(capture(watcher)) } returns Unit
        val click = slot<View.OnClickListener>()
        every { clearButton.setOnClickListener(capture(click)) } returns Unit

        editText.bindClearButton(clearButton)
        verify { clearButton.visibility = View.GONE }

        val typed = mockk<Editable>(relaxed = true)
        every { typed.length } returns 3
        watcher.captured.afterTextChanged(typed)
        verify { clearButton.visibility = View.VISIBLE }

        click.captured.onClick(clearButton)
        verify { editText.requestFocus() }
        verify { editable.clear() }
    }
}
