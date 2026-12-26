package com.brandmauer.voxum

import android.content.Context
import java.io.Closeable

class Device(val name: String, val address: String, val options: Map<String, String>)

/** Выполнение команд. Всё, кроме reload, вызывать из одного фонового потока. */
class Controller(context: Context) : Closeable {
    private val app = context.applicationContext
    private var client: AdbClient? = null
    private var address = ""
    private val speaker = Speaker(app)

    /** Чем выполнена последняя команда: ADB, Tuya, ИК. */
    @Volatile var via = ""
        private set

    @Volatile
    var config: Config = load()
        private set

    private fun load() = try { Config.load(app) } catch (e: Exception) { Config.defaults(app) }

    fun reload() {
        config = load()
    }

    fun devices(): List<Device> = configured().let { all ->
        if (all.any { it.name == "ресивер" }) all else all + Device("ресивер", "tuya", emptyMap())
    }

    private fun configured(): List<Device> = config["DEVICES"].lines().mapNotNull { line ->
        val name = line.substringBefore('=', "").trim()
        val words = line.substringAfter('=').trim().split(Regex("\\s+"))
        if (name.isEmpty() || name.startsWith("#") || words[0].isEmpty()) return@mapNotNull null
        val options = words.drop(1).filter { '=' in it }
            .associate { it.substringBefore('=') to it.substringAfter('=') }
        Device(name, words[0], options)
    }

    fun device(name: String?): Device? = devices().let { all ->
        all.firstOrNull { it.name == name }
            ?: all.firstOrNull()
    }

    fun number(device: Device?, key: String, fallback: Int) =
        (device?.options?.get(key) ?: config[key]).toIntOrNull() ?: fallback

    private fun adb(device: Device): AdbClient {
        if (client == null || address != device.address) {
            client?.close()
            client = AdbClient(app, device.address)
            address = device.address
        }
        return client!!
    }

    fun key(device: Device, code: Int, times: Int = 1): String {
        via = ""
        val command = List(times.coerceIn(1, 60)) { "input keyevent $code" }.joinToString("; ")
        return send(device, command)
    }

    fun channel(device: Device, request: List<String>): String {
        if (device.address == "tuya") return "Для этого устройства каналов нет"
        via = "ADB"
        return Channels(app, config, adb(device), device.name).run(request)
    }

    /** Выключен ли звук на ТВ; null, если узнать нельзя. Только из фонового потока. */
    fun muted(device: Device): Boolean? {
        if (device.address == "tuya") return null
        val routed = config["ROUTES"].lines().map { it.substringBefore('=').trim() }
        if ("${device.name}.звук" in routed || "${device.name}.громкость" in routed) return null
        return try {
            val out = adb(device).shell("dumpsys audio | grep -A4 -e '- STREAM_MUSIC:'")
            Regex("Muted:\\s*(true|false)").find(out)?.groupValues?.get(1)?.toBoolean()
        } catch (e: Exception) {
            null
        }
    }

    fun refreshTuya(): String = Tuya(app, config).refresh()

    fun smart(phrase: String, times: Int = 1): String {
        via = "Tuya"
        val tuya = Tuya(app, config)
        return tuya.run(phrase, times)
            ?: tuya.refresh().let { tuya.run(phrase, times) }
            ?: "Не понял: $phrase"
    }

    /** Разбирает и выполняет фразу. Возвращает ответ и имя устройства. */
    fun perform(heard: List<String>, selected: String?): Pair<String, String?> {
        val phrases = heard.map { Speech.fix(it, config) }
        via = ""
        // вопросы ИИ, таймер и диагностика не меняют текущее устройство
        try {
            assistant(heard.firstOrNull().orEmpty())?.let { return it to selected }
        } catch (e: Exception) {
            speaker.done(false, config)
            throw e
        }
        switchDevice(phrases.firstOrNull().orEmpty())?.let { return it }
        val said = mentioned(phrases.firstOrNull().orEmpty())
        // сценарии Tuya важнее любых других команд и не зависят от текущего устройства
        val scene = try {
            Tuya(app, config).scene(unwake(phrases.firstOrNull().orEmpty()))
        } catch (e: Exception) {
            speaker.done(false, config)
            throw e
        }
        if (scene != null) {
            via = "Tuya"
            remember(said)
            speaker.done(true, config)
            return scene to (said ?: selected)
        }
        irCommand(phrases.firstOrNull().orEmpty(), said ?: selected)?.let {
            remember(said)
            return it
        }
        // выбран пульт Tuya, а команда выполнима только по ADB — отправить на последний ADB-ТВ
        val tv = if (said == null && needsAdb(phrases, selected)) adbDevice() else null
        tv?.let { Progress.step("Текущее устройство: ${it.replaceFirstChar { ch -> ch.uppercase() }}") }
        val result = try {
            run(phrases, said ?: tv ?: selected)
        } catch (e: Exception) {
            if (e.message?.contains("не понял") == true) Unheard.add(app, unwake(heard.firstOrNull().orEmpty()))
            if (said == null) switchToActive() else remember(said)
            throw e
        }
        if (result.first.startsWith("Не понял")) Unheard.add(app, unwake(heard.firstOrNull().orEmpty()))
        if (said != null) remember(said)
        else if (result.first.startsWith("Ошибка")) switchToActive()
        else if (!result.first.startsWith("Не ")) remember(said ?: result.second)
        return result
    }

    /** «Переключи на …», «выбери …»; без названия — следующее устройство по списку. */
    private fun switchDevice(phrase: String): Pair<String, String?>? {
        val match = Regex("^(?:переключи(?:сь|ть)?|выбери|смени)(?: устройство)?(?: на)?(?: (\\S+))?$")
            .find(phrase.lowercase().replace('ё', 'е').trim()) ?: return null
        val word = match.groupValues[1]
        val name = if (word.isEmpty() || word == "устройство") {
            if (!phrase.lowercase().contains("устройств")) return null
            val all = devices()
            val saved = app.getSharedPreferences("remote", Context.MODE_PRIVATE).getString("device", null)
            all[(all.indexOfFirst { it.name == saved } + 1) % all.size].name
        } else {
            mentioned(word) ?: return null
        }
        remember(name)
        speaker.done(true, config)
        return "Текущее устройство: ${name.replaceFirstChar { it.uppercase() }}" to name
    }

    /** Своя ИК-команда устройства, названная во фразе. */
    private fun irCommand(phrase: String, selected: String?): Pair<String, String?>? {
        fun plain(v: String) = v.lowercase().replace('ё', 'е')
        val text = " " + plain(phrase) + " "
        val target = device(selected) ?: return null
        val set = target.options["IR"] ?: return null
        val code = Ir.codes(config, set).entries
            .filter { it.key != Ir.POWER && text.contains(" ${plain(it.key)} ") }
            .maxByOrNull { it.key.length }?.value ?: return null
        via = "ИК"
        val result = Ir.send(app, code)
        speaker.done(result == Ir.SENT, config)
        return result to target.name
    }

    /** Синоним или имя → каноническое имя устройства (из aka= и самого имени). */
    private fun deviceAliases(): Map<String, String> {
        val map = LinkedHashMap<String, String>()
        for (d in devices()) {
            map[d.name.lowercase()] = d.name
            d.options["aka"].orEmpty().split(',')
                .map { it.trim().lowercase() }
                .filter { it.isNotEmpty() }
                .forEach { map[it] = d.name }
        }
        return map
    }

    /** Устройство, названное во фразе, в любом падеже или по синониму. */
    private fun mentioned(phrase: String): String? {
        val words = phrase.lowercase().split(Regex("[^\\p{L}\\d]+"))
        val aliases = deviceAliases()
        words.firstNotNullOfOrNull { aliases[it] }?.let { return it }
        val tv = words.any { it == "тв" || it == "tv" || it.startsWith("телик") }
        return devices().map { it.name }.firstOrNull { name ->
            val full = name.lowercase()
            val stem = if (full.length > 3) full.dropLast(1) else full
            val syns = device(name)?.options?.get("aka").orEmpty().lowercase()
                .split(',').map { it.trim() }.filter { it.isNotEmpty() }
            (tv && (full.startsWith("телевиз") || full == "tv" || full == "тв" ||
                syns.any { it in setOf("тиви", "тв", "телек", "тэвэ") })) ||
                words.any { it.startsWith(stem) && it.length <= full.length + 2 } ||
                words.any { w -> syns.any { s ->
                    w.startsWith(if (s.length > 3) s.dropLast(1) else s) && w.length <= s.length + 2
                } }
        }
    }

    private fun remember(name: String?) {
        if (name == null) return
        val edit = app.getSharedPreferences("remote", Context.MODE_PRIVATE).edit().putString("device", name)
        if (device(name)?.address != "tuya") edit.putString("adb_device", name)
        edit.apply()
    }

    /** Последний использованный ADB-ТВ, иначе первый в списке. */
    private fun adbDevice(): String? {
        val saved = app.getSharedPreferences("remote", Context.MODE_PRIVATE).getString("adb_device", null)
        val all = devices().filter { it.address != "tuya" }
        return (all.firstOrNull { it.name == saved } ?: all.firstOrNull())?.name
    }

    private fun unwake(phrase: String): String {
        val text = phrase.lowercase().trim()
        val wake = config["WAKE_WORDS"].split(',').map { it.trim().lowercase() }
            .firstOrNull { it.isNotEmpty() && text.startsWith("$it ") } ?: return text
        return text.removePrefix(wake).trim(' ', ',')
    }

    /** Приложения, поиск, каналы, плеер и перемотка на время — того, что нет на пульте Tuya. */
    private fun needsAdb(phrases: List<String>, selected: String?): Boolean {
        val current = device(selected) ?: return false
        if (current.address != "tuya") return false
        val first = unwake(phrases.firstOrNull() ?: return false)
        if (Media.claims(first, config)) return true
        val names = devices().map { it.name }
        val parser = CommandParser(config) { key, fallback -> number(current, key, fallback) }
        val plan = phrases.firstNotNullOfOrNull { parser.parse(it, names) } ?: return false
        if (plan.device != null) return false
        if (plan.channel != null) return true
        if (Regex("перемот|мотай").containsMatchIn(first) && Regex("\\d|минут|секунд").containsMatchIn(first)) return true
        val buttons = setOf(
            224, number(current, "POWER_OFF_KEY", 223), 19, 20, 21, 22, 23, 4, 3, 82, 24, 25, 164, 85,
            number(current, "SEEK_BACK", 89), number(current, "SEEK_FWD", 90)
        )
        return plan.commands.any { command ->
            command != CommandParser.STOP && !command.startsWith(CommandParser.VOLUME) &&
                command.split("; ").any { it.removePrefix("input keyevent ").toIntOrNull() !in buttons }
        }
    }

    /** После ошибки выбирает первое включённое устройство; вызывать из фонового потока. */
    fun switchToActive() {
        val active = devices().filter { it.address != "tuya" }.firstOrNull { device ->
            try {
                AdbClient(app, device.address).use { it.shell("dumpsys power | grep mWakefulness=") }.contains("Awake")
            } catch (e: Exception) {
                false
            }
        } ?: return
        remember(active.name)
        Progress.step("Текущее устройство: ${active.name.replaceFirstChar { it.uppercase() }}")
    }

    private fun run(phrases: List<String>, selected: String?): Pair<String, String?> = try {
        media(phrases.firstOrNull().orEmpty(), selected)?.let {
                speaker.done(true, config)
                it to selected
            }
            ?: execute(phrases, selected).also {
                speaker.done(!it.first.startsWith("Не понял"), config)
            }
    } catch (e: Exception) {
        speaker.done(false, config)
        throw e
    }

    private fun media(phrase: String, selected: String?): String? {
        var text = phrase.lowercase().trim()
        config["WAKE_WORDS"].split(',').map { it.trim().lowercase() }
            .firstOrNull { it.isNotEmpty() && text.startsWith("$it ") }
            ?.let { text = text.removePrefix(it).trim(' ', ',') }
        val target = device(selected) ?: return null
        if (target.address == "tuya") return null
        return Media(app, config, adb(target)).handle(text)?.also { via = "ADB" }
    }

    private fun reply(text: String): String {
        speaker.say(text, config)
        return text
    }

    /** Короткая проверка: сеть, Tuya и модели ИИ. Выключенные телевизоры не считаются неполадкой. */
    private fun selfTest(): String {
        val network = (app.getSystemService(Context.CONNECTIVITY_SERVICE) as android.net.ConnectivityManager)
            .activeNetworkInfo
        if (network?.isConnected != true) return "Нет сети"
        val failed = mutableListOf<String>()
        if (config["TUYA_ID"].isNotEmpty()) try {
            Tuya(app, config).ping()
        } catch (e: Exception) {
            failed.add("Туя")
        }
        // проверяются только модели с заданным ключом; подробности ошибки — в лог
        Diagnostics.ai(config) { line ->
            if (line.startsWith("✗")) {
                Progress.step(line)
                failed.add(line.removePrefix("✗ ").substringBefore(':'))
            }
        }
        return if (failed.isEmpty()) "Всё работает" else "Не отвечает " + failed.joinToString(" и ")
    }

    private fun assistant(phrase: String): String? {
        var text = phrase.lowercase().trim()
        config["WAKE_WORDS"].split(',').map { it.trim().lowercase() }
            .firstOrNull { it.isNotEmpty() && text.startsWith("$it ") }
            ?.let { text = text.removePrefix(it).trim(' ', ',') }

        when (text.trim(' ', '.', '!', '?')) {
            "привет" -> return reply("Привет")
            "тест" -> return reply(selfTest())
        }
        Daily.answer(app, text)?.let { return reply(it) }
        if (Weather.matches(text)) return reply(Weather.answer(app, text, config))

        Ai.match(config, text)?.let { (bot, question) ->
            if (question.isEmpty()) return@let
            val answer = Ai.ask(config, bot, question)
            speaker.say(answer, config)
            return answer
        }
        if ("таймер" in text) {
            if (Regex("выключ|отмен|стоп|убери").containsMatchIn(text)) {
                TimerReceiver.cancel(app)
                speaker.done(true, config)
                return "Таймер отменён"
            }
            val unit = when {
                "час" in text && "полчаса" !in text -> 3600L
                "секунд" in text -> 1L
                else -> 60L
            }
            val count = if ("полчаса" in text) 30L
            else Regex("\\d+").find(text)?.value?.toLongOrNull()
                ?: if (Regex("минуту|час($| )").containsMatchIn(text)) 1L else null
            if (count == null || count !in 1..10000) return "Назовите время цифрами"
            TimerReceiver.start(app, count * unit)
            // фраза таймера звучит при любом способе подтверждения
            val phrase = config["FB_TIMER_SET"]
            if (phrase.isNotBlank()) speaker.say(phrase, config) else speaker.done(true, config)
            return "Таймер запущен"
        }
        if (text.startsWith("диагностик")) return Diagnostics.report(app, config)
        return null
    }

    private fun execute(phrases: List<String>, selected: String?): Pair<String, String?> {
        val text = phrases.firstOrNull() ?: return "Пустая команда" to selected
        if (Regex("(обнови|список).*(устройств|сценари|пульт)").containsMatchIn(text.lowercase())) {
            return refreshTuya() to selected
        }
        val names = devices().map { it.name }
        val parser = CommandParser(config) { key, fallback -> number(device(selected), key, fallback) }
        val plan = phrases.firstNotNullOfOrNull { parser.parse(it, names) }
        if (plan == null) {
            // найди/открой/любая команда на ADB-устройстве — не уводить в Tuya
            val cur = device(selected)
            if (cur != null && cur.address != "tuya") {
                // сценарий или пульт Tuya, названный во фразе, работает при любом текущем устройстве
                Tuya(app, config).run(unwake(text))?.let {
                    via = "Tuya"
                    return it to selected
                }
                via = "ADB"
                return "Не понял: $text" to selected
            }
            return smart(text) to selected
        }
        val target = device(plan.device ?: selected)
            ?: return "Добавьте устройство в настройках" to selected
        plan.channel?.let { return channel(target, it) to target.name }
        var result = "Готово"
        plan.commands.forEach { result = send(target, it) }
        return result to target.name
    }

    private fun send(device: Device, command: String): String {
        val code = if (command.startsWith("input keyevent "))
            command.removePrefix("input keyevent ").substringBefore(';').toIntOrNull() else null
        val routes = config["ROUTES"].lines().associate {
            it.substringBefore('=').trim() to it.substringAfter('=', "").trim()
        }
        val off = number(device, "POWER_OFF_KEY", 223)
        val exact = "Не понял: точную громкость пульт Tuya не задаёт, скажите «громче» или «тише»"
        if (device.address == "tuya") {
            if (command == CommandParser.STOP) return smart("${device.name} пауза")
            if (command.startsWith(CommandParser.VOLUME)) return exact
            val button = mapOf(
                224 to "включи", off to "выключи", 19 to "вверх", 20 to "вниз", 21 to "влево",
                22 to "вправо", 23 to "ок", 4 to "назад", 3 to "домой", 82 to "меню",
                24 to "громче", 25 to "тише", 164 to "mute", 85 to "пауза",
                number(device, "SEEK_BACK", 89) to "перемотка назад",
                number(device, "SEEK_FWD", 90) to "перемотка вперед"
            )[code] ?: return "Нет такой кнопки"
            return smart("${device.name} $button", command.split(';').size)
        }
        val power = when (code) {
            224 -> routes["${device.name}.включить"]
                ?: if (device.name == "плазма") "включи плазму" else null
            off -> routes["${device.name}.выключить"]
                ?: if (device.name == "плазма") "выключи плазму" else null
            else -> null
        }
        if (!power.isNullOrEmpty()) return smart(power)
        val set = device.options["IR"]
        // по ИК только включение; выключение идёт по ADB
        if (set != null && code == 224) {
            Ir.codes(config, set)[Ir.POWER]?.let {
                via = "ИК"
                return Ir.send(app, it)
            }
        }
        val word = mapOf(24 to "громче", 25 to "тише", 164 to "звук")[code]
        val phrase = word?.let { w ->
            routes["${device.name}.$w"] ?: routes["${device.name}.громкость"]
                ?.let { "$it ${if (w == "звук") "mute" else w}" }
        }
        if (phrase != null) {
            var times = command.split(';').size
            if (times == number(device, "VOL_STEP", 3)) {
                times = routes["${device.name}.шаг"]?.toIntOrNull() ?: times
            }
            return smart(phrase, if (code == 164) 1 else times)
        }
        if (command.startsWith(CommandParser.VOLUME) &&
            ("${device.name}.громкость" in routes || "${device.name}.звук" in routes)) return exact
        via = "ADB"
        // каждое нажатие на ТВ занимает около секунды
        val pause = Regex("sleep (\\d+)").findAll(command).sumOf { it.groupValues[1].toInt() }
        val presses = command.split("input keyevent").size - 1
        // повторы одной клавиши одной командой: «input keyevent 90 90 90» в разы быстрее
        val merged = Regex("input keyevent (\\d+)(; input keyevent \\1(?!\\d))+").replace(command) { m ->
            "input keyevent" + " ${m.groupValues[1]}".repeat(m.value.split("input keyevent").size - 1)
        }
        val output = adb(device).shell(merged, 15000 + presses * 1500 + pause * 1000)
        if (CommandParser.NO_SEARCH in output) {
            val filters = output.substringAfter(CommandParser.NO_SEARCH).trim()
            return "Не понял: видеоприложение не принимает поиск. Его фильтры:\n$filters"
        }
        return "Готово"
    }

    override fun close() {
        client?.close()
        speaker.close()
    }
}
