package org.ole.planet.myplanet.ui.components

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.util.AttributeSet
import android.view.View
import androidx.core.content.ContextCompat
import org.ole.planet.myplanet.R

class MediaTimelineView @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null, defStyleAttr: Int = 0) : View(context, attrs, defStyleAttr) {
    private val keptPaint = paint(R.color.dashboard_accent_blue, R.dimen.media_timeline_bar)
    private val cutPaint = paint(R.color.hint_color, R.dimen.media_timeline_bar).apply { alpha = CUT_ALPHA }
    private val playheadPaint = paint(R.color.colorAccent, R.dimen.media_timeline_playhead)
    private var bars: List<Float> = emptyList()
    private var keptStart = 0f
    private var keptEnd = 1f
    private var playhead = 0f

    private fun paint(color: Int, width: Int) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        this.color = ContextCompat.getColor(context, color)
        strokeWidth = resources.getDimension(width)
        strokeCap = Paint.Cap.ROUND
    }

    fun setBars(bars: List<Float>) {
        if (this.bars == bars) return
        this.bars = bars
        invalidate()
    }

    fun setKeptRange(start: Float, end: Float) {
        keptStart = start
        keptEnd = end
        invalidate()
    }

    fun setPlayhead(position: Float) {
        playhead = position.coerceIn(0f, 1f)
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val left = paddingLeft.toFloat()
        val span = width - paddingLeft - paddingRight.toFloat()
        val center = height / 2f
        if (bars.isEmpty()) {
            canvas.drawLine(left, center, left + span, center, cutPaint)
            canvas.drawLine(left + span * keptStart, center, left + span * keptEnd, center, keptPaint)
        }
        val tallest = center - keptPaint.strokeWidth
        bars.forEachIndexed { index, loudness ->
            if (loudness < 0) return@forEachIndexed
            val position = (index + 0.5f) / bars.size
            val x = left + span * position
            val reach = tallest * loudness
            canvas.drawLine(x, center - reach, x, center + reach, if (position in keptStart..keptEnd) keptPaint else cutPaint)
        }
        val x = left + span * playhead
        canvas.drawLine(x, playheadPaint.strokeWidth, x, height - playheadPaint.strokeWidth, playheadPaint)
    }

    companion object {
        private const val CUT_ALPHA = 110
    }
}
