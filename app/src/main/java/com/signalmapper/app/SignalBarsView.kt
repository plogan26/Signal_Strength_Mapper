package com.signalmapper.app

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.util.AttributeSet
import android.view.View

/** Four signal bars, like the ones in the status bar. */
class SignalBarsView(context: Context, attrs: AttributeSet?) : View(context, attrs) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

    var level = Level.NO_SERVICE
        set(value) {
            field = value
            contentDescription = if (value == Level.NO_SERVICE) value.label else "${value.value} of 4 bars"
            invalidate()
        }

    override fun onDraw(canvas: Canvas) {
        val gap = width * 0.1f
        val bar = (width - 3 * gap) / 4
        for (i in 0 until 4) {
            paint.color = if (i < level.value) level.color else context.getColor(R.color.bar_empty)
            val left = i * (bar + gap)
            canvas.drawRoundRect(left, height * (0.7f - 0.7f * i / 3), left + bar, height.toFloat(), bar / 4, bar / 4, paint)
        }
    }
}
