package com.brandmauer.voxum

import android.app.Activity
import android.speech.tts.TextToSpeech
import android.widget.Toast

/** Голоса ИИ: GROQ_VOICE, GOOGLE_VOICE и «ИМЯ_VOICE» для своих. */
object Voices {
    fun key(bot: String): String = when (bot) {
        "Groq" -> "GROQ_VOICE"
        "Google" -> "GOOGLE_VOICE"
        else -> bot.uppercase().replace(Regex("[^A-ZА-ЯЁ0-9]+"), "_").trim('_')
            .let { if (it.firstOrNull()?.isLetter() == true) it else "BOT_$it" } + "_VOICE"
    }

    fun get(config: Config, bot: String): String? =
        config[key(bot)].takeIf { it.isNotEmpty() }

    fun set(config: Config, section: String, bot: String, voice: String) {
        config.entry(key(bot), section).value = voice
    }

    /** Обходит все движки синтеза и предлагает их русские голоса. */
    fun pick(a: Activity, current: String, auto: String = "Как для всех", chosen: (String) -> Unit) {
        val found = mutableListOf("")
        fun sheet() {
            val names = found.map { if (it.isEmpty()) auto else it.substringAfter(':') + " · " + it.substringBefore(':').substringAfterLast('.') }
            Sheet(a).setTitle("Голос")
                .setSingleChoiceItems(names.toTypedArray(), found.indexOf(current)) { d, i ->
                    d.dismiss()
                    chosen(found[i])
                }.show()
        }
        fun scan(engines: List<String>) {
            if (a.isFinishing) return
            val name = engines.firstOrNull() ?: return sheet()
            var tts: TextToSpeech? = null
            tts = TextToSpeech(a, { status ->
                a.window.decorView.post {
                    if (status == TextToSpeech.SUCCESS) runCatching {
                        tts?.voices.orEmpty().filter { it.locale.language == "ru" }.map { it.name }.sorted()
                            .forEach { found.add("$name:$it") }
                    }
                    tts?.shutdown()
                    scan(engines.drop(1))
                }
            }, name)
        }
        Toast.makeText(a, "Ищу голоса…", Toast.LENGTH_SHORT).show()
        var probe: TextToSpeech? = null
        probe = TextToSpeech(a) {
            a.window.decorView.post {
                val engines = probe?.engines.orEmpty().map { it.name }
                probe?.shutdown()
                scan(engines)
            }
        }
    }
}
