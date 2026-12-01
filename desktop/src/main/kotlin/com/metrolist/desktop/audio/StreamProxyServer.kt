package com.metrolist.desktop.audio

import com.metrolist.desktop.AppPaths
import com.metrolist.desktop.data.DesktopAudioQuality
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.RandomAccessFile
import java.net.InetAddress
import java.net.InetSocketAddress
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class StreamProxyServer(
    private val resolver: InnerTubeStreamResolver,
    private val qualityProvider: () -> DesktopAudioQuality,
    private val downloadsDirProvider: () -> File,
    private val cacheEnabledProvider: () -> Boolean,
    private val maxCacheSizeMbProvider: () -> Int = { 1024 },
    private val cacheDirProvider: () -> File = { AppPaths.songCacheDir },
    private val onSongCached: (String) -> Unit = {},
) {
    private val httpClient = OkHttpClient.Builder()
        .followRedirects(true)
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .build()

    private val serverExecutor: ExecutorService = Executors.newCachedThreadPool { runnable ->
        Thread(runnable, "miliMusic-stream-proxy").apply { isDaemon = true }
    }

    private val server: HttpServer = HttpServer.create(
        InetSocketAddress(InetAddress.getLoopbackAddress(), 0),
        0,
    ).apply {
        executor = serverExecutor
        createContext("/stream/") { exchange -> handleStream(exchange) }
        start()
    }

    val port: Int get() = server.address.port

    fun streamUrlFor(videoId: String): String = "http://127.0.0.1:$port/stream/$videoId"

    fun findLocalFile(videoId: String): File? {
        val dlDir = downloadsDirProvider()
        val extensions = listOf("webm", "m4a", "opus", "mp3", "mp4", "ogg")
        for (ext in extensions) {
            val f = File(dlDir, "$videoId.$ext")
            if (f.exists() && f.length() > 0L) return f
        }
        val cached = File(cacheDirProvider(), "$videoId.cache")
        if (cached.exists() && cached.length() > 0L) return cached
        return null
    }

    fun enforceCacheLimit() {
        val maxMb = maxCacheSizeMbProvider()
        if (maxMb <= 0) return // 0 or negative = unlimited
        val maxBytes = maxMb.toLong() * 1024L * 1024L
        val dir = cacheDirProvider()
        val files = dir.listFiles { f -> f.isFile && f.name.endsWith(".cache") }?.toList().orEmpty()
        var total = files.sumOf { it.length() }
        if (total <= maxBytes) return
        files.sortedBy { it.lastModified() }.forEach { f ->
            if (total <= maxBytes) return@forEach
            val len = f.length()
            if (f.delete()) {
                total -= len
            }
        }
    }

    fun clearSongCache(): Int {
        val dir = cacheDirProvider()
        var deleted = 0
        dir.listFiles()?.forEach { f ->
            if (f.isFile && f.delete()) deleted++
        }
        return deleted
    }

    private fun isOpenStartRange(rangeHeader: String?): Boolean {
        if (rangeHeader.isNullOrBlank()) return true
        val norm = rangeHeader.trim().lowercase()
        return norm == "bytes=0-"
    }

    private fun isValidVideoId(videoId: String): Boolean =
        videoId.isNotBlank() &&
            !videoId.contains("..") &&
            !videoId.contains('/') &&
            !videoId.contains('\\')

    private fun parseRangeStartEnd(rangeHeader: String?, total: Long): Pair<Long, Long>? {
        if (rangeHeader.isNullOrBlank() || !rangeHeader.startsWith("bytes=", ignoreCase = true) || total <= 0L) return null
        val spec = rangeHeader.substring(6).substringBefore(",").trim()
        val dash = spec.indexOf('-')
        if (dash < 0) return null
        val startPart = spec.substring(0, dash).trim()
        val endPart = spec.substring(dash + 1).trim()
        return if (startPart.isEmpty()) {
            // Suffix range: bytes=-N (last N bytes)
            val suffix = endPart.toLongOrNull() ?: return null
            if (suffix <= 0L) return null
            val start = (total - suffix).coerceAtLeast(0L)
            start to (total - 1)
        } else {
            val start = startPart.toLongOrNull() ?: return null
            val end = if (endPart.isEmpty()) total - 1 else (endPart.toLongOrNull()?.coerceAtMost(total - 1) ?: return null)
            start to end
        }
    }

    private fun handleStream(exchange: HttpExchange) {
        try {
            val videoId = exchange.requestURI.path.removePrefix("/stream/").substringBefore("/")
            if (!isValidVideoId(videoId)) {
                exchange.sendResponseHeaders(400, -1)
                return
            }

            val localFile = findLocalFile(videoId)
            if (localFile != null) {
                serveLocalFile(exchange, localFile)
                return
            }

            val quality = qualityProvider()
            var resolved = runBlocking { resolver.resolve(videoId, quality) }.getOrNull()
            if (resolved == null) {
                exchange.sendResponseHeaders(502, -1)
                return
            }

            val rangeHeader = exchange.requestHeaders.getFirst("Range")
            val openFromZero = isOpenStartRange(rangeHeader)
            val totalKnown = resolved.contentLengthBytes ?: 0L
            if ((resolved.requireBoundedRange || resolved.useRangeChunks) && totalKnown > 0L) {
                val parsedRange = parseRangeStartEnd(rangeHeader, totalKnown)
                if (rangeHeader != null && parsedRange != null) {
                    val (reqStart, reqEnd) = parsedRange
                    if (reqStart < 0L || reqStart >= totalKnown || reqEnd < reqStart) {
                        exchange.responseHeaders.set("Content-Range", "bytes */$totalKnown")
                        exchange.sendResponseHeaders(416, -1)
                        return
                    }
                    streamChunkedUpstream(
                        exchange = exchange,
                        videoId = videoId,
                        quality = quality,
                        initial = resolved,
                        rangeStart = reqStart,
                        rangeEnd = reqEnd,
                        sendAs206 = true,
                    )
                    return
                } else if (openFromZero) {
                    streamChunkedUpstream(
                        exchange = exchange,
                        videoId = videoId,
                        quality = quality,
                        initial = resolved,
                        rangeStart = 0L,
                        rangeEnd = totalKnown - 1,
                        sendAs206 = rangeHeader != null,
                    )
                    return
                }
            }

            var response = openUpstream(resolved, rangeHeader)
            if (response.code == 403 || response.code == 410) {
                response.close()
                resolved = refreshStream(videoId, quality, resolved.clientName) ?: run {
                    exchange.sendResponseHeaders(502, -1)
                    return
                }
                response = openUpstream(resolved, rangeHeader)
            }

            response.use { upstream ->
                val status = upstream.code
                val contentType = upstream.header("Content-Type") ?: resolved.mimeType
                val contentRange = upstream.header("Content-Range")
                val acceptRanges = upstream.header("Accept-Ranges") ?: "bytes"
                val contentLength = upstream.body.contentLength()
                val isHead = exchange.requestMethod.equals("HEAD", ignoreCase = true)

                exchange.responseHeaders.set("Content-Type", contentType)
                exchange.responseHeaders.set("Accept-Ranges", acceptRanges)
                if (contentRange != null) exchange.responseHeaders.set("Content-Range", contentRange)

                if (isHead) {
                    if (contentLength > 0L) exchange.responseHeaders.set("Content-Length", contentLength.toString())
                    exchange.sendResponseHeaders(status, -1)
                    return
                }

                val responseLength = if (contentLength > 0L) contentLength else 0L
                exchange.sendResponseHeaders(status, responseLength)

                val isFullDownload = (status == 200 || (status == 206 && openFromZero)) && cacheEnabledProvider()
                val cacheDir = cacheDirProvider().apply { mkdirs() }
                val cacheTemp = if (isFullDownload) File(cacheDir, "$videoId.${System.nanoTime()}.part") else null
                val cacheFinal = if (isFullDownload) File(cacheDir, "$videoId.cache") else null
                val cacheOut = cacheTemp?.outputStream()?.buffered()

                try {
                    val bodyStream = upstream.body.byteStream()
                    val buffer = ByteArray(32 * 1024)
                    while (true) {
                        val read = bodyStream.read(buffer)
                        if (read == -1) break
                        exchange.responseBody.write(buffer, 0, read)
                        cacheOut?.write(buffer, 0, read)
                    }
                    cacheOut?.flush()
                    cacheOut?.close()
                    if (cacheTemp != null && cacheFinal != null && cacheTemp.exists() && cacheTemp.length() > 0L) {
                        val expectedLen = resolved.contentLengthBytes ?: contentLength
                        if (expectedLen <= 0L || cacheTemp.length() >= expectedLen) {
                            if (replaceFile(cacheTemp, cacheFinal)) {
                                runCatching { onSongCached(videoId) }
                                runCatching { enforceCacheLimit() }
                            }
                        } else {
                            cacheTemp.delete()
                        }
                    }
                } catch (_: Throwable) {
                    runCatching { cacheOut?.close() }
                    cacheTemp?.delete()
                }
            }
        } catch (_: Throwable) {
            runCatching { exchange.sendResponseHeaders(500, -1) }
        } finally {
            runCatching { exchange.close() }
        }
    }

    private fun refreshStream(videoId: String, quality: DesktopAudioQuality, failedClient: String): ResolvedStream? {
        resolver.markClientFailed(videoId, failedClient)
        runBlocking { resolver.refreshAfterRejection() }
        return runBlocking { resolver.resolve(videoId, quality, forceRefresh = true) }.getOrNull()
    }

    private fun streamChunkedUpstream(
        exchange: HttpExchange,
        videoId: String,
        quality: DesktopAudioQuality,
        initial: ResolvedStream,
        rangeStart: Long = 0L,
        rangeEnd: Long = (initial.contentLengthBytes ?: 1L) - 1,
        sendAs206: Boolean = false,
    ) {
        var resolved = initial
        var total = resolved.contentLengthBytes ?: return
        var effectiveStart = rangeStart.coerceIn(0L, (total - 1).coerceAtLeast(0L))
        var effectiveEnd = rangeEnd.coerceIn(effectiveStart, (total - 1).coerceAtLeast(effectiveStart))
        var chunkSize = if (resolved.rangeChunkSizeBytes > 0L) resolved.rangeChunkSizeBytes else 8L * 1024L * 1024L

        if (exchange.requestMethod.equals("HEAD", ignoreCase = true)) {
            val headLen = effectiveEnd - effectiveStart + 1
            exchange.responseHeaders.set("Content-Type", resolved.mimeType)
            exchange.responseHeaders.set("Accept-Ranges", "bytes")
            exchange.responseHeaders.set("Content-Length", headLen.toString())
            if (sendAs206) {
                exchange.responseHeaders.set("Content-Range", "bytes $effectiveStart-$effectiveEnd/$total")
                exchange.sendResponseHeaders(206, -1)
            } else {
                exchange.sendResponseHeaders(200, -1)
            }
            return
        }

        // Open first chunk before committing headers so 403/410 can trigger stream refresh.
        var firstEnd = minOf(effectiveStart + chunkSize - 1, effectiveEnd)
        var firstResp = openUpstream(resolved, "bytes=$effectiveStart-$firstEnd")
        if (firstResp.code == 403 || firstResp.code == 410) {
            firstResp.close()
            resolved = refreshStream(videoId, quality, resolved.clientName) ?: run {
                exchange.sendResponseHeaders(502, -1)
                return
            }
            total = resolved.contentLengthBytes ?: run {
                exchange.sendResponseHeaders(502, -1)
                return
            }
            effectiveStart = rangeStart.coerceIn(0L, (total - 1).coerceAtLeast(0L))
            effectiveEnd = rangeEnd.coerceIn(effectiveStart, (total - 1).coerceAtLeast(effectiveStart))
            chunkSize = if (resolved.rangeChunkSizeBytes > 0L) resolved.rangeChunkSizeBytes else 8L * 1024L * 1024L
            firstEnd = minOf(effectiveStart + chunkSize - 1, effectiveEnd)
            firstResp = openUpstream(resolved, "bytes=$effectiveStart-$firstEnd")
        }

        if (!firstResp.isSuccessful) {
            val code = firstResp.code
            firstResp.close()
            exchange.sendResponseHeaders(code, -1)
            return
        }

        val responseLength = effectiveEnd - effectiveStart + 1
        exchange.responseHeaders.set("Content-Type", resolved.mimeType)
        exchange.responseHeaders.set("Accept-Ranges", "bytes")
        if (sendAs206) {
            exchange.responseHeaders.set("Content-Range", "bytes $effectiveStart-$effectiveEnd/$total")
            exchange.sendResponseHeaders(206, responseLength)
        } else {
            exchange.sendResponseHeaders(200, responseLength)
        }

        val canCacheFull = cacheEnabledProvider() && effectiveStart == 0L && effectiveEnd == total - 1
        val cacheDir = cacheDirProvider().apply { mkdirs() }
        val cacheTemp = if (canCacheFull) File(cacheDir, "${resolved.videoId}.${System.nanoTime()}.part") else null
        val cacheFinal = if (canCacheFull) File(cacheDir, "${resolved.videoId}.cache") else null
        val cacheOut = cacheTemp?.outputStream()?.buffered()

        try {
            var offset = effectiveStart
            val buf = ByteArray(32 * 1024)
            firstResp.use { resp ->
                val input = resp.body.byteStream()
                while (true) {
                    val read = input.read(buf)
                    if (read == -1) break
                    exchange.responseBody.write(buf, 0, read)
                    cacheOut?.write(buf, 0, read)
                    offset += read
                }
            }
            while (offset <= effectiveEnd) {
                val end = minOf(offset + chunkSize - 1, effectiveEnd)
                openUpstream(resolved, "bytes=$offset-$end").use { resp ->
                    if (!resp.isSuccessful) error("HTTP ${resp.code} chunking stream")
                    val input = resp.body.byteStream()
                    while (true) {
                        val read = input.read(buf)
                        if (read == -1) break
                        exchange.responseBody.write(buf, 0, read)
                        cacheOut?.write(buf, 0, read)
                        offset += read
                    }
                }
            }
            cacheOut?.flush()
            cacheOut?.close()
            if (cacheTemp != null && cacheFinal != null && cacheTemp.exists() && cacheTemp.length() == total) {
                if (replaceFile(cacheTemp, cacheFinal)) {
                    runCatching { onSongCached(resolved.videoId) }
                    runCatching { enforceCacheLimit() }
                }
            }
        } catch (_: Throwable) {
            runCatching { cacheOut?.close() }
            cacheTemp?.delete()
        }
    }

    private fun replaceFile(source: File, target: File): Boolean =
        runCatching {
            Files.move(source.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
            true
        }.getOrElse {
            source.delete()
            false
        }

    private fun openUpstream(resolved: ResolvedStream, rangeHeader: String?): okhttp3.Response {
        val reqBuilder = Request.Builder().url(resolved.url)
        resolved.headers.forEach { (k, v) -> reqBuilder.header(k, v) }
        if (rangeHeader != null) {
            reqBuilder.header("Range", rangeHeader)
        } else if ((resolved.requireBoundedRange || resolved.useRangeChunks) && resolved.rangeChunkSizeBytes > 0L) {
            val end = (resolved.rangeChunkSizeBytes - 1).coerceAtLeast(0L)
            reqBuilder.header("Range", "bytes=0-$end")
        }
        return httpClient.newCall(reqBuilder.build()).execute()
    }

    private fun serveLocalFile(exchange: HttpExchange, file: File) {
        val total = file.length()
        val range = exchange.requestHeaders.getFirst("Range")
        val isHead = exchange.requestMethod.equals("HEAD", ignoreCase = true)
        val contentType = detectMimeType(file)
        exchange.responseHeaders.set("Content-Type", contentType)
        exchange.responseHeaders.set("Accept-Ranges", "bytes")

        if (range != null && range.startsWith("bytes=", ignoreCase = true)) {
            if (total <= 0L) {
                exchange.responseHeaders.set("Content-Range", "bytes */0")
                exchange.sendResponseHeaders(416, -1)
                return
            }
            val parsed = parseRangeStartEnd(range, total)
            if (parsed == null) {
                exchange.responseHeaders.set("Content-Range", "bytes */$total")
                exchange.sendResponseHeaders(416, -1)
                return
            }
            val (start, end) = parsed
            if (start < 0L || start >= total || end < start) {
                exchange.responseHeaders.set("Content-Range", "bytes */$total")
                exchange.sendResponseHeaders(416, -1)
                return
            }
            val len = end - start + 1
            exchange.responseHeaders.set("Content-Range", "bytes $start-$end/$total")
            if (isHead) {
                exchange.responseHeaders.set("Content-Length", len.toString())
                exchange.sendResponseHeaders(206, -1)
                return
            }
            exchange.sendResponseHeaders(206, len)
            RandomAccessFile(file, "r").use { raf ->
                raf.seek(start)
                val buf = ByteArray(32 * 1024)
                var remaining = len
                while (remaining > 0L) {
                    val read = raf.read(buf, 0, minOf(buf.size.toLong(), remaining).toInt())
                    if (read == -1) break
                    exchange.responseBody.write(buf, 0, read)
                    remaining -= read
                }
            }
        } else {
            if (isHead) {
                exchange.responseHeaders.set("Content-Length", total.toString())
                exchange.sendResponseHeaders(200, -1)
                return
            }
            exchange.sendResponseHeaders(200, total)
            file.inputStream().buffered().use { it.copyTo(exchange.responseBody) }
        }
    }

    fun close() {
        runCatching { server.stop(0) }
        runCatching { serverExecutor.shutdownNow() }
        runCatching { httpClient.dispatcher.cancelAll() }
        runCatching { httpClient.dispatcher.executorService.shutdownNow() }
        runCatching { httpClient.connectionPool.evictAll() }
    }

    companion object {
        fun detectMimeType(file: File): String {
            return when (file.extension.lowercase()) {
                "m4a", "mp4" -> "audio/mp4"
                "mp3" -> "audio/mpeg"
                "ogg", "opus" -> "audio/ogg"
                "flac" -> "audio/flac"
                "webm" -> "audio/webm"
                else -> sniffMagicMime(file)
            }
        }

        private fun sniffMagicMime(file: File): String {
            val header = ByteArray(12)
            val n = runCatching { file.inputStream().use { it.read(header) } }.getOrDefault(0)
            if (n >= 8 && header[4] == 'f'.code.toByte() && header[5] == 't'.code.toByte() &&
                header[6] == 'y'.code.toByte() && header[7] == 'p'.code.toByte()
            ) return "audio/mp4"
            if (n >= 4 && header[0] == 'O'.code.toByte() && header[1] == 'g'.code.toByte() &&
                header[2] == 'g'.code.toByte() && header[3] == 'S'.code.toByte()
            ) return "audio/ogg"
            if (n >= 4 && header[0] == 'f'.code.toByte() && header[1] == 'L'.code.toByte() &&
                header[2] == 'a'.code.toByte() && header[3] == 'C'.code.toByte()
            ) return "audio/flac"
            if (n >= 3 && header[0] == 'I'.code.toByte() && header[1] == 'D'.code.toByte() && header[2] == '3'.code.toByte()) {
                return "audio/mpeg"
            }
            if (n >= 2 && (header[0].toInt() and 0xFF) == 0xFF && (header[1].toInt() and 0xE0) == 0xE0) {
                return "audio/mpeg"
            }
            return "audio/webm"
        }

        fun directorySizeBytes(dir: File): Long =
            if (!dir.exists()) 0L else dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
    }
}
