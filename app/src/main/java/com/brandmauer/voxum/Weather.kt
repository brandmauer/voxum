package com.brandmauer.voxum

import android.content.Context
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.Calendar
import javax.net.ssl.HttpsURLConnection
import kotlin.math.roundToInt

/** Прогноз из Open-Meteo: без ИИ и без ключа. */
object Weather {
    private class Place(val name: String, val lat: Double, val lon: Double, val people: Long)

    private val fillers = ("погода погоду погоды прогноз прогнозе какая какой каков будет ожидается там городе " +
        "город сегодня завтра послезавтра сейчас понедельник вторник среду среда четверг пятницу пятница " +
        "субботу суббота воскресенье выходные скажи расскажи покажи узнай мне пожалуйста температура " +
        "улице что с а и ну ли в во на для по эти этот эту неделе").split(' ').toSet()

    fun matches(text: String): Boolean {
        val t = text.lowercase().trim()
        return (Regex("(^| )(погод|прогноз)").containsMatchIn(t) || "температура на улице" in t) &&
            !Regex("^(включи|открой|запусти|найди|выключи) ").containsMatchIn(t)
    }

    fun answer(context: Context, text: String, config: Config): String {
        val words = text.lowercase().replace('ё', 'е').split(Regex("[^а-яa-z-]+")).filter { it.isNotEmpty() }
        // «на» и «в» внутри названия (Ростов на Дону) сохраняются
        val named = words.filterIndexed { i, w ->
            w !in fillers || ((w == "на" || w == "в") && i > 0 && i < words.lastIndex &&
                words[i - 1] !in fillers && words[i + 1] !in fillers)
        }.take(4)
        val city = if (named.isEmpty()) listOf(config["WEATHER_CITY"].trim().lowercase()) else named
        return try {
            val place = find(context, city, named.isNotEmpty())
                ?: return "Не нашёл город ${city.joinToString(" ")}"
            forecast(context, place, words)
        } catch (e: Exception) {
            "Ошибка: погода недоступна, ${e.message ?: "нет связи"}"
        }
    }

    private fun get(context: Context, address: String): JSONObject {
        val link = URL(address).openConnection() as HttpURLConnection
        try {
            link.connectTimeout = 8000
            link.readTimeout = 8000
            if (link is HttpsURLConnection) link.sslSocketFactory = Offline.trust(context)
            if (link.responseCode != 200) throw IOException("HTTP ${link.responseCode}")
            return JSONObject(link.inputStream.bufferedReader().use { it.readText() })
        } finally {
            link.disconnect()
        }
    }

    /** Возможные именительные падежи: «москве» → «москва», «казани» → «казань». */
    private fun forms(word: String): List<String> {
        val stem = word.dropLast(1)
        val long = word.dropLast(2)
        val out = mutableListOf(word)
        if (word == "питере" || word == "питер") return listOf("санкт-петербург")
        if (word.endsWith("ем")) out.add(0, long + "ий")
        if (word.endsWith("ом")) out.addAll(0, listOf(long + "ый", long + "ий"))
        if (word.endsWith("ой")) out.add(0, long + "ая")
        if (word.endsWith("ах")) out.add(long + "ы")
        if (word.endsWith("ях")) out.add(long + "и")
        if (word.endsWith("е")) out.addAll(listOf(stem, stem + "а", stem + "я", stem + "ь"))
        if (word.endsWith("и")) out.addAll(listOf(stem + "ь", stem + "ия"))
        return out
    }

    private fun norm(name: String) = name.lowercase().replace('ё', 'е').replace('-', ' ')

    private fun find(context: Context, words: List<String>, inflected: Boolean): Place? {
        var names = listOf("")
        words.forEach { word ->
            val options = if (inflected) forms(word) else listOf(word)
            names = names.flatMap { head -> options.map { "$head $it".trim() } }.take(24)
        }
        var best: Place? = null
        for (name in names.distinct()) {
            val found = get(context, "https://geocoding-api.open-meteo.com/v1/search?count=10&language=ru&name=" +
                URLEncoder.encode(name, "UTF-8")).optJSONArray("results") ?: continue
            for (i in 0 until found.length()) {
                val item = found.getJSONObject(i)
                val people = item.optLong("population")
                if (norm(item.optString("name")) == norm(name) && (best == null || people > best.people))
                    best = Place(item.getString("name"), item.getDouble("latitude"), item.getDouble("longitude"), people)
            }
            // крупный город найден — другие формы не проверяются
            if ((best?.people ?: 0) > 300_000) break
        }
        return best
    }

    private fun days(words: List<String>): List<Pair<Int, String>> {
        val today = Calendar.getInstance().get(Calendar.DAY_OF_WEEK)
        fun until(day: Int) = (day - today + 7) % 7
        if ("выходные" in words) return if (today == Calendar.SUNDAY) listOf(0 to "сегодня")
        else listOf(until(Calendar.SATURDAY) to "в субботу", until(Calendar.SUNDAY) to "в воскресенье")
        if ("послезавтра" in words) return listOf(2 to "послезавтра")
        if ("завтра" in words) return listOf(1 to "завтра")
        val week = listOf(
            Triple("понедельник", Calendar.MONDAY, "в понедельник"), Triple("вторник", Calendar.TUESDAY, "во вторник"),
            Triple("сред", Calendar.WEDNESDAY, "в среду"), Triple("четверг", Calendar.THURSDAY, "в четверг"),
            Triple("пятниц", Calendar.FRIDAY, "в пятницу"), Triple("суббот", Calendar.SATURDAY, "в субботу"),
            Triple("воскресен", Calendar.SUNDAY, "в воскресенье")
        )
        week.firstOrNull { day -> words.any { it.startsWith(day.first) } }
            ?.let { return listOf(until(it.second) to it.third) }
        return listOf(0 to "сегодня")
    }

    private fun degrees(value: Double): String {
        val n = value.roundToInt()
        val a = kotlin.math.abs(n)
        val word = if (a % 10 == 1 && a % 100 != 11) "градус"
        else if (a % 10 in 2..4 && a % 100 !in 12..14) "градуса" else "градусов"
        return (if (n < 0) "минус " else "") + "$a $word"
    }

    private fun sky(code: Int) = when (code) {
        0 -> "ясно"
        1, 2 -> "переменная облачность"
        3 -> "пасмурно"
        45, 48 -> "туман"
        in 51..57 -> "морось"
        61, 80 -> "небольшой дождь"
        63, 65, 81, 82 -> "дождь"
        66, 67 -> "ледяной дождь"
        71, 85 -> "небольшой снег"
        73, 75, 77, 86 -> "снег"
        in 95..99 -> "гроза"
        else -> "осадки"
    }

    private fun forecast(context: Context, place: Place, words: List<String>): String {
        val json = get(context, "https://api.open-meteo.com/v1/forecast?latitude=${place.lat}&longitude=${place.lon}" +
            "&daily=weather_code,temperature_2m_max,temperature_2m_min,precipitation_probability_max," +
            "wind_speed_10m_max&current=temperature_2m&wind_speed_unit=ms&timezone=auto&forecast_days=8")
        val daily = json.getJSONObject("daily")
        fun value(key: String, i: Int) = daily.getJSONArray(key).optDouble(i)
        return place.name + ". " + days(words).joinToString(" ") { (i, title) ->
            val now = if (i == 0) "сейчас ${degrees(json.getJSONObject("current").getDouble("temperature_2m"))}, " else ""
            val rain = value("precipitation_probability_max", i)
            "${title.replaceFirstChar { it.uppercase() }}: ${now}днём ${degrees(value("temperature_2m_max", i))}, " +
                "ночью ${degrees(value("temperature_2m_min", i))}, ${sky(value("weather_code", i).toInt())}" +
                (if (rain.isNaN()) "" else ", вероятность осадков ${rain.roundToInt()}%") +
                ", ветер до ${value("wind_speed_10m_max", i).roundToInt()} м/с."
        }
    }
}
