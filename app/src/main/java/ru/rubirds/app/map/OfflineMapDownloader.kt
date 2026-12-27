package ru.rubirds.app.map

import android.content.Context
import kotlinx.coroutines.*
import okhttp3.OkHttpClient
import okhttp3.Request
import org.osmdroid.config.Configuration
import org.osmdroid.tileprovider.modules.SqlTileWriter
import org.osmdroid.tileprovider.tilesource.TileSourceFactory
import org.osmdroid.util.MapTileIndex
import ru.rubirds.app.data.local.OfflineMapDao
import ru.rubirds.app.data.local.OfflineMapRegionEntity
import ru.rubirds.app.data.local.OfflineMapStatus
import ru.rubirds.app.data.repository.OfflineRegionPresets
import java.io.ByteArrayInputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlin.math.floor

class OfflineMapDownloader(
    private val context: Context,
    private val dao: OfflineMapDao,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val jobs = ConcurrentHashMap<String, Job>()

    private val client = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .build()

    fun configureOsmDroid() {
        val cfg = Configuration.getInstance()
        cfg.userAgentValue = "RU-BIRDS-Android/1.0 (https://www.ru-birds.ru)"
        cfg.osmdroidBasePath = context.filesDir
        cfg.osmdroidTileCache = context.filesDir.resolve("osmdroid_tiles").apply { mkdirs() }
        // Generous offline disk cache (up to 1.2 GB)
        cfg.tileFileSystemCacheMaxBytes = 1200L * 1024L * 1024L
        cfg.tileFileSystemCacheTrimBytes = 1050L * 1024L * 1024L
    }

    fun startDownload(regionId: String) {
        if (jobs[regionId]?.isActive == true) return
        val job = scope.launch {
            val region = dao.getById(regionId) ?: return@launch
            val restoreOnCancel = if (region.status == OfflineMapStatus.READY.name) {
                region
            } else {
                region.copy(
                    status = OfflineMapStatus.IDLE.name,
                    downloadedTiles = 0,
                    sizeBytes = 0L,
                )
            }
            configureOsmDroid()
            val tiles = enumerateTiles(region)
            dao.upsert(
                region.copy(
                    estimatedTiles = tiles.size,
                    downloadedTiles = 0,
                    sizeBytes = 0L,
                    status = OfflineMapStatus.DOWNLOADING.name,
                    updatedAt = System.currentTimeMillis(),
                )
            )

            val writer = SqlTileWriter()
            val source = TileSourceFactory.MAPNIK
            var done = 0
            var totalBytes = 0L
            var failures = 0
            val expiry = System.currentTimeMillis() + 90L * 24L * 3600L * 1000L

            try {
                for (chunk in tiles.chunked(4)) {
                    ensureActive()
                    val results = chunk.map { (z, x, y) ->
                        async {
                            ensureActive()
                            val idx = MapTileIndex.getTileIndex(z, x, y)
                            if (writer.exists(source, idx)) {
                                return@async 0L
                            }
                            val url = source.getTileURLString(idx)
                            val req = Request.Builder()
                                .url(url)
                                .tag(regionId)
                                .header("User-Agent", "RU-BIRDS-Android/1.0 (https://www.ru-birds.ru)")
                                .build()
                            runCatching {
                                client.newCall(req).execute().use { resp ->
                                    if (!resp.isSuccessful) return@use -1L
                                    val bytes = resp.body?.bytes() ?: return@use -1L
                                    writer.saveFile(source, idx, ByteArrayInputStream(bytes), expiry)
                                    bytes.size.toLong()
                                }
                            }.getOrDefault(-1L)
                        }
                    }.awaitAll()

                    ensureActive()
                    for (sz in results) {
                        done++
                        if (sz >= 0L) totalBytes += sz else failures++
                    }
                    if (done % 24 == 0 || done == tiles.size) {
                        dao.upsert(
                            region.copy(
                                estimatedTiles = tiles.size,
                                downloadedTiles = done,
                                sizeBytes = totalBytes,
                                status = OfflineMapStatus.DOWNLOADING.name,
                                updatedAt = System.currentTimeMillis(),
                            )
                        )
                    }
                }
                val finalStatus = if (failures > tiles.size / 3) OfflineMapStatus.ERROR else OfflineMapStatus.READY
                dao.upsert(
                    region.copy(
                        estimatedTiles = tiles.size,
                        downloadedTiles = done,
                        sizeBytes = totalBytes,
                        status = finalStatus.name,
                        updatedAt = System.currentTimeMillis(),
                    )
                )
            } catch (_: CancellationException) {
                withContext(NonCancellable) {
                    dao.upsert(
                        restoreOnCancel.copy(
                            updatedAt = System.currentTimeMillis(),
                        )
                    )
                }
            } catch (_: Exception) {
                withContext(NonCancellable) {
                    dao.upsert(
                        region.copy(
                            status = OfflineMapStatus.ERROR.name,
                            downloadedTiles = done,
                            sizeBytes = totalBytes,
                            updatedAt = System.currentTimeMillis(),
                        )
                    )
                }
            } finally {
                val selfJob = coroutineContext[Job]
                if (selfJob != null) {
                    jobs.remove(regionId, selfJob)
                }
                runCatching { writer.onDetach() }
            }
        }
        jobs[regionId] = job
    }

    fun cancelDownload(regionId: String) {
        val activeJob = jobs.remove(regionId)
        for (call in client.dispatcher.queuedCalls()) {
            if (call.request().tag() == regionId) call.cancel()
        }
        for (call in client.dispatcher.runningCalls()) {
            if (call.request().tag() == regionId) call.cancel()
        }
        if (activeJob != null) {
            activeJob.cancel()
        } else {
            scope.launch {
                val region = dao.getById(regionId) ?: return@launch
                if (region.status == OfflineMapStatus.DOWNLOADING.name) {
                    dao.upsert(
                        region.copy(
                            status = OfflineMapStatus.IDLE.name,
                            downloadedTiles = 0,
                            sizeBytes = 0L,
                            updatedAt = System.currentTimeMillis(),
                        )
                    )
                }
            }
        }
    }

    fun cancelAllDownloads() {
        val ids = jobs.keys.toList()
        ids.forEach { cancelDownload(it) }
    }

    fun resetStaleDownloads() {
        scope.launch {
            val all = dao.getAll()
            for (region in all) {
                if (region.status == OfflineMapStatus.DOWNLOADING.name && jobs[region.id]?.isActive != true) {
                    dao.upsert(
                        region.copy(
                            status = OfflineMapStatus.IDLE.name,
                            downloadedTiles = 0,
                            sizeBytes = 0L,
                            updatedAt = System.currentTimeMillis(),
                        )
                    )
                }
            }
        }
    }

    suspend fun removeRegion(regionId: String) {
        cancelDownload(regionId)
        val region = dao.getById(regionId) ?: return
        withContext(Dispatchers.IO) {
            dao.upsert(
                region.copy(
                    downloadedTiles = 0,
                    sizeBytes = 0L,
                    status = OfflineMapStatus.IDLE.name,
                    updatedAt = System.currentTimeMillis(),
                )
            )
        }
    }

    fun clearAllTileCache(): Long {
        val dir = Configuration.getInstance().osmdroidTileCache ?: return 0L
        val before = dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
        dir.deleteRecursively()
        dir.mkdirs()
        return before
    }

    fun cacheSizeBytes(): Long {
        val dir = Configuration.getInstance().osmdroidTileCache ?: return 0L
        return dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
    }

    private fun enumerateTiles(r: OfflineMapRegionEntity): List<Triple<Int, Int, Int>> {
        val list = ArrayList<Triple<Int, Int, Int>>(r.estimatedTiles.coerceAtLeast(16))
        for (z in r.minZoom..r.maxZoom) {
            val n = 1 shl z
            val xMin = floor((r.west + 180.0) / 360.0 * n).toInt().coerceIn(0, n - 1)
            val xMax = floor((r.east + 180.0) / 360.0 * n).toInt().coerceIn(0, n - 1)
            val yMin = OfflineRegionPresets.latToTileY(r.north, z).coerceIn(0, n - 1)
            val yMax = OfflineRegionPresets.latToTileY(r.south, z).coerceIn(0, n - 1)
            for (x in xMin..xMax) {
                for (y in yMin..yMax) {
                    list += Triple(z, x, y)
                }
            }
        }
        return list
    }
}
