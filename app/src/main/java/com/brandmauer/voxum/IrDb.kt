package com.brandmauer.voxum

import android.app.Activity
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Toast
import org.json.JSONArray
import java.net.HttpURLConnection
import java.net.URL

/** ИК-коды из открытой базы Flipper-IRDB на GitHub. */
object IrDb {
    private const val ROOT = "https://api.github.com/repos/Lucaslhm/Flipper-IRDB/contents"
    private val names = mapOf(
        "power" to Ir.POWER, "vol_up" to "громче", "vol_dn" to "тише", "vol_down" to "тише",
        "mute" to "звук", "ch_next" to "следующий канал", "ch_up" to "следующий канал",
        "ch_prev" to "предыдущий канал", "ch_down" to "предыдущий канал", "up" to "вверх",
        "down" to "вниз", "left" to "влево", "right" to "вправо", "ok" to "ок",
        "back" to "назад", "home" to "домой", "menu" to "меню", "source" to "источник"
    )

    private fun get(url: String): String {
        val c = URL(url).openConnection() as HttpURLConnection
        try {
            c.connectTimeout = 10000
            c.readTimeout = 15000
            c.setRequestProperty("User-Agent", "TVVoice")
            check(c.responseCode == 200) { if (c.responseCode == 403) "лимит GitHub, повторите через час" else "ошибка ${c.responseCode}" }
            return c.inputStream.bufferedReader().use { it.readText() }
        } finally {
            c.disconnect()
        }
    }

    private fun <T> load(a: Activity, work: () -> T, done: (T) -> Unit) {
        Toast.makeText(a, "Загрузка…", Toast.LENGTH_SHORT).show()
        Thread {
            val result = runCatching(work)
            a.runOnUiThread {
                if (a.isFinishing) return@runOnUiThread
                result.onSuccess(done).onFailure { Toast.makeText(a, "База ИК: ${it.message}", Toast.LENGTH_LONG).show() }
            }
        }.start()
    }

    /** Папки и файлы базы; выбранные команды отдаются в save. */
    fun browse(a: Activity, save: (Map<String, String>) -> Unit, url: String = ROOT, title: String = "База ИК-кодов") {
        load(a, {
            val json = JSONArray(get(url))
            (0 until json.length()).map { json.getJSONObject(it) }.filter {
                val n = it.getString("name")
                !n.startsWith(".") && !n.startsWith("_") && (it.getString("type") == "dir" || n.endsWith(".ir"))
            }
        }) { items ->
            Sheet(a).setTitle(title)
                .setItems(items.map { it.getString("name").removeSuffix(".ir") }.toTypedArray()) { d, i ->
                    d.dismiss()
                    val item = items[i]
                    val name = item.getString("name").removeSuffix(".ir")
                    if (item.getString("type") == "dir") browse(a, save, item.getString("url"), name)
                    else load(a, { parse(get(item.getString("download_url"))) }) { choose(a, name, it, save) }
                }.show()
        }
    }

    private fun choose(a: Activity, title: String, codes: Map<String, String>, save: (Map<String, String>) -> Unit) {
        if (codes.isEmpty()) {
            Toast.makeText(a, "В файле нет поддерживаемых кодов", Toast.LENGTH_LONG).show()
            return
        }
        val box = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL }
        val checks = codes.map { (name, code) ->
            val check = CheckBox(a).apply {
                text = if (name == Ir.POWER) "Питание" else name
                isChecked = name == Ir.POWER
            }
            val line = LinearLayout(a)
            line.addView(check, LinearLayout.LayoutParams(0, -2, 1f))
            line.addView(android.widget.ImageButton(a).apply {
                setImageResource(R.drawable.ic_listen)
                setColorFilter(Ui.fg(a))
            imageAlpha = 100
                background = Ui.tile(a, 0)
                contentDescription = "Проверить: $name"
                setOnClickListener { Toast.makeText(a, Ir.send(a, code), Toast.LENGTH_SHORT).show() }
            })
            box.addView(line)
            Triple(check, name, code)
        }
        Sheet(a).setTitle(title).setView(ScrollView(a).apply { addView(box) })
            .setPositiveButton("Добавить") { _, _ ->
                save(checks.filter { it.first.isChecked }.associate { it.second to it.third })
            }.show()
    }

    fun parse(text: String): Map<String, String> {
        val result = LinkedHashMap<String, String>()
        val block = HashMap<String, String>()
        fun flush() {
            val raw = block["name"]?.lowercase()?.replace('=', ' ')?.replace('.', ' ')?.trim()
            val code = if (block["type"] == "raw")
                block["data"]?.let { "${block["frequency"]},${it.trim().replace(' ', ',')}" }
            else encode(block["protocol"].orEmpty(), bytes(block["address"]), bytes(block["command"]))
            if (!raw.isNullOrEmpty() && code != null && Ir.parse(code) != null) result[names[raw] ?: raw] = code
            block.clear()
        }
        text.lines().forEach {
            if (it.startsWith("#")) flush()
            else if (':' in it) {
                val key = it.substringBefore(':').trim()
                if (key == "name") flush()
                block[key] = it.substringAfter(':').trim()
            }
        }
        flush()
        return result
    }

    private fun bytes(v: String?) = v.orEmpty().split(' ').mapNotNull { it.toIntOrNull(16) }

    private fun bits(value: Int, count: Int) = (0 until count).map { value shr it and 1 }

    /** Частота и длительности по протоколу; null — протокол не поддерживается. */
    private fun encode(protocol: String, a: List<Int>, c: List<Int>): String? {
        if (a.size < 2 || c.size < 2) return null
        val x = a[0]
        val y = c[0]
        fun distance(head: List<Int>, data: List<Int>) =
            head + data.flatMap { byte -> bits(byte, 8).flatMap { listOf(560, if (it == 1) 1690 else 560) } } + 560
        fun sirc(address: Int, size: Int): List<Int> {
            val frame = mutableListOf(2400, 600)
            (bits(y, 7) + bits(address, size)).forEach { frame.add(if (it == 1) 1200 else 600); frame.add(600) }
            frame[frame.lastIndex] = 45000 - frame.dropLast(1).sum()
            return frame + frame + frame.dropLast(1)
        }
        /** levels: true — несущая включена; соседние равные уровни складываются. */
        fun merge(levels: List<Pair<Boolean, Int>>): List<Int> {
            val out = mutableListOf<Int>()
            var last = false
            levels.dropWhile { !it.first }.forEach { (on, time) ->
                if (out.isNotEmpty() && on == last) out[out.lastIndex] += time else out.add(time)
                last = on
            }
            if (!last) out.removeAt(out.lastIndex)
            return out
        }
        val msb = { v: Int, n: Int -> bits(v, n).reversed() }
        return when (protocol) {
            "NEC" -> 38000 to distance(listOf(9000, 4500), listOf(x, x xor 255, y, y xor 255))
            "NECext" -> 38000 to distance(listOf(9000, 4500), listOf(x, a[1], y, c[1]))
            "Samsung32" -> 38000 to distance(listOf(4500, 4500), listOf(x, x, y, y xor 255))
            "SIRC" -> 40000 to sirc(x, 5)
            "SIRC15" -> 40000 to sirc(x, 8)
            "SIRC20" -> 40000 to sirc(x or (a[1] shl 8), 13)
            "RC5", "RC5X" -> 36000 to merge((listOf(1, if (protocol == "RC5") 1 else 0, 0) + msb(x, 5) + msb(y, 6))
                .flatMap { listOf((it == 0) to 889, (it == 1) to 889) })
            "RC6" -> 36000 to merge(listOf(true to 2666, false to 889) +
                (listOf(1, 0, 0, 0, 0) + msb(x, 8) + msb(y, 8)).flatMapIndexed { i, b ->
                    val t = if (i == 4) 889 else 444
                    listOf((b == 1) to t, (b == 0) to t)
                })
            else -> null
        }?.let { (frequency, data) -> "$frequency,${data.joinToString(",")}" }
    }
}
