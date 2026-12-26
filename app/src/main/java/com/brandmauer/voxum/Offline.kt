package com.brandmauer.voxum

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.KeyStore
import java.security.cert.CertificateFactory
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.TrustManagerFactory
import java.util.zip.ZipInputStream

/** Офлайн-режим: модель Vosk скачивается один раз. */
object Offline {
    private const val NAME = "vosk-model-small-ru-0.22"
    const val LINK = "https://alphacephei.com/vosk/models/$NAME.zip"
    @Volatile private var loading = false

    private fun prefs(c: Context) = c.getSharedPreferences("ui", Context.MODE_PRIVATE)
    fun enabled(c: Context) = prefs(c).getBoolean("offline", false)
    fun model(c: Context) = File(c.filesDir, NAME)
    /** "vosk", "sherpa" или "giga". */
    fun engine(c: Context): String =
        prefs(c).getString("engine", null) ?: if (prefs(c).getBoolean("sherpa", false)) "sherpa" else "vosk"
    fun sherpa(c: Context) = engine(c) != "vosk"
    fun ready(c: Context) = if (sherpa(c)) Sherpa.ready(c) else model(c).isDirectory && Natives.ready(c)

    val names = listOf(
        "vosk" to "Vosk small (≈45 МБ)",
        "sherpa" to "Sherpa большая (≈130 МБ)",
        "giga" to "GigaAM v3 (≈280 МБ)"
    )

    fun name(engine: String) = names.first { it.first == engine }.second.substringBefore(" (")

    private val main = Handler(Looper.getMainLooper())
    @Volatile private var current = "модель"
    private var toast: Toast? = null

    /** Строка в журнал и всплывающее сообщение. */
    fun report(c: Context, text: String, log: Boolean = true) {
        if (log) Progress.step(text)
        val app = c.applicationContext
        main.post {
            toast?.cancel()
            toast = Toast.makeText(app, text, Toast.LENGTH_SHORT).apply { show() }
        }
    }

    fun installed(c: Context, engine: String) =
        if (engine == "vosk") model(c).isDirectory && Natives.ready(c) else Sherpa.ready(c, engine)

    /** engine == null — онлайн; иначе офлайн с этой моделью, недостающее скачивается. */
    fun select(context: Context, engine: String?) {
        val app = context.applicationContext
        val edit = prefs(app).edit().putBoolean("offline", engine != null)
        if (engine != null) edit.putString("engine", engine)
        edit.apply()
        when {
            engine == null -> report(app, "✓ Онлайн-голос включён")
            installed(app, engine) -> report(app, "✓ ${name(engine)}: офлайн-голос включён")
            loading -> report(app, "${name(engine)}: загрузка начнётся после текущей")
            else -> fetch(app)
        }
        VoiceService.reload(app)
    }

    /** Значок скачивания: выбранность не меняется. */
    fun download(context: Context, engine: String) {
        val app = context.applicationContext
        if (loading) return report(app, "Дождитесь окончания загрузки")
        if (installed(app, engine)) return report(app, "${name(engine)}: модель уже скачана")
        fetch(app, engine)
    }

    /** Удаляет файлы модели; выбранная модель переключается на онлайн. */
    fun delete(context: Context, engine: String) {
        val app = context.applicationContext
        if (loading) return report(app, "Дождитесь окончания загрузки")
        if (enabled(app) && engine(app) == engine) select(app, null)
        if (engine == "vosk") model(app).deleteRecursively() else Sherpa.delete(app, engine)
        report(app, "✓ ${name(engine)}: модель удалена")
    }

    fun fetch(context: Context, only: String? = null) {
        val app = context.applicationContext
        if (loading) return
        loading = true
        val wanted = only ?: engine(app)
        current = name(wanted)
        report(app, "Скачивается $current")
        Thread {
            try {
                if (wanted == "vosk") {
                    Natives.fetch(app)
                    if (!model(app).isDirectory) download(app)
                } else Sherpa.fetch(app, wanted)
                report(app, "✓ ${name(wanted)}: модель загружена")
                if (enabled(app)) main.post { VoiceService.reload(app) }
            } catch (e: Exception) {
                report(app, "✗ ${name(wanted)} не загружена: ${e.message}")
            } finally {
                loading = false
            }
            if (only == null && engine(app) != wanted && enabled(app) && !ready(app)) fetch(app)
        }.start()
    }

    /** Установка из zip, скачанного вручную. */
    fun install(context: Context, uri: Uri) {
        val app = context.applicationContext
        if (loading) return
        loading = true
        Thread {
            try {
                val temp = temp(app)
                val zip = File(temp, "model.zip")
                val source = app.contentResolver.openInputStream(uri) ?: throw IOException("файл не открывается")
                source.use { input -> zip.outputStream().use { input.copyTo(it) } }
                unpack(app, temp, zip)
                Natives.fetch(app)
                report(app, "✓ Модель установлена, офлайн-голос готов")
                if (enabled(app)) Handler(Looper.getMainLooper()).post { VoiceService.reload(app) }
            } catch (e: Exception) {
                report(app, "✗ Модель не установлена: ${e.message}")
            } finally {
                loading = false
            }
        }.start()
    }

    /** Системные сертификаты плюс свежий набор корневых: на старых Android части из них нет. */
    fun trust(c: Context): SSLSocketFactory {
        val store = KeyStore.getInstance(KeyStore.getDefaultType()).apply { load(null) }
        val system = KeyStore.getInstance("AndroidCAStore").apply { load(null) }
        for (alias in system.aliases()) store.setCertificateEntry(alias, system.getCertificate(alias))
        c.resources.openRawResource(R.raw.roots).use { input ->
            CertificateFactory.getInstance("X.509").generateCertificates(input)
                .forEachIndexed { i, cert -> store.setCertificateEntry("root$i", cert) }
        }
        val factory = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
        factory.init(store)
        return SSLContext.getInstance("TLSv1.2").apply { init(null, factory.trustManagers, null) }.socketFactory
    }

    private fun temp(c: Context) = File(c.filesDir, "model.tmp").apply { deleteRecursively(); mkdirs() }

    private fun download(c: Context) {
        val temp = temp(c)
        val zip = File(temp, "model.zip")
        save(c, LINK, zip, "Загрузка модели")
        unpack(c, temp, zip)
    }

    fun save(c: Context, address: String, target: File, title: String) {
        val link = URL(address).openConnection() as HttpURLConnection
        link.connectTimeout = 10000
        link.readTimeout = 30000
        if (link is HttpsURLConnection) link.sslSocketFactory = trust(c)
        // без сжатия, чтобы размер совпадал с Content-Length
        link.setRequestProperty("Accept-Encoding", "identity")
        if (link.responseCode != 200) throw IOException("HTTP ${link.responseCode}")
        val total = link.contentLength.toLong()
        var done = 0L
        var shown = -1L
        link.inputStream.use { input ->
            target.outputStream().use { out ->
                val buffer = ByteArray(65536)
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    out.write(buffer, 0, n)
                    done += n
                    val percent = if (total > 0) done * 100 / total else 0
                    if (percent != shown) {
                        shown = percent
                        val file = title.removePrefix("Загрузка ").removePrefix("Sherpa: ").replace("модели", "модель")
                        Progress.step("⬇ $current: $file $percent%")
                    }
                }
            }
        }
        if (total > 0 && done != total) throw IOException("загрузка оборвалась")
    }

    private fun unpack(c: Context, temp: File, zip: File) {
        report(c, "Распаковка модели…")
        ZipInputStream(zip.inputStream().buffered()).use { z ->
            while (true) {
                val entry = z.nextEntry ?: break
                val file = File(temp, entry.name)
                if (!file.canonicalPath.startsWith(temp.canonicalPath + "/")) throw IOException("плохой архив")
                if (entry.isDirectory) file.mkdirs() else {
                    file.parentFile?.mkdirs()
                    file.outputStream().use { z.copyTo(it) }
                }
            }
        }
        // папка модели — та, внутри которой есть am
        val root = temp.walkTopDown().maxDepth(3).firstOrNull { File(it, "am").isDirectory }
            ?: throw IOException("в архиве нет модели Vosk")
        model(c).deleteRecursively()
        if (!root.renameTo(model(c))) throw IOException("не удалось сохранить")
        temp.deleteRecursively()
    }

    private val small = ("ноль один два три четыре пять шесть семь восемь девять десять одиннадцать " +
        "двенадцать тринадцать четырнадцать пятнадцать шестнадцать семнадцать восемнадцать девятнадцать")
        .split(' ').withIndex().associate { it.value to it.index } + mapOf("одну" to 1, "одна" to 1, "две" to 2)
    private val tens = mapOf(
        "двадцать" to 20, "тридцать" to 30, "сорок" to 40, "пятьдесят" to 50, "шестьдесят" to 60,
        "семьдесят" to 70, "восемьдесят" to 80, "девяносто" to 90, "сто" to 100, "двести" to 200,
        "триста" to 300, "четыреста" to 400, "пятьсот" to 500, "шестьсот" to 600, "семьсот" to 700,
        "восемьсот" to 800, "девятьсот" to 900
    )

    /** Vosk пишет числа словами, командам нужны цифры. */
    fun digits(text: String): String {
        val out = mutableListOf<String>()
        var sum: Int? = null
        var last = 0
        for (word in text.split(' ')) {
            val value = tens[word] ?: small[word]
            if (value != null) {
                val joins = sum != null && (last >= 100 && value < 100 || last in 20..90 && value in 1..9)
                if (!joins) sum?.let { out.add(it.toString()) }
                sum = if (joins) sum!! + value else value
                last = value
            } else {
                sum?.let { out.add(it.toString()) }
                sum = null
                out.add(word)
            }
        }
        sum?.let { out.add(it.toString()) }
        return out.joinToString(" ")
    }
}
