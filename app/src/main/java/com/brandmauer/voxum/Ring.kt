package com.brandmauer.voxum

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.os.SystemClock
import android.view.View

/** Вращающаяся дуга прогресса вокруг кнопки микрофона. */
class Ring(context: Context) : View(context) {
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeWidth = 5 * resources.displayMetrics.density
        color = Ui.pri(context)
    }

    override fun onDraw(canvas: Canvas) {
        val edge = line.strokeWidth
        val angle = SystemClock.uptimeMillis() % 1200 * 0.3f
        canvas.drawArc(edge, edge, width - edge, height - edge, angle, 100f, false, line)
        postInvalidateOnAnimation()
    }
}
