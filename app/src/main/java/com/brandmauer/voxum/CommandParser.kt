package com.brandmauer.voxum

class Plan(
    val commands: List<String>,
    val device: String?,
    val channel: List<String>? = null
)

/** Разбор русской фразы в shell-команды для ТВ. */
class CommandParser(private val config: Config, private val number: (String, Int) -> Int) {
    companion object {
        /** Закрывает приложение на экране и возвращает на главный экран ТВ. */
        const val STOP = "p=\$(dumpsys window | grep -m1 mCurrentFocus | grep -oE '[A-Za-z0-9_.]+/' | tr -d /); " +
            "input keyevent 3; case \"\$p\" in ''|*launcher*|*mitv*|com.android.*|com.google.android.tv*) ;; " +
            "*) am force-stop \"\$p\";; esac"

        /** Начало команды точной громкости. */
        const val VOLUME = "n="
        const val NO_SEARCH = "TVV_NOSEARCH"
    }

    /** Названия приложений, известные и без списка в настройках: слова, ключ пакета, пакет. */
    private val aliases = listOf(
        Triple("аудио( ?(блэр|плеер))?|(аб|об|оба|а б|а бэд|абэ|эйби|эй би) ?плеер|abplayer", "APK_AUDIO", "com.brandmauer.abplayer"),
        Triple("видео", "APK_VIDEO", "com.seena.app"),
        Triple("айпи ?тиви|ай пи тиви|ай пи ти ви|ip ?tv|иптв", "APK_IPTV", "com.pult.tv"),
        Triple("рутуб|ру тьюб|rutube", "APK_RUTUBE", "ru.rutube.app"),
        Triple("ютуб|ютюб|youtube|смарт ?туб|смарт ?тюб|смарт ?тьюб|smart ?tube", "APK_YOUTUBE", "org.smarttube.stable")
    )
    private val numbers = listOf(
        "один|одну|раз", "два|две|дважды", "три|трижды", "четыре", "пять", "шесть", "семь",
        "восемь", "девять", "десять", "одиннадцать", "двенадцать", "тринадцать",
        "четырнадцать", "пятнадцать", "шестнадцать", "семнадцать", "восемнадцать",
        "девятнадцать", "двадцать"
    ).flatMapIndexed { i, words -> words.split('|').map { it to i + 1 } }.toMap() +
        mapOf("тридцать" to 30, "сорок" to 40, "пятьдесят" to 50, "шестьдесят" to 60)

    private fun clean(text: String) = text.lowercase().replace('ё', 'е')
        .replace(Regex("[^\\p{L}\\p{N}+ ]"), " ").replace(Regex("\\s+"), " ").trim()

    /** Синонимы устройств из aka= в DEVICES: синоним → каноническое имя. */
    private fun aliases(): Map<String, String> {
        val map = LinkedHashMap<String, String>()
        for (line in config["DEVICES"].lines()) {
            val name = line.substringBefore('=', "").trim()
            if (name.isEmpty() || name.startsWith("#")) continue
            map[clean(name)] = name
            val aka = line.substringAfter('=', "").split(Regex("\\s+"))
                .firstOrNull { it.startsWith("aka=") }
                ?.removePrefix("aka=")
                .orEmpty()
            aka.split(',').map { clean(it) }.filter { it.isNotEmpty() }.forEach { map[it] = name }
        }
        return map
    }

    fun parse(phrase: String, devices: List<String>): Plan? {

        var text = clean(phrase)
        val wake = config["WAKE_WORDS"].split(',')
            .map { clean(it) }.filter { it.isNotEmpty() }
        wake.firstOrNull { text == it || text.startsWith("$it ") }
            ?.let { text = text.removePrefix(it).trim() }

        var device: String? = null
        val aliasMap = aliases()
        for ((syn, name) in aliasMap) {
            val stem = if (syn.length > 3) syn.dropLast(1) else syn
            val regex = Regex("(^| )на ${Regex.escape(stem)}\\p{L}{0,3}(?= |$)")
            if (regex.containsMatchIn(text)) {
                device = name
                text = text.replace(regex, "").trim()
            }
        }
        if (text.isEmpty()) return null

        power(text, device, devices)?.let { return it }
        search(text)?.let { return Plan(listOf(it), device) }
        page(text)?.let { return Plan(listOf(it), device) }
        channel(text)?.let { return Plan(emptyList(), device, it) }
        val commands = text.split(Regex(" (и|потом|затем) ")).map { single(it) ?: return null }
        return Plan(commands, device)
    }

    /** «вкл тв / тиви / плазму»: устройство по названию, раньше поиска приложений. */
    private fun power(text: String, chosen: String?, devices: List<String>): Plan? {
        val words = text.replace("ти ви", "тиви").split(' ').toMutableList()
        val on = words.removeAll(listOf("вкл", "включи", "включить"))
        val off = words.removeAll(listOf("выкл", "выключи", "выключить", "отключи", "отключить", "выруби"))
        if (on == off || words.size > 1) return null
        val word = words.firstOrNull()
        val aliasMap = aliases()
        val target = when {
            word == null -> chosen
            else -> aliasMap[word]
                ?: aliasMap.entries.firstOrNull { (syn, _) ->
                    word.startsWith(if (syn.length > 3) syn.dropLast(1) else syn)
                }?.value
                ?: devices.firstOrNull { name ->
                    val n = clean(name)
                    word.startsWith(if (n.length > 3) n.dropLast(1) else n)
                }
                ?: return null
        }
        val code = if (on) 224 else number("POWER_OFF_KEY", 223)
        return Plan(listOf("input keyevent $code"), target)
    }

    private fun channel(text: String): List<String>? {
        val words = text.split(' ')
        val mentioned = words.any { it.startsWith("канал") }
        if (mentioned && words.any { it.startsWith("обнови") }) return listOf("scan")
        if (words.any { it.startsWith("следующ") || it.startsWith("предыдущ") }) return null
        val skip = setOf("включи", "открой", "запусти", "переключи", "на", "номер")
        val rest = words.filter { it !in skip && !it.startsWith("канал") }.joinToString(" ")
        if (rest.isEmpty()) return null
        val names = config["CHANNELS"].lines()
            .firstOrNull { clean(it.substringBefore('=')) == rest }
            ?.substringAfter('=')?.split(',')
        if (names != null) return names
        if (!mentioned) return null
        val ordinal = listOf(
            "перв", "втор", "трет", "четверт", "пят", "шест", "седьм", "восьм", "девят", "десят"
        ).indexOfFirst { rest.matches(Regex("$it(ый|ой|ий|ую|ью|ьей)")) }
        val number = rest.toIntOrNull() ?: numbers[rest]
            ?: if (ordinal >= 0) ordinal + 1 else null
        return listOf(number?.toString() ?: rest)
    }

    private fun search(text: String): String? {
        val match = Regex("^(найди|найти|поиск|поищи) (.+)$").find(text) ?: return null
        var query = match.groupValues[2]
        // по умолчанию — SmartTube (поиск в приложении, не в браузере)
        var pkg = config["APK_YOUTUBE"].ifEmpty { "org.smarttube.stable" }
        val sites = listOf(
            "сине|сина|seena" to "APK_VIDEO",
            "рутубе|рутуб|rutube" to "APK_RUTUBE",
            "ютубе|ютуб|ютюбе|youtube|смарт ?тубе?|smart ?tube" to "APK_YOUTUBE"
        )
        var explicit = false
        for ((words, pkgKey) in sites) {
            val regex = Regex("(^| )(на|в) ($words)(?= |$)")
            if (regex.containsMatchIn(query)) {
                query = query.replace(regex, "").trim()
                pkg = config[pkgKey].ifEmpty {
                    when (pkgKey) {
                        "APK_VIDEO" -> "com.seena.app"
                        "APK_RUTUBE" -> "ru.rutube.app"
                        else -> "org.smarttube.stable"
                    }
                }
                explicit = true
            }
        }
        // фильмы и сериалы — Seena, если приложение не названо явно
        val film = Regex("(^| )(фильм|фильма|фильмы|сериал|сериала|сериалы|мультфильм|мультик|кино)(?= |$)")
        val isFilm = !explicit && film.containsMatchIn(query)
        if (isFilm) {
            query = query.replace(film, "").trim()
            pkg = config["APK_VIDEO"].ifEmpty { "com.seena.app" }
        }
        return videoSearch(query.removePrefix("мне ").trim(), pkg)
    }

    /** Поиск внутри видеоприложения: поисковые интенты Android, без адресов сайтов. */
    private fun videoSearch(query: String, pkg: String): String? {
        val q = query.replace("'", "").trim()
        if (q.isEmpty() || !isPackage(pkg)) return null
        // сначала ссылка на поиск: SmartTube не принимает поисковые интенты без адреса
        val (key, default) = when (pkg) {
            config["APK_VIDEO"] -> "SEENA_SEARCH_URL" to "https://seena.tv/search?query={q}"
            config["APK_RUTUBE"] -> "RUTUBE_SEARCH_URL" to "https://rutube.ru/search/?query={q}"
            else -> "YOUTUBE_SEARCH_URL" to "https://www.youtube.com/results?search_query={q}"
        }
        val url = config[key].ifEmpty { default }
            .replace("{q}", java.net.URLEncoder.encode(q, "UTF-8")).replace("'", "")
        var command = "q='$q'; ok=; r=\$(am start -a android.intent.action.VIEW -d '$url' -p $pkg 2>&1); " +
            "case \"\$r\" in *Error*|*Exception*) ;; *) ok=1;; esac; " +
            "[ -z \"\$ok\" ] && for a in android.intent.action.SEARCH " +
            "android.media.action.MEDIA_PLAY_FROM_SEARCH com.google.android.gms.actions.SEARCH_ACTION; do " +
            "r=\$(am start -a \$a --es query \"\$q\" -p $pkg 2>&1); " +
            "case \"\$r\" in *Error*|*Exception*) ;; *) ok=1; break;; esac; done; " +
            "if [ -z \"\$ok\" ]; then monkey -p $pkg -c android.intent.category.LAUNCHER 1 >/dev/null 2>&1; " +
            "echo $NO_SEARCH; dumpsys package $pkg | grep -E 'Action:|Scheme:|Authority:|Path' | head -n 25"
        val delay = number("AUTOPLAY_DELAY", 4).coerceIn(0, 30)
        if (pkg == config["APK_VIDEO"]) {
            // в Seena фильм выбирает пользователь: только убрать клавиатуру и перейти к результатам, без OK
            command += "; else sleep $delay; if dumpsys input_method | grep -q mInputShown=true; " +
                "then input keyevent 4; sleep 1; input keyevent 20; fi"
        } else if (config["AUTOPLAY"] == "1") {
            command += "; else sleep $delay; input keyevent 23"
        }
        // открытый фильм не даёт Seena перейти к поиску: сначала закрываем приложение
        val restart = if (pkg == config["APK_VIDEO"]) "am force-stop $pkg; sleep 1; " else ""
        return "$restart$command; fi"
    }

    /** «Открой фильмы / сериалы»: открывает видеоприложение. */
    private fun page(text: String): String? {
        if (!Regex("^(открой|запусти|включи|покажи) (фильмы|сериалы)$").matches(text)) return null
        val pkg = config["APK_VIDEO"].ifEmpty { "com.seena.app" }
        if (!isPackage(pkg)) return null
        return "monkey -p $pkg -c android.intent.category.LAUNCHER 1"
    }

    private fun single(text: String): String? {
        val words = text.split(' ')
        fun has(vararg stems: String) = words.any { w -> stems.any { w.startsWith(it) } }
        val count = words.firstNotNullOfOrNull { it.toIntOrNull() ?: numbers[it] }
        fun keys(code: Int, times: Int = count ?: 1) =
            List(times.coerceIn(1, 60)) { "input keyevent $code" }.joinToString("; ")

        val mute = "(^| )((отключи|отключить|выключи|выключить|выруби|убери|убрать|включи|включить|верни) (весь )?звук" +
            "|без звука|тишина|тихий режим|заглуши|замолчи|мьют|mute)(?= |$)"
        if (Regex(mute).containsMatchIn(text)) return keys(164, 1)
        if (has("открой", "запусти", "включи")) app(text)?.let { return it }
        if (text in config["STOP_WORDS"].split(',').map { clean(it) }) return STOP
        val volume = count ?: number("VOL_STEP", 3)
        if (has("громкост")) {
            if (has("вниз", "ниже", "меньше", "убав", "уменьш")) return keys(25, volume)
            if (has("вверх", "выше", "больше", "прибав", "увелич")) return keys(24, volume)
            if (count != null) return "$VOLUME${count.coerceIn(0, 100)}; " +
                "m=\$(media volume --stream 3 --get | grep -oE '[0-9]+]' | tr -d ']'); " +
                "[ -n \"\$m\" ] && [ \$n -gt \"\$m\" ] && n=\$m; media volume --stream 3 --set \$n"
        }
        return when {
            has("перемот", "мотай", "отмотай") -> {
                val seconds = (count ?: 1) * if (has("минут")) 60 else if (has("секунд")) 1 else 10
                val step = number("SEEK_STEP", 10).coerceAtLeast(1)
                val code = if (has("назад", "отмот")) number("SEEK_BACK", 89) else number("SEEK_FWD", 90)
                keys(code, seconds / step)
            }
            has("громче", "прибав") -> keys(24, volume)
            has("тише", "убав") -> keys(25, volume)
            has("пауз", "стоп", "продолж", "плей") -> keys(85, 1)
            has("следующ") -> keys(87)
            has("предыдущ") -> keys(88)
            has("выключи", "выключить", "отключи", "отключить") && (words.size == 1 || tv(words)) -> keys(number("POWER_OFF_KEY", 223), 1)
            has("включи", "включить") && (words.size == 1 || tv(words)) -> keys(224, 1)
            has("влево", "налево", "левее") -> keys(21)
            has("вправо", "направо", "правее") -> keys(22)
            has("вверх", "наверх", "выше") -> keys(19)
            has("вниз", "ниже") -> keys(20)
            has("назад") -> keys(4)
            has("домой") -> keys(3)
            has("меню") -> keys(82)
            words.any { it in setOf("ок", "окей", "ok", "выбери", "нажми", "энтер") } -> keys(23)
            else -> app(text)
        }
    }

    private fun tv(words: List<String>) = words.any {
        it == "тв" || it.startsWith("телевиз") || it.startsWith("телик") || it.startsWith("плазм")
    }

    private fun app(text: String): String? {
        val pkg = config["APPS"].lines().firstOrNull {
            val word = it.substringBefore('=', "").trim()
            word.isNotEmpty() && " $text".contains(" ${clean(word)}")
        }?.substringAfter('=')?.trim()
            ?: aliases.firstOrNull { Regex("(^| )(${it.first})(?= |$)").containsMatchIn(text) }
                ?.let { config[it.second].ifEmpty { it.third } }
            ?: return null
        if (!isPackage(pkg)) return null
        return "monkey -p $pkg -c android.intent.category.LEANBACK_LAUNCHER 1 || " +
            "monkey -p $pkg -c android.intent.category.LAUNCHER 1"
    }

    private fun isPackage(name: String) = name.matches(Regex("[A-Za-z0-9_.]+"))
}
