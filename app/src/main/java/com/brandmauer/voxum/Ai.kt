package com.brandmauer.voxum

import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/** Свой ИИ, добавленный пользователем. */
data class Provider(
    val name: String, val words: String, val url: String, val model: String, val key: String,
    val idle: String = "60"
)

/** Собеседник: встроенный или свой. */
class Bot(val name: String, val words: List<String>, val idle: Long, val google: Boolean, val own: Provider?)

/** Ответы Groq, Google и своих ИИ; модели пробуются по порядку. */
object Ai {
    private fun split(text: String) = text.split(',').map { it.trim().lowercase().replace('ё', 'е') }
        .filter { it.isNotEmpty() }

    private fun millis(seconds: String) = (seconds.trim().toLongOrNull() ?: 60L).coerceIn(5L, 3600L) * 1000

    fun bots(config: Config): List<Bot> = listOf(
        Bot("Groq", split(config["GROQ_WORDS"].ifEmpty { "грок,grok" }), millis(config["GROQ_IDLE"]), false, null),
        Bot("Google", split(config["GOOGLE_WORDS"].ifEmpty { "гугл,google" }), millis(config["GOOGLE_IDLE"]), true, null)
    ) + custom(config).map { Bot(it.name, split(it.words), millis(it.idle), false, it) }

    /** Фраза начинается словом обращения: собеседник и остаток (может быть пустым). */
    fun match(config: Config, phrase: String): Pair<Bot, String>? {
        // распознаватель часто искажает слово обращения и добавляет «эй», «ну»
        val text = phrase.trim().replace(Regex("^((эй|ну|а|ок|окей|так|привет|алло|слушай|спроси у|спроси|диалог с)[ ,]+)+", RegexOption.IGNORE_CASE), "")
        val plain = text.lowercase().replace('ё', 'е')
        var found: Pair<Bot, String>? = null
        var length = 0
        for (bot in bots(config)) for (word in bot.words + heard(bot.name)) {
            val starts = plain == word || plain.startsWith("$word ") || plain.startsWith("$word,")
            if (starts && word.length > length) {
                length = word.length
                found = bot to text.substring(word.length).trim(' ', ',')
            }
        }
        return found
    }

    private fun heard(name: String) = when (name) {
        "Groq" -> listOf("грок", "грог", "крок", "грокк", "грек", "гроку", "грока", "grok", "groq")
        "Google" -> listOf("гугл", "гугол", "гугле", "гуглу", "гугла", "гогл", "гугль", "гогол", "google")
        else -> emptyList()
    }

    fun custom(config: Config): List<Provider> = config["AI_CUSTOM"].lines().mapNotNull { line ->
        val name = line.substringBefore('=', "").trim()
        val parts = line.substringAfter('=').split('|')
        if (name.isEmpty() || parts.size < 4) null
        else Provider(name, parts[0], parts[1], parts[2], parts[3], parts.getOrNull(4) ?: "60")
    }

    /** history — прежние пары «вопрос, ответ» текущего диалога. */
    fun ask(config: Config, bot: Bot, question: String, history: List<Pair<String, String>> = emptyList()): String {
        val own = bot.own
        if (own != null) {
            val base = own.url.trimEnd('/')
            val url = if (base.endsWith("/chat/completions")) base else "$base/chat/completions"
            return chat(config, url, own.key, own.model, "max_tokens", question, history)
        }
        val key = config[if (bot.google) "GOOGLE_KEY" else "GROQ_KEY"]
        if (key.isEmpty()) throw IOException("нет ключа ИИ в настройках")
        val models = config[if (bot.google) "GOOGLE_MODEL" else "GROQ_MODEL"]
            .split(',').map { it.trim() }.filter { it.isNotEmpty() }
        var last: Exception = IOException("не заданы модели ИИ")
        for (model in models) {
            try {
                return if (bot.google) google(config, key, model, question, history)
                // рассуждающим моделям лимит нужен с запасом
                else chat(
                    config, "https://api.groq.com/openai/v1/chat/completions", key, model,
                    "max_completion_tokens", question, history
                )
            } catch (e: Exception) {
                last = e
            }
        }
        throw last
    }

    fun models(config: Config, google: Boolean): List<String> {
        val key = config[if (google) "GOOGLE_KEY" else "GROQ_KEY"]
        if (key.isEmpty()) throw IOException("нет ключа ИИ в настройках")
        val url = if (google) "https://generativelanguage.googleapis.com/v1beta/models?pageSize=200"
        else "https://api.groq.com/openai/v1/models"
        val connection = URL(url).openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = 8000
            connection.readTimeout = 15000
            if (google) connection.setRequestProperty("x-goog-api-key", key)
            else connection.setRequestProperty("Authorization", "Bearer $key")
            if (connection.responseCode != 200) throw IOException("ИИ: ошибка ${connection.responseCode}")
            val json = JSONObject(connection.inputStream.bufferedReader().use { it.readText() })
            val array = json.getJSONArray(if (google) "models" else "data")
            return (0 until array.length()).map { array.getJSONObject(it) }
                .filter { !google || "generateContent" in it.optString("supportedGenerationMethods") }
                .map { if (google) it.getString("name").removePrefix("models/") else it.getString("id") }
                .sorted()
        } finally {
            connection.disconnect()
        }
    }

    private fun limit(config: Config) = (config["AI_MAX_TOKENS"].toIntOrNull() ?: 100) + 1000

    private fun chat(
        config: Config, url: String, key: String, model: String, limitName: String,
        question: String, history: List<Pair<String, String>>
    ): String {
        fun message(role: String, text: String) = JSONObject().put("role", role).put("content", text)
        val messages = JSONArray().put(message("system", config["AI_SYSTEM"]))
        history.forEach { messages.put(message("user", it.first)).put(message("assistant", it.second)) }
        messages.put(message("user", question))
        val body = JSONObject().put("model", model).put("messages", messages).put(limitName, limit(config))
        return post(url, "Authorization", "Bearer $key", body)
            .getJSONArray("choices").getJSONObject(0).getJSONObject("message")
            .getString("content").trim()
    }

    private fun google(
        config: Config, key: String, model: String, question: String, history: List<Pair<String, String>>
    ): String {
        fun content(text: String, role: String? = null) =
            JSONObject().put("parts", JSONArray().put(JSONObject().put("text", text)))
                .apply { if (role != null) put("role", role) }
        val contents = JSONArray()
        history.forEach { contents.put(content(it.first, "user")).put(content(it.second, "model")) }
        contents.put(content(question, "user"))
        val body = JSONObject()
            .put("system_instruction", content(config["AI_SYSTEM"]))
            .put("contents", contents)
        return post(
            "https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent",
            "x-goog-api-key", key, body
        ).getJSONArray("candidates").getJSONObject(0).getJSONObject("content")
            .getJSONArray("parts").getJSONObject(0).getString("text").trim()
    }

    private fun post(url: String, header: String, value: String, body: JSONObject): JSONObject {
        val connection = URL(url).openConnection() as HttpURLConnection
        try {
            connection.requestMethod = "POST"
            connection.connectTimeout = 8000
            connection.readTimeout = 20000
            connection.doOutput = true
            connection.setRequestProperty("Content-Type", "application/json")
            connection.setRequestProperty(header, value)
            connection.outputStream.use { it.write(body.toString().toByteArray()) }
            if (connection.responseCode !in 200..299) {
                throw IOException("ИИ: ошибка ${connection.responseCode}")
            }
            return JSONObject(connection.inputStream.bufferedReader().use { it.readText() })
        } finally {
            connection.disconnect()
        }
    }
}
