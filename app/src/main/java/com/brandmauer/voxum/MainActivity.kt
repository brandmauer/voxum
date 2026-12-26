package com.brandmauer.voxum

import android.app.Activity
import android.content.Intent
import android.graphics.Typeface
import android.os.Bundle
import android.text.Editable
import android.text.InputFilter
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast

class MainActivity : Activity() {
    private lateinit var config: Config
    private lateinit var list: LinearLayout
    private var opening: String? = null
    private var folding = false
    private var dirty = false
    private var level: String? = null
    private var direct = false
    private lateinit var back: ImageButton
    private lateinit var heading: TextView

    private val sounds = mapOf(
        "SND_ACC" to "Принято", "SND_DONE" to "Готово", "SND_ERR" to "Ошибка", "SND_TIMER" to "Таймер"
    )
    private val hidden = setOf(
        "WAKE_WORDS", "WAKE_VARIANTS", "WAKE_VARIANTS_START", "STOP_WORDS", "GROQ_WORDS", "GOOGLE_WORDS",
        "DEVICES", "DEVICE_DEFAULT", "ROUTES", "IRCODES", "APPS", "WEATHER_CITY", "APK_YOUTUBE", "APK_VIDEO", "APK_RUTUBE", "APK_AUDIO", "APK_IPTV", "APK_FILES", "PLAYLISTS", "SPEECH_FIX", "CHANNELS", "CHANNEL_LIST", "AUTOPLAY", "FEEDBACK", "VOICE", "VC_IDLE_MIN", "SESSION_MIN", "IR_DEFAULT", "TUYA_NAMES", "NEXT_KEY", "SEEK_BACK", "SEEK_FWD", "SPEED_KEY_UP", "SPEED_KEY_DOWN", "POWER_OFF_KEY", "AUDIO_KEY", "CONF_VER", "GROQ_VOICE", "GOOGLE_VOICE", "AI_CUSTOM", "BEEP_ACC", "BEEP_DONE", "BEEP_ERR"
    )
    private lateinit var scroll: ScrollView
    private val preview by lazy { Speaker(applicationContext) }

    override fun onCreate(state: Bundle?) {
        Ui.apply(this)
        super.onCreate(state)
        config = try { Config.load(this) } catch (e: Exception) {
            toast("Ошибка настроек: ${e.message}")
            Config.defaults(this)
        }
        window.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_PAN)
        // несохранённые правки переживают пересоздание окна
        state?.getString("draft")?.let { draft ->
            runCatching { Config.parse(draft) }.onSuccess {
                config = it
                dirty = true
            }
        }
        level = state?.getString("level") ?: intent.getStringExtra("section")
        direct = intent.hasExtra("section")
        build()
    }

    private fun build() {
        val screen = column().apply { fitsSystemWindows = true }
        val root = column().apply { setPadding(0, dp(4), 0, 0) }
        screen.addView(root, LinearLayout.LayoutParams(-1, 0, 1f))
        val header = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(40)
            setPadding(dp(12), 0, dp(12), 0)
        }
        fun action(res: Int, name: String, run: () -> Unit) = ImageButton(this).apply {
            setImageResource(res)
            setColorFilter(Ui.fg(context))
            imageAlpha = 100
            contentDescription = name
            background = Ui.tile(context, 0)
            setOnClickListener { Ui.feedback(it); run() }
            header.addView(this, LinearLayout.LayoutParams(dp(40), dp(40)))
        }
        back = action(R.drawable.ic_left, "Назад") { if (level != null && !direct) up() else leave { finish() } }
        heading = TextView(this).apply { textSize = 18f; setPadding(dp(4), 0, 0, 0) }
        header.addView(heading, LinearLayout.LayoutParams(0, -2, 1f))
        root.addView(header)
        list = column()
        val page = column().apply {
            setPadding(dp(12), 0, dp(12), dp(8))
            isFocusableInTouchMode = true
            addView(list)
        }
        scroll = ScrollView(this).apply { addView(page) }
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        screen.addView(Ui.nav(this, 2) { index ->
            if (index < 2) leave {
                RemoteActivity.startPage = index
                finish()
                overridePendingTransition(0, 0)
            } else if (level != null) {
                direct = false
                up()
            }
        })
        setContentView(screen)
        draw()
    }

    /** Новые тема и акцент без пересоздания окна, на том же месте списка. */
    private fun restyle() {
        val y = scroll.scrollY
        Ui.apply(this)
        build()
        keepScroll(y)
    }

    private fun keepScroll(y: Int) {
        val view = scroll
        view.viewTreeObserver.addOnPreDrawListener(object : android.view.ViewTreeObserver.OnPreDrawListener {
            override fun onPreDraw(): Boolean {
                view.viewTreeObserver.removeOnPreDrawListener(this)
                view.scrollTo(0, y)
                return true
            }
        })
    }

    private val saver = android.os.Handler(android.os.Looper.getMainLooper())
    private val autosave = Runnable { if (dirty) persist() }

    private fun actions() {
        // строка заголовка нужна только для «Назад» внутри раздела
        (back.parent as View).visibility = if (level == null) View.GONE else View.VISIBLE
    }

    /** Автосохранение: через секунду после последней правки, чтобы не писать на каждую букву. */
    private fun markDirty() {
        dirty = true
        saver.removeCallbacks(autosave)
        saver.postDelayed(autosave, 1000)
    }

    /** Записать несохранённое, не дожидаясь паузы. */
    private fun flush() {
        saver.removeCallbacks(autosave)
        if (dirty) persist()
    }

    override fun onSaveInstanceState(out: Bundle) {
        super.onSaveInstanceState(out)
        out.putString("level", level)
        if (dirty) out.putString("draft", config.render())
    }

    private fun leave(exit: () -> Unit) {
        flush()
        exit()
    }

    private fun up() {
        level = null
        draw()
    }

    @Deprecated("Deprecated in Java")
    @Suppress("DEPRECATION")
    override fun onBackPressed() {
        if (level != null && !direct) up() else leave { finish() }
    }

    private fun shown(name: String) = when {
        name == "КАНАЛЫ PULT" -> "Каналы"
        name == "TUYA" -> "Tuya"
        name.startsWith("ИИ") -> "ИИ"
        else -> name.lowercase().replaceFirstChar { it.uppercase() }.replace("ик-", "ИК-")
    }

    private fun sectionIcon(name: String) = when {
        name.startsWith("ГОЛОС") -> R.drawable.ic_sec_voice
        name.startsWith("УСТРОЙСТВА") -> R.drawable.ic_sec_devices
        name.startsWith("ПУЛЬТ") -> R.drawable.ic_sec_remote
        name.startsWith("СИГНАЛЫ") -> R.drawable.ic_sec_signals
        name == "ПРИЛОЖЕНИЯ" -> R.drawable.ic_sec_apps
        name.startsWith("КАНАЛЫ") -> R.drawable.ic_sec_channels
        name == "TUYA" -> R.drawable.ic_sec_tuya
        name.startsWith("ИИ") -> R.drawable.ic_sec_ai
        name == LOOK -> R.drawable.ic_sec_look
        name == BACKUP -> R.drawable.ic_sec_backup
        else -> R.drawable.ic_sec_other
    }

    private fun draw() {
        val y = scroll.scrollY
        keepScroll(y)
        list.removeAllViews()
        val section = level
        back.visibility = if (section == null) View.GONE else View.VISIBLE
        actions()
        heading.text = section?.let { shown(it) }.orEmpty()
        when {
            section != null -> content(section)
            else -> {
                val all = config.entries.map { it.section }.distinct()
                    .filterNot { it.startsWith("СЛУЖЕБНОЕ") || it.startsWith("ДЛЯ ОПЫТНЫХ") || it.contains("ПАКЕТ") } + LOOK + BACKUP
                val prefs = getSharedPreferences("ui", MODE_PRIVATE)
                val open = prefs.getStringSet("open", emptySet()).orEmpty()
                fun keep(next: Set<String>) {
                    prefs.edit().putStringSet("open", next).apply()
                    draw()
                }
                all.forEach { name ->
                    val expanded = name in open
                    var body: LinearLayout? = null
                    var arrow: View? = null
                    val header = sectionHeader(shown(name), sectionIcon(name), expanded, {
                        val box = body
                        when {
                            folding -> {}
                            box == null -> {
                                opening = name
                                keep(open + name)
                            }
                            else -> {
                                folding = true
                                arrow?.animate()?.rotation(180f)?.setDuration(FOLD_MS)?.start()
                                fold(box, box.height, 0) {
                                    folding = false
                                    keep(open - name)
                                }
                            }
                        }
                    }, { keep(if (open.containsAll(all)) emptySet() else all.toSet()) })
                    arrow = header.getChildAt(header.childCount - 1)
                    list.addView(header)
                    if (expanded) {
                        // содержимое раздела в своём блоке, чтобы менять его высоту
                        val main = list
                        val box = column()
                        main.addView(box)
                        list = box
                        content(name)
                        list = main
                        Ui.arrange(box)
                        body = box
                        if (opening == name) {
                            opening = null
                            val width = main.width - main.paddingLeft - main.paddingRight
                            box.measure(
                                View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
                            )
                            arrow?.rotation = 180f
                            arrow?.animate()?.rotation(0f)?.setDuration(FOLD_MS)?.start()
                            fold(box, 0, box.measuredHeight) {
                                box.layoutParams = box.layoutParams.apply { height = -2 }
                            }
                        }
                    }
                }
            }
        }
        // единые отступы по вертикали
        Ui.arrange(list)
    }

    /** Плавно меняет высоту блока раздела. */
    private fun fold(box: View, from: Int, to: Int, done: () -> Unit) {
        box.layoutParams = box.layoutParams.apply { height = from }
        android.animation.ValueAnimator.ofInt(from, to).apply {
            duration = FOLD_MS
            interpolator = android.view.animation.DecelerateInterpolator()
            addUpdateListener {
                box.layoutParams = box.layoutParams.apply { height = it.animatedValue as Int }
                box.alpha = if (to > from) it.animatedFraction else 1f - it.animatedFraction
            }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: android.animation.Animator) = done()
            })
            start()
        }
    }

    private fun rows(items: List<Entry>) {
        items.filterNot { it.key in hidden }.forEach {
            when {
                it.key.startsWith("SND_") && it.key != "SND_VOLUME" ->
                    sound(it.key, sounds[it.key] ?: it.key, "Файл для режима «Медиафайл».", "не выбран")
                else -> {
                    list.addView(row(it))
                }
            }
        }
    }

    private fun editors(target: LinearLayout = list) = Editors(this, config, target, { markDirty() }, { draw() })

    private fun sectionHeader(name: String, icon: Int, expanded: Boolean, toggle: () -> Unit, toggleAll: () -> Unit) =
        LinearLayout(this).apply {
            tag = Ui.SECTION_TAG
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(48)
            background = Ui.tile(context, Ui.sf2(context))
            setPadding(dp(12), 0, dp(4), 0)
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(Ui.GAP) }
            addView(android.widget.ImageView(context).apply {
                setImageResource(icon)
                setColorFilter(Ui.fg(context))
                imageAlpha = 100
            }, LinearLayout.LayoutParams(dp(20), dp(20)).apply { rightMargin = dp(12) })
            addView(TextView(context).apply {
                text = name
                textSize = 16f
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                setTextColor(Ui.fg(context))
            }, LinearLayout.LayoutParams(0, -2, 1f))
            val chevron = ImageButton(context).apply {
                setImageResource(if (expanded) R.drawable.ic_up else R.drawable.ic_down)
                setColorFilter(Ui.fg(context))
            imageAlpha = 100
                contentDescription = (if (expanded) "Свернуть: " else "Развернуть: ") + name
                background = Ui.tile(context, 0)
            }
            addView(chevron, LinearLayout.LayoutParams(dp(40), dp(40)))
            listOf<View>(this, chevron).forEach {
                it.setOnClickListener { view -> Ui.feedback(view); toggle() }
                it.setOnLongClickListener { toggleAll(); true }
            }
        }

    private fun content(section: String) {
        val editors = editors()
        when {
            section == BACKUP -> {
                list.addView(button("Импорт настроек") { pick(Intent.ACTION_OPEN_DOCUMENT, IMPORT) })
                list.addView(button("Экспорт настроек") { pick(Intent.ACTION_CREATE_DOCUMENT, EXPORT) })
                list.addView(button("Сброс настроек") { confirmReset() })
            }
            section == LOOK -> {
                rows(config.entries.filter { it.key.startsWith("AV_") })
                list.addView(button("Тема") { Ui.chooseTheme(this) { restyle() } })
                list.addView(label("Акцентный цвет"))
                list.addView(Ui.accentRow(this) { restyle() })
                listOf("click" to "Звук нажатия кнопок", "haptic" to "Тактильный отклик").forEach { (key, name) ->
                    list.addView(Ui.toggle(this, name).apply {
                        isChecked = Ui.on(context, key)
                        setOnCheckedChangeListener { view, value ->
                            Ui.setOn(context, key, value)
                            if (value) Ui.feedback(view)
                        }
                    })
                }
                awakeToggle()
                list.addView(Ui.toggle(this, "Мигать диодом").apply {
                    isChecked = Led.on(context)
                    setOnCheckedChangeListener { _, value ->
                        Led.setOn(context, value)
                        if (value && !Led.permitted(context)) Led.request(this@MainActivity)
                    }
                })
                list.addView(button("Диагностика диодов") { ledSheet() })
                batteryButton()
                autostart()
            }
            section == "ПРИЛОЖЕНИЯ" -> editors.apps()
            section.startsWith("ИИ") -> ai(section)
            section == "КАНАЛЫ PULT" -> {
                val controller = Controller(this)
                val devices = controller.devices().filter { it.address != "tuya" }
                controller.close()
                val prefs = getSharedPreferences("remote", MODE_PRIVATE)
                // устройство с пульта; если у него нет ADB — последнее с ADB
                val current = listOf("device", "adb_device")
                    .firstNotNullOfOrNull { key -> devices.firstOrNull { it.name == prefs.getString(key, null) } }
                    ?: devices.firstOrNull()
                editors.channels(current) { device, request -> channel(device, request) }
            }
            else -> {
                if (section.startsWith("УСТРОЙСТВА")) {
                    DeviceEditor(this, config, list, { markDirty() }, { draw() }).show()
                }
                if (section.startsWith("ГОЛОС")) {
                    voice()
                    editors.voiceWords()
                }
                if (section.startsWith("СИГНАЛЫ")) signals(section) { keys ->
                    rows(keys.map { config.entry(it, section) })
                }
                else rows(config.entries.filter { it.section == section && !it.key.startsWith("AV_") })
                if (section.startsWith("ГОЛОС")) {
                    unheard()
                    editors.fixButton()
                    list.addView(button("Диагностика слышимости") { hearingSheet() })
                }
            }
        }
    }

    private fun hearingSheet() {
        val toggle = Ui.toggle(this, "Диагностика слышимости").apply {
            isChecked = Led.hearing(context)
            setOnCheckedChangeListener { _, value ->
                Led.setHearing(context, value)
                if (value && !Led.permitted(context)) Led.request(this@MainActivity)
            }
        }
        Sheet(this).setTitle("Диагностика слышимости")
            .setMessage("Пока включено, диод загорается зелёным, когда телефон слышит хоть что-то, " +
                "а в журнале появляется строка «Слышу звук». На большинстве телефонов диод виден только при погашенном экране. " +
                "Голос должен быть включён.")
            .setView(toggle)
            .setPositiveButton("Готово", null)
            .show()
    }

    private fun awakeToggle() {
        val ui = getSharedPreferences("ui", MODE_PRIVATE)
        list.addView(Ui.toggle(this, "Не засыпать при прослушивании").apply {
            isChecked = ui.getBoolean("awake", true)
            setOnCheckedChangeListener { _, value ->
                ui.edit().putBoolean("awake", value).apply()
                VoiceService.reload(applicationContext)
            }
        })
    }

    /** Запуск после включения телефона. */
    private fun autostart() {
        val remote = getSharedPreferences("remote", MODE_PRIVATE)
        list.addView(button("Разрешить автозапуск") {
            open(
                Intent().setClassName("com.miui.securitycenter", "com.miui.permcenter.autostart.AutoStartManagementActivity"),
                Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, android.net.Uri.parse("package:$packageName"))
            )
        })
        list.addView(Ui.toggle(this, "Автозапуск при включении телефона").apply {
            isChecked = remote.getBoolean("autostart", true)
            setOnCheckedChangeListener { _, value -> remote.edit().putBoolean("autostart", value).apply() }
        })
    }

    private fun batteryButton() {
        list.addView(button("Отключить экономию батареи") {
            open(
                Intent(android.provider.Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS),
                Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, android.net.Uri.parse("package:$packageName"))
            )
        })
    }

    private fun open(first: Intent, second: Intent) {
        runCatching { startActivity(first) }
            .onFailure { runCatching { startActivity(second) }.onFailure { toast("Откройте настройки телефона") } }
    }

    private fun ledSheet() {
        val sheet = Sheet(this)
            .setTitle("Диагностика диодов")
            .setPositiveButton("Тест (погасите экран)") { _, _ ->
                toast("Сразу погасите экран")
                Led.test(this)
            }
            .setNeutralButton("Настройки уведомлений") { _, _ -> Led.openSettings(this) }
        if (!Led.permitted(this)) sheet.setNegativeButton("Разрешить уведомления") { _, _ -> Led.request(this) }
        sheet.show()
    }

    /** ИИ блоками: Groq, Google, свои и общие настройки. */
    private fun ai(section: String) {
        fun group(title: String, fill: (LinearLayout) -> Unit) {
            val box = column()
            box.addView(Ui.title(this, title).apply { setTextColor(Ui.pri(context)) })
            fill(box)
            list.addView(box)
        }
        listOf("Groq" to "GROQ", "Google Gemini" to "GOOGLE").forEach { (title, prefix) ->
            group(title) { box ->
                val editors = editors(box)
                editors.aiWords(section, prefix == "GOOGLE")
                box.addView(row(config.entry("${prefix}_KEY", section)))
                box.addView(row(config.entry("${prefix}_MODEL", section)))
                box.addView(row(config.entry("${prefix}_IDLE", section, "60")))
                voiceField(box, section, if (prefix == "GOOGLE") "Google" else "Groq")
            }
        }
        group("Другие ИИ") { box ->
            editors(box).customAi(section)
            Ai.custom(config).forEach { voiceField(box, section, it.name) }
        }
        group("Общие настройки") { box ->
            box.addView(row(config.entry("AI_MAX_TOKENS", section, "100")))
            box.addView(row(config.entry("AI_SYSTEM", section)))
        }
    }

    /** Повторы и громкость, затем способ подтверждения, зависящие от него пункты и фразы таймера. */
    private fun signals(section: String, rows: (List<String>) -> Unit) {
        rows(listOf("TIMER_REPEAT", "SND_VOLUME", "SAY_VOL", "SAY_RATE"))

        val mode = config.entry("FEEDBACK", section, "beep")
        val modes = listOf(
            "voice" to "Голос", "media" to "Медиафайл", "beep" to "Бип",
            "off" to "Выключены"
        )
        val current = modes.indexOfFirst { it.first == mode.value }.let { if (it < 0) 2 else it }
        val choose = {
            Sheet(this)
                .setTitle("Подтверждения")
                .setSingleChoiceItems(modes.map { it.second }.toTypedArray(), current) { dialog, i ->
                    change(mode, modes[i].first)
                    dialog.dismiss()
                    draw()
                }
                .show()
            Unit
        }
        list.addView(Ui.withHelp(label("Подтверждения"), "Подтверждения", "Как телефон сообщает о приёме и результате команды."))
        val picker = Ui.input(this).apply {
            setText(modes[current].second)
            isFocusable = false
            setOnClickListener { choose() }
        }
        list.addView(Ui.withIcon(picker, R.drawable.ic_down, "Выбрать способ подтверждения", choose))

        val events = listOf(
            Triple("SND_ACC", "FB_ACC", "Команда принята"),
            Triple("SND_DONE", "FB_DONE", "Выполнено"),
            Triple("SND_ERR", "FB_ERR", "Ошибка")
        )
        val kind = modes[current].first
        preview.warm(config)
        if (kind != "off") {
            events.forEach { (file, phrase, name) ->
                when (kind) {
                    "voice" -> phraseField(section, file, phrase, name)
                    "media" -> sound(file, name, "Проигрывается выбранный файл. Крестик убирает выбор: тогда тишина.", "не озвучивать")
                    else -> beepSwitch(section, file, name)
                }
            }
            if (kind == "media") sound(
                "SND_TIMER", "Сигнал таймера", "Свой файл вместо стандартного сигнала. Крестик возвращает стандартный.", "стандартный"
            ) else beepLine("SND_TIMER", "Сигнал таймера")
        }
        phraseField(section, "SND_DONE", "FB_TIMER_SET", "Таймер запущен (голосом)")
        phraseField(section, "SND_TIMER", "FB_TIMER", "Таймер сработал (голосом)")
    }

    private fun phraseField(section: String, file: String, key: String, name: String) {
        val entry = config.entry(key, section)
        list.addView(Ui.withHelp(label(name), name, "Текст произносится голосом. Крестик очищает текст и отключает фразу."))
        val input = field(entry).apply { hint = "не озвучивать" }
        list.addView(Ui.withIcons(
            input,
            Triple(R.drawable.ic_listen, "Прослушать: $name") { listen(file, input.text.toString()) },
            Triple(R.drawable.ic_close, "Очистить: $name") { input.setText("") }
        ))
    }

    /** Бип события: крестик отключает, нажатие на пустое поле включает. */
    private fun beepSwitch(section: String, key: String, name: String) {
        val entry = config.entry(key.replace("SND_", "BEEP_"), section, "бип")
        list.addView(Ui.withHelp(label(name), name, "Крестик отключает сигнал. Нажмите на пустое поле, чтобы включить."))
        val state = Ui.input(this).apply {
            hint = "не озвучивать"
            setText(entry.value)
            isFocusable = false
            setOnClickListener {
                if (entry.value.isEmpty()) {
                    change(entry, "бип")
                    setText(entry.value)
                }
            }
        }
        list.addView(Ui.withIcons(
            state,
            Triple(R.drawable.ic_listen, "Прослушать: $name") { preview.preview(key, config) },
            Triple(R.drawable.ic_close, "Очистить: $name") {
                change(entry, "")
                state.setText("")
            }
        ))
    }

    private fun beepLine(key: String, name: String) {
        list.addView(label(name))
        val state = Ui.input(this).apply {
            setText("бип")
            isFocusable = false
        }
        list.addView(Ui.withIcons(state, Triple(R.drawable.ic_listen, "Прослушать: $name") { preview.preview(key, config) }))
    }

    private fun label(value: String) = Ui.title(this, value)

    private fun sound(key: String, name: String, help: String, empty: String) {
        val entry = config.entry(key, "СИГНАЛЫ И ОЗВУЧКА")
        list.addView(Ui.withHelp(label(name), name, help))
        val choose = {
            Sounds.pick(this, key) { picked ->
                change(entry, picked)
                draw()
            }
        }
        val state = Ui.input(this).apply {
            hint = empty
            setText(if (Sounds.file(this@MainActivity, config, key) != null) entry.value else "")
            isFocusable = false
            setOnClickListener { choose() }
        }
        list.addView(Ui.withIcons(
            state,
            Triple(R.drawable.ic_listen, "Прослушать: $name") { listen(key, null) },
            Triple(R.drawable.ic_note, "Выбрать файл: $name") { choose() },
            Triple(R.drawable.ic_close, "Очистить: $name") {
                change(entry, "")
                draw()
            }
        ))
    }

    /** Фраза голосом; без неё — выбранный файл, для таймера — стандартный сигнал. */
    private fun listen(key: String, phrase: String?) {
        when {
            !phrase.isNullOrBlank() -> preview.say(phrase, config)
            phrase != null -> toast("Текст пуст")
            Sounds.file(this, config, key) != null ->
                preview.signal(key, android.media.ToneGenerator.TONE_PROP_BEEP, config)
            key == "SND_TIMER" -> preview.preview(key, config)
            else -> toast("Файл не выбран")
        }
    }

    private fun channel(device: Device, request: List<String>) {
        toast("Выполняю…")
        Thread {
            val controller = Controller(applicationContext)
            val result = try {
                controller.channel(device, request)
            } catch (e: Exception) {
                "Ошибка: ${e.message}"
            } finally {
                controller.close()
            }
            Progress.step(result)
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                toast(result)
                draw()
            }
        }.start()
    }

    private fun voice() {
        val title = "Распознавание голоса"
        list.addView(Ui.withHelp(label(title), title,
            "Онлайн — речь распознаёт Google, нужен интернет. Офлайн — распознаётся на телефоне; " +
                "выбранная модель скачивается один раз. Команды Tuya и ИИ требуют интернет."))
        val speech = Ui.input(this).apply {
            setText(if (Offline.enabled(context)) "Офлайн · " + Offline.name(Offline.engine(context)) else "Онлайн")
            isFocusable = false
            setOnClickListener { speechSheet() }
        }
        list.addView(Ui.withIcon(speech, R.drawable.ic_models, "Модели распознавания") { speechSheet() })
        assistantVoice()
    }

    /** Голос ассистента, которого зовут словом активации. */
    private fun assistantVoice() {
        val entry = config.entry("VOICE", "ГОЛОС И АКТИВАЦИЯ")
        val name = config["WAKE_WORDS"].substringBefore(',').trim().ifEmpty { "сири" }
            .replaceFirstChar { it.uppercase() }
        val system = "Системный"
        list.addView(label("Голос синтеза речи"))
        val input = Ui.input(this).apply {
            isFocusable = false
            hint = system
            setText(entry.value.substringAfter(':'))
            setOnClickListener {
                Voices.pick(this@MainActivity, entry.value, system) { voice ->
                    saveNow("VOICE", "ГОЛОС И АКТИВАЦИЯ", voice)
                    draw()
                    preview.say("Это голос $name", config)
                }
            }
        }
        list.addView(Ui.withIcons(
            input,
            Triple(R.drawable.ic_voice, "Выбрать голос: $name") { input.performClick(); Unit },
            Triple(R.drawable.ic_listen, "Прослушать голос: $name") { preview.say("Это голос $name", config) }
        ))
    }

    private fun speechSheet() {
        val box = column()
        val rows = mutableListOf<Pair<EditText, String?>>()
        fun marks() = rows.forEach { (view, id) ->
            val on = if (id == null) !Offline.enabled(this) else Offline.enabled(this) && Offline.engine(this) == id
            val ready = id == null || Offline.installed(this, id)
            val name = if (id == null) "Онлайн" else Offline.names.first { it.first == id }.second
            view.setText((if (ready) "●  " else "○  ") + name)
            view.setTextColor(if (ready) Ui.fg(this) else 0xFF8A8F9C.toInt())
            view.setTypeface(null, if (on) Typeface.BOLD else Typeface.NORMAL)
        }
        fun field(id: String?) = Ui.input(this).apply {
            isFocusable = false
            setOnClickListener {
                Offline.select(this@MainActivity, id)
                marks()
                draw()
            }
            rows.add(this to id)
        }
        box.addView(field(null))
        Offline.names.forEach { (id, _) ->
            val remove = {
                Sheet(this).setTitle("Удалить модель").setMessage(Offline.name(id))
                    .setPositiveButton("Удалить") { _, _ ->
                        Offline.delete(this, id)
                        marks()
                        draw()
                    }
                    .setNegativeButton("Отмена", null)
                    .show()
                Unit
            }
            val load = { Offline.download(this, id) }
            box.addView(Ui.withIcons(field(id),
                Triple(R.drawable.ic_cloud_download, "Скачать: ${Offline.name(id)}", load),
                Triple(R.drawable.ic_trash, "Удалить: ${Offline.name(id)}", remove)))
        }
        marks()
        val log = TextView(this).apply {
            textSize = 12f
            setTextColor(Ui.fg(context))
            setPadding(dp(8), dp(8), dp(8), dp(8))
            text = Progress.journal(true)
        }
        val scroll = android.widget.ScrollView(this).apply {
            background = Ui.box(context, Ui.sf(context), Ui.ol(context))
            addView(log)
            setOnTouchListener { view, _ -> view.parent.requestDisallowInterceptTouchEvent(true); false }
        }
        box.addView(scroll, LinearLayout.LayoutParams(-1, resources.displayMetrics.heightPixels * 35 / 100).apply { setMargins(0, dp(8), 0, dp(8)) })
        Progress.screen = {
            log.text = Progress.journal(true)
            marks()
        }
        Sheet(this).setTitle("Распознавание голоса").setView(box).show()
            .setOnDismissListener { Progress.screen = null }
    }

    private fun voiceField(box: LinearLayout, section: String, bot: String) {
        box.addView(label("Голос: $bot"))
        val current = Voices.get(config, bot).orEmpty()
        val input = Ui.input(this).apply {
            isFocusable = false
            hint = "Как для всех"
            setText(current.substringAfter(':'))
            setOnClickListener {
                Voices.pick(this@MainActivity, current) { voice ->
                    saveNow(Voices.key(bot), section, voice)
                    draw()
                    if (voice.isNotEmpty()) preview.say("Это голос $bot", config, voice)
                }
            }
        }
        box.addView(Ui.withIcons(
            input,
            Triple(R.drawable.ic_voice, "Выбрать голос: $bot") { input.performClick(); Unit },
            Triple(R.drawable.ic_listen, "Прослушать голос: $bot") { preview.say("Это голос $bot", config, Voices.get(config, bot)) }
        ))
    }

    private fun row(entry: Entry): View = column().apply {
        val title = Texts.items[entry.key]?.first ?: entry.key
        addView(Ui.withHelp(label(title), title, Texts.items[entry.key]?.second ?: entry.hint))
        if (entry.key == "AUTOPLAY_DELAY") addView(autoplay(entry))
        else if (entry.key == "SAY_RATE") addView(rate(entry))
        else if (entry.key == "GROQ_MODEL" || entry.key == "GOOGLE_MODEL") addView(model(entry))
        else addView(field(entry))
    }

    /** Поле модели со значком обновления списка внутри. */
    private fun model(entry: Entry) = Ui.withIcon(field(entry), R.drawable.ic_refresh, "Обновить список моделей") {
        editors().models(entry.key == "GOOGLE_MODEL")
    }

    private fun rate(entry: Entry) = Ui.input(this).apply {
        val auto = "как в телефоне"
        isFocusable = false
        hint = auto
        setText(entry.value)
        setOnClickListener {
            val values = listOf("", "0.5", "0.75", "0.9", "1", "1.1", "1.25", "1.5", "1.75", "2")
            Sheet(context).setTitle("Скорость речи")
                .setSingleChoiceItems(values.map { it.ifEmpty { auto } }.toTypedArray(), values.indexOf(entry.value)) { _, i ->
                    change(entry, values[i])
                    setText(values[i])
                }.show()
        }
    }

    /** Одно поле: пусто — не открывать, 0 — сразу, число — пауза в секундах. */
    private fun autoplay(entry: Entry) = Ui.input(this).apply {
        val on = config.entry("AUTOPLAY", entry.section, "1")
        inputType = InputType.TYPE_CLASS_NUMBER
        hint = "не открывать"
        setText(if (on.value == "1") entry.value else "")
        onChange {
            change(entry, it)
            change(on, if (it.isEmpty()) "0" else "1")
        }
    }

    private fun field(entry: Entry) = Ui.input(this).apply {
        val multi = entry.value.contains('\n')
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS or when {
            multi -> InputType.TYPE_TEXT_FLAG_MULTI_LINE
            else -> 0
        }
        setText(if (multi) entry.value.trim('\n') else entry.value)
        // эти символы запрещены форматом tv.conf
        filters = arrayOf(InputFilter { src, start, end, _, _, _ ->
            val part = src.substring(start, end)
            val clean = part.filterNot { it in "\"$`\\" }
            if (clean == part) null else clean
        })
        onChange { change(entry, if (multi) "\n$it\n" else it) }
    }

    /** Кнопка в конце раздела «Голос и активация». */
    private fun unheard() {
        val count = Unheard.all(this).size
        list.addView(button(if (count > 0) "Непонятые фразы: $count" else "Непонятые фразы") {
            Unheard.show(this, config, { heard, target -> rule(heard, target) }, { rule(it, null) }, { draw() })
        })
    }

    /** Добавляет или убирает (target == null) правило распознавания и сразу сохраняет. */
    private fun rule(heard: String, target: String?) {
        val entry = config.entry("SPEECH_FIX", "ГОЛОС И АКТИВАЦИЯ", config["SPEECH_FIX"])
        val lines = entry.value.lines().filter { it.isNotBlank() && it.substringBefore('=').trim() != heard }
        val next = if (target == null) lines else lines + "$heard=$target"
        change(entry, next.joinToString("\n", "\n", "\n"))
        flush()
    }

    /** Записывает одну настройку сразу, не трогая остальные несохранённые правки. */
    private fun saveNow(key: String, section: String, value: String) {
        config.entry(key, section).value = value
        try {
            val stored = Config.load(this)
            stored.entry(key, section).value = value
            stored.save(this)
            VoiceService.refresh(applicationContext)
        } catch (e: Exception) {
            toast(e.message ?: "Ошибка сохранения")
        }
    }

    private fun change(entry: Entry, value: String) {
        entry.value = value
        markDirty()
    }

    override fun onPause() {
        flush()
        Progress.screen = null
        super.onPause()
    }

    private fun persist() {
        try {
            config.save(this)
            dirty = false
            actions()
            VoiceService.refresh(applicationContext)
        } catch (e: Exception) {
            toast(e.message ?: "Ошибка сохранения")
        }
    }

    private fun pick(action: String, code: Int) {
        val intent = Intent(action)
            .addCategory(Intent.CATEGORY_OPENABLE)
            .setType(if (code == EXPORT) "application/octet-stream" else "*/*")
        if (code == EXPORT) intent.putExtra(Intent.EXTRA_TITLE, "tv.conf")
        try {
            startActivityForResult(intent, code)
        } catch (e: Exception) {
            toast("Нет приложения для выбора файлов")
        }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        val picked = if (resultCode == RESULT_OK) data?.data else null
        if (Sounds.onResult(this, requestCode, picked) { key, name ->
                change(config.entry(key, "СИГНАЛЫ И ОЗВУЧКА"), name)
            }) return draw()
        val uri = data?.data ?: return
        if (resultCode != RESULT_OK) return
        if (requestCode == MODEL) {
            toast("Установка модели, ход — в журнале")
            return Offline.install(this, uri)
        }
        try {
            if (requestCode == IMPORT) {
                val text = contentResolver.openInputStream(uri)!!.bufferedReader().use { it.readText() }
                config = Config.parse(text)
                persist()
                draw()
                toast("Настройки импортированы")
            } else if (requestCode == EXPORT) {
                contentResolver.openOutputStream(uri, "wt")!!.bufferedWriter().use { it.write(config.export()) }
                toast("Сохранено. Файл содержит ваши ключи")
            }
        } catch (e: Exception) {
            toast("Ошибка: ${e.message}")
        }
    }

    private fun confirmReset() {
        Sheet(this)
            .setMessage("Вернуть стандартные настройки?")
            .setPositiveButton("Да") { _, _ ->
                config = Config.defaults(this)
                persist()
                draw()
            }
            .setNegativeButton("Нет", null)
            .show()
    }

    private fun column() = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

    private fun button(title: String, action: () -> Unit) = Ui.button(this, title) { action() }

    private fun EditText.onChange(action: (String) -> Unit) = addTextChangedListener(object : TextWatcher {
        override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
        override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
        override fun afterTextChanged(s: Editable?) = action(s.toString())
    })

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()

    private fun toast(message: String) = Toast.makeText(this, message, Toast.LENGTH_LONG).show()

    private companion object {
        const val LOOK = "ИНТЕРФЕЙС И ПОВЕДЕНИЕ"
        const val BACKUP = "ИМПОРТ, ЭКСПОРТ, СБРОС"
        const val IMPORT = 1
        const val EXPORT = 2
        const val MODEL = 3
        const val FOLD_MS = 220L
    }
}
