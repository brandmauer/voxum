package com.brandmauer.voxum

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/** Облако Tuya: сценарии и ИК-пульты. Вызывать из фонового потока. */
class Tuya(context: Context, private val config: Config) {
    private val cacheFile = File(context.filesDir, "tuya.json")
    private var token = ""

    private fun cache(): JSONObject? =
        if (cacheFile.exists()) runCatching { JSONObject(cacheFile.readText()) }.getOrNull() else null

    fun sceneNames(): List<String> =
        cache()?.getJSONArray("scenes")?.objects()?.map { it.getString("name") }.orEmpty()

    fun remoteNames(): String = cache()?.getJSONArray("remotes")?.objects()
        ?.joinToString { it.getString("name") }.orEmpty().ifEmpty { "нет" }

    /** Выполняет фразу по сохранённому списку; null, если подходящего нет. */
    /** Запускает сценарий, названный фразой целиком; null, если такого нет. */
    fun scene(phrase: String): String? {
        val data = cache() ?: return null
        val words = words(phrase)
        data.getJSONArray("scenes").objects().firstOrNull { scene ->
            val name = words(scene.getString("name"))
            name.isNotEmpty() && name.size == words.size && name.all { n -> words.any { same(n, it) } }
        }?.let { scene ->
            val id = scene.getString("id")
            val path = if (scene.has("home")) "/v1.0/homes/${scene.getString("home")}/scenes/$id/trigger"
            else "/v2.0/cloud/scene/rule/$id/actions/trigger"
            call("POST", path)
            return "Выполнено: ${scene.getString("name")}"
        }
        return null
    }

    fun run(phrase: String, times: Int = 1): String? {
        val data = cache() ?: return null
        val words = words(phrase)
        scene(phrase)?.let { return it }
        // сначала пульты с полным совпадением имени, затем с частичным («AV ресивер»)
        val ordered = data.getJSONArray("remotes").objects().sortedBy { remote ->
            if (words(remote.getString("name")).all { n -> words.any { same(n, it) } }) 0 else 1
        }
        for (remote in ordered) {
            val name = words(remote.getString("name"))
            if (name.isEmpty() || !name.any { n -> words.any { same(n, it) } }) continue
            val rest = words.filterNot { w -> name.any { same(it, w) } }.joinToString(" ")
            if (rest.isEmpty()) continue
            val alias = mapOf(
                "громче" to "volume up|volume_up|volume+|vol+|vol_up", "тише" to "volume down|volume_down|volume-|vol-|vol_down",
                "mute" to "mute", "без звука" to "mute", "включи" to "power", "выключи" to "power",
                "вверх" to "up", "вниз" to "down", "влево" to "left", "вправо" to "right",
                "пауза" to "pause|play", "перемотка назад" to "rewind|fast backward",
                "перемотка вперед" to "fast forward", "меню" to "menu", "назад" to "back", "домой" to "home", "ок" to "ok"
            )[rest]?.split('|').orEmpty()
            val key = remote.getJSONArray("keys").objects().firstOrNull { k ->
                val title = k.optString("key_name").lowercase()
                val code = k.optString("key").lowercase()
                words(title).joinToString(" ") == rest || alias.any { code == it || title == it }
            } ?: continue
            val base = "/v2.0/infrareds/${remote.getString("hub")}/remotes/${remote.getString("id")}"
            val body = JSONObject()
                .put("category_id", remote.getInt("category"))
                .put("remote_index", remote.getInt("index"))
                .put("key", key.getString("key"))
                .put("key_id", key.optInt("key_id"))
            repeat(times.coerceIn(1, 30)) {
                if (it > 0) Thread.sleep(250)
                call("POST", "$base/raw/command", body.toString())
            }
            return "${remote.getString("name")}: ${key.optString("key_name", rest)}"
        }
        return null
    }

    /** Бросает исключение, если облако Tuya недоступно или ключи не подходят. */
    fun ping() {
        call("GET", "/v1.0/users/${config["TUYA_UID"]}/homes")
    }

    fun refresh(): String {
        val uid = config["TUYA_UID"]
        val scenes = JSONArray()
        val homes = call("GET", "/v1.0/users/$uid/homes") as JSONArray
        for (home in homes.objects()) {
            val id = home.getString("home_id")
            try {
                (call("GET", "/v1.1/homes/$id/scenes") as JSONArray).objects().forEach {
                    scenes.put(JSONObject().put("id", it.getString("scene_id"))
                        .put("name", it.getString("name")).put("home", id))
                }
            } catch (e: IOException) {
                val result = call("GET", "/v2.0/cloud/scene/rule?space_id=$id&type=scene") as JSONObject
                result.optJSONArray("list")?.objects()?.forEach {
                    scenes.put(JSONObject().put("id", it.getString("id")).put("name", it.getString("name")))
                }
            }
        }
        val hubs = config["TUYA_IR"].split(' ', ',').filter { it.isNotBlank() }.ifEmpty {
            (call("GET", "/v1.0/users/$uid/devices") as JSONArray).objects()
                .filter { it.optString("category") == "wnykq" }.map { it.getString("id") }
        }
        val remotes = JSONArray()
        for (hub in hubs) {
            for (r in (call("GET", "/v2.0/infrareds/$hub/remotes") as JSONArray).objects()) {
                val id = r.getString("remote_id")
                val keys = call("GET", "/v2.0/infrareds/$hub/remotes/$id/keys") as JSONObject
                remotes.put(JSONObject().put("hub", hub).put("id", id)
                    .put("name", r.getString("remote_name"))
                    .put("category", keys.getInt("category_id"))
                    .put("index", keys.getInt("remote_index"))
                    .put("keys", keys.optJSONArray("key_list") ?: JSONArray()))
            }
        }
        cacheFile.writeText(JSONObject().put("scenes", scenes).put("remotes", remotes).toString())
        return "Сценариев: ${scenes.length()}, пультов: ${remotes.length()}"
    }

    private fun call(method: String, path: String, body: String = ""): Any {
        val id = config["TUYA_ID"]
        val secret = config["TUYA_SECRET"]
        if (id.isEmpty() || secret.isEmpty()) throw IOException("нет ключей Tuya в настройках")
        if (token.isEmpty() && !path.startsWith("/v1.0/token")) {
            token = (call("GET", "/v1.0/token?grant_type=1") as JSONObject).getString("access_token")
        }
        val time = System.currentTimeMillis().toString()
        val hash = hex(MessageDigest.getInstance("SHA-256").digest(body.toByteArray()))
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(secret.toByteArray(), "HmacSHA256"))
        val sign = hex(mac.doFinal("$id$token$time$method\n$hash\n\n$path".toByteArray())).uppercase()
        val host = config["TUYA_HOST"].ifEmpty { "https://openapi.tuyaeu.com" }.trimEnd('/')
        val connection = URL(host + path).openConnection() as HttpURLConnection
        try {
            connection.requestMethod = method
            connection.connectTimeout = 8000
            connection.readTimeout = 8000
            mapOf("client_id" to id, "sign" to sign, "t" to time, "sign_method" to "HMAC-SHA256")
                .forEach { connection.setRequestProperty(it.key, it.value) }
            if (token.isNotEmpty()) connection.setRequestProperty("access_token", token)
            if (body.isNotEmpty()) {
                connection.doOutput = true
                connection.setRequestProperty("Content-Type", "application/json")
                connection.outputStream.use { it.write(body.toByteArray()) }
            }
            val json = JSONObject(connection.inputStream.bufferedReader().use { it.readText() })
            if (!json.optBoolean("success")) {
                val code = json.optInt("code")
                val message = json.optString("msg")
                if (code == 28841002 || code == 28841004 ||
                    Regex("expire|subscri|quota|trial", RegexOption.IGNORE_CASE).containsMatchIn(message) &&
                    !message.contains("token", true) && !message.contains("sign", true)
                ) {
                    expired = true
                    Progress.step("✗ Tuya: пробный период или лимит IoT Core закончился (код $code: $message)")
                }
                throw IOException("Tuya: $message")
            }
            return json.get("result")
        } finally {
            connection.disconnect()
        }
    }

    companion object {
        /** Показать пояснение о пробном периоде при открытом приложении. */
        @Volatile var expired = false
        const val LINK = "https://platform.tuya.com/cloud/products"
    }

    private fun hex(bytes: ByteArray) = bytes.joinToString("") { "%02x".format(it) }

    private fun words(text: String) = text.lowercase().replace('ё', 'е')
        .split(Regex("[^\\p{L}\\p{N}]+"))
        .filter { it.isNotEmpty() && it !in setOf("на", "в", "и", "пожалуйста") }

    private fun same(a: String, b: String) =
        b.startsWith(a.take(minOf(5, a.length - 1).coerceAtLeast(2)))

    private fun JSONArray.objects() = (0 until length()).map { getJSONObject(it) }
}
