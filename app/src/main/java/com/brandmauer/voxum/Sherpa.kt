package com.brandmauer.voxum

import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.Process
import com.k2fsa.sherpa.onnx.*
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.zip.ZipFile

/** Zipformer и GigaAM через sherpa-onnx с горячими словами. Всё, кроме VAD, скачивается. */
object Sherpa {
    private const val LIB = "https://github.com/k2-fsa/sherpa-onnx/releases/download/v1.13.0/sherpa-onnx-1.13.0.aar"
    private const val LIB_SHA = "28e9b348736d84b610361daf161f5904440d6d516531e896bf9ee8b0ad02764e"
    private const val HF = "https://huggingface.co"

    private class Model(val folder: String, val base: String, val files: List<String>)

    private val zipformer = Model(
        "sherpa-ru", "$HF/alphacep/vosk-model-ru/resolve/main",
        listOf(
            "am-onnx/encoder.int8.onnx", "am-onnx/decoder.onnx", "am-onnx/joiner.int8.onnx",
            "lang/tokens.txt", "lang/bpe.model"
        )
    )
    private val giga = Model(
        "gigaam-v3", "$HF/csukuangfj/sherpa-onnx-nemo-transducer-giga-am-v3-russian-2025-12-16/resolve/main",
        listOf("encoder.int8.onnx", "decoder.onnx", "joiner.onnx", "tokens.txt")
    )
    private val libs = listOf("libonnxruntime.so", "libsherpa-onnx-jni.so")

    private fun model(c: Context, engine: String = Offline.engine(c)) = if (engine == "giga") giga else zipformer
    private fun dir(c: Context) = File(c.filesDir, model(c).folder)
    private fun libDir(c: Context) = File(c.filesDir, "natives/sherpa-1.13.0")

    private fun file(c: Context, path: String) = File(dir(c), path.substringAfter('/'))

    fun ready(c: Context, engine: String = Offline.engine(c)) = model(c, engine).let { m ->
        libs.all { File(libDir(c), it).isFile } &&
            m.files.all { File(c.filesDir, "${m.folder}/${it.substringAfter('/')}").isFile }
    }

    fun delete(c: Context, engine: String) {
        File(c.filesDir, if (engine == "giga") giga.folder else zipformer.folder).deleteRecursively()
    }

    /** Вызывать не из главного потока. */
    fun fetch(c: Context, engine: String) {
        fetchLibs(c)
        // движок могут переключить во время загрузки — модель и папка фиксируются здесь
        val wanted = model(c, engine)
        val folder = File(c.filesDir, wanted.folder).apply { mkdirs() }
        for (path in wanted.files) {
            val out = File(folder, path.substringAfter('/'))
            if (out.isFile) continue
            val part = File(out.path + ".part")
            Offline.save(c, "${wanted.base}/$path", part, "Sherpa: ${out.name}")
            if (!part.renameTo(out)) throw IOException("не удалось сохранить ${out.name}")
        }
    }

    private fun fetchLibs(c: Context) {
        // библиотеки 2.0.3 не грузятся на Android 6
        File(c.filesDir, "natives/sherpa-2.0.3").deleteRecursively()
        val target = libDir(c).apply { mkdirs() }
        if (libs.all { File(target, it).isFile }) return
        val abi = if (Process.is64Bit()) Build.SUPPORTED_64_BIT_ABIS[0] else Build.SUPPORTED_32_BIT_ABIS[0]
        val archive = File(target, "sherpa.aar")
        try {
            Offline.save(c, LIB, archive, "Sherpa: библиотеки")
            val digest = MessageDigest.getInstance("SHA-256")
            archive.inputStream().use { input ->
                val buffer = ByteArray(65536)
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    digest.update(buffer, 0, n)
                }
            }
            if (digest.digest().joinToString("") { "%02x".format(it) } != LIB_SHA)
                throw IOException("не совпала контрольная сумма библиотек")
            ZipFile(archive).use { zip ->
                for (name in libs) {
                    val entry = zip.getEntry("jni/$abi/$name") ?: throw IOException("нет $name для $abi")
                    val part = File(target, "$name.part")
                    zip.getInputStream(entry).use { input -> part.outputStream().use { input.copyTo(it) } }
                    if (!part.renameTo(File(target, name))) throw IOException("не удалось сохранить $name")
                }
            }
        } finally {
            archive.delete()
        }
    }

    /** Из bpe.model (protobuf SentencePiece) — словарь «токен, вес», нужный для горячих слов. */
    private fun vocab(c: Context): File {
        val out = File(dir(c), "bpe.vocab")
        if (out.isFile) return out
        val data = ByteBuffer.wrap(File(dir(c), "bpe.model").readBytes()).order(ByteOrder.LITTLE_ENDIAN)
        fun varint(): Int {
            var value = 0
            var shift = 0
            while (true) {
                val b = data.get().toInt()
                value = value or ((b and 127) shl shift)
                if (b and 128 == 0) return value
                shift += 7
            }
        }
        fun skip(type: Int) {
            when (type) {
                0 -> varint()
                1 -> data.position(data.position() + 8)
                2 -> { val n = varint(); data.position(data.position() + n) }
                5 -> data.position(data.position() + 4)
                else -> throw IOException("неизвестный формат bpe.model")
            }
        }
        val text = StringBuilder()
        while (data.hasRemaining()) {
            val tag = varint()
            if (tag != 10) { skip(tag and 7); continue }
            val length = varint()
            val end = data.position() + length
            var piece = ""
            var score = 0f
            while (data.position() < end) {
                val field = varint()
                if (field == 10) {
                    val bytes = ByteArray(varint())
                    data.get(bytes)
                    piece = String(bytes, Charsets.UTF_8)
                } else if (field == 21) score = data.float
                else skip(field and 7)
            }
            text.append(piece).append('\t').append(score).append('\n')
        }
        val part = File(out.path + ".part")
        part.writeText(text.toString())
        part.renameTo(out)
        return out
    }

    /** Названия из настроек, которым модель должна отдавать предпочтение. */
    fun hotwords(c: Context, config: Config): String {
        val synonyms = listOf("APPS", "PLAYLISTS").flatMap { key ->
            config[key].lines().filter { '=' in it }.flatMap { it.substringBefore('=').split(',') }
        }
        val names = listOf("DEVICES", "CHANNELS").flatMap { key ->
            config[key].lines().filter { '=' in it }.map { it.substringBefore('=') }
        }
        val words = listOf("WAKE_WORDS", "STOP_WORDS").flatMap { config[it].split(',') }
        val scenes = Tuya(c.applicationContext, config).sceneNames()
        return (words + synonyms + names + scenes + listOf("абплеер", "рутуб", "сина"))
            .map { it.trim().lowercase().replace('ё', 'е') }
            .filter { it.matches(Regex("[а-я]+( [а-я]+)*")) }
            .distinct().joinToString("/")
    }

    /** GigaAM распознаёт по буквам: слова превращаются в цепочки букв из tokens.txt. */
    private fun letters(c: Context, hotwords: String): String {
        val tokens = File(dir(c), "tokens.txt").readLines().map { it.substringBeforeLast(' ') }.toSet()
        val spaced = "▁" in tokens
        return hotwords.split('/').filter { phrase ->
            phrase.isNotEmpty() && (spaced || ' ' !in phrase) &&
                phrase.all { it == ' ' || it.toString() in tokens }
        }.joinToString("/") { phrase ->
            if (!spaced) phrase
            else phrase.split(' ').joinToString(" ") { word -> "▁ " + word.toList().joinToString(" ") }
        }
    }

    /** Микрофон → VAD → распознавание фразы. Создавать не из главного потока. */
    class Speech(
        context: Context,
        words: String,
        private val result: (String) -> Unit,
        private val error: (String) -> Unit,
        private val voice: () -> Unit = {}
    ) {
        private val recognizer: OfflineRecognizer
        @Volatile private var hotwords: String
        private val gigaam = Offline.engine(context) == "giga"
        private val vad: Vad
        private val main = Handler(Looper.getMainLooper())
        @Volatile private var active = true
        @Volatile private var paused = false
        private var thread: Thread? = null

        init {
            System.load(File(libDir(context), libs[0]).absolutePath)
            System.load(File(libDir(context), libs[1]).absolutePath)
            fun path(name: String) = File(dir(context), name).absolutePath
            hotwords = if (gigaam) letters(context, words) else words
            val transducer = OfflineTransducerModelConfig(
                encoder = path("encoder.int8.onnx"),
                decoder = path("decoder.onnx"),
                joiner = path(if (gigaam) "joiner.onnx" else "joiner.int8.onnx")
            )
            recognizer = OfflineRecognizer(
                config = OfflineRecognizerConfig(
                    featConfig = FeatureConfig(sampleRate = 16000, featureDim = if (gigaam) 64 else 80),
                    modelConfig = OfflineModelConfig(
                        transducer = transducer,
                        tokens = path("tokens.txt"),
                        modelType = if (gigaam) "nemo_transducer" else "",
                        modelingUnit = if (gigaam) "cjkchar" else "bpe",
                        bpeVocab = if (gigaam) "" else vocab(context).absolutePath,
                        numThreads = 2
                    ),
                    decodingMethod = "modified_beam_search",
                    hotwordsScore = 2.0f
                )
            )
            vad = Vad(
                context.assets,
                VadModelConfig(
                    sileroVadModelConfig = SileroVadModelConfig(
                        model = "silero_vad.onnx", threshold = 0.4f, minSilenceDuration = 0.5f, maxSpeechDuration = 12f
                    )
                )
            )
        }

        /** Новый список слов из настроек, без перезагрузки модели. */
        fun update(context: Context, words: String) {
            hotwords = if (gigaam) letters(context, words) else words
        }

        fun start() {
            thread = Thread { listen() }.apply { start() }
        }

        fun setPause(value: Boolean) {
            paused = value
        }

        fun stop() {
            active = false
        }

        fun shutdown() {
            active = false
            thread?.join(3000)
        }

        private fun listen() {
            var microphone: AudioRecord? = null
            try {
                val minimum = AudioRecord.getMinBufferSize(
                    16000, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT
                )
                val record = AudioRecord(
                    MediaRecorder.AudioSource.VOICE_RECOGNITION, 16000, AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT, maxOf(minimum, 64000)
                )
                microphone = record
                if (record.state != AudioRecord.STATE_INITIALIZED) throw IOException("микрофон занят")
                record.startRecording()
                val buffer = ShortArray(512)
                // последние 20 секунд звука: чтобы вернуть обрезанное начало фразы
                val past = FloatArray(16000 * 20)
                var fed = 0
                while (active) {
                    val n = record.read(buffer, 0, buffer.size)
                    if (n <= 0) throw IOException("ошибка записи $n")
                    if (paused) {
                        vad.reset()
                        fed = 0
                        continue
                    }
                    val chunk = FloatArray(n) { buffer[it] / 32768f }
                    // счётчик не должен переполниться при долгой работе
                    if (fed > 16000 * 3600 && !vad.isSpeechDetected() && vad.empty()) {
                        vad.reset()
                        fed = 0
                    }
                    for (value in chunk) past[fed++ % past.size] = value
                    vad.acceptWaveform(chunk)
                    if (VoiceService.meter != null) {
                        var sum = 0f
                        for (value in chunk) sum += value * value
                        VoiceService.hear(kotlin.math.sqrt(sum / n) * 8f)
                    }
                    if (vad.isSpeechDetected()) main.post { if (active && !paused) voice() }
                    while (active && !vad.empty()) {
                        val segment = vad.front()
                        // 0,3 секунды перед фразой: тихое «сири» не обрезается
                        val from = maxOf(segment.start - 4800, fed - past.size, 0)
                        val lead = if (segment.start <= fed) maxOf(segment.start - from, 0) else 0
                        val samples = FloatArray(lead + segment.samples.size)
                        for (i in 0 until lead) samples[i] = past[(from + i) % past.size]
                        segment.samples.copyInto(samples, lead)
                        vad.pop()
                        val stream = if (hotwords.isEmpty()) recognizer.createStream()
                        else recognizer.createStream(hotwords)
                        stream.acceptWaveform(samples, 16000)
                        recognizer.decode(stream)
                        val text = recognizer.getResult(stream).text.lowercase().trim()
                        stream.release()
                        if (text.isNotEmpty()) main.post { if (active && !paused) result(text) }
                    }
                }
            } catch (e: Exception) {
                main.post { error(e.message ?: "ошибка распознавания") }
            } finally {
                microphone?.release()
                vad.release()
                recognizer.release()
            }
        }
    }
}
