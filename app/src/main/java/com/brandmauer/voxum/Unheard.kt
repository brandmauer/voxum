package com.brandmauer.voxum

import android.content.Context
import android.widget.LinearLayout
import org.json.JSONObject

/** Непонятые фразы: копятся из всех источников команд, разбираются в настройках. */
object Unheard {
    private const val LIMIT = 50

    private fun prefs(c: Context) = c.getSharedPreferences("unheard", Context.MODE_PRIVATE)

    private fun read(c: Context) = try {
        JSONObject(prefs(c).getString("list", "{}") ?: "{}")
    } catch (e: Exception) {
        JSONObject()
    }

    private fun write(c: Context, data: JSONObject) = prefs(c).edit().putString("list", data.toString()).apply()

    fun enabled(c: Context) = !prefs(c).getBoolean("off", false)

    @Synchronized
    fun add(c: Context, phrase: String, times: Int = 1) {
        // при отмене правила (times > 1 или вручную) фраза возвращается всегда
        if (times == 1 && !enabled(c)) return
        val key = phrase.lowercase().replace('ё', 'е').filterNot { it in ",=\"$`\\\n" }.trim()
        if (key.isEmpty()) return
        val data = read(c)
        data.put(key, data.optInt(key) + times)
        while (data.length() > LIMIT) {
            val rare = data.keys().asSequence().filter { it != key }.minByOrNull { data.optInt(it) } ?: break
            data.remove(rare)
        }
        write(c, data)
    }

    @Synchronized
    fun remove(c: Context, phrase: String) {
        val data = read(c)
        data.remove(phrase)
        write(c, data)
    }

    @Synchronized
    fun clear(c: Context) = write(c, JSONObject())

    /** Частые сверху. */
    @Synchronized
    fun all(c: Context): List<Pair<String, Int>> {
        val data = read(c)
        return data.keys().asSequence().map { it to data.optInt(it) }.toList().sortedByDescending { it.second }
    }

    /** Команды, которые можно назначить непонятой фразе. */
    private fun commands(c: Context, config: Config): List<String> {
        fun lines(key: String) = config[key].lines().filter { '=' in it && !it.trim().startsWith("#") }
        fun first(value: String) = value.substringBefore(',').trim()
        val base = listOf(
            "громче", "тише", "без звука", "пауза", "продолжить", "следующий", "предыдущий", "назад", "домой",
            "меню", "ок", "вверх", "вниз", "влево", "вправо", "стоп", "субтитры", "перемотка вперед",
            "перемотка назад", "включи", "выключи"
        )
        val devices = lines("DEVICES").map { it.substringBefore('=').trim() }
            .flatMap { listOf("включи $it", "выключи $it") }
        val apps = lines("APPS").distinctBy { it.substringAfter('=').trim() }
            .map { "открой " + first(it.substringBefore('=')) }
        val playlists = lines("PLAYLISTS").map { "включи " + first(it.substringBefore('=')) }
        val channels = lines("CHANNELS").map { "включи канал " + it.substringBefore('=').trim() }
        val scenes = Tuya(c.applicationContext, config).sceneNames()
        return (base + devices + apps + playlists + channels + scenes).map { it.lowercase() }.distinct()
    }

    private fun distance(a: String, b: String): Int {
        var row = IntArray(b.length + 1) { it }
        for (i in a.indices) {
            val next = IntArray(b.length + 1)
            next[0] = i + 1
            for (j in b.indices) {
                next[j + 1] = minOf(next[j] + 1, row[j + 1] + 1, row[j] + if (a[i] == b[j]) 0 else 1)
            }
            row = next
        }
        return row[b.length]
    }

    /** Самые похожие команды первыми; число из фразы сохраняется. */
    private fun ranked(phrase: String, commands: List<String>): List<String> {
        val number = Regex("\\d+").find(phrase)?.value
        val numbered = if (number == null) emptyList() else
            listOf("тише на $number", "громче на $number", "громкость $number", "таймер на $number минут")
        return (numbered + commands).sortedBy { distance(phrase, it).toFloat() / maxOf(phrase.length, it.length) }
    }

    /**
     * Шторка: у каждой фразы две подходящие команды, одно касание — запомнено.
     * learn и forget пишут и убирают правило в «Исправлениях распознавания».
     */
    fun show(
        c: Context,
        config: Config,
        learn: (String, String) -> Unit,
        forget: (String) -> Unit,
        closed: () -> Unit
    ) {
        val commands = commands(c, config)
        val box = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL }
        fun title() = if (enabled(c)) "Отключить сбор фраз" else "Включить сбор фраз"
        box.addView(Ui.button(c, title()) { view ->
            prefs(c).edit().putBoolean("off", enabled(c)).apply()
            (view as android.widget.Button).text = title()
        })
        all(c).forEach { (phrase, count) ->
            val item = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL }
            val options = ranked(phrase, commands)
            fun draw() {
                item.removeAllViews()
                item.addView(Ui.title(c, if (count > 1) "«$phrase» ×$count" else "«$phrase»"))
                fun done(target: String) {
                    learn(phrase, target)
                    remove(c, phrase)
                    item.removeAllViews()
                    item.addView(Ui.title(c, "✓ «$phrase» → $target"))
                    item.addView(Ui.button(c, "Отменить") {
                        forget(phrase)
                        add(c, phrase, count)
                        draw()
                    })
                }
                options.take(2).forEach { target -> item.addView(Ui.button(c, target) { done(target) }) }
                item.addView(Ui.button(c, "Другая команда…") {
                    val input = Ui.input(c).apply { hint = "Своя команда" }
                    val choices = options.drop(2).take(30)
                    val content = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL }
                    content.addView(input)
                    val dialog = Sheet(c).setTitle("«$phrase»").setView(content)
                        .setPositiveButton("Сохранить свою") { _, _ ->
                            val own = input.text.toString().lowercase().filterNot { it in ",=\"$`\\\n" }.trim()
                            if (own.isNotEmpty()) done(own)
                        }
                    val shown = dialog.show()
                    choices.forEach { target ->
                        content.addView(Ui.button(c, target) {
                            shown.dismiss()
                            done(target)
                        })
                    }
                })
                item.addView(Ui.button(c, "Удалить из списка") {
                    remove(c, phrase)
                    box.removeView(item)
                })
            }
            draw()
            box.addView(item)
        }
        val empty = box.childCount == 1
        val sheet = Sheet(c).setTitle("Непонятые фразы")
            .setMessage(if (empty) "Пока пусто." else "Нажмите на то, что вы имели в виду.")
            .setView(box)
        if (!empty) sheet.setNegativeButton("Очистить всё") { _, _ -> clear(c) }
        sheet.setPositiveButton("Готово", null).show().setOnDismissListener { closed() }
    }
}
