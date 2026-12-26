package com.brandmauer.voxum

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import android.graphics.drawable.LayerDrawable
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.FrameLayout
import android.animation.ValueAnimator
import android.text.SpannableStringBuilder
import android.view.VelocityTracker
import android.view.ViewConfiguration
import kotlin.math.abs
import java.util.concurrent.Executors

class RemoteActivity : Activity() {
    private val worker = Executors.newSingleThreadExecutor()
    private lateinit var controller: Controller
    private lateinit var spinner: Spinner
    private lateinit var status: TextView
    private lateinit var mic: ImageButton
    companion object {
        private const val SAVE_JOURNAL = 50
 var startPage = -1 }
    private var look = 0
    private lateinit var bar: Ring
    private lateinit var nav: LinearLayout
    private lateinit var home: LinearLayout
    private lateinit var remote: LinearLayout
    private lateinit var logScroll: ScrollView
    private var pending = 0
    private var devices = emptyList<Device>()
    private lateinit var mute: ImageButton
    private lateinit var talking: LinearLayout
    private lateinit var talker: TextView
    private lateinit var halo: View
    private lateinit var pages: FrameLayout
    private val fade = Fx.Fade()
    private var fading: ValueAnimator? = null
    private var newest: String? = null
    private var level = 0f
    private var downX = 0f
    private var downY = 0f
    private var dragging = false
    private var moving = false
    private var origin = 0
    private var tracker: VelocityTracker? = null

    override fun onCreate(state: Bundle?) {
        Ui.apply(this)
        look = Ui.stamp(this)
        super.onCreate(state)
        controller = Controller(this)
        build()
    }

    private fun build() {
        val pad = dp(8)
        val root = column().apply { setPadding(pad, 0, pad, pad) }
        spinner = Ui.frame(Spinner(this))
        val arrow = getDrawable(R.drawable.ic_down)!!.mutate()
        arrow.setTint(Ui.ic(this))
        spinner.background = LayerDrawable(arrayOf(spinner.background, arrow)).apply {
            setLayerGravity(1, Gravity.END or Gravity.CENTER_VERTICAL)
            setLayerSize(1, dp(24), dp(24))
            setLayerInsetEnd(1, dp(16))
        }
        spinner.setPadding(dp(8), dp(2), dp(40), dp(2))
        // те же отступы от краёв, что и у кнопок
        (spinner.layoutParams as LinearLayout.LayoutParams).apply { leftMargin = dp(4); rightMargin = dp(4) }
        spinner.minimumHeight = dp(48)
        root.addView(spinner)
        // выбор устройства в шторке, а не в выпадающем списке
        spinner.setOnTouchListener { _, event ->
            if (event.action == MotionEvent.ACTION_UP) Sheet(this)
                .setTitle("Устройство")
                .setSingleChoiceItems(devices.map { cap(it.name) }.toTypedArray(), spinner.selectedItemPosition) { _, i ->
                    spinner.setSelection(i)
                    getSharedPreferences("remote", MODE_PRIVATE).edit().putString("device", devices[i].name).apply()
                    if (devices[i].address != "tuya") getSharedPreferences("remote", MODE_PRIVATE)
                        .edit().putString("adb_device", devices[i].name).apply()
                }
                .show()
            true
        }
        home = column()
        remote = column().apply { visibility = View.GONE }
        status = TextView(this).apply {
            textSize = 12f
            setPadding(pad, pad, pad, pad)
        }
        status.setOnLongClickListener {
            Sheet(this).setTitle("Журнал").setItems(arrayOf("Копировать", "Сохранить как", "Поделиться", "Очистить")) { _, i ->
                when (i) {
                    0 -> copyJournal()
                    1 -> saveJournal()
                    2 -> startActivity(Intent.createChooser(
                        Intent(Intent.ACTION_SEND).setType("text/plain")
                            .putExtra(Intent.EXTRA_TEXT, Progress.journal()), "Журнал"
                    ))
                    else -> Progress.clear()
                }
            }.show()
            true
        }
        logScroll = ScrollView(this).apply {
            background = Ui.box(context, Ui.sf(context), Ui.ol(context))
            addView(status)
            // прокрутка лога не должна уезжать вместе со страницей
            setOnTouchListener { view, _ -> view.parent.requestDisallowInterceptTouchEvent(true); false }
        }
        home.addView(logScroll, LinearLayout.LayoutParams(-1, 0, 1f).apply { setMargins(dp(4), dp(8), dp(4), dp(4)) })
        pages = FrameLayout(this)
        pages.addView(home, FrameLayout.LayoutParams(-1, -1))
        pages.addView(remote, FrameLayout.LayoutParams(-1, -1))
        root.addView(pages, LinearLayout.LayoutParams(-1, 0, 1f))

        fun row(vararg buttons: View) {
            val line = LinearLayout(this).apply { isBaselineAligned = false }
            buttons.forEach {
                line.addView(it, LinearLayout.LayoutParams(0, -1, 1f).apply { setMargins(dp(4), dp(4), dp(4), dp(4)) })
            }
            remote.addView(line, LinearLayout.LayoutParams(-1, 0, 1f))
        }
        fun k(res: Int, name: String, fill: Int = Ui.sf2(this), code: () -> Int, times: () -> Int = { 1 }) =
            icon(res, name) { key(code(), times(), it) }.apply { background = Ui.tile(context, fill) }
        fun key(res: Int, name: String, code: Int) = k(res, name, code = { code })
        val red = 0xFFC84333.toInt()
        row(
            k(R.drawable.ic_power, "Включить", red, { 224 }).apply { setColorFilter(-1) },
            key(R.drawable.ic_list, "Меню ТВ", 82),
            k(R.drawable.ic_off, "Выключить", code = { number("POWER_OFF_KEY", 223) })
        )
        row(key(R.drawable.ic_back, "Назад", 4), key(R.drawable.ic_up, "Вверх", 19), key(R.drawable.ic_home, "Домой", 3))
        row(
            key(R.drawable.ic_left, "Влево", 21),
            key(R.drawable.ic_txt_ok, "OK", 23),
            key(R.drawable.ic_right, "Вправо", 22)
        )
        mute = key(R.drawable.ic_mute, "Без звука", 164)
        row(mute, key(R.drawable.ic_down, "Вниз", 20), key(R.drawable.ic_play, "Пауза", 85))
        row(
            k(R.drawable.ic_rew, "Назад по видео", code = { number("SEEK_BACK", 89) }),
            k(R.drawable.ic_volup, "Громче", code = { 24 }, times = { number("VOL_STEP", 3) }),
            k(R.drawable.ic_ff, "Вперёд по видео", code = { number("SEEK_FWD", 90) })
        )
        row(
            icon(R.drawable.ic_txt_ch, "Каналы") { showChannels() }.apply { background = Ui.tile(context, Ui.sf2(context)) },
            k(R.drawable.ic_voldown, "Тише", code = { 25 }, times = { number("VOL_STEP", 3) }),
            icon(R.drawable.ic_txt_tuya, "Сценарии Tuya") { showScenes(it) }.apply { background = Ui.tile(context, Ui.sf2(context)) }
        )
        // нажатие уменьшает все кнопки; стрелки и громкость повторяются при удержании
        val repeated = mapOf("Вверх" to 19, "Вниз" to 20, "Влево" to 21, "Вправо" to 22, "Громче" to 24, "Тише" to 25)
        for (i in 0 until remote.childCount) {
            val line = remote.getChildAt(i) as LinearLayout
            for (j in 0 until line.childCount) {
                val button = line.getChildAt(j)
                val code = repeated[button.contentDescription?.toString()]
                if (code == null) Fx.press(button)
                else Fx.press(button, Ui.pri(this)) {
                    // пока ТВ не ответил, новые нажатия не копятся
                    if (pending == 0) {
                        val times = if (code == 24 || code == 25) number("VOL_STEP", 3) else 1
                        key(code, times, button)
                    }
                }
            }
        }
        mic = icon(R.drawable.ic_mic, "Прослушивание", 132) { toggleWake() }
        bar = Ring(this).apply { visibility = View.INVISIBLE }
        Fx.press(mic)
        halo = View(this).apply {
            background = Ui.round(Ui.pri(context))
            alpha = 0f
            isClickable = false
        }
        val center = FrameLayout(this)
        center.addView(halo, FrameLayout.LayoutParams(dp(132), dp(132), Gravity.CENTER))
        center.addView(bar, FrameLayout.LayoutParams(dp(150), dp(150), Gravity.CENTER))
        center.addView(mic, FrameLayout.LayoutParams(dp(132), dp(132), Gravity.CENTER))
        home.addView(center, 0, LinearLayout.LayoutParams(-1, dp(208)))
        val tools = LinearLayout(this).apply { isBaselineAligned = false }
        fun tool(title: String, action: () -> Unit) = tools.addView(Ui.frame(Button(this)).apply {
            text = title
            textSize = 12f
            isAllCaps = false
            setOnClickListener {
                Ui.feedback(it)
                action()
            }
            Fx.press(this)
        }, LinearLayout.LayoutParams(0, dp(48), 1f).apply { setMargins(dp(4), 0, dp(4), 0) })
        tool("Перезапустить голос") { restartVoice() }
        tool("Проверить связь и устройства") { check() }
        home.addView(tools, 1)

        // режим диалога: имя ИИ и круглый значок с динамиком
        talking = LinearLayout(this).apply { gravity = Gravity.CENTER; visibility = View.GONE }
        talker = TextView(this).apply { textSize = 16f }
        talking.addView(talker)
        talking.addView(ImageView(this).apply {
            setImageResource(R.drawable.ic_volup)
            setColorFilter(Ui.ic(context))
            contentDescription = "Идёт диалог"
        }, LinearLayout.LayoutParams(dp(24), dp(24)).apply { leftMargin = dp(8) })
        home.addView(talking, 1, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8) })

        nav = Ui.nav(this, 0) { page(it) }
        val screen = column().apply { fitsSystemWindows = true }
        screen.addView(root, LinearLayout.LayoutParams(-1, 0, 1f))
        screen.addView(nav)
        setContentView(screen)
    }

    private fun settings() {
        startActivity(Intent(this, MainActivity::class.java))
        overridePendingTransition(0, 0)
    }

    private fun copyJournal() {
        val clipboard = getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
        clipboard.setPrimaryClip(android.content.ClipData.newPlainText("Журнал", Progress.journal()))
        android.widget.Toast.makeText(this, "Скопировано", android.widget.Toast.LENGTH_SHORT).show()
    }

    private fun saveJournal() {
        val intent = Intent(Intent.ACTION_CREATE_DOCUMENT)
            .addCategory(Intent.CATEGORY_OPENABLE)
            .setType("text/plain")
            .putExtra(Intent.EXTRA_TITLE, "voxum-log.txt")
        try {
            startActivityForResult(intent, SAVE_JOURNAL)
        } catch (e: Exception) {
            android.widget.Toast.makeText(this, "Нет приложения для сохранения файлов", android.widget.Toast.LENGTH_LONG).show()
        }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        val uri = data?.data ?: return
        if (requestCode != SAVE_JOURNAL || resultCode != RESULT_OK) return
        val message = try {
            contentResolver.openOutputStream(uri, "wt")!!.bufferedWriter()
                .use { it.write(Progress.journal().toString()) }
            "Сохранено"
        } catch (e: Exception) {
            "Ошибка: ${e.message}"
        }
        android.widget.Toast.makeText(this, message, android.widget.Toast.LENGTH_LONG).show()
    }

    private fun cap(text: String) = text.replaceFirstChar { it.uppercase() }
    private fun column() = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun icon(res: Int, name: String, size: Int = 0, action: (View) -> Unit) =
        ImageButton(this).apply {
            setImageResource(res)
            setColorFilter(Ui.ic(context))
            contentDescription = name
            if (size > 0) {
                background = Ui.round(Ui.sf2(context))
                layoutParams = LinearLayout.LayoutParams(dp(size), dp(size))
                scaleType = ImageView.ScaleType.FIT_CENTER
                setPadding(dp(40), dp(40), dp(40), dp(40))
            }
            setOnClickListener {
                Ui.feedback(it)
                action(it)
            }
        }

    private fun shownPage() = if (remote.visibility == View.VISIBLE) 1 else 0
    private fun view(index: Int) = if (index == 0) home else remote

    /** Страницы тянутся за пальцем: главная, пульт, настройки. */
    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = event.rawX
                downY = event.rawY
                dragging = false
                tracker?.recycle()
                tracker = VelocityTracker.obtain()
                tracker?.addMovement(event)
            }
            MotionEvent.ACTION_MOVE -> {
                tracker?.addMovement(event)
                val dx = event.rawX - downX
                if (!dragging && !moving && abs(dx) > ViewConfiguration.get(this).scaledTouchSlop * 2 &&
                    abs(dx) > abs(event.rawY - downY) * 2) {
                    dragging = true
                    origin = shownPage()
                    val cancel = MotionEvent.obtain(event)
                    cancel.action = MotionEvent.ACTION_CANCEL
                    super.dispatchTouchEvent(cancel)
                    cancel.recycle()
                }
                if (dragging) {
                    drag(dx)
                    return true
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> if (dragging) {
                dragging = false
                tracker?.addMovement(event)
                tracker?.computeCurrentVelocity(1000)
                val speed = tracker?.xVelocity ?: 0f
                val dx = event.rawX - downX
                val fast = abs(speed) > dp(500) && speed * dx > 0 && abs(dx) > dp(32)
                release(dx, event.actionMasked == MotionEvent.ACTION_UP && (fast || abs(dx) > pages.width / 3))
                return true
            }
        }
        return super.dispatchTouchEvent(event)
    }

    private fun drag(dx: Float) {
        val current = origin
        val next = current + if (dx < 0) 1 else -1
        val other = view(1 - current)
        if (next in 0..1) {
            view(current).translationX = dx
            other.visibility = View.VISIBLE
            other.translationX = dx + if (dx < 0) pages.width.toFloat() else -pages.width.toFloat()
        } else {
            // дальше нет страницы: тянется с сопротивлением
            view(current).translationX = dx / 3
            other.visibility = View.GONE
        }
    }

    private fun release(dx: Float, accept: Boolean) {
        val current = origin
        val next = current + if (dx < 0) 1 else -1
        when {
            accept && next in 0..1 -> slide(current, next)
            accept && next == 2 -> {
                settle(current)
                settings()
            }
            else -> {
                moving = true
                val other = view(1 - current)
                if (other.visibility == View.VISIBLE) other.animate()
                    .translationX(if (current == 0) pages.width.toFloat() else -pages.width.toFloat())
                    .setDuration(160).start()
                view(current).animate().translationX(0f).setDuration(160).withEndAction { settle(current) }.start()
            }
        }
    }

    private fun slide(from: Int, to: Int) {
        moving = true
        val width = pages.width.toFloat()
        val side = if (to > from) 1 else -1
        val next = view(to)
        if (next.visibility != View.VISIBLE) {
            next.visibility = View.VISIBLE
            next.translationX = side * width
        }
        Ui.select(nav, to)
        view(from).animate().translationX(-side * width).setDuration(180).start()
        next.animate().translationX(0f).setDuration(180).withEndAction {
            settle(to)
            if (to == 1) syncMute()
        }.start()
    }

    /** Ставит страницу на место без анимации. */
    private fun settle(index: Int) {
        home.animate().cancel()
        remote.animate().cancel()
        home.translationX = 0f
        remote.translationX = 0f
        home.visibility = if (index == 0) View.VISIBLE else View.GONE
        remote.visibility = if (index == 1) View.VISIBLE else View.GONE
        Ui.select(nav, index)
        moving = false
    }

    override fun onResume() {
        super.onResume()
        if (look != Ui.stamp(this)) {
            val page = if (remote.visibility == View.VISIBLE) 1 else 0
            look = Ui.stamp(this)
            Ui.apply(this)
            build()
            if (startPage < 0) startPage = page
        }
        controller.reload()
        devices = controller.devices()
        val prefs = getSharedPreferences("remote", MODE_PRIVATE)
        val selected = controller.device(prefs.getString("device", null))?.name
        spinner.adapter = ArrayAdapter(
            this, android.R.layout.simple_spinner_item, devices.map { cap(it.name) }
        )
        spinner.setSelection(devices.indexOfFirst { it.name == selected }.coerceAtLeast(0))
        spinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                prefs.edit().putString("device", devices[position].name).apply()
                if (devices[position].address != "tuya") prefs.edit().putString("adb_device", devices[position].name).apply()
                syncMute()
            }
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }
        if (devices.isEmpty()) Progress.step("Добавьте устройство в настройках")
        updateWake(VoiceService.running)
        // голос включается сам, если его не выключали вручную
        if (!VoiceService.running && !restarting && !prefs.getBoolean("voice_off", false)) {
            val granted = checkSelfPermission(Manifest.permission.RECORD_AUDIO) ==
                PackageManager.PERMISSION_GRANTED
            if (granted || !asked) {
                asked = true
                toggleWake()
            }
        }
        Progress.screen = { refresh() }
        refresh()
        settle(if (startPage >= 0) startPage.coerceAtMost(1) else shownPage())
        if (startPage == 2) settings()
        startPage = -1
        syncMute()
        VoiceService.meter = { value -> runOnUiThread { pulse(value) } }
    }

    /** Журнал: время приглушено, слово «Диалог:» не показывается. */
    private fun journal(): CharSequence {
        val text = Progress.journal(true, marks = true)
        if (text.isEmpty()) return "Журнал: что услышано и выполнено"
        val result = android.text.SpannableString(text)
        val color = status.currentTextColor
        val dim = (color and 0x00ffffff) or 0x80000000.toInt()
        Regex("(?m)^\\d\\d:\\d\\d:\\d\\d").findAll(text).forEach {
            result.setSpan(android.text.style.ForegroundColorSpan(dim), it.range.first, it.range.last + 1, 0)
        }
        // спокойная подсветка по типу строки
        val dark = Ui.dark(this)
        val good = if (dark) 0xFF8FC9A0.toInt() else 0xFF2E6B45.toInt()
        val bad = if (dark) 0xFFE5A8A3.toInt() else 0xFF9E3B34.toInt()
        val talk = if (dark) 0xFFC5B8E8.toInt() else 0xFF5B4B8A.toInt()
        val done = listOf("Готово", "✓", "канал ", "Скорость", "Субтитры", "ИК-сигнал", "Таймер", "ABPlayer", "Дорожка", "Быстрее", "Медленнее")
        Regex("(?m)^\\d\\d:\\d\\d:\\d\\d  (.*)$").findAll(text).forEach { match ->
            val line = match.groups[1]!!
            val value = line.value
            val command = Regex("^\\p{Lu}\\p{Ll}+: ").containsMatchIn(value) && !value.startsWith("Диалог:") &&
                !value.startsWith("Ошибка:")
            val tone = when {
                value.startsWith("Ошибка") || value.startsWith("Не ") || "✗" in value -> bad
                value.startsWith("Диалог:") -> talk
                command -> color
                done.any { value.startsWith(it) } -> good
                else -> (color and 0x00ffffff) or 0xB0000000.toInt()
            }
            result.setSpan(android.text.style.ForegroundColorSpan(tone), line.range.first, line.range.last + 1, 0)
            val via = Regex(" \\((ADB|Tuya|ИК)\\)$").find(value)
            if (via != null) result.setSpan(
                android.text.style.ForegroundColorSpan(dim), line.range.first + via.range.first, line.range.last + 1, 0
            )
        }
        val shown = android.text.SpannableStringBuilder(result)
        Regex("(?m)(?<=^\\d\\d:\\d\\d:\\d\\d  )Диалог: ").findAll(text).toList().asReversed().forEach {
            shown.delete(it.range.first, it.range.last + 1)
        }
        // значки нужны только для подсветки, в журнале их не видно
        Progress.MARKS.findAll(shown.toString()).toList().asReversed().forEach {
            shown.delete(it.range.first, it.range.last + 1)
        }
        return shown
    }

    private fun refresh() {
        showJournal()
        bar.visibility = if (pending > 0 || Progress.working > 0) View.VISIBLE else View.INVISIBLE
        logScroll.post { logScroll.scrollTo(0, 0) }
        val dialog = VoiceService.dialog
        talker.text = dialog.orEmpty()
        talking.visibility = if (dialog == null) View.GONE else View.VISIBLE
        if (Tuya.expired) {
            Tuya.expired = false
            tuyaExpired()
        }
        val saved = getSharedPreferences("remote", MODE_PRIVATE).getString("device", null)
        val index = devices.indexOfFirst { it.name == saved }
        if (index >= 0 && index != spinner.selectedItemPosition) spinner.setSelection(index)
    }

    /** Новая строка журнала мягко проявляется. */
    private fun showJournal() {
        val text = SpannableStringBuilder(journal())
        val last = Progress.journal().substringAfterLast('\n')
        if (newest != null && last != newest && last.isNotEmpty()) {
            fading?.cancel()
            fade.amount = 0f
            fading = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 350
                addUpdateListener {
                    fade.amount = it.animatedFraction
                    status.invalidate()
                }
                start()
            }
        }
        newest = last
        val end = text.indexOf('\n').let { if (it < 0) text.length else it }
        if (fading?.isRunning == true) text.setSpan(fade, 0, end, 0)
        status.text = text
    }

    private fun page(index: Int) {
        if (index == 2) return settings()
        if (moving || index == shownPage()) return
        if (pages.width > 0) slide(shownPage(), index)
        else {
            settle(index)
            if (index == 1) syncMute()
        }
    }

    /** Ореол вокруг микрофона растёт вместе с громкостью. */
    private fun pulse(value: Float) {
        if (Progress.screen == null || home.visibility != View.VISIBLE || mic.tag != true) return
        // подъём мгновенный, спад плавный
        level = maxOf(value, level * 0.85f)
        val size = 1f + level * 0.25f
        halo.scaleX = size
        halo.scaleY = size
        halo.alpha = if (level < 0.05f) 0f else 0.15f + level * 0.3f
    }

    private fun tuyaExpired() {
        Sheet(this)
            .setTitle("Tuya: доступ закончился")
            .setMessage("Пробный период или лимит сервиса IoT Core исчерпан, поэтому команды Tuya не выполняются.\n\n" +
                "1. Войдите на platform.tuya.com.\n2. Cloud → Cloud Services → IoT Core.\n" +
                "3. Нажмите «Extend Trial Period», укажите срок и причину (например, домашнее использование).\n" +
                "4. Дождитесь одобрения и повторите команду.")
            .setPositiveButton("Перейти по ссылке") { _, _ ->
                try {
                    startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(Tuya.LINK)))
                } catch (e: Exception) {
                    Progress.step("Браузер не найден")
                }
            }
            .setNegativeButton("Закрыть", null)
            .show()
    }

    private fun muteKey() = "mute_" + device()?.name

    private fun showMute() {
        val on = getSharedPreferences("remote", MODE_PRIVATE).getBoolean(muteKey(), false)
        Fx.recolor(mute, if (on) Ui.pri(this) else Ui.sf2(this), if (on) Ui.onp(this) else Ui.ic(this)) {
            Ui.tile(this, it)
        }
        mute.contentDescription = if (on) "Звук выключен, включить" else "Без звука"
    }

    /** Уточняет состояние звука у ТВ; если нельзя, остаётся запомненное. */
    private fun syncMute() {
        showMute()
        if (remote.visibility != View.VISIBLE) return
        val target = device() ?: return
        val key = muteKey()
        worker.execute {
            val state = controller.muted(target) ?: return@execute
            getSharedPreferences("remote", MODE_PRIVATE).edit().putBoolean(key, state).apply()
            runOnUiThread { showMute() }
        }
    }

    @Deprecated("Deprecated in Java")
    @Suppress("DEPRECATION")
    override fun onBackPressed() {
        if (remote.visibility == View.VISIBLE) page(0)
        else super.onBackPressed()
    }

    override fun onPause() {
        Progress.screen = null
        VoiceService.meter = null
        level = 0f
        halo.alpha = 0f
        super.onPause()
    }

    private fun device() = devices.getOrNull(spinner.selectedItemPosition)

    private fun number(key: String, fallback: Int) = controller.number(device(), key, fallback)

    private fun background(after: () -> Unit = {}, button: View? = null, task: () -> String) {
        Progress.step("✓ Нажато, отправка…")
        pending++
        refresh()
        worker.execute {
            var result = try { task() } catch (e: Exception) {
                controller.switchToActive()
                "Ошибка: ${e.message}"
            }
            if (controller.via.isNotEmpty()) result += " (${controller.via})"
            runOnUiThread {
                pending--
                val failed = result.startsWith("Ошибка") || result.startsWith("Не ")
                Progress.step((if (failed) "✗ " else "✓ ") + result)
                if (!failed) after()
                button?.let { Fx.flash(it, if (failed) 0xFFE53935.toInt() else Ui.pri(this)) }
                refresh()
            }
        }
    }

    private fun key(code: Int, times: Int = 1, button: View? = null) {
        val target = device() ?: return
        val key = muteKey()
        background(button = button, after = {
            val prefs = getSharedPreferences("remote", MODE_PRIVATE)
            if (code == 164) prefs.edit().putBoolean(key, !prefs.getBoolean(key, false)).apply()
            if (code == 24 || code == 25) prefs.edit().putBoolean(key, false).apply()
            if (code == 164 || code == 24 || code == 25) syncMute()
        }) { controller.key(target, code, times) }
    }

    private fun perform(phrases: List<String>) {
        val selected = device()?.name
        background {
            val (message, name) = controller.perform(phrases, selected)
            runOnUiThread {
                val index = devices.indexOfFirst { it.name == name }
                if (index >= 0) spinner.setSelection(index)
            }
            message
        }
    }

    /** Каналы в большой шторке поверх пульта. */
    private fun showChannels() {
        val config = try { Config.load(this) } catch (e: Exception) { Config.defaults(this) }
        val box = column().apply { minimumHeight = resources.displayMetrics.heightPixels * 75 / 100 }
        var changed = false
        fun toast(text: String) = android.widget.Toast.makeText(this, text, android.widget.Toast.LENGTH_LONG).show()
        fun fill() {
            box.removeAllViews()
            val adb = devices.filter { it.address != "tuya" }
            val prefs = getSharedPreferences("remote", MODE_PRIVATE)
            // устройство с пульта; если у него нет ADB — последнее с ADB
            val current = listOf("device", "adb_device")
                .firstNotNullOfOrNull { key -> adb.firstOrNull { it.name == prefs.getString(key, null) } }
                ?: adb.firstOrNull()
            Editors(this, config, box, { changed = true }, { fill() }).channels(current) { device, request ->
                toast("Выполняю…")
                background {
                    try {
                        val result = controller.channel(device, request)
                        runOnUiThread {
                            toast(result)
                            fill()
                        }
                        result
                    } catch (e: Exception) {
                        runOnUiThread { toast("Ошибка: ${e.message}") }
                        throw e
                    }
                }
            }
            Ui.arrange(box)
        }
        fill()
        Sheet(this).setTitle("Каналы").setView(box).show().setOnDismissListener {
            if (changed) try {
                config.save(this)
                controller.reload()
                VoiceService.refresh(applicationContext)
            } catch (e: Exception) {
                toast(e.message ?: "Ошибка сохранения")
            }
        }
    }

    private fun showScenes(button: View) {
        val names = Tuya(applicationContext, controller.config).sceneNames()
        Sheet(this)
            .setTitle("Сценарии Tuya")
            .setItems(names.toTypedArray()) { _, i -> background(button = button) { controller.smart(names[i]) } }
            .setPositiveButton("Обновить список") { _, _ -> background { controller.refreshTuya() } }
            .setNegativeButton("Закрыть", null)
            .show()
    }

    private fun updateWake(on: Boolean) {
        mic.tag = on
        Fx.recolor(mic, if (on) Ui.pri(this) else Ui.sf2(this), if (on) Ui.onp(this) else Ui.ic(this)) {
            Ui.round(it)
        }
        if (!on) {
            level = 0f
            halo.alpha = 0f
        }
        mic.contentDescription = if (on) "Выключить прослушивание" else "Включить прослушивание"
    }

    private var restarting = false
    private var asked = false
    @Volatile private var checking = false

    private fun restartVoice() {
        if (restarting) return
        restarting = true
        Progress.work(1)
        Progress.step(if (VoiceService.running) "Останавливаю прослушивание…" else "Прослушивание было выключено")
        stopService(Intent(this, VoiceService::class.java))
        updateWake(false)
        mic.postDelayed({
            restarting = false
            if (!isFinishing && !isDestroyed && mic.tag != true) {
                Progress.step("Запускаю службу распознавания…")
                // дальше о ходе запуска пишет сама служба
                toggleWake()
            }
            Progress.work(-1)
        }, 800)
    }

    private fun check() {
        if (checking) return
        checking = true
        Progress.step("Проверка связи и устройств…")
        Progress.work(1)
        val app = applicationContext
        Thread {
            val started = System.currentTimeMillis()
            try {
                controller.reload()
                val config = controller.config
                Diagnostics.environment(app, config) { Progress.step(it) }
                Diagnostics.report(app, config) { Progress.step(it) }
                if (config["TUYA_ID"].isNotEmpty()) {
                    Progress.step("Tuya: проверка облака…")
                    try {
                        Progress.step("✓ Tuya: " + Tuya(app, config).refresh())
                    } catch (e: Exception) {
                        Progress.step("✗ Tuya: ${e.message}")
                    }
                } else Progress.step("Tuya: ключи не заданы, пропускаю")
                Diagnostics.ai(config) { Progress.step(it) }
                Progress.step("Проверка завершена за ${(System.currentTimeMillis() - started) / 1000} с")
            } catch (e: Exception) {
                Progress.step("✗ Проверка: ${e.message}")
            } finally {
                checking = false
                Progress.work(-1)
            }
        }.start()
    }

    private fun toggleWake() {
        val intent = Intent(this, VoiceService::class.java)
        val prefs = getSharedPreferences("remote", MODE_PRIVATE)
        if (mic.tag == true) {
            prefs.edit().putBoolean("voice_off", true).apply()
            stopService(intent)
            updateWake(false)
            return
        }
        val needed = mutableListOf(Manifest.permission.RECORD_AUDIO)
        if (Build.VERSION.SDK_INT >= 33) needed.add(Manifest.permission.POST_NOTIFICATIONS)
        val missing = needed.filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(missing.toTypedArray(), 2)
            return
        }
        prefs.edit().putBoolean("voice_off", false).apply()
        if (Build.VERSION.SDK_INT >= 26) startForegroundService(intent) else startService(intent)
        updateWake(true)
    }

    override fun onRequestPermissionsResult(code: Int, permissions: Array<out String>, results: IntArray) {
        super.onRequestPermissionsResult(code, permissions, results)
        if (code != 2) return
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            toggleWake()
        } else {
            Progress.step("Без доступа к микрофону прослушивание не работает")
        }
    }

    override fun onDestroy() {
        worker.execute { controller.close() }
        worker.shutdown()
        super.onDestroy()
    }
}
