package ru.rubirds.app.voice

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.zip.ZipInputStream

sealed class VoiceModelDownloadState {
    object NotInstalled : VoiceModelDownloadState()
    data class Downloading(val percent: Int, val bytesDone: Long, val bytesTotal: Long) : VoiceModelDownloadState()
    object Verifying : VoiceModelDownloadState()
    object Unpacking : VoiceModelDownloadState()
    data class Installed(val sizeBytes: Long) : VoiceModelDownloadState()
    data class Error(val message: String) : VoiceModelDownloadState()
}

/**
 * Manages optional on-demand download of the offline Vosk Russian model
 * into internal app storage (context.filesDir/vosk/model-ru/).
 *
 * - Requires NO extra storage permissions.
 * - Survives APK updates and is never evicted as cache.
 * - Verifies SHA-256 integrity and guards against zip-slip paths before atomic swap.
 */
object VoiceModelManager {

    const val MODEL_URL = "https://www.ru-birds.ru/mobile/models/vosk-model-small-ru-0.22.zip"
    const val EXPECTED_SIZE_BYTES = 46_221_547L
    const val EXPECTED_SHA256 = "8bb5fdc3ec4d3e76204c2889aa0389daa73e1b30758ecc81abe0e1095106bcb8"

    private val _state = MutableStateFlow<VoiceModelDownloadState>(VoiceModelDownloadState.NotInstalled)
    val state: StateFlow<VoiceModelDownloadState> = _state.asStateFlow()

    fun baseDir(context: Context): File = File(context.filesDir, "vosk")

    fun modelDir(context: Context): File = File(baseDir(context), "model-ru")

    fun isInstalled(context: Context): Boolean {
        val dir = modelDir(context)
        return dir.isDirectory && File(dir, "am/final.mdl").isFile && File(dir, "graph/Gr.fst").isFile
    }

    fun installedSizeBytes(context: Context): Long {
        val dir = modelDir(context)
        if (!dir.isDirectory) return 0L
        return dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
    }

    fun refreshState(context: Context) {
        val cur = _state.value
        if (cur is VoiceModelDownloadState.Downloading ||
            cur is VoiceModelDownloadState.Verifying ||
            cur is VoiceModelDownloadState.Unpacking
        ) return
        _state.value = if (isInstalled(context)) {
            VoiceModelDownloadState.Installed(installedSizeBytes(context))
        } else {
            VoiceModelDownloadState.NotInstalled
        }
    }

    suspend fun downloadAndInstall(context: Context): Boolean = withContext(Dispatchers.IO) {
        val root = baseDir(context).apply { mkdirs() }
        val partZip = File(root, "model-ru.zip.part")
        val tmpExtract = File(root, "model-ru.tmp")
        val finalDir = modelDir(context)

        try {
            partZip.delete()
            tmpExtract.deleteRecursively()

            val conn = (URL(MODEL_URL).openConnection() as HttpURLConnection).apply {
                connectTimeout = 20_000
                readTimeout = 30_000
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", "RU-BIRDS-Android")
            }
            val code = conn.responseCode
            if (code !in 200..299) {
                throw IllegalStateException("Сервер вернул ошибку HTTP $code")
            }
            val total = conn.contentLengthLong.takeIf { it > 0 } ?: EXPECTED_SIZE_BYTES
            var downloaded = 0L
            val md = MessageDigest.getInstance("SHA-256")
            var lastReportedPct = -1

            conn.inputStream.use { input ->
                FileOutputStream(partZip).use { output ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n <= 0) break
                        output.write(buf, 0, n)
                        md.update(buf, 0, n)
                        downloaded += n
                        val pct = ((downloaded * 100) / total).toInt().coerceIn(0, 100)
                        if (pct != lastReportedPct) {
                            lastReportedPct = pct
                            _state.value = VoiceModelDownloadState.Downloading(pct, downloaded, total)
                        }
                    }
                }
            }
            conn.disconnect()

            _state.value = VoiceModelDownloadState.Verifying
            val sha = md.digest().joinToString("") { "%02x".format(it) }
            if (sha != EXPECTED_SHA256) {
                throw IllegalStateException("Контрольная сумма модели не совпала. Попробуйте скачать снова.")
            }

            _state.value = VoiceModelDownloadState.Unpacking
            tmpExtract.mkdirs()
            val canonicalRoot = tmpExtract.canonicalPath + File.separator
            ZipInputStream(partZip.inputStream().buffered()).use { zis ->
                val buf = ByteArray(64 * 1024)
                while (true) {
                    val entry = zis.nextEntry ?: break
                    val outFile = File(tmpExtract, entry.name)
                    if (!outFile.canonicalPath.startsWith(canonicalRoot)) {
                        throw SecurityException("Некорректный путь в архиве модели: ${entry.name}")
                    }
                    if (entry.isDirectory) {
                        outFile.mkdirs()
                    } else {
                        outFile.parentFile?.mkdirs()
                        FileOutputStream(outFile).use { fos ->
                            while (true) {
                                val r = zis.read(buf)
                                if (r <= 0) break
                                fos.write(buf, 0, r)
                            }
                        }
                    }
                    zis.closeEntry()
                }
            }

            val unpackedModel = File(tmpExtract, "model-ru")
            if (!unpackedModel.isDirectory || !File(unpackedModel, "am/final.mdl").isFile) {
                throw IllegalStateException("Архив модели повреждён (нет am/final.mdl)")
            }

            if (finalDir.exists()) finalDir.deleteRecursively()
            if (!unpackedModel.renameTo(finalDir)) {
                unpackedModel.copyRecursively(finalDir, overwrite = true)
            }
            tmpExtract.deleteRecursively()
            partZip.delete()

            _state.value = VoiceModelDownloadState.Installed(installedSizeBytes(context))
            true
        } catch (e: Exception) {
            partZip.delete()
            tmpExtract.deleteRecursively()
            _state.value = VoiceModelDownloadState.Error(e.localizedMessage ?: "Ошибка загрузки модели")
            false
        }
    }

    suspend fun deleteModel(context: Context) = withContext(Dispatchers.IO) {
        modelDir(context).deleteRecursively()
        _state.value = VoiceModelDownloadState.NotInstalled
    }
}
