package com.brandmauer.voxum

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import android.widget.Toast
import java.io.File

/** Свои звуки: лежат в папке media приложения, в tv.conf хранится имя файла (SND_…). */
object Sounds {
    const val REQUEST = 100
    private val keys = listOf("SND_ACC", "SND_DONE", "SND_ERR", "SND_TIMER")
    private val oldNames = listOf("принято", "готово", "ошибка", "таймер")

    fun dir(context: Context) =
        File(context.getExternalFilesDir(null) ?: context.filesDir, "media").apply { mkdirs() }

    fun file(context: Context, config: Config, key: String): File? {
        val name = config[key]
        if (name.isEmpty()) return null
        return File(dir(context), File(name).name).takeIf { it.isFile }
    }

    /** Сразу список файлов из папки приложения; новый файл добавляется кнопкой. */
    fun pick(activity: Activity, key: String, chosen: (String) -> Unit) {
        val names = dir(activity).listFiles()?.filter { it.isFile && !it.name.endsWith(".tmp") }
            ?.map { it.name }?.sorted().orEmpty()
        val sheet = Sheet(activity).setTitle("Медиафайлы")
        if (names.isEmpty()) sheet.setMessage("Папка пуста: ${dir(activity).path}")
        else sheet.setItems(names.toTypedArray()) { dialog, i ->
            dialog.dismiss()
            chosen(names[i])
        }
        sheet.setPositiveButton("Добавить файл…") { _, _ -> add(activity, key) }.show()
    }

    private fun add(activity: Activity, key: String) {
        // номер сигнала передаётся в коде запроса
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT)
            .addCategory(Intent.CATEGORY_OPENABLE)
            .setType("audio/*")
        try {
            activity.startActivityForResult(intent, REQUEST + keys.indexOf(key))
        } catch (e: Exception) {
            Toast.makeText(activity, "Нет приложения для выбора файлов", Toast.LENGTH_LONG).show()
        }
    }

    /** true, если результат относился к выбору звука; файл копируется в папку приложения. */
    fun onResult(context: Context, requestCode: Int, uri: Uri?, chosen: (String, String) -> Unit): Boolean {
        val key = keys.getOrNull(requestCode - REQUEST) ?: return false
        if (uri == null) return true
        try {
            val shown = context.contentResolver
                .query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { if (it.moveToFirst()) it.getString(0) else null }
            val name = shown.orEmpty().filterNot { it in "\"$`\\/\r\n" }.trim().trimStart('.')
                .ifEmpty { "звук_${oldNames[keys.indexOf(key)]}" }
            val temp = File(dir(context), "sound.tmp")
            context.contentResolver.openInputStream(uri)!!.use { input ->
                temp.outputStream().use { input.copyTo(it) }
            }
            check(temp.renameTo(File(dir(context), name)))
            chosen(key, name)
        } catch (e: Exception) {
            Toast.makeText(context, "Не удалось сохранить звук", Toast.LENGTH_SHORT).show()
        }
        return true
    }

    /** Звуки прежних версий переносятся в папку media. true, если настройки изменились. */
    fun migrate(context: Context, config: Config): Boolean {
        var changed = false
        keys.forEachIndexed { i, key ->
            val old = File(context.filesDir, "sound_$key")
            if (old.isFile) runCatching {
                val name = "звук_${oldNames[i]}"
                old.copyTo(File(dir(context), name), overwrite = true)
                old.delete()
                config.entry(key, "СИГНАЛЫ И ОЗВУЧКА").value = name
                changed = true
            } else if (config[key] == "snd_${key.substringAfter('_').lowercase()}.wav" &&
                file(context, config, key) == null) {
                config.entry(key, "СИГНАЛЫ И ОЗВУЧКА").value = ""
                changed = true
            }
        }
        return changed
    }
}
