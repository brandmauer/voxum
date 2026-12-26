package com.brandmauer.voxum

import android.content.Context
import java.io.File

class Entry(
    val key: String,
    var value: String,
    val quoted: Boolean,
    val section: String,
    val hint: String
)

/** tv.conf: комментарии и порядок строк сохраняются при записи. */
class Config private constructor(private val parts: MutableList<Any>) {
    val entries: List<Entry> get() = parts.filterIsInstance<Entry>()

    /** Настройка по ключу; отсутствующая добавляется в конец своего раздела. */
    fun entry(key: String, section: String, default: String = ""): Entry {
        entries.lastOrNull { it.key == key }?.let { return it }
        val added = Entry(key, default, true, section, "")
        val last = parts.indexOfLast { it is Entry && it.section == section }
        parts.add(if (last < 0) parts.size else last + 1, added)
        return added
    }

    operator fun get(key: String): String = entries.lastOrNull { it.key == key }?.value.orEmpty()
        .ifEmpty { apps[key].orEmpty() }

    fun render(): String = parts.joinToString("\n") { p ->
        if (p is Entry) {
            val v = p.value
            // списки: KEY: и строки ниже (без кавычек и без отступа)
            when {
                '\n' in v -> "${p.key}:\n${v.trim('\n')}"
                v.isEmpty() -> "${p.key}=\"\""
                else -> "${p.key}=$v"
            }
        } else p as String
    } + "\n"

    /** Компактный вид для экспорта: только разделы и значения. */
    fun export(): String = entries.associateBy { it.key }.values.groupBy { it.section }.entries
        .mapIndexed { i, (section, list) ->
            "# ${i + 1}. $section\n" + list.joinToString("\n") { e ->
                val value = e.value.trim()
                when {
                    '\n' in value -> "${e.key}:\n$value"
                    value.isEmpty() -> "${e.key}=\"\""
                    else -> "${e.key}=$value"
                }
            }
        }.joinToString("\n\n", postfix = "\n")

    fun save(context: Context) {
        val tmp = File(context.filesDir, "tv.conf.tmp")
        tmp.writeText(render().replace("TV Voice.", "Voxum."))
        check(tmp.renameTo(file(context))) { "Не удалось сохранить настройки" }
    }

    companion object {
        private val grouped = setOf("APPS", "CHANNELS")

        private fun expand(value: String) = value.split("\n").flatMap { line ->
            if ('=' !in line) listOf(line)
            else line.substringBefore('=').split(',').map { "${it.trim()}=${line.substringAfter('=')}" }
        }.joinToString("\n")

        /** Старые заголовок и текст уведомления объединяются в AV_NOTE. */
        private fun merge(parts: MutableList<Any>) {
            val old = parts.filterIsInstance<Entry>().filter { it.key in setOf("AV_TITLE", "AV_TEXT", "AV_OFF_TEXT") }
            if (old.isEmpty()) return
            if (parts.none { it is Entry && it.key == "AV_NOTE" }) {
                val title = old.lastOrNull { it.key == "AV_TITLE" }?.value?.ifEmpty { null } ?: "Voxum"
                val text = old.lastOrNull { it.key == "AV_TEXT" }?.value.orEmpty()
                val at = parts.indexOfFirst { p -> old.any { it === p } }
                parts.add(at, Entry("AV_NOTE", "$title. $text", true, old[0].section, ""))
            }
            parts.removeAll { p -> old.any { it === p } }
        }

        /** Фразы таймера и бипы событий; прежний ACC_SIGNAL заменён на BEEP_ACC. */
        private fun upgrade(parts: MutableList<Any>) {
            val old = parts.filterIsInstance<Entry>().lastOrNull { it.key == "ACC_SIGNAL" }
            val acc = if (old == null || old.value.trim() == "1") "бип" else ""
            parts.removeAll { it is Entry && it.key == "ACC_SIGNAL" }
            val section = "СИГНАЛЫ И ОЗВУЧКА"
            listOf(
                "BEEP_ACC" to acc, "BEEP_DONE" to "бип", "BEEP_ERR" to "бип",
                "FB_TIMER_SET" to "Таймер запущен", "FB_TIMER" to "Таймер сработал"
            ).forEach { (key, value) ->
                if (parts.none { it is Entry && it.key == key }) {
                    val last = parts.indexOfLast { it is Entry && it.section == section }
                    parts.add(if (last < 0) parts.size else last + 1, Entry(key, value, false, section, ""))
                }
            }
        }

        /** Пакеты приложений по умолчанию. */
        private val apps = mapOf(
            "APK_YOUTUBE" to "org.smarttube.stable",
            "APK_VIDEO" to "com.seena.app",
            "APK_RUTUBE" to "ru.rutube.app",
            "APK_AUDIO" to "com.brandmauer.abplayer",
            "APK_IPTV" to "com.pult.tv",
            "APK_FILES" to "com.brandmauer.filarix",
            "WEATHER_CITY" to "Москва",
            "SPEECH_FIX" to "\nв права,в право,направа,в прав=вправо\nв лево,в лева,лева=влево\nв верх,в вверх=вверх\nв низ=вниз\nплэйлист,плэй лист,плей лист,плей листы,пле лист,плейлисты,плейлис,лейлист,playlist,play list=плейлист\n",
            "PLAYLISTS" to "\nворлд,уорлд=World\nрашн,рашен,русское=Russian\nрашн рок,рашен рок,русский рок=Russian Rock\nрашн поп,рашен поп,русский поп,русская попса=Russian Pop\nрадио,radio=Radio\n"
        )

        /** Старые WAKE_VARIANTS, WAKE_START и строки «слово=варианты» сводятся в списки через запятую. */
        private fun wake(parts: MutableList<Any>) {
            fun find(key: String) = parts.filterIsInstance<Entry>().lastOrNull { it.key == key }
            fun list(entry: Entry?) = entry?.value.orEmpty().lines().flatMap { line ->
                if ('=' in line) listOf(line.substringBefore('=')) + line.substringAfter('=').split(',')
                else line.split(',')
            }.map { it.trim() }.filter { it.isNotEmpty() }
            val main = find("WAKE_WORDS") ?: return
            find("WAKE_VARIANTS")?.let { main.value = (list(main) + list(it)).distinct().joinToString(",") }
            val start = find("WAKE_VARIANTS_START")
            val old = find("WAKE_START")
            val first = list(main).firstOrNull()
            val words = (list(start) + list(old)).distinct().filter { it != first }.joinToString(",")
            if (start != null) start.value = words
            else if (old != null) parts.add(parts.indexOf(main) + 1,
                Entry("WAKE_VARIANTS_START", words, true, main.section, ""))
            parts.removeAll { it is Entry && (it.key == "WAKE_VARIANTS" || it.key == "WAKE_START") }
        }

        /** Раздел «ПАКЕТЫ» упразднён: ключи APK_* переносятся в «ПРИЛОЖЕНИЯ». */
        private fun regroup(parts: MutableList<Any>) {
            val moved = parts.filterIsInstance<Entry>().filter {
                it.section.contains("ПАКЕТ", true) || (it.key.startsWith("APK_") && it.section != "ПРИЛОЖЕНИЯ")
            }
            parts.removeAll { it is String && it.startsWith("#") && it.contains("ПАКЕТ", true) }
            moved.forEach { e ->
                parts.removeAll { it === e }
                val last = parts.indexOfLast { it is Entry && it.section == "ПРИЛОЖЕНИЯ" }
                parts.add(if (last < 0) parts.size else last + 1,
                    Entry(e.key, e.value, e.quoted, "ПРИЛОЖЕНИЯ", ""))
            }
        }

        /** Варианты названий приложений переезжают из SPEECH_FIX в синонимы APPS. */
        private fun appWords(parts: MutableList<Any>) {
            fun find(key: String) = parts.filterIsInstance<Entry>().lastOrNull { it.key == key }
            val list = find("APPS") ?: return
            val fix = find("SPEECH_FIX")
            val targets = mapOf("абплеер" to "APK_AUDIO", "рутуб" to "APK_RUTUBE",
                "на рутуб" to "APK_RUTUBE", "смарттуб" to "APK_YOUTUBE")
            val moved = if (fix != null) fix.value.lines().filter { it.substringAfter('=', "").trim() in targets }
            else listOf("плеер,плейер,плеере,плейере,аб плеер,аб плейер,об плеер,об плейер,об плеере,о б плеер,о б плейер,а б плеер,ап плеер,оба плеер,эйби плеер,абплейер,абплейере,абплеер=абплеер", "ру туб,ру тюб,ру тьюб,рутюб,ру тубе,рутубе,ру ту,ру тут,ру тупо,рут уб,русский туб,русский ютуб,русское видео,нору туб,норы туб,на ру туб,на ру тюб,нарутуб=рутуб", "смарт туб,смарт тюб,смарт тьюб=смарттуб")
            if (moved.isEmpty()) return
            val known = list.value.lines().map { it.substringBefore('=').trim() }.toMutableSet()
            val added = moved.flatMap { line ->
                val key = targets.getValue(line.substringAfter('=').trim())
                val pkg = find(key)?.value?.ifEmpty { null } ?: apps.getValue(key)
                line.substringBefore('=').split(',').map { it.trim() }
                    .filter { it.isNotEmpty() && known.add(it) }.map { "$it=$pkg" }
            }
            if (added.isNotEmpty()) list.value = "\n" + (list.value.lines().filter { it.isNotBlank() } + added).joinToString("\n") + "\n"
            if (fix != null) fix.value = "\n" + fix.value.lines()
                .filter { it.isNotBlank() && it !in moved }.joinToString("\n") + "\n"
        }

        /** Файловый менеджер: ключ APK_FILES и названия для голоса. */
        private fun files(parts: MutableList<Any>) {
            if (parts.any { it is Entry && it.key == "APK_FILES" }) return
            val pkg = apps.getValue("APK_FILES")
            val list = parts.filterIsInstance<Entry>().lastOrNull { it.key == "APPS" } ?: return
            parts.add(parts.indexOf(list) + 1, Entry("APK_FILES", pkg, false, list.section, ""))
            if (pkg !in list.value) list.value = "\n" + (list.value.lines().filter { it.isNotBlank() } +
                listOf("файлы", "файловый менеджер", "филарикс").map { "$it=$pkg" }).joinToString("\n") + "\n"
        }

        private val renamed = mapOf(
            "SMARTTUBE_PKG" to "APK_YOUTUBE", "SEENA_PKG" to "APK_VIDEO", "RUTUBE_PKG" to "APK_RUTUBE",
            "ABPLAYER_PKG" to "APK_AUDIO", "PULT_PKG" to "APK_IPTV", "IPTV_PKG" to "APK_IPTV"
        )

        /** Старые ключи *_PKG переименовываются в APK_*; дубли удаляются. */
        private fun rename(parts: MutableList<Any>) {
            var i = 0
            while (i < parts.size) {
                val e = parts[i] as? Entry
                val key = e?.let { renamed[it.key] }
                if (e == null || key == null) i++
                else if (parts.any { it is Entry && it.key == key }) parts.removeAt(i)
                else parts[i++] = Entry(key, e.value, e.quoted, e.section, "")
            }
        }

        private val KEY = Regex("^([A-ZА-ЯЁ][A-ZА-ЯЁ0-9_.]*)=(.*)$")
        /** Список: KEY: затем строки до следующего ключа или раздела. Без отступа. */
        private val BLOCK = Regex("^([A-ZА-ЯЁ][A-ZА-ЯЁ0-9_.]*):\\s*(#.*)?$")
        private val SECTION = Regex("^#\\s+\\d+\\.\\s+(.+)$")

        private fun file(context: Context) = File(context.filesDir, "tv.conf")

        fun defaults(context: Context): Config =
            parse(context.assets.open("tv.conf").bufferedReader().use { it.readText() })

        fun load(context: Context): Config {
            val config = if (file(context).exists()) parse(file(context).readText()) else defaults(context)
            if (Sounds.migrate(context, config)) runCatching { config.save(context) }
            return config
        }

        fun parse(text: String): Config {
            val lines = text.removePrefix("\uFEFF").replace("\r", "").trimEnd('\n').split("\n")
            val parts = mutableListOf<Any>()
            val hint = mutableListOf<String>()
            var section = "Прочее"
            var i = 0
            while (i < lines.size) {
                val line = lines[i]
                val block = BLOCK.find(line)
                val match = KEY.find(line)
                if (block != null || match != null) {
                    val key = (block ?: match!!).groupValues[1]
                    var value = if (block != null) "" else match!!.groupValues[2]
                    var quoted = value.startsWith("\"")
                    if (quoted) {
                        value = value.substring(1)
                        while ('"' !in value) {
                            require(++i < lines.size) { "Не закрыта кавычка: $key" }
                            value += "\n" + lines[i]
                        }
                        value = value.substringBeforeLast('"')
                    } else if (block != null || value.isEmpty()) {
                        // KEY: или KEY= — строки до следующего ключа или раздела, без отступа
                        val body = mutableListOf<String>()
                        while (i + 1 < lines.size) {
                            val next = lines[i + 1]
                            if (KEY.containsMatchIn(next) || BLOCK.containsMatchIn(next) ||
                                SECTION.containsMatchIn(next)) break
                            if (next.startsWith("# ===")) break
                            i++
                            body.add(lines[i])
                        }
                        value = body.joinToString("\n").trim('\n')
                        quoted = false
                    }
                    if (key in grouped) value = expand(value)
                    parts.add(Entry(key, value, quoted, section, hint.joinToString("\n")))
                } else {
                    parts.add(line)
                    val title = SECTION.find(line)
                    when {
                        title != null -> {
                            section = title.groupValues[1].trim()
                            // старые файлы: «служебное» показываем в разделе каналов
                            if (section.startsWith("СЛУЖЕБНОЕ")) section = "КАНАЛЫ PULT"
                            hint.clear()
                        }
                        line.isBlank() || line.startsWith("# ===") -> hint.clear()
                        line.startsWith("#") -> hint.add(line.removePrefix("#").trim())
                    }
                }
                i++
            }
            require(parts.any { it is Entry }) { "В файле нет настроек" }
            rename(parts)
            regroup(parts)
            appWords(parts)
            files(parts)
            wake(parts)
            merge(parts)
            upgrade(parts)
            return Config(parts)
        }
    }
}
