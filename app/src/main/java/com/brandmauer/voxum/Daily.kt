package com.brandmauer.voxum

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import java.util.Locale
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.sqrt

/** Калькулятор и заряд телефона: отвечают без интернета. */
object Daily {
    fun answer(context: Context, phrase: String): String? {
        val text = phrase.lowercase().replace('ё', 'е').trim(' ', '.', '!', '?')
        return battery(context, text) ?: calculate(text)
    }

    private fun battery(context: Context, text: String): String? {
        if (text.split(' ').size > 6 || Regex("^(включи|открой|запусти|найди|выключи) ").containsMatchIn(text)) return null
        if (!Regex("(^| )(заряд|заряда|зарядка|батарея|батареи|батарейка|аккумулятор|аккумулятора)( |$)")
                .containsMatchIn(text)) return null
        val state = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) ?: return null
        val level = state.getIntExtra(BatteryManager.EXTRA_LEVEL, 0) * 100 /
            state.getIntExtra(BatteryManager.EXTRA_SCALE, 100).coerceAtLeast(1)
        val power = if (state.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0) ", телефон на зарядке" else ""
        return "Заряд $level%$power"
    }

    private val replacements = listOf(
        "(квадратный корень|корень квадратный|корень) из" to "√",
        "(умножить|умножь|помножить|умноженное) на" to "*",
        "(разделить|раздели|поделить|подели|делить|деленное) на" to "/",
        "(процентов|процента|процент|%) от" to "%",
        "процентов|процента|процент" to "%%",
        "плюс" to "+", "минус" to "-", "в квадрате" to "^2", "в кубе" to "^3", "в степени" to "^"
    )

    private fun calculate(text: String): String? {
        val start = Regex("^(сколько будет|сколько это|посчитай|вычисли|калькулятор|сколько) ").find(text)
        var t = if (start != null) text.substring(start.range.last + 1) else text
        replacements.forEach { (from, to) -> t = t.replace(Regex(from), to) }
        // «2400 плюс 15%» — проценты от левой части
        t = t.replace(Regex("(?<!%)%(?=\\s*($|[+\\-]))"), "%%")
        // «2 тысячи 400» и «2 400» — одно число
        listOf("миллион(а|ов)?" to 1_000_000L, "тысяч[аиу]?" to 1000L).forEach { (word, scale) ->
            t = Regex("(?:(\\d+) ?)?(?<![а-я])$word(?![а-я])(?: (\\d+))?").replace(t) {
                ((it.groupValues[1].toLongOrNull() ?: 1) * scale +
                    (it.groups[it.groupValues.lastIndex]?.value?.toLongOrNull() ?: 0)).toString()
            }
        }
        t = t.replace(Regex("(\\d) (?=\\d{3}(\\D|$))"), "$1")
            .replace(Regex("(?<=\\d) ?(х|x|×|·| на ) ?(?=\\d)"), "*").replace('÷', '/').replace(',', '.')
            .replace(" ", "")
        // без «сколько будет» считается только чистое выражение с действием
        if (!t.matches(Regex("[0-9.+\\-*/^%√]+")) || t.none { it.isDigit() } || t.none { it in "+-*/^%√" }) return null
        val result = try {
            Parser(t).run()
        } catch (e: ArithmeticException) {
            return "На ноль делить нельзя"
        } catch (e: Exception) {
            return null
        }
        if (result.isNaN() || result.isInfinite()) return "Посчитать нельзя"
        val shown = if (abs(result - Math.rint(result)) < 1e-9 && abs(result) < 1e15)
            Math.rint(result).toLong().toString()
        else String.format(Locale.ROOT, "%.4f", result).trimEnd('0').trimEnd('.').replace('.', ',')
        return "Получается $shown"
    }

    private class Parser(private val s: String) {
        private var i = 0

        fun run(): Double {
            val value = sum()
            require(i == s.length)
            return value
        }

        private fun eat(c: String) = s.startsWith(c, i).also { if (it) i += c.length }

        private fun sum(): Double {
            var value = term()
            while (i < s.length && s[i] in "+-") {
                val sign = if (s[i++] == '+') 1 else -1
                var next = term()
                // «2400 плюс 15 процентов»
                if (eat("%%")) next = value * next / 100
                value += sign * next
            }
            return value
        }

        private fun term(): Double {
            var value = factor()
            while (i < s.length) {
                if (s.startsWith("%%", i)) break
                if (eat("*")) value *= factor()
                else if (eat("/")) {
                    val by = factor()
                    if (by == 0.0) throw ArithmeticException()
                    value /= by
                } else if (eat("%")) value = value / 100 * factor()
                else break
            }
            return value
        }

        private fun factor(): Double {
            if (eat("-")) return -factor()
            if (eat("√")) return sqrt(factor())
            val from = i
            while (i < s.length && (s[i].isDigit() || s[i] == '.')) i++
            val value = s.substring(from, i).toDouble()
            return if (eat("^")) value.pow(factor()) else value
        }
    }
}
