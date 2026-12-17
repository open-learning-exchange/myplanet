package org.ole.planet.myplanet.ui.calendar

import android.widget.TextView
import androidx.core.widget.doAfterTextChanged
import com.applandeo.materialcalendarview.CalendarView

fun CalendarView.collapseHeaderSpacing() {
    val label = findViewById<TextView>(com.applandeo.materialcalendarview.R.id.currentDateLabel) ?: return
    label.doAfterTextChanged { text ->
        val raw = text?.toString() ?: return@doAfterTextChanged
        val collapsed = collapseSpaces(raw)
        if (collapsed != raw) label.text = collapsed
    }
    label.text = label.text
}

internal fun collapseSpaces(text: String): String = text.replace(Regex(" {2,}"), " ")
