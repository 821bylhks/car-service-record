package com.trackbook.headunit.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.util.AttributeSet
import android.view.View
import androidx.core.content.ContextCompat
import com.trackbook.headunit.R

class SpeedScaleView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private val majorTickPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ContextCompat.getColor(context, R.color.text_primary)
        strokeWidth = 3f
    }

    private val minorTickPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ContextCompat.getColor(context, R.color.text_secondary)
        strokeWidth = 2f
    }

    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ContextCompat.getColor(context, R.color.text_secondary)
        textSize = 24f
        textAlign = Paint.Align.CENTER
    }

    private val maxSpeedKmh = 240

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val padHorizontal = 24f
        val usableWidth = width - (padHorizontal * 2f)
        if (usableWidth <= 0f) return

        for (speed in 0..maxSpeedKmh step 10) {
            val fraction = speed.toFloat() / maxSpeedKmh.toFloat()
            val x = padHorizontal + (fraction * usableWidth)
            val isMajor = speed % 20 == 0

            if (isMajor) {
                canvas.drawLine(x, 0f, x, 18f, majorTickPaint)
                val label = if (speed == maxSpeedKmh) "240 km/h" else speed.toString()
                canvas.drawText(label, x, 44f, labelPaint)
            } else {
                canvas.drawLine(x, 0f, x, 10f, minorTickPaint)
            }
        }
    }
}
