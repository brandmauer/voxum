package com.brandmauer.voxum

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import java.util.concurrent.Executors

/** Постоянное прослушивание: выполняет фразы со словом активации. */
class VoiceService : Service(), RecognitionListener {
    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()
    private lateinit var controller: Controller
    private val signals by lazy { Speaker(applicationContext) }
    private var recognizer: SpeechRecognizer? = null
    private var armedUntil = 0L
    private var model: org.vosk.Model? = null
    private var speech: org.vosk.android.SpeechService? = null
    private var sherpa: Sherpa.Speech? = null
    private var loading = false
    private var busy = 0
    private var generation = 0
    private var starting = false
    private val startTimeout = Runnable { started("✗ Распознавание не отвечает") }
    private val idle = Runnable { if (running) show(idleText()) }
    private val restart = Runnable { listen() }
    private val watchdog: Runnable = Runnable { check() }
    private var heard = 0L
    private var noticed = 0L
    private val awake by lazy {
        getSystemService(android.os.PowerManager::class.java)
            .newWakeLock(android.os.PowerManager.PARTIAL_WAKE_LOCK, "voxum:listen")
            .apply { setReferenceCounted(false) }
    }

    /** Без этого при погашенном экране процессор засыпает и первая фраза теряется. */
    private fun keepAwake() {
        if (getSharedPreferences("ui", MODE_PRIVATE).getBoolean("awake", true)) awake.acquire()
    }

    private fun sleep() {
        if (awake.isHeld) awake.release()
    }

    /** Диагностика слышимости: диод и строка в журнале, не чаще раза в 2 секунды. */
    private fun noticed() {
        if (!Led.hearing(this)) return
        val now = android.os.SystemClock.elapsedRealtime()
        if (now - noticed < 2000) return
        noticed = now
        Led.show(this, Led.GREEN, true, 1500)
        log("Слышу звук")
    }

    // режим диалога с ИИ
    private val talker = Executors.newSingleThreadExecutor()
    private var bot: Bot? = null
    private var talkUntil = 0L
    private var session = 0
    private var asking = false
    private var muted = false
    private var hushed = false
    private val unhush = Runnable { hush(false) }
    private val history = mutableListOf<Pair<String, String>>()
    private val expire = Runnable {
        if (bot != null && !asking && !muted) {
            leave()
            status(idleText())
        }
    }
    private val unmute = Runnable { resumeListening() }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        controller = Controller(this)
        if (Build.VERSION.SDK_INT >= 26) {
            getSystemService(NotificationManager::class.java).createNotificationChannel(
                NotificationChannel("voice", "Прослушивание", NotificationManager.IMPORTANCE_LOW)
            )
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == STOP) {
            getSharedPreferences("remote", MODE_PRIVATE).edit().putBoolean("voice_off", true).apply()
            stopSelf()
            return START_NOT_STICKY
        }
        if (intent == null && getSharedPreferences("remote", MODE_PRIVATE).getBoolean("voice_off", false)) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (intent?.action == RELOAD) release()
        // новые настройки: модель остаётся в памяти
        if (intent?.action == REFRESH) controller.reload()
        try {
            startForeground(1, notification(idleText()))
        } catch (e: Exception) {
            stopSelf()
            return START_NOT_STICKY
        }
        running = true
        if (intent == null) log("Система перезапустила службу")
        if (intent?.action == REFRESH) sherpa?.let { engine ->
            worker.execute { engine.update(this, Sherpa.hotwords(this, controller.config)) }
        }
        if (recognizer == null && speech == null && sherpa == null && !loading) startEngine()
        main.removeCallbacks(watchdog)
        main.postDelayed(watchdog, 60_000)
        return START_STICKY
    }

    private fun startEngine() {
        alive()
        keepAwake()
        begin()
        when {
            Offline.enabled(this) && Offline.ready(this) -> if (Offline.sherpa(this)) sherpa() else offline()
            // пока офлайн-модели нет, распознавание Google не запускаем: оно пищит в канале «Медиа»
            Offline.enabled(this) -> {
                show("Жду загрузку офлайн-модели")
                started("Микрофон включится после загрузки модели")
            }
            SpeechRecognizer.isRecognitionAvailable(this) -> listen()
            else -> {
                started("✗ Распознавание речи на телефоне недоступно")
                stopSelf()
            }
        }
    }

    private fun alive() {
        heard = android.os.SystemClock.elapsedRealtime()
    }

    private fun log(text: String) {
        val time = java.text.SimpleDateFormat("dd.MM HH:mm:ss", java.util.Locale.US).format(java.util.Date())
        Progress.step("$time $text")
    }

    /** Полчаса без единой распознанной фразы — запускаем распознавание заново. */
    private fun check() {
        main.postDelayed(watchdog, 60_000)
        if (muted || loading || (recognizer == null && speech == null && sherpa == null)) return
        if (android.os.SystemClock.elapsedRealtime() - heard < 30 * 60_000L) return
        log("30 минут тишины — перезапуск распознавания")
        release()
        startEngine()
    }

    /** Запуск идёт: крутится индикатор, пока распознавание не будет готово. */
    private fun begin() {
        if (!starting) Progress.work(1)
        starting = true
        // после обновления модель уже есть, а библиотек ещё нет — докачать
        if (Offline.enabled(this) && !Offline.ready(this)) Offline.fetch(this)
        Progress.step("Запуск распознавания: " + if (Offline.enabled(this)) "офлайн" else "онлайн")
        main.removeCallbacks(startTimeout)
        main.postDelayed(startTimeout, 30_000)
    }

    private fun started(message: String) {
        if (!starting) return
        starting = false
        main.removeCallbacks(startTimeout)
        Progress.step(message)
        Progress.work(-1)
    }

    /** Останавливает распознавание перед сменой режима, служба продолжает работать. */
    private fun release() {
        sleep()
        leave()
        muted = false
        main.removeCallbacks(restart)
        main.removeCallbacks(unmute)
        if (recognizer != null) hushFor(1000)
        recognizer?.destroy()
        recognizer = null
        speech?.stop()
        speech?.shutdown()
        sherpa?.shutdown()
        sherpa = null
        speech = null
        loading = false
        generation++
        controller.reload()
    }

    private fun words(key: String) = controller.config[key].split(',')
        .map { it.trim().lowercase() }.filter { it.isNotEmpty() }

    /** AV_NOTE: до первой точки — заголовок, после — текст. */
    private fun idleText() = controller.config["AV_NOTE"].substringAfter('.', "").trim()
        .replace("{слово}", words("WAKE_WORDS").firstOrNull() ?: "сири")

    private fun notification(text: String): Notification {
        val flags = PendingIntent.FLAG_IMMUTABLE
        val open = PendingIntent.getActivity(this, 0, Intent(this, RemoteActivity::class.java), flags)
        val stop = PendingIntent.getService(
            this, 1, Intent(this, VoiceService::class.java).setAction(STOP), flags
        )
        val builder = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(this, "voice")
        else @Suppress("DEPRECATION") Notification.Builder(this)
        @Suppress("DEPRECATION")
        builder.addAction(R.drawable.ic_stop, "Стоп", stop)
        return builder.setSmallIcon(R.drawable.ic_mic)
            .setContentTitle(controller.config["AV_NOTE"].replace("TV Voice", "Voxum").substringBefore('.').trim().ifEmpty { "Voxum" })
            .setContentText(text)
            .setContentIntent(open)
            .setOngoing(true)
            .build()
    }

    private fun show(text: String) =
        getSystemService(NotificationManager::class.java).notify(1, notification(text))

    /** Текущее состояние; через delay мс возвращается «Слушаю». */
    private fun status(text: String, delay: Long = 0) {
        main.removeCallbacks(idle)
        show(text)
        if (delay > 0) main.postDelayed(idle, delay)
    }

    /** Глушит «Медиа», чтобы не пищало распознавание Google; играющий звук не трогает. */
    private fun hush(on: Boolean) {
        val audio = getSystemService(android.media.AudioManager::class.java)
        val stream = android.media.AudioManager.STREAM_MUSIC
        main.removeCallbacks(unhush)
        if (on && !hushed && !audio.isMusicActive && !audio.isStreamMute(stream)) {
            audio.adjustStreamVolume(stream, android.media.AudioManager.ADJUST_MUTE, 0)
            hushed = true
        } else if (!on && hushed) {
            audio.adjustStreamVolume(stream, android.media.AudioManager.ADJUST_UNMUTE, 0)
            hushed = false
        }
    }

    private fun hushFor(time: Long) {
        hush(true)
        main.postDelayed(unhush, time)
    }

    private fun listen() {
        if (muted) return
        hushFor(2500)
        recognizer?.destroy()
        controller.reload()
        recognizer = SpeechRecognizer.createSpeechRecognizer(this).also {
            it.setRecognitionListener(this)
            it.startListening(
                Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                    .putExtra(
                        RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                        RecognizerIntent.LANGUAGE_MODEL_FREE_FORM
                    )
                    .putExtra(RecognizerIntent.EXTRA_LANGUAGE, "ru-RU")
            )
        }
    }

    private fun sherpa() {
        loading = true
        val mine = generation
        show("Загрузка модели…")
        Offline.report(this, "Загружаю модель в память…")
        worker.execute {
            val loaded = runCatching {
                controller.reload()
                Sherpa.Speech(this, Sherpa.hotwords(this, controller.config), { text ->
                    controller.reload()
                    handle(listOf(Offline.digits(text)))
                }, { show("✗ Микрофон: $it") }, { noticed() })
            }
            main.post {
                if (!running || mine != generation) {
                    loaded.getOrNull()?.let { it.start(); it.stop() }
                    return@post
                }
                loading = false
                loaded.onSuccess { Offline.report(this, "✓ Модель готова", false) }
                loaded.onSuccess {
                    sherpa = it
                    it.start()
                    show(idleText())
                    started("✓ Микрофон готов, слушаю (офлайн)")
                }.onFailure {
                    show("✗ Sherpa: ${it.message}")
                    started("✗ Sherpa: ${it.message}")
                }
            }
        }
    }

    private fun offline() {
        loading = true
        val mine = generation
        show("Загрузка офлайн-модели…")
        Offline.report(this, "Загружаю офлайн-модель в память…")
        worker.execute {
            val loaded = runCatching {
                    Natives.load(this)
                    org.vosk.Model(Offline.model(this).path)
                }
            main.post {
                if (!running || mine != generation) return@post
                loading = false
                loaded.onSuccess { Offline.report(this, "✓ Модель готова", false) }
                loaded.mapCatching {
                    model = it
                    speech = org.vosk.android.SpeechService(org.vosk.Recognizer(it, 16000f), 16000f)
                    speech!!.startListening(vosk)
                }.onSuccess {
                    show(idleText())
                    started("✓ Микрофон готов, слушаю (офлайн)")
                }.onFailure {
                    show("✗ Офлайн: ${it.message}")
                    started("✗ Офлайн: ${it.message}")
                }
            }
        }
    }

    private val vosk = object : org.vosk.android.RecognitionListener {
        override fun onResult(hypothesis: String?) {
            val text = org.json.JSONObject(hypothesis ?: return).optString("text")
            if (text.isEmpty()) return
            controller.reload()
            handle(listOf(Offline.digits(text)))
        }
        override fun onPartialResult(hypothesis: String?) {
            val partial = org.json.JSONObject(hypothesis ?: return).optString("partial")
            if (partial.isNotEmpty()) {
                hear(0.7f)
                noticed()
            }
        }
        override fun onFinalResult(hypothesis: String?) {}
        override fun onError(exception: Exception?) = show("✗ Микрофон: ${exception?.message}")
        override fun onTimeout() {}
    }

    private fun again(delay: Long) {
        main.removeCallbacks(restart)
        main.postDelayed(restart, delay)
    }

    /** Команда без слова активации, "" если названо только оно, null если его нет. */
    private fun command(phrase: String): String? {
        val text = " " + phrase.lowercase().replace('ё', 'е').replace(Regex("[,.!?]"), "") + " "
        val anywhere = words("WAKE_WORDS").ifEmpty { listOf("сири") }
        for (word in anywhere) {
            val at = text.indexOf(" $word ")
            if (at >= 0) return text.substring(at + word.length + 2).trim()
        }
        // WAKE_VARIANTS_START — только в начале фразы (ложные распознавания вроде «серия»)
        val start = words("WAKE_VARIANTS_START")
        return start.firstOrNull { text.startsWith(" $it ") }
            ?.let { text.substring(it.length + 2).trim() }
    }

    override fun onResults(results: Bundle?) {
        hushFor(1200)
        if (handle(results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION).orEmpty())) again(200)
    }

    /** false, если прозвучала команда остановки. */
    private fun handle(phrases: List<String>): Boolean {
        if (phrases.isNotEmpty()) alive()
        controller.reload()
        var found = phrases.firstNotNullOfOrNull { command(it) }
        // команда со словом активации завершает диалог
        if (found != null) {
            if (bot != null && found.isEmpty()) Progress.step("Диалог завершён")
            leave()
        }
        else {
            val call = phrases.firstNotNullOfOrNull { Ai.match(controller.config, it) }
            if (call != null) {
                talk(call.first, call.second)
                return true
            }
            val current = bot
            if (current != null && (asking || System.currentTimeMillis() < talkUntil)) {
                phrases.firstOrNull()?.trim()?.takeIf { it.length > 1 }?.let { talk(current, it) }
                return true
            }
            leave()
        }
        if (found == null && System.currentTimeMillis() < armedUntil) found = phrases.firstOrNull()
        when {
            found == null -> {}
            found.isEmpty() -> {
                armedUntil = System.currentTimeMillis() + 8000
                status("Слушаю команду…", 8000)
            }
            Ai.match(controller.config, found) != null -> {
                armedUntil = 0
                val call = Ai.match(controller.config, found)!!
                talk(call.first, call.second)
            }
            else -> {
                armedUntil = 0
                val selected = getSharedPreferences("remote", MODE_PRIVATE).getString("device", null)
                val text: String = found
                signals.accept(controller.config)
                Led.show(this, Led.YELLOW)
                val wake = words("WAKE_WORDS").firstOrNull() ?: "сири"
                val line = "${wake.replaceFirstChar { it.uppercase() }}: $text"
                Progress.step(line)
                Progress.work(1)
                busy++
                status("Выполняю команду…")
                worker.execute {
                    val answer = try {
                        controller.perform(listOf(text), selected).first
                    } catch (e: Exception) {
                        "Ошибка: ${e.message ?: "ТВ не ответил вовремя"}"
                    }
                    if (controller.via.isNotEmpty()) Progress.mark(line, " (${controller.via})")
                    Progress.step(answer)
                    Progress.work(-1)
                    main.post {
                        if (!running) return@post
                        val failed = answer.startsWith("Ошибка") || answer.startsWith("Не ")
                        Led.show(this, if (failed) Led.RED else Led.GREEN)
                        if (--busy > 0) return@post
                        if (failed) status("Команда не выполнена", 4000)
                        else status(idleText())
                    }
                }
            }
        }
        return true
    }

    /** Входит в диалог и передаёт вопрос; пустой вопрос — только вход. */
    private fun talk(next: Bot, question: String) {
        armedUntil = 0
        if (bot?.name != next.name) {
            leave()
            bot = next
            dialog = next.name
            Progress.refresh()
            Progress.step("Диалог: ${next.name}")
        }
        if (question.isEmpty()) return wait(next)
        // пока ждём ответ, новые фразы не принимаются
        if (asking) return
        asking = true
        main.removeCallbacks(expire)
        val mine = session
        val past = history.toList()
        val config = controller.config
        Progress.step("Диалог: ${next.name} ← $question")
        status("${next.name}: думаю…")
        Progress.work(1)
        talker.execute {
            val result = runCatching {
                Daily.answer(this, question)
                    ?: if (Weather.matches(question)) Weather.answer(this, question, config)
                else Ai.ask(config, next, question, past)
            }
            Progress.work(-1)
            main.post {
                // диалог уже завершён командой — ответ не нужен
                if (!running || mine != session) return@post
                asking = false
                result.onSuccess { answer ->
                    history.add(question to answer)
                    if (history.size > 10) history.removeAt(0)
                    Progress.step("Диалог: ${next.name}: $answer")
                    pauseListening()
                    Led.show(this, Led.GREEN)
                    signals.say(answer, config, Voices.get(config, next.name)) { if (mine == session) resumeListening() }
                }.onFailure {
                    Progress.step("Диалог: ${next.name}: ✗ ${it.message}")
                    signals.done(false, config)
                    Led.show(this, Led.RED)
                    wait(next)
                }
            }
        }
    }

    /** Отсчёт времени до выхода из диалога. */
    private fun wait(current: Bot) {
        talkUntil = System.currentTimeMillis() + current.idle
        status("Диалог: ${current.name}")
        main.removeCallbacks(expire)
        main.postDelayed(expire, current.idle)
    }

    private fun leave() {
        session++
        bot = null
        dialog = null
        Progress.refresh()
        asking = false
        history.clear()
        main.removeCallbacks(expire)
        if (muted) resumeListening()
    }

    /** Микрофон молчит, пока озвучивается ответ, иначе телефон услышит сам себя. */
    private fun pauseListening() {
        if (recognizer != null) hushFor(1000)
        muted = true
        main.removeCallbacks(restart)
        recognizer?.cancel()
        speech?.setPause(true)
        sherpa?.setPause(true)
        main.postDelayed(unmute, 90_000)
    }

    private fun resumeListening() {
        if (!muted) return
        muted = false
        main.removeCallbacks(unmute)
        if (!running) return
        if (speech != null) speech?.setPause(false) else if (sherpa != null) sherpa?.setPause(false) else again(300)
        bot?.let { wait(it) }
    }

    override fun onError(error: Int) {
        hushFor(1200)
        if (error != SpeechRecognizer.ERROR_NO_MATCH && error != SpeechRecognizer.ERROR_SPEECH_TIMEOUT) {
            started("✗ Ошибка распознавания: " + when (error) {
                SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "нет сети"
                SpeechRecognizer.ERROR_AUDIO -> "микрофон"
                SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "распознаватель занят"
                SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "нет доступа к микрофону"
                else -> "код $error"
            })
        }
        if (error == SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS) {
            stopSelf()
            return
        }
        val silence = error == SpeechRecognizer.ERROR_NO_MATCH ||
            error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT
        again(if (silence) 300 else 3000)
    }

    override fun onReadyForSpeech(params: Bundle?) {
        main.removeCallbacks(unhush)
        main.postDelayed(unhush, 500)
        started("✓ Микрофон готов, слушаю (онлайн)")
    }
    override fun onBeginningOfSpeech() = noticed()
    override fun onRmsChanged(rmsdB: Float) = hear((rmsdB + 2f) / 12f)
    override fun onBufferReceived(buffer: ByteArray?) {}
    override fun onEndOfSpeech() = hushFor(1200)
    override fun onPartialResults(partialResults: Bundle?) {}
    override fun onEvent(eventType: Int, params: Bundle?) {}

    override fun onDestroy() {
        sleep()
        signals.close()
        running = false
        started("Запуск прослушивания отменён")
        dialog = null
        Progress.refresh()
        main.removeCallbacksAndMessages(null)
        recognizer?.destroy()
        recognizer = null
        speech?.stop()
        speech?.shutdown()
        sherpa?.shutdown()
        sherpa = null
        speech = null
        worker.execute { controller.close() }
        worker.shutdown()
        talker.shutdown()
        hush(false)
        super.onDestroy()
    }

    companion object {
        const val STOP = "stop"
        private const val RELOAD = "reload"
        private const val REFRESH = "refresh"

        /** Получатель громкости микрофона (0..1) для пульсации на главной. */
        @Volatile
        var meter: ((Float) -> Unit)? = null

        fun hear(level: Float) {
            meter?.invoke(level.coerceIn(0f, 1f))
        }

        /** Имя ИИ, с которым идёт диалог. */
        @Volatile
        var dialog: String? = null
            private set

        /** (Пере)запускает прослушивание, если его не выключили вручную. */
        fun reload(context: android.content.Context) = send(context, RELOAD)

        /** Применяет настройки без перезагрузки модели; неработающее распознавание запускает. */
        fun refresh(context: android.content.Context) = send(context, REFRESH)

        private fun send(context: android.content.Context, action: String) {
            val prefs = context.getSharedPreferences("remote", android.content.Context.MODE_PRIVATE)
            if (prefs.getBoolean("voice_off", false)) return
            if (context.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) !=
                android.content.pm.PackageManager.PERMISSION_GRANTED) return
            val intent = Intent(context, VoiceService::class.java).setAction(action)
            runCatching {
                if (Build.VERSION.SDK_INT >= 26) context.startForegroundService(intent)
                else context.startService(intent)
            }
        }
        @Volatile
        var running = false
            private set
    }
}
