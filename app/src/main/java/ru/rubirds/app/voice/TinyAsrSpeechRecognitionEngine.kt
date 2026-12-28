package ru.rubirds.app.voice

import android.content.Context
import android.os.Build
import org.json.JSONArray
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.zip.GZIPInputStream

/**
 * Stateful decoder for one TinyASR session.
 *
 * Events from tinyasr_session_push/finish:
 *  - partial: live open/tail text, never a final phrase;
 *  - commit: final words appended to the current phrase;
 *  - eou (p > 0.5): the end-of-turn head says the phrase is finished. The actual commit
 *    for that sentence arrives ~0.2 s later in a following push, so eou alone must NOT
 *    finish the phrase. The phrase ends when the commit that follows a positive eou arrives;
 *  - finish(): flushes all committed/open words into one final phrase.
 */
internal class TinyAsrPhraseAccumulator {
    private val committedParts = mutableListOf<String>()
    private var partialText = ""
    private var eouPending = false
    var lastEouP: Double = -1.0
        private set
    var maxEouP: Double = -1.0
        private set

    val committedText: String
        get() = committedParts.filter { it.isNotBlank() }.joinToString(" ").trim()

    fun accept(payload: ByteArray, flush: Boolean = false): RecognitionFrame {
        val raw = payload.decodeToString().trim().ifBlank { "[]" }
        val events = runCatching { JSONArray(raw) }.getOrElse { JSONArray() }
        var commitThisCall = false
        for (i in 0 until events.length()) {
            val event = events.optJSONObject(i) ?: continue
            when (event.optString("type")) {
                "commit" -> {
                    val text = words(event.optJSONArray("words"))
                    if (text.isNotBlank()) {
                        committedParts += text
                        commitThisCall = true
                    }
                }
                "replace" -> {
                    committedParts.clear()
                    val text = words(event.optJSONArray("words"))
                    if (text.isNotBlank()) committedParts += text
                    commitThisCall = true
                }
                "partial" -> {
                    partialText = joinNonBlank(
                        words(event.optJSONArray("open")),
                        words(event.optJSONArray("tail")),
                    )
                }
                "eou" -> {
                    val p = event.optDouble("p", 0.0)
                    lastEouP = p
                    if (p > maxEouP) maxEouP = p
                    eouPending = p > 0.5
                }
            }
        }

        if (commitThisCall && eouPending) {
            val text = committedText
            val hypotheses = if (text.isBlank()) emptyList() else listOf(SpeechHypothesis(text))
            committedParts.clear()
            partialText = ""
            eouPending = false
            return RecognitionFrame(
                partial = "",
                committedText = text,
                finalHypotheses = hypotheses,
                phraseEnded = true,
                endReason = "tinyasr_eou_commit",
            )
        }

        if (flush) {
            val text = committedText.ifBlank { partialText.trim() }
            val hypotheses = if (text.isBlank()) emptyList() else listOf(SpeechHypothesis(text))
            committedParts.clear()
            partialText = ""
            eouPending = false
            return RecognitionFrame(
                partial = "",
                committedText = text,
                finalHypotheses = hypotheses,
                phraseEnded = true,
                endReason = "tinyasr_finish",
            )
        }

        return RecognitionFrame(partial = partialText, committedText = committedText)
    }

    private fun words(array: JSONArray?): String {
        if (array == null) return ""
        val sb = StringBuilder()
        for (i in 0 until array.length()) {
            val word = array.optJSONObject(i) ?: continue
            val text = word.optString("text")
            if (text.isBlank()) continue
            if (sb.isNotEmpty() && !word.optBoolean("join", false)) sb.append(' ')
            sb.append(text)
        }
        return sb.toString().trim()
    }

    private fun joinNonBlank(a: String, b: String): String =
        listOf(a.trim(), b.trim()).filter { it.isNotBlank() }.joinToString(" ")
}

/** Offline TinyASR engine with a bundled model, Silero VAD, and native libraries. */
class TinyAsrSpeechRecognitionEngine(private val app: Context) : SpeechRecognitionEngine {
    override val engineId = "tinyasr"
    override val modelVersion = "TinyASR API 10 · en-ru-uk · 7a22af6"
    private var model: Long = 0

    private fun assetExists(name: String): Boolean =
        runCatching { app.assets.open(name).use { true } }.getOrDefault(false)

    private fun abiSupported(): Boolean =
        Build.SUPPORTED_ABIS.any { it == "armeabi-v7a" || it == "arm64-v8a" || it == "x86_64" }

    private fun nativeLoads(): Boolean = runCatching {
        TinyAsrNative
        true
    }.getOrDefault(false)

    override fun isAvailable(): Boolean =
        abiSupported() &&
            assetExists("asr/tinyasr/en-ru-uk.tzf.packed") &&
            assetExists("asr/tinyasr/silero_vad.onnx.packed") &&
            nativeLoads()

    override fun availabilityDetails(): String =
        "abis=[${Build.SUPPORTED_ABIS.joinToString(",")}] abiSupported=${abiSupported()} " +
            "nativeLib=${nativeLoads()} " +
            "modelAsset=${assetExists("asr/tinyasr/en-ru-uk.tzf.packed")} " +
            "vadAsset=${assetExists("asr/tinyasr/silero_vad.onnx.packed")} " +
            "modelLoaded=${model != 0L}"

    override fun initialize() {
        if (model != 0L) return
        VoiceDiag.log("MODEL", "TinyASR initialize check: ${availabilityDetails()}")
        check(abiSupported()) { "TinyASR не поддерживается на этом ABI: ${Build.SUPPORTED_ABIS.joinToString()}" }
        check(assetExists("asr/tinyasr/en-ru-uk.tzf.packed") && assetExists("asr/tinyasr/silero_vad.onnx.packed")) {
            "Модель TinyASR отсутствует в APK."
        }
        check(nativeLoads()) { "Нативная библиотека TinyASR не загрузилась." }
        val startNs = System.nanoTime()
        try {
            val modelFile = unpack("en-ru-uk.tzf", "5215d4e6c90b9c119f1267862d83833ba5b6ea9c28c5df4ebefe4265e26f2f53")
            val vadFile = unpack("silero_vad.onnx", "4f4fd094f7d05a852d037c5c190c91fd2c0b87047f4f788da63ad7322e7fbc13")
            val loaded = TinyAsrNative.load(modelFile.absolutePath, vadFile.absolutePath)
            check(loaded != 0L) { "Не удалось открыть модель TinyASR." }
            model = loaded
            VoiceDiag.log(
                "MODEL",
                "TinyASR model loaded in ${(System.nanoTime() - startNs) / 1_000_000}ms " +
                    "model=${modelFile.absolutePath}(${modelFile.length()}) vad=${vadFile.absolutePath}(${vadFile.length()})",
            )
        } catch (err: Throwable) {
            VoiceDiag.log("ERROR", "TinyASR initialize failed: ${err.javaClass.simpleName}: ${err.message}")
            throw IllegalStateException("Не удалось открыть модель TinyASR: ${err.message ?: err.javaClass.simpleName}")
        }
    }

    private fun unpack(name: String, expectedSha256: String): File {
        val dir = File(app.noBackupFilesDir, "tinyasr/7a22af6").apply { mkdirs() }
        val packed = File(dir, "$name.gz.tmp")
        val raw = File(dir, "$name.tmp")
        val final = File(dir, name)
        val marker = File(dir, "$name.sha256")
        if (final.isFile && marker.isFile && marker.readText().trim() == hash(final)) {
            VoiceDiag.log("MODEL", "TinyASR asset cached: $name size=${final.length()}")
            return final
        }
        val startNs = System.nanoTime()
        try {
            app.assets.open("asr/tinyasr/$name.packed").use { input -> packed.outputStream().use { input.copyTo(it) } }
            check(hash(packed) == expectedSha256) { "Проверка модели TinyASR не прошла: $name" }
            GZIPInputStream(packed.inputStream()).use { input ->
                raw.outputStream().use { input.copyTo(it) }
            }
            val decoded = hash(raw)
            Files.move(raw.toPath(), final.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            marker.writeText(decoded)
            VoiceDiag.log(
                "MODEL",
                "TinyASR asset unpacked: $name packed=${packed.length()} unpacked=${final.length()} in ${(System.nanoTime() - startNs) / 1_000_000}ms",
            )
            return final
        } catch (err: Throwable) {
            VoiceDiag.log("ERROR", "TinyASR unpack failed for $name: ${err.javaClass.simpleName}: ${err.message}")
            throw err
        } finally {
            packed.delete()
            raw.delete()
        }
    }

    private fun hash(file: File): String {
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

    override fun open(options: RecognitionOptions): SpeechRecognitionSession {
        check(model != 0L) { "Модель TinyASR не загружена." }
        val handle = TinyAsrNative.open(model)
        check(handle != 0L) { "Не удалось открыть сессию TinyASR." }
        VoiceDiag.log("ASR", "TinyASR session opened")
        return TinyAsrSession(handle)
    }

    override fun close() {
        val current = model
        model = 0
        if (current != 0L) {
            runCatching { TinyAsrNative.closeModel(current) }
            VoiceDiag.log("MODEL", "TinyASR model closed")
        }
    }

    private inner class TinyAsrSession(private var handle: Long) : SpeechRecognitionSession {
        private val accumulator = TinyAsrPhraseAccumulator()
        private var finished = false

        override fun push(samples: ShortArray, size: Int): RecognitionFrame {
            if (finished || handle == 0L) return RecognitionFrame(endReason = "tinyasr_finished")
            val payload = try {
                TinyAsrNative.push(handle, samples, size)
            } catch (err: Throwable) {
                VoiceDiag.log("ERROR", "TinyASR push failed: ${err.javaClass.simpleName}: ${err.message}")
                throw err
            }
            return accumulator.accept(payload, flush = false)
        }

        override fun finish(): RecognitionFrame {
            if (finished) return RecognitionFrame(endReason = "tinyasr_already_finished")
            finished = true
            val h = handle
            if (h == 0L) return RecognitionFrame(endReason = "tinyasr_closed")
            val payload = try {
                TinyAsrNative.finish(h)
            } catch (err: Throwable) {
                VoiceDiag.log("ERROR", "TinyASR finish failed: ${err.javaClass.simpleName}: ${err.message}")
                ByteArray(0)
            }
            return accumulator.accept(payload, flush = true)
        }

        override fun close() {
            val h = handle
            handle = 0L
            if (h != 0L) runCatching { TinyAsrNative.closeSession(h) }
            VoiceDiag.log("ASR", "TinyASR session closed")
        }
    }

    companion object {
        /** Kept for contract tests: decodes one raw event array without session state. */
        internal fun decodeTinyAsrFrame(payload: ByteArray): RecognitionFrame =
            TinyAsrPhraseAccumulator().accept(payload, flush = false)
    }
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
