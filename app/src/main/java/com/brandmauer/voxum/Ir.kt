package com.brandmauer.voxum

import android.content.Context
import android.hardware.ConsumerIrManager

/** ИК-коды: строки «набор.команда=частота,импульсы…» в IRCODES. */
object Ir {
    const val POWER = "power"
    const val SENT = "ИК-сигнал отправлен"

    fun codes(config: Config, set: String): Map<String, String> = config["IRCODES"].lines()
        .filter { '=' in it && it.substringBefore('.').trim() == set }
        .associate { it.substringBefore('=').substringAfter('.').trim() to it.substringAfter('=').trim() }

    /** Частота и длительности; разделители — запятые, пробелы или переносы. */
    fun parse(code: String): IntArray? {
        val parts = code.split(Regex("[,;\\s]+")).filter { it.isNotEmpty() }
        val data = parts.mapNotNull { it.toIntOrNull() }
        return if (data.size < 2 || data.size != parts.size || data.any { it <= 0 }) null else data.toIntArray()
    }

    fun send(context: Context, code: String): String {
        val sender = context.getSystemService(Context.CONSUMER_IR_SERVICE) as? ConsumerIrManager
        if (sender == null || !sender.hasIrEmitter()) return "В телефоне нет ИК-передатчика"
        val data = parse(code) ?: return "Неверный ИК-код"
        return try {
            sender.transmit(data[0], data.copyOfRange(1, data.size))
            SENT
        } catch (e: Exception) {
            "Ошибка: ${e.message}"
        }
    }
}
