package com.brandmauer.voxum

import android.animation.ValueAnimator
import android.app.Dialog
import android.content.Context
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.MotionEvent
import kotlin.math.abs
import android.view.View
import android.view.ViewGroup
import android.view.ViewConfiguration
import android.view.WindowManager
import android.view.Window
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/** Нижняя шторка вместо всплывающих окон; вызовы как у AlertDialog.Builder. */
class Sheet(private val c: Context, private val slide: Boolean = true) {
    private var title: CharSequence? = null
    private var message: CharSequence? = null
    private var view: View? = null
    private var items: Array<out CharSequence> = emptyArray()
    private var checked = -1
    private var onItem: ((Dialog, Int) -> Unit)? = null
    private val buttons = mutableListOf<Pair<String, ((Dialog, Int) -> Unit)?>>()

    fun setTitle(text: CharSequence) = apply { title = text }
    fun setMessage(text: CharSequence) = apply { message = text }
    fun setView(content: View) = apply { view = content }
    fun setItems(list: Array<out CharSequence>, action: (Dialog, Int) -> Unit) = apply {
        items = list
        onItem = action
    }
    fun setSingleChoiceItems(list: Array<out CharSequence>, selected: Int, action: (Dialog, Int) -> Unit) =
        setItems(list, action).apply { checked = selected }
    fun setPositiveButton(text: String, action: ((Dialog, Int) -> Unit)?) = apply { buttons.add(text to action) }
    fun setNeutralButton(text: String, action: ((Dialog, Int) -> Unit)?) = setPositiveButton(text, action)
    fun setNegativeButton(text: String, action: ((Dialog, Int) -> Unit)?) = setPositiveButton(text, action)

    private fun dp(v: Int) = (v * c.resources.displayMetrics.density).toInt()

    private fun text(value: CharSequence, size: Float) = TextView(c).apply {
        text = value
        textSize = size
        setTextColor(Ui.fg(c))
        setPadding(dp(4), dp(10), dp(4), dp(10))
    }

    fun show(): Dialog {
        val dialog = Animated(c)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        val scroll = ScrollView(c)
        val body = object : LinearLayout(c) {
            private var x0 = 0f
            private var y0 = 0f
            private var t0 = 0L
            private var allowed = false
            private var drag = false
            private val slop = ViewConfiguration.get(c).scaledTouchSlop

            /** Жест перехватывается здесь: ScrollView внутри не может его запретить. */
            override fun dispatchTouchEvent(e: MotionEvent): Boolean {
                val dy = e.rawY - y0
                when (e.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        x0 = e.rawX
                        y0 = e.rawY
                        t0 = e.eventTime
                        drag = false
                        // тянуть можно за верх шторки или когда список прокручен в начало
                        allowed = e.y < scroll.top || !scroll.canScrollVertically(-1)
                        super.dispatchTouchEvent(e)
                        return true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        if (!drag && allowed && dy > slop && dy > abs(e.rawX - x0) * 1.2f) {
                            drag = true
                            val cancel = MotionEvent.obtain(e)
                            cancel.action = MotionEvent.ACTION_CANCEL
                            super.dispatchTouchEvent(cancel)
                            cancel.recycle()
                        }
                        if (drag) {
                            translationY = (dy - slop).coerceAtLeast(0f)
                            return true
                        }
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> if (drag) {
                        drag = false
                        val fast = dy > dp(32) && dy / (e.eventTime - t0).coerceAtLeast(1) > resources.displayMetrics.density * 0.5f
                        if (e.actionMasked == MotionEvent.ACTION_UP && (dy > dp(80) || fast)) dialog.dismiss()
                        else animate().translationY(0f).start()
                        return true
                    }
                }
                return super.dispatchTouchEvent(e)
            }
        }.apply {
            orientation = LinearLayout.VERTICAL
            // поле ввода не получает фокус само, клавиатура не выскакивает
            isFocusableInTouchMode = true
            descendantFocusability = ViewGroup.FOCUS_BEFORE_DESCENDANTS
            setPadding(dp(16), dp(8), dp(16), dp(16))
            val r = dp(20).toFloat()
            background = GradientDrawable().apply {
                setColor(Ui.sf(c))
                cornerRadii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f)
            }
        }
        body.addView(View(c).apply { background = Ui.box(c, Ui.ol(c)) },
            LinearLayout.LayoutParams(dp(36), dp(4)).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                topMargin = dp(4)
                bottomMargin = dp(4)
            })
        title?.let { body.addView(text(it, 20f)) }
        val list = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL }
        message?.let { list.addView(text(it, 16f)) }
        view?.let {
            list.addView(it)
            Ui.arrange(it)
        }
        items.forEachIndexed { i, item ->
            val mark = if (checked < 0) "" else if (i == checked) "●  " else "○  "
            list.addView(text("$mark$item", 17f).apply {
                minHeight = dp(52)
                gravity = Gravity.CENTER_VERTICAL
                background = Ui.tile(c, 0)
                setOnClickListener {
                    dialog.dismiss()
                    onItem?.invoke(dialog, i)
                }
            })
        }
        scroll.addView(list)
        body.addView(scroll, LinearLayout.LayoutParams(-1, -2, 1f))
        buttons.forEach { (name, action) ->
            body.addView(Ui.frame(Button(c)).apply {
                text = name
                isAllCaps = false
                setOnClickListener {
                    dialog.dismiss()
                    action?.invoke(dialog, 0)
                }
                (layoutParams as LinearLayout.LayoutParams).apply { topMargin = dp(Ui.GAP); bottomMargin = 0 }
            })
        }
        dialog.setContentView(body)
        dialog.body = body
        dialog.window?.run {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setGravity(Gravity.BOTTOM)
            setWindowAnimations(0)
            decorView.setPadding(0, 0, 0, 0)
            setLayout(-1, -2)
            addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            setDimAmount(if (slide) 0f else DIM)
            setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        }
        dialog.show()
        if (slide) {
            body.translationY = dp(300).toFloat()
            body.animate().translationY(0f).setDuration(200).start()
            dialog.dim(0f, DIM, 200)
        }
        return dialog
    }
}

private const val DIM = 0.5f
private const val CLOSE_MS = 180L

/** Окно шторки: закрывается уезжая вниз, затемнение гаснет вместе с ней. */
private class Animated(context: Context) : Dialog(context) {
    var body: View? = null
    private var closing = false

    fun dim(from: Float, to: Float, time: Long) {
        ValueAnimator.ofFloat(from, to).apply {
            duration = time
            addUpdateListener {
                if (isShowing) window?.setDimAmount(it.animatedValue as Float)
            }
            start()
        }
    }

    override fun dismiss() {
        val view = body
        if (closing) return
        if (view == null || !isShowing || !view.isAttachedToWindow) {
            super.dismiss()
            return
        }
        closing = true
        // пока шторка уезжает, нажатия проходят к экрану под ней
        window?.addFlags(WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE)
        dim(window?.attributes?.dimAmount ?: DIM, 0f, CLOSE_MS)
        view.animate().translationY(view.height.toFloat()).setDuration(CLOSE_MS).withEndAction {
            try {
                super.dismiss()
            } catch (e: IllegalArgumentException) {
                // экран под шторкой уже закрыт
            }
        }.start()
    }
}
