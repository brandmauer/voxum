package com.brandmauer.voxum

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.MediaPlayer
import android.media.ToneGenerator
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener

/** Сигналы и озвучка через поток будильника. */
class Speaker(private val context: Context) {
    private val main = Handler(Looper.getMainLooper())
    private val audio = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private var tts: TextToSpeech? = null
    private var ready = false
    private var ttsKey = ""
    private var generation = 0
    private var pending: ((TextToSpeech?) -> Unit)? = null
    private var saved: Int? = null

    private fun key(config: Config, voice: String) = voice.substringBefore(':') + "|" + config["SAY_RATE"]

    /** Движок синтеза создаётся один раз: повторная озвучка начинается без паузы. */
    private fun engine(config: Config, voice: String, action: (TextToSpeech?) -> Unit) {
        val key = key(config, voice)
        val current = tts
        if (current != null && ttsKey == key) {
            if (ready) action(current) else pending = action
            return
        }
        current?.shutdown()
        ready = false
        ttsKey = key
        pending = action
        val mine = ++generation
        tts = TextToSpeech(context, { status ->
            main.post {
                if (mine != generation) return@post
                val run = pending
                pending = null
                if (status == TextToSpeech.SUCCESS) {
                    ready = true
                    // пусто — скорость из настроек телефона
                    config["SAY_RATE"].replace(',', '.').toFloatOrNull()
                        ?.let { tts?.setSpeechRate(it.coerceIn(0.3f, 3f)) }
                    run?.invoke(tts)
                } else {
                    tts = null
                    run?.invoke(null)
                }
            }
        }, voice.substringBefore(':').ifEmpty { null })
    }

    /** Заранее поднимает движок голоса. */
    fun warm(config: Config) {
        main.post {
            val voice = config["VOICE"]
            if (tts == null || ttsKey != key(config, voice)) engine(config, voice) {}
        }
    }

    private fun volume(value: String): Int? {
        val level = value.toIntOrNull() ?: return null
        return try {
            val old = audio.getStreamVolume(AudioManager.STREAM_ALARM)
            val max = audio.getStreamMaxVolume(AudioManager.STREAM_ALARM)
            audio.setStreamVolume(AudioManager.STREAM_ALARM, level.coerceIn(0, max), 0)
            old
        } catch (e: SecurityException) {
            null
        }
    }

    private fun restore(old: Int?) {
        if (old != null) volume(old.toString())
    }

    fun beep(tone: Int, level: String, loud: Int = 90, length: Int = 600) {
        try {
            val old = volume(level)
            val generator = ToneGenerator(AudioManager.STREAM_ALARM, loud)
            generator.startTone(tone, length)
            main.postDelayed({ generator.release(); restore(old) }, length + 200L)
        } catch (ignored: RuntimeException) {
        }
    }

    /** Прослушивание сигнала из настроек. */
    fun preview(key: String, config: Config) {
        beep(when (key) {
            "SND_ACC" -> ToneGenerator.TONE_PROP_BEEP
            "SND_DONE" -> ToneGenerator.TONE_PROP_ACK
            "SND_ERR" -> ToneGenerator.TONE_PROP_NACK
            else -> ToneGenerator.TONE_CDMA_ALERT_CALL_GUARD
        }, config["SND_VOLUME"])
    }

    /** Играет свой звук, а без него тон. Возвращает длительность в мс. */
    fun signal(key: String, tone: Int, config: Config): Long {
        val level = config["SND_VOLUME"]
        val file = if (config["FEEDBACK"] == "media") Sounds.file(context, config, key) else null
        if (file != null) {
            val player = MediaPlayer()
            var old: Int? = null
            try {
                player.setAudioAttributes(
                    AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).build()
                )
                player.setDataSource(file.path)
                player.prepare()
                player.setOnCompletionListener { it.release(); restore(old) }
                old = volume(level)
                player.start()
                return player.duration.toLong()
            } catch (e: Exception) {
                player.release()
                restore(old)
            }
        }
        beep(tone, level)
        return 1000
    }

    /** finished вызывается в главном потоке, когда речь закончилась или не состоялась. */
    fun say(text: String, config: Config, own: String? = null, finished: (() -> Unit)? = null) {
        fun end() { if (finished != null) main.post { finished() } }
        if (text.isBlank()) return end()
        cancelAccept()
        main.post {
            val voice = own ?: config["VOICE"]
            engine(config, voice) { engine ->
                if (engine == null) end() else speak(engine, text, voice, config, ::end)
            }
        }
    }

    private fun speak(engine: TextToSpeech, text: String, voice: String, config: Config, end: () -> Unit) {
        engine.language = java.util.Locale("ru", "RU")
        val wanted = voice.substringAfter(':', "")
        if (wanted.isNotEmpty()) {
            runCatching { engine.voices.firstOrNull { it.name.startsWith(wanted) } }
                .getOrNull()?.let { engine.voice = it }
        }
        if (Offline.enabled(context) && (wanted.isEmpty() || engine.voice?.isNetworkConnectionRequired != false)) runCatching {
            engine.voices.firstOrNull {
                it.locale.language == "ru" && !it.isNetworkConnectionRequired &&
                    TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED !in it.features
            }?.let { engine.voice = it }
        }
        engine.setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).build())
        engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(id: String?) {}
            override fun onDone(id: String?) {
                main.post {
                    restore(saved)
                    saved = null
                    end()
                }
            }
            @Deprecated("Deprecated in Java")
            override fun onError(id: String?) = onDone(id)
        })
        val old = volume(config["SAY_VOL"])
        if (saved == null) saved = old
        if (engine.speak(text, TextToSpeech.QUEUE_FLUSH, null, "say") != TextToSpeech.SUCCESS) {
            restore(saved)
            saved = null
            // движок отключился: в следующий раз создаётся заново
            engine.shutdown()
            tts = null
            end()
        }
    }

    fun done(ok: Boolean, config: Config) {
        cancelAccept()
        val tone = if (ok) ToneGenerator.TONE_PROP_ACK else ToneGenerator.TONE_PROP_NACK
        confirm(if (ok) "SND_DONE" else "SND_ERR", if (ok) "FB_DONE" else "FB_ERR", tone, config)
    }

    fun accept(config: Config) {
        cancelAccept()
        // команда выполнилась быстрее секунды — звучит только «выполнено»
        val task = Runnable { confirm("SND_ACC", "FB_ACC", ToneGenerator.TONE_PROP_BEEP, config) }
        waiting = task
        timer.postDelayed(task, 1000)
    }

    private fun cancelAccept() {
        waiting?.let { timer.removeCallbacks(it) }
        waiting = null
    }

    private companion object {
        val timer = Handler(Looper.getMainLooper())
        @Volatile var waiting: Runnable? = null
    }

    private fun confirm(key: String, phrase: String, tone: Int, config: Config) {
        when (config["FEEDBACK"]) {
            "off" -> {}
            "voice" -> say(config[phrase], config)
            "media" -> if (Sounds.file(context, config, key) != null) signal(key, tone, config)
            // пустое поле в настройках отключает бип события
            else -> if (config[key.replace("SND_", "BEEP_")].isNotEmpty()) beep(tone, config["SND_VOLUME"])
        }
    }

    fun close() {
        main.post { generation++; tts?.shutdown(); tts = null; ready = false; pending = null }
    }
}
