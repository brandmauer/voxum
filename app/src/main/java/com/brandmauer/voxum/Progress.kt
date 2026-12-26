package com.brandmauer.voxum

import android.os.Handler
import android.os.Looper

/** Ход выполнения команды: шаги видны в журнале на главной. */
object Progress {
    private val main = Handler(Looper.getMainLooper())
    @Volatile var screen: ((String) -> Unit)? = null

    private val lines = mutableListOf<Pair<String, String>>()
    @Volatile var working = 0
        private set

    /** Журнал для окна на главной (только из главного потока). */
    fun journal(newestFirst: Boolean = false, marks: Boolean = false): String {
        val text = (if (newestFirst) lines.asReversed() else lines).joinToString("\n") { "${it.first}  ${it.second}" }
        return if (marks) text else text.replace(MARKS, "")
    }

    /** Служебные отметки успеха и ошибки: в журнале не показываются. */
    val MARKS = Regex("[✓✔✗✘] ?")

    fun clear() {
        lines.clear()
        screen?.invoke("")
    }

    /** Дописывает к строке журнала способ выполнения. */
    fun mark(text: String, suffix: String) {
        main.post {
            val i = lines.indexOfLast { it.second == text }
            if (i >= 0) lines[i] = lines[i].first to text + suffix
            screen?.invoke("")
        }
    }

    fun refresh() {
        main.post { screen?.invoke("") }
    }

    fun work(delta: Int) {
        main.post {
            working += delta
            screen?.invoke("")
        }
    }

    fun step(text: String) {
        main.post {
            if (text.isEmpty()) return@post
            // проценты загрузки модели обновляют одну строку, пока не появился итог
            if (text.startsWith("⬇ ")) {
                val key = text.substringBefore(':') + ":"
                val i = lines.indexOfLast { it.second.startsWith(key) }
                if (i >= 0 && lines.drop(i + 1).none { it.second.startsWith("✓") || it.second.startsWith("✗") }) {
                    lines[i] = lines[i].first to text
                    screen?.invoke(text)
                    return@post
                }
            }
            val time = java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.ROOT).format(java.util.Date())
            lines.add(time to text)
            if (lines.size > 100) lines.removeAt(0)
            screen?.invoke(text)
        }
    }
}
