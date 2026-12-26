package com.brandmauer.voxum

import android.content.Context
import java.io.IOException
import kotlin.math.roundToInt

/** Субтитры, скорость, аудиодорожка SmartTube и расширенные команды ABPlayer. */
class Media(context: Context, private val config: Config, private val adb: AdbClient) {
    private val agent = TvAgent(context, adb)

    companion object {
        private const val PLAYER = "абплеер|аб плеер|abplayer| плеере? |плейлист|плэйлист| радио| трек| песн" +
            "| книг| глав|эквалайзер|эффекты|закладк| точк. [аб] |вперемешку|повтор| сон | усни "

        /** Относится ли фраза к командам этого класса; ничего не выполняет. */
        fun claims(phrase: String, config: Config): Boolean {
            val text = " " + phrase.lowercase().replace('ё', 'е') + " "
            fun has(pattern: String) = Regex(pattern).containsMatchIn(text)
            if (has("^ (найди|найти|поиск|поищи) ")) return false
            if (has("^ (открой|запусти) ") && !has("плейлист")) return false
            return findPlaylist(text, config) != null || has(PLAYER) || has("субтитр|дорожк|озвучк|скорост")
        }

        /** «Голосовые варианты=название в ABPlayer» из PLAYLISTS; длинные проверяются первыми. */
        private fun findPlaylist(text: String, config: Config): String? {
            if (!Regex(" (включи|включить|открой|запусти|играй|плейлист|плэйлист) ").containsMatchIn(text)) return null
            // «включи радио …» без слова «плейлист» — это радиостанция
            if (" радио" in text && !Regex("плейлист|плэйлист").containsMatchIn(text)) return null
            return config["PLAYLISTS"].lines().filter { '=' in it }.flatMap { line ->
                val name = line.substringAfter('=').trim().replace("'", "")
                (line.substringBefore('=').split(',') + name).map { it.trim().lowercase().replace('ё', 'е') to name }
            }.filter { it.first.isNotEmpty() && it.second.isNotEmpty() && " ${it.first} " in text }
                .maxByOrNull { it.first.length }?.second
        }
    }

    /** null, если фраза не относится к этим командам. */
    fun handle(phrase: String): String? {
        val text = " " + phrase.lowercase().replace('ё', 'е')
            .replace(Regex("[\"'`$\\\\!?]"), "") + " "
        fun has(pattern: String) = Regex(pattern).containsMatchIn(text)
        // поиск и открытие приложений разбирает CommandParser
        if (has("^ (найди|найти|поиск|поищи) ")) return null
        if (has("^ (открой|запусти) ") && !has("плейлист")) return null

        playlist(text)?.let { return it }

        if (has(PLAYER)) return player(text, ::has)

        return when {
            has("субтитр") -> captions()
            has("дорожк|озвучк") -> {
                adb.shell("input keyevent ${config["AUDIO_KEY"].toIntOrNull() ?: 222}")
                "Дорожка переключена"
            }
            has("скорост") -> speed(text, ::has)
            else -> null
        }
    }

    private fun playlist(text: String): String? {
        val found = findPlaylist(text, config) ?: return null
        val shuffle = if (Regex("вперемешку|случайн").containsMatchIn(text)) "--ez shuffle true" else ""
        return send("PLAY_PLAYLIST", "--es playlist '$found' $shuffle", "плейлист $found")
    }

    private fun captions(): String {
        val variant = config["CC_VARIANT"].toIntOrNull()?.coerceIn(1, 5) ?: 3
        val xy = config["CC_XY"].filter { it.isDigit() || it == ' ' }.trim()
        agent.call("cc", "$variant $xy".trim())
        return "Субтитры переключены"
    }

    private fun value(text: String): Double? {
        if ("полтора" in text) return 1.5
        if (Regex("обычн|нормальн|стандартн").containsMatchIn(text)) return 1.0
        if ("двойн" in text) return 2.0
        val match = Regex("(\\d+)(?:[.,:]| и | )?(\\d+)?").find(text) ?: return null
        val (whole, part) = match.destructured
        return "$whole.${part.ifEmpty { "0" }}".toDoubleOrNull()
    }

    private fun speed(text: String, has: (String) -> Boolean): String {
        val up = has("плюс|быстрее|больше|выше|прибав|увелич")
        if (up || has("минус|медленн|меньше|ниже|убав|уменьш")) {
            val code = config[if (up) "SPEED_KEY_UP" else "SPEED_KEY_DOWN"].toIntOrNull()
                ?: if (up) 19 else 20
            val steps = config["SPEED_STEPS"].toIntOrNull()?.coerceIn(1, 10) ?: 1
            adb.shell(List(steps) { "input keyevent $code" }.joinToString("; "))
            return if (up) "Быстрее" else "Медленнее"
        }
        val speed = value(text) ?: throw IOException("не понял скорость")
        val target = (speed * 100).roundToInt().coerceIn(25, 400)
        val list = config["SPEED_LIST"].ifEmpty { "long" }.filter { it.isLetter() }
        val argument = "$target $list ${config["SPEED_KEY_UP"].toIntOrNull() ?: 19} " +
            "${config["SPEED_KEY_DOWN"].toIntOrNull() ?: 20}"
        // агент за один вызов проходит не все деления: продолжаем с достигнутого
        var reply: String? = null
        var attempt = 1
        while (reply == null) {
            try {
                reply = agent.call("speed", argument)
            } catch (e: IOException) {
                if (attempt++ >= 5 || e.message?.contains("не установилась") != true) throw e
            }
        }
        return "Скорость ${reply.substringBefore(' ')}"
    }

    private fun send(action: String, extras: String = "", message: String): String {
        val pkg = config["APK_AUDIO"].filter { it.isLetterOrDigit() || it in "._" }
        val output = adb.shell(
            "am start -n $pkg/com.brandmauer.abplayer.MainActivity " +
                "-a com.brandmauer.abplayer.action.$action $extras 2>&1"
        )
        if ("Error" in output || "Exception" in output) {
            throw IOException("ABPlayer не принял команду")
        }
        return "ABPlayer: $message"
    }

    /** Название после ключевого слова. */
    private fun name(text: String, key: String) =
        Regex("($key)\\S* (.+)").find(text)?.groupValues?.get(2)
            ?.replace(Regex(" (в|на) (аб ?плеере?|abplayer|плеере)"), "")?.trim().orEmpty()

    private fun player(text: String, has: (String) -> Boolean): String {
        val off = has("выключ|отключ|отмен|убери")
        val number = Regex("\\d+").find(text)?.value?.toIntOrNull()
        val shuffle = if (has("вперемешку|случайн")) "--ez shuffle true" else ""
        return when {
            has("следующ\\S* глав|глава вперед") -> send("NEXT_CHAPTER", message = "следующая глава")
            has("(предыдущ|прошл)\\S* глав|глава назад") ->
                send("PREVIOUS_CHAPTER", message = "предыдущая глава")
            has(" сон | сна | усни | засни ") -> when {
                has("продли|добавь") ->
                    send("SLEEP_EXTEND", "--ei minutes ${number ?: 10}", "сон продлён")
                has("конца (главы|трека|песни)") ->
                    send("SLEEP", "--es mode endTrack", "сон после трека")
                has("конца (плейлиста|списка)") ->
                    send("SLEEP", "--es mode endPlaylist", "сон после плейлиста")
                off -> send("SLEEP", "--ei minutes 0", "сон отменён")
                else -> send("SLEEP", "--ei minutes ${number ?: 30}", "сон через ${number ?: 30} мин")
            }
            has("эквалайзер|пресет") && name(text, "эквалайзер|пресет").isNotEmpty() && !off -> {
                val preset = name(text, "эквалайзер|пресет")
                send("EQ_PRESET", "--es preset '$preset'", "эквалайзер $preset")
            }
            has("эквалайзер|эффекты") ->
                send("SOUND_EFFECTS", "--ez enabled ${!off}", if (off) "без эффектов" else "эффекты")
            has("закладк") -> send("BOOKMARK", message = "закладка")
            has("точк. а ") -> send("SET_A", message = "точка А")
            has("точк. б ") -> send("SET_B", message = "точка Б")
            has("вперемешку|по порядку") -> {
                val on = !off && !has("по порядку")
                send("SHUFFLE", "--ez enabled $on", if (on) "вперемешку" else "по порядку")
            }
            has("повтор") -> {
                val mode = if (off) 0 else if (has("трек|песн|глав")) 2 else 1
                send("REPEAT", "--ei mode $mode", "повтор")
            }
            has("плейлист|плэйлист") -> {
                val list = name(text, "плейлист|плэйлист")
                send("PLAY_PLAYLIST", "--es playlist '$list' $shuffle", "плейлист $list")
            }
            has("радио") -> {
                val station = name(text, "радиостанци|радио")
                val extras = if (station.isEmpty()) "" else "--es station '$station'"
                send("PLAY_RADIO", extras, "радио $station")
            }
            has("следующ|дальше") -> send("NEXT", message = "следующий")
            has("предыдущ|прошл") -> send("PREVIOUS", message = "предыдущий")
            has("пауз| стоп |останови") && !has("сними|снять") -> send("PAUSE", message = "пауза")
            has("сначала|с начала") -> send("SEEK_TO", "--ei position 0", "с начала")
            has("назад|вперед|перемот") -> {
                val seconds = (number ?: 10) * if (has("минут")) 60 else 1
                val signed = if (has("назад")) -seconds else seconds
                send("SEEK_BY", "--ei seconds $signed", "перемотка $signed с")
            }
            has("скорост|быстрее|медленнее") -> when {
                has("быстрее|плюс|больше") -> send("SPEED_STEP", "--es delta 0.1", "быстрее")
                has("медленн|минус|меньше") -> send("SPEED_STEP", "--es delta -0.1", "медленнее")
                else -> send("SET_SPEED", "--es speed ${value(text) ?: 1.0}", "скорость")
            }
            has("громкост") && number != null ->
                send("SET_VOLUME", "--ei percent ${number.coerceIn(0, 100)}", "громкость $number%")
            has(" трек| песн| композиц| книг") && name(text, "трек|песн|композиц|аудиокниг|книг").isNotEmpty() -> {
                val query = name(text, "трек|песн|композиц|аудиокниг|книг")
                send("PLAY_TRACK", "--es query '$query'", query)
            }
            else -> send("PLAY", message = "играет")
        }
    }
}
