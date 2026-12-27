package ru.rubirds.app.voice

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import org.vosk.Model
import org.vosk.Recognizer
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.zip.GZIPInputStream

class VoskSpeechRecognitionEngine(private val app: Context) : SpeechRecognitionEngine {
    override val modelVersion = "Vosk ru 0.22"
    private var model: Model? = null
    override fun isAvailable() = VoiceModelManager.isInstalled(app)
    override fun initialize() {
        check(isAvailable()) { "Скачайте модель Vosk в настройках." }
        if (model == null) model = Model(VoiceModelManager.modelDir(app).absolutePath)
    }
    override fun open(): SpeechRecognitionSession {
        val recognizer = Recognizer(checkNotNull(model), 16000f).apply { setMaxAlternatives(3) }
        return object : SpeechRecognitionSession {
            override fun push(samples: ShortArray, size: Int): RecognitionFrame =
                if (recognizer.acceptWaveForm(samples, size)) final(recognizer.result)
                else RecognitionFrame(JSONObject(recognizer.partialResult).optString("partial"))
            override fun finish() = final(recognizer.finalResult)
            override fun close() = recognizer.close()
            private fun final(json: String): RecognitionFrame {
                val result = JSONObject(json)
                val alternatives = result.optJSONArray("alternatives")
                val texts = if (alternatives == null) listOf(result.optString("text")) else
                    (0 until alternatives.length()).mapNotNull { alternatives.optJSONObject(it)?.optString("text") }
                return RecognitionFrame(finalHypotheses = texts.map(String::trim).filter(String::isNotBlank)
                    .distinct().mapIndexed { rank, text -> SpeechHypothesis(text, rank = rank) })
            }
        }
    }
    override fun close() { model?.close(); model = null }
}

internal object TinyAsrNative {
    init { System.loadLibrary("tinyasr_rubirds") }
    external fun load(model: String, vad: String): Long
    external fun open(model: Long): Long
    external fun push(session: Long, audio: ShortArray, size: Int): ByteArray
    external fun finish(session: Long): ByteArray
    external fun closeSession(session: Long)
    external fun closeModel(model: Long)
}

/** The experimental debug artifact contains pinned model assets. Inference uses only files in this app. */
class TinyAsrSpeechRecognitionEngine(private val app: Context) : SpeechRecognitionEngine {
    override val modelVersion = "TinyASR API 10 · en-ru-uk · 7a22af6"
    private var model: Long = 0

    override fun isAvailable(): Boolean =
        android.os.Build.SUPPORTED_ABIS.any { it == "arm64-v8a" || it == "x86_64" } &&
            runCatching { app.assets.open("asr/tinyasr/en-ru-uk.tzf.packed").use { true } }.getOrDefault(false)

    override fun initialize() {
        if (model != 0L) return
        check(isAvailable()) { "Модель TinyASR недоступна на этом устройстве." }
        val modelFile = unpack("en-ru-uk.tzf", "5215d4e6c90b9c119f1267862d83833ba5b6ea9c28c5df4ebefe4265e26f2f53")
        val vadFile = unpack("silero_vad.onnx", "4f4fd094f7d05a852d037c5c190c91fd2c0b87047f4f788da63ad7322e7fbc13")
        model = TinyAsrNative.load(modelFile.absolutePath, vadFile.absolutePath)
        check(model != 0L) { "Не удалось открыть модель TinyASR." }
    }

    private fun unpack(name: String, expected: String): File {
        val dir = File(app.noBackupFilesDir, "tinyasr/7a22af6").apply { mkdirs() }
        val zip = File(dir, "$name.gz.tmp")
        val raw = File(dir, "$name.tmp")
        val final = File(dir, name)
        val marker = File(dir, "$name.sha256")
        fun hash(file: File): String {
            val md = MessageDigest.getInstance("SHA-256")
            file.inputStream().use { input ->
                val buffer = ByteArray(65536)
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    md.update(buffer, 0, n)
                }
            }
            return md.digest().joinToString("") { "%02x".format(it) }
        }
        if (final.isFile && marker.isFile && marker.readText().trim() == hash(final)) return final
        try {
            app.assets.open("asr/tinyasr/$name.packed").use { input -> zip.outputStream().use { input.copyTo(it) } }
            check(hash(zip) == expected) { "Проверка модели TinyASR не прошла." }
            GZIPInputStream(zip.inputStream()).use { input ->
                raw.outputStream().use { input.copyTo(it) }
            }
            val decoded = hash(raw)
            Files.move(raw.toPath(), final.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            marker.writeText(decoded)
            return final
        } finally {
            zip.delete()
            raw.delete()
        }
    }

    override fun open(): SpeechRecognitionSession {
        val handle = TinyAsrNative.open(model)
        check(handle != 0L)
        return object : SpeechRecognitionSession {
            override fun push(samples: ShortArray, size: Int) = decodeTinyAsrFrame(TinyAsrNative.push(handle, samples, size))
            override fun finish() = decodeTinyAsrFrame(TinyAsrNative.finish(handle))
            override fun close() = TinyAsrNative.closeSession(handle)
        }
    }

    override fun close() {
        if (model != 0L) TinyAsrNative.closeModel(model)
        model = 0
    }

    companion object {
        internal fun decodeTinyAsrFrame(payload: ByteArray): RecognitionFrame {
            val events = JSONArray(payload.decodeToString())
            var partial = ""
            val committed = mutableListOf<String>()
            fun words(words: JSONArray?): String = if (words == null) "" else (0 until words.length())
                .mapNotNull { words.optJSONObject(it)?.optString("text")?.takeIf(String::isNotBlank) }
                .joinToString(" ")
            for (i in 0 until events.length()) {
                val event = events.optJSONObject(i) ?: continue
                when (event.optString("type")) {
                    "commit" -> words(event.optJSONArray("words")).takeIf(String::isNotBlank)?.let(committed::add)
                    "partial" -> partial = listOf(words(event.optJSONArray("open")), words(event.optJSONArray("tail")))
                        .filter(String::isNotBlank).joinToString(" ")
                    // End-of-turn and partial events never create an observation.
                }
            }
            return RecognitionFrame(partial, if (committed.isEmpty()) emptyList()
                else listOf(SpeechHypothesis(committed.joinToString(" "))))
        }
    }
}
