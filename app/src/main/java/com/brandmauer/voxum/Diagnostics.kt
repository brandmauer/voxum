package com.brandmauer.voxum

import android.Manifest
import android.app.Application
import android.content.Context
import android.content.pm.PackageManager
import android.hardware.ConsumerIrManager
import android.net.ConnectivityManager
import android.speech.SpeechRecognizer
import android.os.Build
import java.io.File
import java.util.Date

private fun logDir(context: Context) =
    File(context.getExternalFilesDir(null) ?: context.filesDir, "log").apply { mkdirs() }

/** Записывает сбои в log/crash.txt. */
class App : Application() {
    override fun onCreate() {
        super.onCreate()
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            runCatching {
                File(logDir(this), "crash.txt")
                    .writeText("${Date()}\n${error.stackTraceToString()}")
            }
            previous?.uncaughtException(thread, error)
        }
    }
}

object Diagnostics {
    /** Сеть, микрофон, распознавание и ИК телефона. */
    fun environment(context: Context, config: Config, log: (String) -> Unit) {
        log("Проверяю сеть…")
        @Suppress("DEPRECATION")
        val network = (context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager).activeNetworkInfo
        @Suppress("DEPRECATION")
        log(if (network?.isConnected == true) "✓ Сеть: ${network.typeName}" else "✗ Нет сети")
        val mic = context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        log(if (mic) "✓ Доступ к микрофону есть" else "✗ Нет доступа к микрофону")
        if (Offline.enabled(context)) log(
            if (Offline.ready(context)) "✓ Распознавание: офлайн, модель загружена"
            else "✗ Распознавание: офлайн, модель не загружена"
        ) else log(
            if (SpeechRecognizer.isRecognitionAvailable(context)) "✓ Распознавание: онлайн"
            else "✗ Распознавание Google недоступно"
        )
        log(if (VoiceService.running) "✓ Прослушивание включено" else "Прослушивание выключено")
        val ir = context.getSystemService(Context.CONSUMER_IR_SERVICE) as? ConsumerIrManager
        log(if (ir?.hasIrEmitter() == true) "✓ ИК-передатчик есть" else "ИК-передатчика нет")
    }

    /** Проверка ключей ИИ запросом списка моделей. */
    fun ai(config: Config, log: (String) -> Unit) {
        listOf(Triple("Groq", "GROQ_KEY", false), Triple("Google", "GOOGLE_KEY", true)).forEach { (name, key, google) ->
            if (config[key].isEmpty()) return@forEach log("$name: ключ не задан, пропускаю")
            log("$name: проверяю ключ…")
            try {
                Ai.models(config, google)
                log("✓ $name отвечает")
            } catch (e: Exception) {
                log("✗ $name: ${e.message}")
            }
        }
    }

    /** Отчёт без ключей; вызывать из фонового потока. */
    fun report(context: Context, config: Config, log: (String) -> Unit = {}): String {
        val text = StringBuilder("Voxum, ${Date()}\n")
        text.append("${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE}\n")
        for (name in listOf("GROQ_KEY", "GOOGLE_KEY", "TUYA_ID", "TUYA_SECRET", "TUYA_UID")) {
            text.append("$name: ${if (config[name].isEmpty()) "нет" else "задан"}\n")
        }
        Controller(context).use { controller ->
            for (device in controller.devices()) {
                log("Проверяю ${device.name}…")
                val result = if (device.address == "tuya") "через Tuya" else try {
                    AdbClient(context, device.address).use {
                        it.shell("getprop ro.product.model; toybox nc --help >/dev/null && echo nc ok")
                    }.trim()
                } catch (e: Exception) {
                    "нет связи: ${e.message}"
                }
                text.append("${device.name} (${device.address}): $result\n")
                val mark = if (result.startsWith("нет связи")) "✗" else "✓"
                log("$mark ${device.name} (${device.address}): $result")
            }
        }
        val crash = File(logDir(context), "crash.txt")
        if (crash.exists()) text.append("\nПоследний сбой:\n${crash.readText().take(3000)}")
        File(logDir(context), "report.txt").writeText(text.toString())
        return text.toString()
    }
}
