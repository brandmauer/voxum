package com.brandmauer.voxum

/** Замены того, что слышит распознавание: «варианты через запятую=как надо» из SPEECH_FIX. */
object Speech {
    private val hidden = mapOf("тишины" to "тише на", "тиши" to "тише")

    fun fix(phrase: String, config: Config): String {
        val text = phrase.lowercase().replace('ё', 'е')
        val words = config["SPEECH_FIX"].lines().filter { '=' in it }.flatMap { line ->
            val target = line.substringAfter('=').trim()
            line.substringBefore('=').split(',').map { it.trim().lowercase().replace('ё', 'е') to target }
        }.filter { it.first.isNotEmpty() && it.second.isNotEmpty() }.toMap()
        // синонимы приложений из APPS приводятся к названиям, понятным разбору команд
        val all = words.toMutableMap()
        config["APPS"].lines().filter { '=' in it }.forEach { line ->
            val word = line.substringBefore('=').trim().lowercase().replace('ё', 'е')
            val name = when (line.substringAfter('=').trim()) {
                config["APK_AUDIO"] -> "абплеер"
                config["APK_RUTUBE"] ->
                    if (word.startsWith("на ") || word.startsWith("нор") || word == "нарутуб") "на рутуб" else "рутуб"
                config["APK_YOUTUBE"] -> "смарттуб".takeIf { word.startsWith("смарт") || word.startsWith("smart") }
                else -> null
            }
            if (word.isNotEmpty() && name != null) if (word !in all) all[word] = name
        }
        // встроенные ослышки: в настройках не показываются, правила пользователя важнее
        for ((heard, target) in hidden) if (heard !in all) all[heard] = target
        // один проход, длинные варианты первыми: «об плеер» раньше, чем «плеер»
        val pattern = all.keys.sortedByDescending { it.length }.joinToString("|") { Regex.escape(it) }
        return Regex("(?<![^ ])($pattern)(?![^ ,.!?])").replace(text) { all.getValue(it.value) }
    }
}
