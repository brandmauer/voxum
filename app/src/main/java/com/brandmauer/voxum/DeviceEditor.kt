package com.brandmauer.voxum

import android.app.Activity
import android.content.Context
import android.view.Gravity
import android.widget.Button
import android.widget.EditText
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import java.io.File

/** Устройства: у каждого свои значки «основное», ADB, Tuya и ИК. */
class DeviceEditor(
    private val a: Activity,
    private val config: Config,
    private val list: LinearLayout,
    private val changed: () -> Unit,
    private val redraw: () -> Unit
) {
    private val section = "УСТРОЙСТВА И ИК-КОДЫ"
    private fun dp(v: Int) = (v * a.resources.displayMetrics.density).toInt()
    private fun entry(key: String) = config.entry(key, section)
    private fun toast(text: String) = Toast.makeText(a, text, Toast.LENGTH_LONG).show()
    private fun cap(text: String) = text.replaceFirstChar { it.uppercase() }
    private fun column() = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL }

    private fun pairs(key: String) = entry(key).value.lines().filter { '=' in it }
        .associate { it.substringBefore('=').trim() to it.substringAfter('=').trim() }

    private fun put(key: String, name: String, value: String) {
        val map = LinkedHashMap(pairs(key))
        if (value.isEmpty()) map.remove(name) else map[name] = value
        entry(key).value = map.entries.joinToString("\n", "\n", "\n") { "${it.key}=${it.value}" }
        changed()
    }

    private fun field(box: LinearLayout, title: String, value: String): EditText {
        box.addView(Ui.title(a, title))
        val input = Ui.input(a).apply { setText(value) }
        box.addView(input)
        return input
    }

    private fun clean(input: EditText) = input.text.toString().filterNot { it in "\"$`\\\n" }.trim()

    private fun icon(res: Int, name: String, action: () -> Unit) = ImageButton(a).apply {
        setImageResource(res)
        setColorFilter(Ui.fg(a))
            imageAlpha = 100
        contentDescription = name
        background = Ui.tile(a, 0)
        setOnClickListener { action() }
    }

    fun show() {
        val devices = LinkedHashMap(pairs("DEVICES"))
        devices.getOrPut("ресивер") { "tuya" }
        val main = a.getSharedPreferences("remote", Context.MODE_PRIVATE).getString("device", "")
        devices.forEach { (name, value) ->
            val address = value.substringBefore(' ')
            val shown = name.replaceFirstChar { it.uppercase() }
            val row = Ui.spaced(LinearLayout(a)).apply {
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = dp(48)
                background = Ui.box(a, 0, Ui.ol(a))
                setPadding(dp(12), 0, dp(4), 0)
            }
            row.addView(TextView(a).apply {
                text = shown
                textSize = 14f
                setTextColor(Ui.fg(a))
                gravity = Gravity.CENTER_VERTICAL
                minHeight = dp(48)
                contentDescription = "Сведения: $shown"
                setOnClickListener { Ui.feedback(it); info(shown, name, value, name == main) }
            }, LinearLayout.LayoutParams(0, -2, 1f))
            fun add(label: String, title: String, action: () -> Unit) {
                val item = TextView(a).apply {
                    text = label
                    textSize = 13f
                    setTypeface(null, android.graphics.Typeface.BOLD)
                    gravity = Gravity.CENTER
                    minWidth = dp(48)
                    setPadding(dp(8), 0, dp(8), 0)
                    // как значок рядом: тот же цвет и та же прозрачность
                    setTextColor((Ui.fg(a) and 0x00FFFFFF) or (100 shl 24))
                    background = Ui.tile(a, 0)
                    contentDescription = "$title: $shown"
                    setOnClickListener { Ui.feedback(it); action() }
                }
                row.addView(item, LinearLayout.LayoutParams(-2, dp(40)))
            }
            if (address != "tuya") add("ADB", "Подключить по ADB") { adb(name, value) }
            add("IRDA", "ИК-команды") { ir(name) }
            add("TUYA", "Маршруты Tuya") { routes(name) }
            // синонимы — справа от ADB / IRDA / TUYA
            row.addView(icon(R.drawable.ic_say, "Синонимы: $shown") {
                Ui.feedback(row); info(shown, name, value, name == main)
            }, LinearLayout.LayoutParams(dp(40), dp(40)))
            list.addView(row)
        }
        list.addView(Ui.button(a, "Добавить устройство") { create() })
    }

    private fun info(title: String, name: String, value: String, main: Boolean) {
        val words = value.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
        val address = words.firstOrNull().orEmpty()
        val opts = words.drop(1).filter { '=' in it }
            .associate { it.substringBefore('=') to it.substringAfter('=') }
        val aka = opts["aka"].orEmpty()
        val box = column()
        // «ресивер» добавляется программой сам, поэтому его имя не меняется
        val fixed = name == "ресивер"
        var synonyms = aka
        box.addView(Ui.title(a, "Название"))
        val heading = Ui.input(a).apply {
            setText(cap(name))
            if (fixed) isFocusable = false
        }
        box.addView(Ui.withIcon(heading, R.drawable.ic_say, "Синонимы: $title") {
            val other = column()
            val input = field(other, "Синонимы через запятую", synonyms)
            Sheet(a).setTitle("Синонимы").setView(other).setPositiveButton("Готово", null).show()
                .setOnDismissListener { synonyms = clean(input) }
        })
        box.addView(Ui.title(a, "Адрес"))
        box.addView(TextView(a).apply {
            text = address
            setTextColor(Ui.fg(a))
            textSize = 14f
        })
        box.addView(TextView(a).apply {
            text = "Текущее: " + if (main) "да" else "нет"
            setTextColor(Ui.fg(a))
            textSize = 13f
        })
        opts.filterKeys { it != "aka" }.forEach { (key, v) ->
            val label = if (key == "IR") "Набор ИК" else Texts.items[key]?.first ?: key
            box.addView(TextView(a).apply {
                text = "$label: $v"
                setTextColor(Ui.fg(a))
                textSize = 13f
            })
        }
        val routes = pairs("ROUTES").filterKeys { it.startsWith("$name.") }
        if (routes.isNotEmpty()) {
            box.addView(Ui.title(a, "Маршруты Tuya"))
            routes.forEach { (key, phrase) ->
                box.addView(TextView(a).apply {
                    text = "• ${key.substringAfter('.')} → $phrase"
                    setTextColor(Ui.fg(a))
                    textSize = 13f
                })
            }
        }
        Sheet(a).setTitle(title).setView(box)
            .setPositiveButton("Готово") { _, _ ->
                val typed = clean(heading).lowercase().replace("=", "").trim()
                var key = name
                if (!fixed && typed.isNotEmpty() && typed != name) {
                    if (typed in pairs("DEVICES") || typed == "ресивер") toast("Такое имя уже есть")
                    else key = typed
                }
                val list = synonyms.split(',').map { it.trim().lowercase() }
                    .filter { it.isNotEmpty() && it != key }
                    .distinct()
                val rest = opts.filterKeys { it != "aka" }
                    .entries.joinToString(" ") { "${it.key}=${it.value}" }
                val akaPart = if (list.isEmpty()) "" else " aka=${list.joinToString(",")}"
                val base = listOf(address, rest).filter { it.isNotEmpty() }.joinToString(" ")
                if (key != name) rename(name, key)
                put("DEVICES", key, (base + akaPart).trim())
                redraw()
            }.show()
    }

    /** Переносит всё, что привязано к имени устройства; порядок в списке сохраняется. */
    private fun rename(old: String, new: String) {
        fun move(key: String, change: (String) -> String) {
            val next = pairs(key).entries.joinToString("\n", "\n", "\n") { "${change(it.key)}=${it.value}" }
            entry(key).value = next
        }
        move("DEVICES") { if (it == old) new else it }
        move("ROUTES") { if (it.startsWith("$old.")) new + it.removePrefix(old) else it }
        config.entries.firstOrNull { it.key == "DEVICE_DEFAULT" && it.value == old }?.value = new
        config.entries.filter { it.key.startsWith("CHANNEL_LIST.") && it.key.substringAfter('.').equals(old, true) }
            .toList().forEach { config.entry("CHANNEL_LIST.$new", it.section).value = it.value }
        val remote = a.getSharedPreferences("remote", Context.MODE_PRIVATE)
        val edit = remote.edit().putBoolean("mute_$new", remote.getBoolean("mute_$old", false))
        listOf("device", "adb_device").forEach { if (remote.getString(it, null) == old) edit.putString(it, new) }
        edit.apply()
        val channels = a.getSharedPreferences("channels", Context.MODE_PRIVATE)
        channels.getString(old, null)?.let { channels.edit().putString(new, it).apply() }
        changed()
    }

    private fun create() {
        val box = column()
        val name = field(box, "Название", "")
        val address = field(box, "IP:порт или tuya", "")
        Sheet(a).setTitle("Новое устройство").setView(box)
            .setPositiveButton("Добавить") { _, _ ->
                val key = clean(name).lowercase().replace("=", "")
                if (key.isNotEmpty() && clean(address).isNotEmpty()) {
                    put("DEVICES", key, clean(address))
                    redraw()
                }
            }.show()
    }

    private fun adb(name: String, value: String) {
        val old = value.substringBefore(' ')
        val box = column()
        val input = field(box, "IP:порт", old)
        fun connect(reset: Boolean) {
            val typed = clean(input)
            if (!Regex("[\\w.-]+(:\\d{1,5})?").matches(typed)) return toast("Неверный адрес")
            val full = if (':' in typed) typed else "$typed:5555"
            put("DEVICES", name, value.replaceFirst(old, full))
            redraw()
            toast("Подключение… На ТВ нажмите «Разрешить»")
            val app = a.applicationContext
            Thread {
                if (reset) File(app.filesDir, "adbkey").delete()
                val result = try {
                    AdbClient(app, full).use { "✓ $name: " + it.shell("getprop ro.product.model").trim() }
                } catch (e: Exception) {
                    "✗ $name: ${e.message}"
                }
                Progress.step(result)
                a.runOnUiThread { toast(result) }
            }.start()
        }
        Sheet(a).setTitle("ADB: ${cap(name)}").setView(box)
            .setMessage("На ТВ включите «Отладку по USB/сети» в разделе «Для разработчиков».")
            .setPositiveButton("Подключить") { _, _ -> connect(false) }
            .setNeutralButton("С новым ключом") { _, _ -> connect(true) }
            .show()
    }

    private fun routes(name: String) {
        val saved = pairs("ROUTES")
        val plasma = name == "плазма"
        val box = column()
        val inputs = listOf(
            Triple("включить", "Фраза Tuya: включить", if (plasma) "включи плазму" else ""),
            Triple("выключить", "Фраза Tuya: выключить", if (plasma) "выключи плазму" else ""),
            Triple("громкость", "Пульт Tuya для громкости", ""),
            Triple("шаг", "Шагов громкости за раз", "")
        ).map { (key, title, default) -> key to field(box, title, saved["$name.$key"] ?: default) }
        Sheet(a).setTitle("Tuya: ${cap(name)}").setView(box)
            .setPositiveButton("Сохранить") { _, _ ->
                inputs.forEach { (key, input) -> put("ROUTES", "$name.$key", clean(input)) }
            }.show()
    }

    private fun download(name: String) = IrDb.browse(a, {
        store(name, it)
        redraw()
        toast("Добавлено кодов: ${it.size}")
        ir(name, false)
    })

    private fun store(name: String, codes: Map<String, String>) {
        if (codes.isEmpty()) return
        // ресивер показывается и без записи в DEVICES
        if (name !in pairs("DEVICES")) put("DEVICES", name, "tuya")
        val set = irSet(name) ?: name.filterNot { it == '.' || it == ' ' || it == '=' }
        codes.forEach { (command, code) -> put("IRCODES", "$set.$command", code) }
        link(name, set)
    }

    private fun options(name: String) = (pairs("DEVICES")[name] ?: "tuya").split(' ').filter { it.isNotEmpty() }

    private fun irSet(name: String) = options(name).firstOrNull { it.startsWith("IR=") }?.removePrefix("IR=")

    /** Привязывает набор кодов к устройству или убирает его. */
    private fun link(name: String, set: String?) {
        val rest = options(name).filterNot { it.startsWith("IR=") }.joinToString(" ")
        put("DEVICES", name, if (set == null) rest else "$rest IR=$set")
    }

    private fun ir(name: String, slide: Boolean = true) {
        val codes = irSet(name)?.let { Ir.codes(config, it) }.orEmpty()
        val box = column()
        var sheet: android.app.Dialog? = null
        fun edit(command: String?) {
            sheet?.dismiss()
            command(name, command)
        }
        fun load() {
            sheet?.dismiss()
            download(name)
        }
        val source = LinearLayout(a).apply { gravity = Gravity.CENTER_VERTICAL }
        source.addView(TextView(a).apply {
            text = "Скачать коды из сети"
            textSize = 14f
            setTextColor(Ui.fg(a))
            gravity = Gravity.CENTER_VERTICAL
            minHeight = dp(44)
            setOnClickListener { load() }
        }, LinearLayout.LayoutParams(0, -2, 1f))
        source.addView(icon(R.drawable.ic_cloud_download, "Скачать ИК-коды: ${cap(name)}") { load() },
            LinearLayout.LayoutParams(dp(40), dp(40)))
        box.addView(source)
        (listOf(Ir.POWER) + codes.keys.filter { it != Ir.POWER }).forEach { command ->
            val title = if (command == Ir.POWER) "Питание" else cap(command)
            val code = codes[command]
            val line = LinearLayout(a).apply { gravity = Gravity.CENTER_VERTICAL }
            line.addView(TextView(a).apply {
                text = title
                textSize = 14f
                setTextColor(Ui.fg(a))
                gravity = Gravity.CENTER_VERTICAL
                minHeight = dp(44)
                setOnClickListener { edit(command) }
            }, LinearLayout.LayoutParams(0, -2, 1f))
            if (code != null) line.addView(icon(R.drawable.ic_listen, "Проверить: $title") { toast(Ir.send(a, code)) },
                LinearLayout.LayoutParams(dp(40), dp(40)))
            line.addView(icon(R.drawable.ic_edit, "Изменить: $title") { edit(command) },
                LinearLayout.LayoutParams(dp(40), dp(40)))
            box.addView(line)
        }
        sheet = Sheet(a, slide).setTitle("ИК: ${cap(name)}")
            .setMessage("Голосом: слово активации, название команды и устройство.")
            .setView(box)
            .setPositiveButton("Добавить команду") { _, _ -> command(name, null) }
            .show()
    }

    /** Название команды и её код; здесь же переименование и удаление. */
    private fun command(name: String, old: String?) {
        val set = irSet(name) ?: name.filterNot { it == '.' || it == ' ' || it == '=' }
        val power = old == Ir.POWER
        val saved = old?.let { Ir.codes(config, set)[it] }
        val box = column()
        val title = if (power) null else field(box, "Название команды", old.orEmpty())
        val code = field(box, "Код: частота,импульсы,паузы…", saved.orEmpty())
        box.addView(Ui.button(a, "Проверить сигнал") { toast(Ir.send(a, code.text.toString())) })
        val sheet = Sheet(a).setTitle(if (power) "Питание" else if (old == null) "Новая команда" else cap(old))
            .setMessage("Частота в герцах и длительности в микросекундах через запятую, например 36000,1000,580,580. Коды есть в приложении irplus и базах irdb.")
            .setView(box)
            .setPositiveButton("Сохранить") { _, _ ->
                val key = if (title == null) Ir.POWER
                else clean(title).lowercase().filterNot { it == '=' || it == '.' }
                val data = Ir.parse(code.text.toString())
                if (key.isEmpty() || data == null) toast("Нужны название и код из чисел")
                else {
                    if (old != null && old != key) put("IRCODES", "$set.$old", "")
                    put("IRCODES", "$set.$key", data.joinToString(","))
                    link(name, set)
                    redraw()
                }
                ir(name, false)
            }
        if (saved != null) sheet.setNeutralButton("Удалить") { _, _ ->
            put("IRCODES", "$set.$old", "")
            if (Ir.codes(config, set).isEmpty()) link(name, null)
            redraw()
            ir(name, false)
        }
        sheet.show()
    }
}
