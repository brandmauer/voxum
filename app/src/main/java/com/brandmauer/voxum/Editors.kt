package com.brandmauer.voxum

import android.app.Activity
import android.content.Intent
import android.text.Editable
import android.text.InputType
import android.widget.Toast
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TextView

/** Удобные редакторы приложений, каналов, звуков и моделей. */
class Editors(
    private val a: Activity,
    private val config: Config,
    private val list: LinearLayout,
    private val changed: () -> Unit,
    private val redraw: () -> Unit
) {
    private fun dp(v: Int) = (v * a.resources.displayMetrics.density).toInt()

    private fun label(value: String) = Ui.title(a, value)

    private fun icon(res: Int, name: String, action: () -> Unit) = ImageButton(a).apply {
        setImageResource(res)
        setColorFilter(Ui.fg(a))
            imageAlpha = 100
        contentDescription = name
        background = Ui.tile(a, 0)
        layoutParams = LinearLayout.LayoutParams(dp(48), dp(48))
        setOnClickListener { action() }
    }

    private fun line(vararg views: View) = LinearLayout(a).apply {
        gravity = Gravity.CENTER_VERTICAL
        views.forEachIndexed { i, v ->
            addView(v, if (i == 0) LinearLayout.LayoutParams(0, -2, 1f) else LinearLayout.LayoutParams(dp(48), dp(48)))
        }
    }

    private fun button(title: String, action: () -> Unit) = Ui.button(a, title) { action() }

    private fun field(value: String, tip: String, action: (String) -> Unit) = Ui.input(a).apply {
        hint = tip
        setText(value)
        addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) = action(s.toString().filterNot { it in "\"$`\\=" })
        })
    }

    private fun words(text: String) = text.split(',').map { it.trim().lowercase() }.filter { it.isNotEmpty() }

    private fun pairs(entry: Entry) = entry.value.lines().filter { '=' in it }
        .map { it.substringBefore('=').trim() to it.substringAfter('=').trim() }

    private fun store(entry: Entry, pairs: List<Pair<String, String>>) {
        entry.value = pairs.joinToString("\n", "\n", "\n") { "${it.first}=${it.second}" }
        changed()
    }

    private fun title(name: String, help: String) = list.addView(Ui.withHelp(label(name), name, help))

    /** Подпись с «?», в поле основное слово, синонимы — по значку внутри поля. */
    private fun synonyms(name: String, help: String, value: List<String>, action: (List<String>) -> Unit) {
        title(name, help)
        var word = value.firstOrNull().orEmpty()
        var others = value.drop(1)
        fun store() = action((listOf(word) + others).filter { it.isNotEmpty() })
        val input = field(word, "слово") { word = words(it).joinToString(" "); store() }
        list.addView(Ui.withIcon(input, R.drawable.ic_say, "Синонимы: $name") {
            sheet(name, "Варианты слова через запятую.",
                listOf(field(others.joinToString(", "), "синонимы через запятую") { others = words(it); store() }))
        })
    }

    private fun sheet(name: String, message: String, views: List<View>) {
        val box = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL }
        views.forEach { box.addView(it) }
        Sheet(a).setTitle(name).setMessage(message).setView(box).setPositiveButton("Готово", null).show()
    }

    private fun plain(key: String, section: String, default: String, name: String, help: String) {
        val entry = config.entry(key, section, default)
        synonyms(name, help, words(entry.value)) {
            entry.value = it.joinToString(",")
            changed()
        }
    }

    fun aiWords(section: String, google: Boolean) =
        if (google) plain("GOOGLE_WORDS", section, "гугл,google", "Слова обращения", "Одно из этих слов в начале фразы (без слова активации) включает диалог с Google. Выход — по таймеру или любой командой со словом активации.")
        else plain("GROQ_WORDS", section, "грок,grok", "Слова обращения", "Одно из этих слов в начале фразы (без слова активации) включает диалог с Groq. Выход — по таймеру или любой командой со словом активации.")

    /** Свои ИИ с API, совместимым с OpenAI. */
    fun customAi(section: String) {
        val entry = config.entry("AI_CUSTOM", section)
        val all = Ai.custom(config)
        fun save(next: List<Provider>) {
            entry.value = if (next.isEmpty()) "" else next.joinToString("\n", "\n", "\n") {
                "${it.name}=${it.words}|${it.url}|${it.model}|${it.key}|${it.idle}"
            }
            changed()
            redraw()
        }
        fun edit(old: Provider?) {
            val box = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL }
            fun input(title: String, value: String, tip: String): EditText {
                box.addView(label(title))
                val view = Ui.input(a).apply {
                    hint = tip
                    inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
                    setText(value)
                }
                box.addView(view)
                return view
            }
            val name = input("Название", old?.name.orEmpty(), "DeepSeek")
            val call = input("Слова обращения", old?.words.orEmpty(), "дипсик, deepseek")
            val url = input("Адрес API", old?.url.orEmpty(), "https://api.deepseek.com/v1")
            val model = input("Модель", old?.model.orEmpty(), "deepseek-chat")
            val key = input("Ключ", old?.key.orEmpty(), "sk-…")
            val idle = input("Выход из диалога через, секунд", old?.idle ?: "60", "60")
            fun clean(v: EditText) = v.text.toString().filterNot { it in "\"$`\\|\n" }.trim()
            Sheet(a).setTitle(if (old == null) "Новый ИИ" else old.name)
                .setMessage("Подходит любой сервис с API, совместимым с OpenAI: DeepSeek, OpenRouter, Mistral, OpenAI. " +
                    "Адрес, название модели и ключ берутся в личном кабинете или документации сервиса.")
                .setView(box)
                .setPositiveButton("Сохранить") { _, _ ->
                    val next = Provider(clean(name).replace("=", ""), clean(call).lowercase(), clean(url), clean(model), clean(key), clean(idle))
                    if (next.name.isEmpty() || next.words.isEmpty() || next.model.isEmpty() || !next.url.startsWith("https://")) {
                        Toast.makeText(a, "Нужны название, слова, модель и адрес https://", Toast.LENGTH_LONG).show()
                    } else save(all.filterNot { it.name == old?.name || it.name == next.name } + next)
                }.show()
        }
        all.forEach { item ->
            list.addView(line(
                label("${item.name}: ${item.words}").apply { setOnClickListener { edit(item) } },
                icon(R.drawable.ic_settings, "Изменить: ${item.name}") { edit(item) },
                icon(R.drawable.ic_close, "Удалить: ${item.name}") { save(all - item) }
            ))
        }
        list.addView(button("Добавить ИИ") { edit(null) })
    }

    /** Первое слово списка — в поле, остальные — по значку синонимов внутри поля. */
    private fun word(key: String, section: String, default: String, name: String, help: String) {
        val entry = config.entry(key, section, default)
        var all = words(entry.value)
        fun save(next: List<String>) {
            all = next.distinct()
            entry.value = all.joinToString(",")
            changed()
        }
        title(name, help)
        val input = field(all.firstOrNull().orEmpty(), "слово") {
            val first = words(it).firstOrNull()
            if (first != null) save(listOf(first) + all.drop(1))
        }
        list.addView(Ui.withIcon(input, R.drawable.ic_say, "Синонимы: $name") {
            val others = field(all.drop(1).joinToString(", "), "синонимы через запятую") {
                save(all.take(1) + words(it))
            }
            Sheet(a).setTitle(name).setMessage("Синонимы и варианты распознавания, через запятую.")
                .setView(others).setPositiveButton("Готово", null).show()
        })
    }

    /** «как надо=что слышит»: в настройках хранится наоборот, перестановка обратима. */
    private fun swap(text: String) = text.lines().joinToString("\n") {
        if ('=' in it) "${it.substringAfter('=')}=${it.substringBefore('=')}" else it
    }

    /** Кнопка под «Непонятыми фразами». */
    fun fixButton() {
        val title = "Исправления распознавания"
        list.addView(button(title) {
            val fix = config.entry("SPEECH_FIX", "ГОЛОС И АКТИВАЦИЯ", config["SPEECH_FIX"])
            sheet(title, "По строке: как надо = что слышит телефон (через запятую).", listOf(table(fix)))
        })
    }

    fun voiceWords() {
        val section = "ГОЛОС И АКТИВАЦИЯ"
        word("WAKE_WORDS", section, "сири", "Слово активации",
            "В поле — основное слово. Значок в поле открывает синонимы: они срабатывают в любом месте фразы.")
        word("WAKE_VARIANTS_START", section, "серия", "Только в начале фразы",
            "Похожие слова, которые нельзя ловить в середине (например «серия»). Список — по значку в поле.")
        word("STOP_WORDS", section, "стоп", "Слово остановки",
            "Слово активации и это слово (или синоним из значка) закрывают приложение на ТВ и открывают главный экран.")
        val city = config.entry("WEATHER_CITY", section, config["WEATHER_CITY"])
        title("Город для погоды", "Используется, если в вопросе «погода на завтра» город не назван. Прогноз берётся из Open-Meteo.")
        list.addView(field(city.value, "Москва") {
            city.value = it.trim()
            changed()
        })
    }


    fun apps() {
        val apps = config.entry("APPS", "ПРИЛОЖЕНИЯ")
        val roles = listOf(
            Triple("Аудио", "APK_AUDIO", "com.brandmauer.abplayer"),
            Triple("Файлы", "APK_FILES", "com.brandmauer.filarix"),
            Triple("Видео", "APK_VIDEO", "com.seena.app"),
            Triple("YouTube", "APK_YOUTUBE", "org.smarttube.stable"),
            Triple("IPTV", "APK_IPTV", "com.pult.tv"),
            Triple("RuTube", "APK_RUTUBE", "ru.rutube.app")
        )
        val main = roles.map { (title, key, default) ->
            val role = config.entry(key, "ПРИЛОЖЕНИЯ", default)
            app(apps, title, role.value) { role.value = it; changed() }
            role.value
        }
        pairs(apps).map { it.second }.distinct().filter { it !in main }.forEach { app(apps, "Приложение", it) {} }
        list.addView(button("Добавить приложение") {
            val name = Ui.input(a).apply { hint = "Пакет, например ru.rutube.app" }
            Sheet(a).setTitle("Новое приложение").setView(name)
                .setPositiveButton("Добавить") { _, _ ->
                    val pkg = name.text.toString().trim()
                    if (pkg.matches(Regex("[A-Za-z0-9_.]+"))) {
                        store(apps, pairs(apps) + (pkg.substringAfterLast('.') to pkg))
                        redraw()
                    }
                }.show()
        })
        playlists()
    }

    /** PLAYLISTS: строка «синонимы через запятую=название в ABPlayer». */
    private fun playlists() {
        val entry = config.entry("PLAYLISTS", "ПРИЛОЖЕНИЯ", config["PLAYLISTS"])
        val items = entry.value.lines().filter { '=' in it }
            .map { it.substringAfter('=').trim() to words(it.substringBefore('=')) }.toMutableList()
        fun save() {
            entry.value = items.joinToString("\n", "\n", "\n") { "${it.second.joinToString(",")}=${it.first}" }
            changed()
        }
        fun clean(text: String) = text.filterNot { it in "\"$`\\=\n" }.trim()
        title("Плейлисты Аудио", "В поле — название плейлиста; значок в поле открывает, как его называть голосом.")
        items.indices.forEach { i ->
            val name = items[i].first
            val input = field(name, "название плейлиста") {
                if (it.isNotBlank()) { items[i] = it.trim() to items[i].second; save() }
            }
            val synonyms = {
                sheet(items[i].first, "Как называть плейлист голосом, через запятую.",
                    listOf(field(items[i].second.joinToString(", "), "слово, синонимы через запятую") {
                        items[i] = items[i].first to words(it)
                        save()
                    }))
            }
            val remove = {
                Sheet(a).setTitle("Удалить плейлист").setMessage(items[i].first)
                    .setPositiveButton("Удалить") { _, _ ->
                        items.removeAt(i)
                        save()
                        redraw()
                    }
                    .setNegativeButton("Отмена", null)
                    .show()
                Unit
            }
            val row = Ui.withIcons(input,
                Triple(R.drawable.ic_say, "Синонимы: $name", synonyms),
                Triple(R.drawable.ic_trash, "Удалить: $name", remove))
            // 4dp — только от названия до первого поля, между полями — обычный отступ
            if (i > 0) (row.layoutParams as LinearLayout.LayoutParams).topMargin = dp(Ui.GAP)
            list.addView(row)
        }
        list.addView(button("Добавить плейлист") {
            val input = Ui.input(a).apply { hint = "Название в ABPlayer" }
            Sheet(a).setTitle("Новый плейлист").setView(input)
                .setPositiveButton("Добавить") { _, _ ->
                    val name = clean(input.text.toString())
                    if (name.isNotEmpty()) {
                        items.add(name to listOf(name.lowercase().replace(",", " ")))
                        save()
                        redraw()
                    }
                }.show()
        })
    }

    /** Многострочный список «варианты=значение». */
    private fun table(entry: Entry): View =
        Ui.frame(EditText(a)).apply {
            minLines = 14
            gravity = Gravity.TOP
            isSingleLine = false
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or
                InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            setText(swap(entry.value.trim()))
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
                override fun afterTextChanged(s: Editable?) {
                    entry.value = "\n" + swap(s.toString().filterNot { it in "\"$`\\" }.trim()) + "\n"
                    changed()
                }
            })
        }

    private fun app(apps: Entry, title: String, start: String, rename: (String) -> Unit) {
        var pkg = start
        var names = pairs(apps).filter { it.second == pkg }.map { it.first }
        fun save(next: String, newNames: List<String>) {
            val rest = pairs(apps).filterNot { it.second == pkg || it.first in newNames }
            pkg = next
            names = newNames
            store(apps, rest + names.map { it to pkg })
        }
        this.title(title, "В поле — имя пакета на ТВ; значок в поле открывает названия для голоса.\n\n" +
            Texts.commands(config, pkg))
        val input = field(pkg, "имя пакета") {
            if (it.isNotBlank()) { save(it.trim(), names); rename(it.trim()) }
        }
        val synonyms = {
            sheet(title, "Как называть приложение голосом, через запятую.",
                listOf(field(names.joinToString(", "), "слово, синонимы через запятую") { save(pkg, words(it)) }))
        }
        val remove = {
            Sheet(a).setTitle("Удалить: $title").setMessage(pkg)
                .setPositiveButton("Удалить") { _, _ ->
                    store(apps, pairs(apps).filterNot { it.second == pkg })
                    rename("")
                    redraw()
                }
                .setNegativeButton("Отмена", null)
                .show()
            Unit
        }
        list.addView(Ui.withIcons(input,
            Triple(R.drawable.ic_say, "Синонимы: $title", synonyms),
            Triple(R.drawable.ic_trash, "Удалить: $title", remove)))
    }

    private fun cap(text: String) = text.replaceFirstChar { it.uppercase() }

    private fun bar(text: TextView, first: ImageButton, second: ImageButton? = null) = Ui.spaced(LinearLayout(a), 8).apply {
        gravity = Gravity.CENTER_VERTICAL
        addView(text, LinearLayout.LayoutParams(0, -2, 1f))
        addView(first, LinearLayout.LayoutParams(dp(40), dp(40)))
        if (second != null) addView(second, LinearLayout.LayoutParams(dp(40), dp(40)))
    }

    private fun plainLabel(text: String) = label(text).apply { setTypeface(null, android.graphics.Typeface.NORMAL) }

    /** Каналы текущего устройства. */
    fun channels(device: Device?, run: (Device, List<String>) -> Unit) {
        if (device == null) {
            list.addView(plainLabel("Добавьте устройство"))
            return
        }
        list.addView(bar(label(cap(device.name)),
            icon(R.drawable.ic_refresh, "Обновить с ТВ: ${cap(device.name)}") { run(device, listOf("scan")) }))
        val synonyms = config.entry("CHANNELS", "КАНАЛЫ PULT")
        val box = list
        val saved = a.getSharedPreferences("channels", 0).getString(device.name, null)
            ?: config["CHANNEL_LIST"]
        val before = box.childCount
        saved.lines().filter { '=' in it }.forEach { row ->
            val number = row.substringBefore('=').trim()
            val name = row.substringAfter('=').trim()
            val own = name.lowercase()
            box.addView(bar(plainLabel("$number. ${cap(name)}"),
                icon(R.drawable.ic_say, "Синонимы: $name") {
                    fun mine() = pairs(synonyms).filter { own in words(it.second) }
                    var names = mine().map { it.first }
                    val variants = mine().firstOrNull()?.second ?: own
                    val input = field((listOf(name) + names.filter { it != own }).joinToString(", "), "слово, синонимы через запятую") { text ->
                        val next = words(text).filter { it != own || it in names }
                        val rest = pairs(synonyms).filterNot { it.first in names || it.first in next }
                        names = next
                        store(synonyms, rest + next.map { it to variants })
                    }
                    Sheet(a).setTitle(cap(name)).setMessage("Как называть канал голосом, через запятую.")
                        .setView(input).setPositiveButton("Готово", null).show()
                },
                icon(R.drawable.ic_listen, "Включить: $name") { run(device, listOf(number)) }))
        }
        if (box.childCount == before) box.addView(plainLabel("Список пуст — обновите с ТВ"))
    }

    /** Список моделей с сервера; выбранная становится основной. */
    fun models(google: Boolean) {
        Toast.makeText(a, "Обновляю список моделей…", Toast.LENGTH_SHORT).show()
        Thread {
            val found = runCatching { Ai.models(config, google) }
            a.runOnUiThread {
                if (a.isFinishing || a.isDestroyed) return@runOnUiThread
                val models = found.getOrDefault(emptyList())
                val sheet = Sheet(a).setTitle("Сделать основной")
                if (models.isEmpty()) sheet.setMessage(found.exceptionOrNull()?.message ?: "Список пуст")
                else sheet.setItems(models.toTypedArray()) { _, i ->
                    val entry = config.entry(if (google) "GOOGLE_MODEL" else "GROQ_MODEL", "ИИ")
                    entry.value = (listOf(models[i]) + entry.value.split(',').map { it.trim() })
                        .filter { it.isNotEmpty() }.distinct().joinToString(",")
                    changed()
                    redraw()
                }
                sheet.show()
            }
        }.start()
    }
}
