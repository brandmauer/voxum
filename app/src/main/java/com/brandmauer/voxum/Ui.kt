package com.brandmauer.voxum

import android.app.Activity
import android.content.Context
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.widget.FrameLayout
import android.widget.SeekBar
import android.widget.Switch
import kotlin.math.abs
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.graphics.drawable.StateListDrawable
import android.widget.Button
import android.widget.EditText
import android.view.Gravity
import android.view.View
import android.view.HapticFeedbackConstants
import android.media.AudioManager
import android.widget.TextView
import android.widget.ImageButton
import android.widget.LinearLayout

/** Тема: системная, светлая или тёмная. */
object Ui {
    private fun prefs(c: Context) = c.getSharedPreferences("ui", Context.MODE_PRIVATE)
    fun mode(c: Context) = prefs(c).getInt("theme", 0)

    fun dark(c: Context) = when (mode(c)) {
        1 -> false
        2 -> true
        else -> c.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK ==
            Configuration.UI_MODE_NIGHT_YES
    }

    fun fg(c: Context) = if (dark(c)) 0xFFE3E2E8.toInt() else 0xFF07080A.toInt()
    fun bg(c: Context) = if (dark(c)) 0xFF111318.toInt() else 0xFFFFFFFF.toInt()
    fun sf2(c: Context) = if (dark(c)) 0xFF272A31.toInt() else 0xFFDFE4EF.toInt()
    fun ol(c: Context) = if (dark(c)) 0xFF444852.toInt() else 0xFF8F96A8.toInt()
    fun sf(c: Context) = if (dark(c)) 0xFF1B1D23.toInt() else 0xFFFFFFFF.toInt()

    private val accentNames = arrayOf("Синий", "Зелёный", "Фиолетовый", "Красный", "Оранжевый", "Бирюзовый")
    private val accentColors = arrayOf(
        longArrayOf(0xFF0B57D0, 0xFFFFFFFF, 0xFFD3E3FD, 0xFF062E6F) to longArrayOf(0xFFA8C7FA, 0xFF062E6F, 0xFF0842A0, 0xFFD3E3FD),
        longArrayOf(0xFF146C2E, 0xFFFFFFFF, 0xFFC4EED0, 0xFF072711) to longArrayOf(0xFF6DD58C, 0xFF0A3818, 0xFF0F5223, 0xFFC4EED0),
        longArrayOf(0xFF6750A4, 0xFFFFFFFF, 0xFFEADDFF, 0xFF21005D) to longArrayOf(0xFFD0BCFF, 0xFF381E72, 0xFF4F378B, 0xFFEADDFF),
        longArrayOf(0xFFB3261E, 0xFFFFFFFF, 0xFFF9DEDC, 0xFF410E0B) to longArrayOf(0xFFF2B8B5, 0xFF601410, 0xFF8C1D18, 0xFFF9DEDC),
        longArrayOf(0xFF9A4600, 0xFFFFFFFF, 0xFFFFDCC7, 0xFF311300) to longArrayOf(0xFFFFB688, 0xFF512400, 0xFF733400, 0xFFFFDCC7),
        longArrayOf(0xFF006A6A, 0xFFFFFFFF, 0xFF9CF1F0, 0xFF002020) to longArrayOf(0xFF80D5D4, 0xFF003737, 0xFF004F50, 0xFF9CF1F0)
    )
    private val custom get() = accentNames.size
    private fun accent(c: Context) = prefs(c).getInt("accent", 0).coerceIn(0, custom)
    private fun customColor(c: Context) = prefs(c).getInt("custom", 0xFF0B57D0.toInt())

    private fun blend(a: Int, b: Int, t: Float): Int {
        fun mix(x: Int, y: Int) = (x + (y - x) * t).toInt()
        return Color.rgb(mix(Color.red(a), Color.red(b)), mix(Color.green(a), Color.green(b)), mix(Color.blue(a), Color.blue(b)))
    }

    private fun light(v: Int) = (0.299f * Color.red(v) + 0.587f * Color.green(v) + 0.114f * Color.blue(v)) / 255f

    private fun color(c: Context, i: Int): Int {
        if (accent(c) < custom) {
            val pair = accentColors[accent(c)]
            return (if (dark(c)) pair.second else pair.first)[i].toInt()
        }
        // свой цвет используется ровно таким, каким выбран
        val main = customColor(c)
        return when (i) {
            0 -> main
            1 -> if (light(main) > 0.55f) Color.BLACK else Color.WHITE
            2 -> blend(main, bg(c), 0.75f)
            else -> blend(main, fg(c), 0.65f)
        }
    }
    /** Значки и подписи меню: в светлой теме мягче, чем текст. */
    fun ic(c: Context) = if (dark(c)) fg(c) else 0xFF5F6778.toInt()
    fun pri(c: Context) = color(c, 0)
    fun onp(c: Context) = color(c, 1)
    fun pc(c: Context) = color(c, 2)
    fun onpc(c: Context) = color(c, 3)

    /** Меняется при смене темы или акцента: экран нужно пересоздать. */
    fun stamp(c: Context) = mode(c) * 10 + accent(c) + if (accent(c) == custom) customColor(c) * 31 else 0

    /** Ближайший готовый цвет: для системных элементов при своём акценте. */
    private fun style(c: Context): Int {
        if (accent(c) < custom) return accent(c)
        fun hue(v: Int) = FloatArray(3).also { Color.colorToHSV(v, it) }[0]
        val own = hue(customColor(c))
        return accentColors.indices.minByOrNull {
            val d = abs(hue(accentColors[it].first[0].toInt()) - own)
            minOf(d, 360f - d)
        } ?: 0
    }

    fun tint(view: Switch) {
        val c = view.context
        val states = arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf())
        view.thumbTintList = ColorStateList(states, intArrayOf(pri(c), if (dark(c)) 0xFFB0B3BC.toInt() else 0xFFF1F1F1.toInt()))
        view.trackTintList = ColorStateList(states, intArrayOf((pri(c) and 0x00FFFFFF) or 0x80000000.toInt(), ol(c)))
    }

    private fun setAccent(a: Activity, index: Int, changed: () -> Unit, color: Int? = null) {
        val edit = prefs(a).edit().putInt("accent", index)
        if (color != null) edit.putInt("custom", color)
        edit.apply()
        changed()
    }

    /** Кружки: готовые цвета и свой. */
    fun accentRow(a: Activity, changed: () -> Unit) = LinearLayout(a).apply {
        for (i in 0..custom) {
            val fill = when {
                i < custom -> accentColors[i].let { if (dark(a)) it.second else it.first }[0].toInt()
                else -> customColor(a)
            }
            val circle = TextView(a).apply {
                text = if (i == accent(a)) "✓" else if (i == custom) "+" else ""
                textSize = 16f
                gravity = Gravity.CENTER
                setTextColor(if (light(fill) > 0.55f) Color.BLACK else Color.WHITE)
                background = round(fill)
                contentDescription = if (i < custom) accentNames[i] else "Свой цвет"
                setOnClickListener {
                    feedback(it)
                    if (i < custom) setAccent(a, i, changed) else pickColor(a, changed)
                }
            }
            val cell = FrameLayout(a)
            cell.addView(circle, FrameLayout.LayoutParams(dp(a, 34), dp(a, 34), Gravity.CENTER))
            addView(cell, LinearLayout.LayoutParams(0, dp(a, 46), 1f))
        }
    }

    private fun pickColor(a: Activity, changed: () -> Unit) {
        var value = customColor(a)
        val hsv = FloatArray(3).also { Color.colorToHSV(value, it) }
        val box = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL }
        val preview = View(a).apply { background = round(value) }
        box.addView(preview, LinearLayout.LayoutParams(dp(a, 72), dp(a, 72)).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            topMargin = dp(a, 12)
            bottomMargin = dp(a, 8)
        })
        val bars = mutableListOf<SeekBar>()
        val listener = object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(s: SeekBar?, progress: Int, fromUser: Boolean) {
                if (!fromUser) return
                value = Color.HSVToColor(floatArrayOf(bars[0].progress.toFloat(), bars[1].progress / 100f, bars[2].progress / 100f))
                preview.background = round(value)
            }
            override fun onStartTrackingTouch(s: SeekBar?) {}
            override fun onStopTrackingTouch(s: SeekBar?) {}
        }
        listOf(
            Triple("Оттенок", 359, hsv[0].toInt()),
            Triple("Насыщенность", 100, (hsv[1] * 100).toInt()),
            Triple("Яркость", 100, (hsv[2] * 100).toInt())
        ).forEach { (name, max, start) ->
            box.addView(TextView(a).apply {
                text = name
                textSize = 15f
                setTextColor(fg(a))
                tag = LABEL_TAG
            })
            val bar = SeekBar(a)
            bar.max = max
            bar.progress = start
            bar.setPadding(dp(a, 12), dp(a, 14), dp(a, 12), dp(a, 14))
            bar.setOnSeekBarChangeListener(listener)
            bars.add(bar)
            box.addView(bar)
        }
        Sheet(a).setTitle("Свой цвет").setView(box)
            .setPositiveButton("Применить") { _, _ -> setAccent(a, custom, changed, value) }
            .show()
    }

    /** Вызывать до super.onCreate. */
    @Suppress("DEPRECATION")
    fun apply(a: Activity) {
        val dark = dark(a)
        a.setTheme(
            if (dark) R.style.AppDark
            else R.style.AppLight
        )
        val overlays = if (dark) intArrayOf(R.style.Accent0Dark, R.style.Accent1Dark, R.style.Accent2Dark, R.style.Accent3Dark, R.style.Accent4Dark, R.style.Accent5Dark)
        else intArrayOf(R.style.Accent0, R.style.Accent1, R.style.Accent2, R.style.Accent3, R.style.Accent4, R.style.Accent5)
        a.theme.applyStyle(overlays[style(a)], true)
        a.window.statusBarColor = bg(a)
        a.window.decorView.setBackgroundColor(bg(a))
        a.window.decorView.systemUiVisibility =
            if (dark) 0 else View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
    }

    private fun dp(c: Context, v: Int) = (v * c.resources.displayMetrics.density).toInt()

    /** Все элементы — прямоугольники со скруглением 8dp, как в прототипе. */
    fun box(c: Context, fill: Int, stroke: Int = 0, width: Int = 1) = GradientDrawable().apply {
        cornerRadius = dp(c, 8).toFloat()
        setColor(fill)
        if (stroke != 0) setStroke(dp(c, width), stroke)
    }

    fun tile(c: Context, fill: Int) =
        RippleDrawable(ColorStateList.valueOf(0x55888888), box(c, fill), box(c, -1))

    private fun oval(fill: Int) = GradientDrawable().apply {
        setShape(GradientDrawable.OVAL)
        setColor(fill)
    }

    /** Круг: микрофон, стрелки и OK. */
    fun round(fill: Int) = RippleDrawable(ColorStateList.valueOf(0x55888888), oval(fill), oval(-1))

    fun <T : View> frame(view: T): T {
        val c = view.context
        view.background = when (view) {
            is Button -> RippleDrawable(ColorStateList.valueOf(0x55888888), box(c, 0, ol(c)), box(c, -1))
                .also { view.stateListAnimator = null }
            is EditText -> StateListDrawable().apply {
                addState(intArrayOf(android.R.attr.state_focused), box(c, 0, pri(c), 2))
                addState(intArrayOf(), box(c, 0, ol(c)))
            }
            else -> tile(c, sf2(c))
        }
        view.setPadding(dp(c, 10), dp(c, 7), dp(c, 10), dp(c, 7))
        view.minimumHeight = dp(c, 48)
        if (view is TextView) {
            view.textSize = 13f
            view.minHeight = dp(c, 48)
        }
        val margin = dp(c, 3)
        view.layoutParams = LinearLayout.LayoutParams(-1, -2).apply { setMargins(0, margin, 0, margin) }
        return view
    }

    /** Отступ между пунктами настроек; заметно больше, чем от названия до поля. */
    const val GAP = 12
    /** Отступ от названия до его поля. */
    const val LABEL = 4
    private const val LABEL_TAG = "label"
    /** Заголовки разделов настроек стоят плотнее остального. */
    const val SECTION_TAG = "section"
    private const val SECTION_GAP = 8

    private fun margins(view: View, top: Int) {
        val params = view.layoutParams as? android.view.ViewGroup.MarginLayoutParams ?: return
        params.topMargin = dp(view.context, top)
        params.bottomMargin = 0
        view.layoutParams = params
    }

    private fun column(view: View) =
        view is LinearLayout && view.orientation == LinearLayout.VERTICAL && view.tag != LABEL_TAG

    /** Единые вертикальные отступы: LABEL от названия до поля, GAP между пунктами. */
    fun arrange(view: View) {
        val group = if (view is android.widget.ScrollView) view.getChildAt(0) else view
        if (group == null || !column(group)) return margins(view, GAP)
        group as LinearLayout
        var previous: View? = null
        for (i in 0 until group.childCount) {
            val child = group.getChildAt(i)
            if (column(child)) {
                // отступы внутри блока задают его элементы
                margins(child, 0)
                arrange(child)
            } else {
                val plain = TextView::class.java
                val near = (previous?.tag == LABEL_TAG && child.tag != LABEL_TAG) ||
                    (previous?.javaClass == plain && child.javaClass == plain)
                margins(child, when {
                    near -> LABEL
                    child.tag == SECTION_TAG -> SECTION_GAP
                    else -> GAP
                })
            }
            previous = child
        }
    }

    fun <T : View> spaced(view: T, top: Int = GAP): T {
        view.layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(view.context, top) }
        return view
    }

    /** Название пункта настроек. */
    fun title(c: Context, value: String) = spaced(TextView(c).apply {
        text = value
        textSize = 14f
        setTypeface(null, Typeface.BOLD)
        setTextColor(fg(c))
        gravity = Gravity.CENTER_VERTICAL
        minHeight = dp(c, 32)
        tag = LABEL_TAG
    })

    /** Поле ввода или выбора. */
    fun input(c: Context) = spaced(frame(EditText(c)).apply {
        textSize = 14f
        // одна строка: все поля одной высоты
        inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        setTextColor(fg(c))
        minHeight = dp(c, 48)
        setPadding(dp(c, 12), dp(c, 10), dp(c, 12), dp(c, 10))
    }, 4)

    fun button(c: Context, value: String, action: (View) -> Unit) = spaced(frame(Button(c)).apply {
        text = value
        textSize = 14f
        isAllCaps = false
        minHeight = dp(c, 48)
        setOnClickListener { feedback(it); action(it) }
    })

    fun toggle(c: Context, value: String) = spaced(Switch(c).apply {
        text = value
        textSize = 14f
        setTypeface(null, Typeface.BOLD)
        setTextColor(fg(c))
        minHeight = dp(c, 48)
        tint(this)
    })

    /** Поле со значком внутри справа. */
    fun withIcon(input: EditText, res: Int, name: String, action: () -> Unit) =
        withIcons(input, Triple(res, name, action))

    /** Поле с несколькими значками внутри справа. */
    fun withIcons(input: EditText, vararg icons: Triple<Int, String, () -> Unit>) =
        spaced(FrameLayout(input.context).apply {
            val c = context
            input.setPadding(dp(c, 12), dp(c, 10), dp(c, 12 + 40 * icons.size), dp(c, 10))
            addView(input, FrameLayout.LayoutParams(-1, -2))
            val bar = LinearLayout(c)
            icons.forEach { (res, name, action) ->
                bar.addView(ImageButton(c).apply {
                    setImageResource(res)
                    setColorFilter(fg(c))
                    imageAlpha = 100
                    contentDescription = name
                    background = tile(c, 0)
                    setOnClickListener { feedback(it); action() }
                }, LinearLayout.LayoutParams(dp(c, 40), dp(c, 40)))
            }
            addView(bar, FrameLayout.LayoutParams(-2, -2, Gravity.END or Gravity.CENTER_VERTICAL))
        }, 4)

    /** Круглый «?», по нажатию — пояснение во всплывающем окне. */
    fun help(c: Context, title: String, text: String) = ImageButton(c).apply {
        setImageResource(R.drawable.ic_help)
        setColorFilter(fg(c))
        imageAlpha = 100
        contentDescription = "Пояснение: $title"
        background = tile(c, 0)
        layoutParams = LinearLayout.LayoutParams(dp(c, 32), dp(c, 32))
        setOnClickListener {
            feedback(it)
            Sheet(c)
                .setTitle(title)
                .setMessage(text)
                .setPositiveButton("Понятно", null)
                .show()
        }
    }

    /** Элемент на всю ширину и «?» справа. */
    fun withHelp(view: View, title: String, text: String) = spaced(LinearLayout(view.context)).apply {
        tag = LABEL_TAG
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = dp(context, 32)
        if (text.isNotEmpty()) addView(help(context, title, text))
        addView(view, LinearLayout.LayoutParams(0, -2, 1f).apply {
            if (text.isNotEmpty()) leftMargin = dp(context, 4)
        })
    }

    fun on(c: Context, key: String) = prefs(c).getBoolean(key, true)
    fun setOn(c: Context, key: String, value: Boolean) = prefs(c).edit().putBoolean(key, value).apply()

    /** Звук и вибрация нажатия по настройкам раздела «Интерфейс». */
    @Suppress("DEPRECATION")
    fun feedback(view: View) {
        val c = view.context
        view.isSoundEffectsEnabled = false
        if (on(c, "haptic")) view.performHapticFeedback(
            HapticFeedbackConstants.VIRTUAL_KEY, HapticFeedbackConstants.FLAG_IGNORE_GLOBAL_SETTING
        )
        if (on(c, "click")) (c.getSystemService(Context.AUDIO_SERVICE) as AudioManager)
            .playSoundEffect(AudioManager.FX_KEY_CLICK, 1f)
    }

    /** Нижняя панель: главная, пульт, настройки. */
    fun nav(c: Context, selected: Int, action: (Int) -> Unit) = LinearLayout(c).apply {
        listOf(
            R.drawable.ic_home to "Главная", R.drawable.ic_ir to "Пульт",
            R.drawable.ic_settings to "Настройки"
        ).forEachIndexed { i, (res, name) ->
            addView(TextView(c).apply {
                contentDescription = name
                gravity = Gravity.CENTER_HORIZONTAL
                setPadding(0, dp(c, 16), 0, 0)
                setCompoundDrawablesWithIntrinsicBounds(0, res, 0, 0)
                setOnClickListener {
                    it.isSoundEffectsEnabled = false
                    feedback(it)
                    action(i)
                }
            }, LinearLayout.LayoutParams(0, dp(c, 56), 1f))
        }
        select(this, selected)
    }

    fun select(bar: LinearLayout, selected: Int) {
        for (i in 0 until bar.childCount) {
            val item = bar.getChildAt(i) as TextView
            val color = if (i == selected) pri(item.context) else ic(item.context)
            item.setTextColor(ic(item.context))
            item.compoundDrawables[1]?.mutate()?.setTint(color)
        }
    }

    fun chooseTheme(a: Activity, changed: () -> Unit) {
        Sheet(a)
            .setTitle("Тема")
            .setSingleChoiceItems(arrayOf("Системная", "Светлая", "Тёмная"), mode(a)) { d, i ->
                prefs(a).edit().putInt("theme", i).apply()
                d.dismiss()
                changed()
            }
            .show()
    }
}
