package com.brandmauer.voxum

import android.animation.ArgbEvaluator
import android.animation.ValueAnimator
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.text.TextPaint
import android.text.style.CharacterStyle
import android.view.MotionEvent
import android.view.View
import android.widget.ImageView
import java.util.WeakHashMap

/** Визуальные эффекты: нажатие, автоповтор, вспышка ответа, смена цвета, проявление строки. */
object Fx {
    private const val HOLD_MS = 400L
    private const val REPEAT_MS = 220L

    private fun cover(view: View, color: Int) = GradientDrawable().apply {
        cornerRadius = 8 * view.resources.displayMetrics.density
        setColor(color)
        setBounds(0, 0, view.width, view.height)
    }

    /** Кнопка уменьшается под пальцем; с repeat удержание повторяет команду с подсветкой. */
    fun press(view: View, highlight: Int = 0, repeat: (() -> Unit)? = null) {
        var held = false
        var light: Drawable? = null
        val again = object : Runnable {
            override fun run() {
                if (!view.isAttachedToWindow) return
                if (!held) {
                    held = true
                    light = cover(view, (highlight and 0x00FFFFFF) or 0x40000000).also { view.overlay.add(it) }
                }
                repeat?.invoke()
                view.postDelayed(this, REPEAT_MS)
            }
        }
        fun release() {
            view.removeCallbacks(again)
            light?.let { view.overlay.remove(it) }
            light = null
            view.animate().scaleX(1f).scaleY(1f).setDuration(100).start()
        }
        view.setOnTouchListener { v, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    held = false
                    v.animate().scaleX(0.95f).scaleY(0.95f).setDuration(70).start()
                    if (repeat != null) v.postDelayed(again, HOLD_MS)
                    false
                }
                MotionEvent.ACTION_MOVE -> {
                    if (event.x < 0 || event.y < 0 || event.x > v.width || event.y > v.height) release()
                    false
                }
                MotionEvent.ACTION_UP -> {
                    release()
                    // после удержания отдельного нажатия уже не нужно
                    if (held) v.isPressed = false
                    held
                }
                MotionEvent.ACTION_CANCEL -> {
                    release()
                    false
                }
                else -> false
            }
        }
    }

    /** Короткая вспышка поверх кнопки. */
    fun flash(view: View, color: Int) {
        if (!view.isAttachedToWindow || view.width == 0) return
        val light = cover(view, color)
        view.overlay.add(light)
        ValueAnimator.ofInt(170, 0).apply {
            duration = 450
            addUpdateListener {
                light.alpha = it.animatedValue as Int
                view.invalidate()
                if (it.animatedFraction >= 1f) view.overlay.remove(light)
            }
            start()
        }
    }

    private class Look(var fill: Int, var ink: Int, var run: ValueAnimator? = null)

    private val looks = WeakHashMap<View, Look>()

    /** Плавно переводит фон и значок кнопки в новые цвета. */
    fun recolor(view: ImageView, fill: Int, ink: Int, shape: (Int) -> Drawable) {
        fun paint(look: Look, back: Int, front: Int) {
            look.fill = back
            look.ink = front
            view.background = shape(back)
            view.setColorFilter(front)
        }
        val old = looks[view]
        if (old == null) {
            val look = Look(fill, ink)
            looks[view] = look
            paint(look, fill, ink)
            return
        }
        old.run?.cancel()
        val fromFill = old.fill
        val fromInk = old.ink
        if (fromFill == fill && fromInk == ink) return paint(old, fill, ink)
        val mix = ArgbEvaluator()
        old.run = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 220
            addUpdateListener {
                val t = it.animatedFraction
                paint(old, mix.evaluate(t, fromFill, fill) as Int, mix.evaluate(t, fromInk, ink) as Int)
            }
            start()
        }
    }

    /** Проявление текста: прозрачность растёт от нуля. */
    class Fade : CharacterStyle() {
        var amount = 1f
        override fun updateDrawState(paint: TextPaint) {
            paint.alpha = (paint.alpha * amount).toInt()
        }
    }
}
