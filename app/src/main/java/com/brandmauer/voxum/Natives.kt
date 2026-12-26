package com.brandmauer.voxum

import android.content.Context
import android.os.Build
import android.os.Process
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.zip.ZipFile

/**
 * Нативные библиотеки распознавания не входят в APK: скачиваются из Maven Central
 * и проверяются по SHA-256, посчитанному при сборке.
 */
object Natives {
    private const val MAVEN = "https://repo1.maven.org/maven2"

    private class Lib(val file: String, val link: String, val sha: String)

    private val libs = listOf(
        Lib("libjnidispatch.so", "$MAVEN/net/java/dev/jna/jna/5.13.0/jna-5.13.0.aar", BuildConfig.JNA_SHA),
        Lib("libvosk.so", "$MAVEN/com/alphacephei/vosk-android/0.3.47/vosk-android-0.3.47.aar", BuildConfig.VOSK_SHA)
    )

    private fun dir(c: Context) = File(c.filesDir, "natives/vosk-0.3.47")

    fun ready(c: Context) = libs.all { File(dir(c), it.file).isFile }

    /** Скачивает недостающее. Вызывать не из главного потока. */
    fun fetch(c: Context) {
        val abi = if (Process.is64Bit()) Build.SUPPORTED_64_BIT_ABIS[0] else Build.SUPPORTED_32_BIT_ABIS[0]
        val target = dir(c).apply { mkdirs() }
        for (lib in libs) {
            val out = File(target, lib.file)
            if (out.isFile) continue
            val archive = File(target, lib.file + ".aar")
            val part = File(target, lib.file + ".tmp")
            try {
                Offline.save(c, lib.link, archive, "Загрузка ${lib.file}")
                if (sha(archive) != lib.sha) throw IOException("${lib.file}: не совпала контрольная сумма")
                ZipFile(archive).use { zip ->
                    val entry = zip.getEntry("jni/$abi/${lib.file}")
                        ?: throw IOException("нет ${lib.file} для $abi")
                    zip.getInputStream(entry).use { input -> part.outputStream().use { input.copyTo(it) } }
                }
                if (!part.renameTo(out)) throw IOException("не удалось сохранить ${lib.file}")
            } finally {
                archive.delete()
                part.delete()
            }
        }
    }

    /** Вызывать до первого обращения к классам Vosk: JNA берёт библиотеки из этих папок. */
    fun load(c: Context) {
        System.setProperty("jna.boot.library.path", dir(c).absolutePath)
        System.setProperty("jna.library.path", dir(c).absolutePath)
    }

    private fun sha(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(65536)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                digest.update(buffer, 0, n)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}
