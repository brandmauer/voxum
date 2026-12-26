package com.brandmauer.voxum

import android.content.Context
import java.io.IOException

/** Каналы Pult: список читается с экрана ТВ и хранится в CHANNEL_LIST. */
class Channels(
    private val context: Context,
    private val config: Config,
    private val adb: AdbClient,
    private val device: String
) {
    private val agent = TvAgent(context, adb)

    fun list(): List<Pair<Int, String>> {
        val prefs = context.getSharedPreferences("channels", 0).getString(device, null)
        val fromConfig = config["CHANNEL_LIST.${device.uppercase()}"]
            .ifEmpty { config["CHANNEL_LIST.${device.lowercase()}"] }
            .ifEmpty {
                config.entries.lastOrNull {
                    it.key.startsWith("CHANNEL_LIST.") &&
                        it.key.removePrefix("CHANNEL_LIST.").equals(device, ignoreCase = true)
                }?.value.orEmpty()
            }
            .ifEmpty { config["CHANNEL_LIST"] }
        return (prefs ?: fromConfig).lines().mapNotNull { line ->
            val number = line.substringBefore('=').trim().toIntOrNull() ?: return@mapNotNull null
            number to line.substringAfter('=', "").trim()
        }
    }

    /** request: "scan", номер или варианты названия. */
    fun run(request: List<String>): String {
        if (request == listOf("scan")) return "Каналов сохранено: ${scan()}"
        request.singleOrNull()?.toIntOrNull()?.let { return pult("chn", "$it") }
        var number = find(request)
        if (number == null) {
            scan()
            number = find(request) ?: throw IOException("канал ${request.first()} не найден")
        }
        return pult("chn", "$number")
    }

    private fun find(names: List<String>): Int? {
        val channels = list().map { it.first to it.second.lowercase().replace('ё', 'е') }
        for (raw in names) {
            val name = raw.trim().lowercase().replace('ё', 'е')
            if (name.isEmpty()) continue
            channels.firstOrNull { it.second == name }?.let { return it.first }
            val stem = if (name.length > 4) name.trimEnd('а', 'я', 'у', 'ю', 'ы', 'и', 'ь') else name
            channels.firstOrNull { " ${it.second}".contains(" $stem") }?.let { return it.first }
        }
        return null
    }

    private fun scan(): Int {
        val found = pult("scan").substringBefore(" [").split(';')
            .filter { it.matches(Regex("\\d+=.+")) }
        if (found.isEmpty()) throw IOException("список каналов пуст")
        context.getSharedPreferences("channels", 0).edit()
            .putString(device, found.joinToString("\n")).apply()
        return found.size
    }

    private fun pult(command: String, argument: String = ""): String = try {
        agent.call(command, argument)
    } catch (e: IOException) {
        if (e.message?.contains("Pult не на экране") != true) throw e
        val pkg = config["APK_IPTV"].filter { it.isLetterOrDigit() || it in "._" }
        adb.shell("monkey -p $pkg -c android.intent.category.LAUNCHER 1")
        Thread.sleep(1500)
        agent.call(command, argument)
    }
}
