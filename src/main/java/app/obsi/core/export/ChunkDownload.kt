package app.obsi.core.export

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.coroutineContext

/**
 * Downloads a big file (a video or audio stream) in ranged pieces, `Range: bytes=a-b`, about 10 MB each (like
 * yt-dlp's `http_chunk_size`), a few at once, each piece retried on its own. Made for YouTube stream links, which
 * slow down or refuse one long request, and for any server that drops big downloads half way.
 *
 * - A piece that fails is tried again from where it stopped, with a growing wait ([retries] times).
 * - A 403 or 410 (an expired link) asks [Source.refresh] once for a fresh link, then goes on.
 * - A server that ignores ranges (answers 200) is read in one go instead.
 * - A download that stopped (cancelled, no signal, the app closed) resumes from the pieces already on disk: they
 *   are kept in `<dest>.part` with a list of finished pieces beside it. Call [discard] to throw them away.
 * - Cancelling the coroutine stops at once: open requests are cancelled, not waited for.
 *
 * ```
 * val file = File(context.cacheDir, "video.mp4")
 * ChunkDownload.download(ChunkDownload.client, ChunkDownload.Source(streamUrl, mapOf("User-Agent" to ua)) { freshUrl() }, file) { done, total ->
 *     progress(done.toFloat() / total)
 * }
 * ```
 * The pure part ([ranges]) and the whole download (against a local server) are tested on the computer.
 */
object ChunkDownload {
    /** The usual piece size: 10 MB. */
    const val CHUNK = 10L * 1024 * 1024

    /** How many pieces download at once by default. More is faster on a good line, but servers may slow each one. */
    const val PARALLEL = 3

    /** One piece of the file: bytes [start] to [end], both included. [index] counts from 0. */
    data class Piece(val index: Int, val start: Long, val end: Long) {
        val size: Long get() = end - start + 1
    }

    /**
     * Where to download from. [headers] go on every request (a User-Agent, a Referer). [refresh] gives a fresh link
     * when the old one expires (403 or 410); null when there is no way to get one.
     */
    class Source(val url: String, val headers: Map<String, String> = emptyMap(), val refresh: (suspend () -> String?)? = null)

    /** The download stopped for good. [code] is the HTTP status when the server refused, else null. */
    class Failed(message: String, val code: Int? = null, cause: Throwable? = null) : IOException(message, cause)

    /** A client with sensible waits for big downloads. Share it; it keeps connections open between pieces. */
    val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(40, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .build()
    }

    /**
     * The pieces of a file of [total] bytes, [chunk] bytes each (the last one shorter). Empty for a size of 0 or less.
     * `ranges(25, 10)` is `0-9, 10-19, 20-24`.
     */
    fun ranges(total: Long, chunk: Long = CHUNK): List<Piece> {
        if (total <= 0) return emptyList()
        val c = chunk.coerceAtLeast(1)
        val n = ((total + c - 1) / c).toInt()
        return List(n) { i -> Piece(i, i * c, minOf(total, (i + 1) * c) - 1) }
    }

    /** The total size from a `Content-Range: bytes 0-9/12345` header, or null when it has none (or `*`). */
    fun totalOf(contentRange: String?): Long? = contentRange?.substringAfterLast('/')?.trim()?.toLongOrNull()?.takeIf { it >= 0 }

    /** The first byte from a `Content-Range: bytes 100-199/12345` header, or null. */
    fun startOf(contentRange: String?): Long? = contentRange?.trim()?.removePrefix("bytes")?.trim()?.substringBefore('-')?.trim()?.toLongOrNull()

    /** Throws away a stopped download's pieces for [dest]. */
    fun discard(dest: File) {
        part(dest).delete()
        doneList(dest).delete()
    }

    private fun part(dest: File) = File(dest.path + ".part")
    private fun doneList(dest: File) = File(dest.path + ".part.done")

    /**
     * Downloads [source] into [dest] (replaced when there) and returns its size in bytes. [progress] gets the bytes
     * done and the total, at most about every half percent, from a download thread. Throws [Failed] when the server
     * refuses or keeps failing, and CancellationException when cancelled (the pieces stay, to resume).
     */
    suspend fun download(
        http: OkHttpClient,
        source: Source,
        dest: File,
        chunk: Long = CHUNK,
        parallel: Int = PARALLEL,
        retries: Int = 4,
        progress: (done: Long, total: Long) -> Unit = { _, _ -> },
    ): Long = withContext(Dispatchers.IO) {
        dest.parentFile?.mkdirs()
        val state = State(source)
        val partFile = part(dest)
        val listFile = doneList(dest)

        // What a stopped download left: the total on the first line, then the finished pieces.
        val saved = runCatching { listFile.readLines() }.getOrDefault(emptyList())
        val savedTotal = saved.firstOrNull()?.toLongOrNull()
        val savedDone = saved.drop(1).mapNotNull { it.trim().toIntOrNull() }.toMutableSet()
        val resume = savedTotal != null && partFile.exists() && savedDone.isNotEmpty()

        // The first request learns the size. When starting fresh it is the whole first piece; resuming, one byte.
        val probeEnd = if (resume) 0L else chunk - 1
        val first = withRetry(state, retries) { url -> probe(http, url, source.headers, probeEnd, partFile, resume) }
        if (first.whole) {
            // The server ignored the range and sent everything: that is the file.
            progress(first.bytes, first.bytes)
            listFile.delete()
            return@withContext finish(partFile, dest, first.bytes)
        }
        val total = first.total
        if (total == 0L) { partFile.delete(); partFile.createNewFile(); listFile.delete(); return@withContext finish(partFile, dest, 0) }
        if (resume && savedTotal != total) {
            // The file on the server is not the one we stopped on: start again.
            savedDone.clear()
            partFile.delete()
        }

        val pieces = ranges(total, chunk)
        val done = AtomicLong(0)
        val shown = AtomicLong(-1)
        fun tell() {
            val d = done.get()
            val step = (total / 200).coerceAtLeast(1)
            val last = shown.get()
            if (d >= total || last < 0 || d - last >= step) { shown.set(d); progress(d.coerceAtMost(total), total) }
        }

        RandomAccessFile(partFile, "rw").use { raf ->
            if (raf.length() != total) raf.setLength(total)
            val ch = raf.channel
            val list = Mutex()
            suspend fun markDone(i: Int) = list.withLock {
                savedDone += i
                listFile.writeText(buildString { append(total).append('\n'); savedDone.sorted().forEach { append(it).append('\n') } })
            }
            if (!resume || savedTotal != total) listFile.writeText("$total\n")

            // The probe's bytes are the first piece, when it was asked for whole.
            if (!resume && first.bytes > 0) {
                ch.force(false)
                if (first.bytes >= pieces[0].size) { markDone(0); done.addAndGet(pieces[0].size) }
            }
            pieces.filter { it.index in savedDone }.forEach { done.addAndGet(it.size) }
            tell()

            val todo = pieces.filter { it.index !in savedDone }
            val next = AtomicInteger(0)
            coroutineScope {
                repeat(parallel.coerceIn(1, 8).coerceAtMost(todo.size.coerceAtLeast(1))) {
                    launch {
                        while (true) {
                            val p = todo.getOrNull(next.getAndIncrement()) ?: break
                            var at = p.start
                            withRetry(state, retries) { url ->
                                // A retry goes on from the last byte written, not from the piece's start.
                                fetch(http, url, source.headers, at, p.end, ch) { n -> at += n; done.addAndGet(n.toLong()); tell() }
                                if (at <= p.end) throw IOException("piece ${p.index} stopped at $at of ${p.end}")
                            }
                            markDone(p.index)
                        }
                    }
                }
            }
            ch.force(false)
        }
        progress(total, total)
        listFile.delete()
        finish(partFile, dest, total)
    }

    private fun finish(part: File, dest: File, size: Long): Long {
        if (part.length() != size) throw Failed("The download came out the wrong size (${part.length()} of $size bytes).")
        if (dest.exists() && !dest.delete()) throw Failed("Could not replace ${dest.name}.")
        if (!part.renameTo(dest)) {
            part.copyTo(dest, overwrite = true); part.delete()
        }
        return size
    }

    /** The link in use, shared by every piece, and whether it has been refreshed yet. */
    private class State(source: Source) {
        @Volatile var url: String = source.url
        val refresh = source.refresh
        val lock = Mutex()
        @Volatile var refreshed = 0
    }

    private class HttpError(val code: Int) : IOException("HTTP $code")

    /**
     * Runs [block] with the current link, trying again on network errors and server errors (5xx, 429) with a growing
     * wait, and once with a fresh link on 403 or 410. Other refusals (404) fail at once.
     */
    private suspend fun <T> withRetry(state: State, retries: Int, block: suspend (String) -> T): T {
        var tries = 0
        while (true) {
            coroutineContext.ensureActive()
            val url = state.url
            try {
                return block(url)
            } catch (e: HttpError) {
                val expired = e.code == 403 || e.code == 410
                if (expired && state.refresh != null) {
                    val fresh = state.lock.withLock {
                        // Another piece may have refreshed it already while this one waited.
                        if (state.url != url) true
                        else if (state.refreshed >= 2) false
                        else runCatching { state.refresh?.invoke() }.getOrNull()?.takeIf { it.isNotBlank() }?.let { state.url = it; state.refreshed++; true } ?: false
                    }
                    if (fresh) continue
                }
                val again = e.code == 429 || e.code >= 500 || (expired && tries < 1)
                if (!again || tries >= retries) throw Failed(refusal(e.code), e.code, e)
            } catch (e: Failed) {
                throw e
            } catch (e: IOException) {
                if (tries >= retries) throw Failed("The download kept failing: ${e.message ?: "no connection"}.", null, e)
            }
            tries++
            delay(minOf(8_000L, 600L * (1L shl tries)))
        }
    }

    private fun refusal(code: Int) = when (code) {
        403 -> "The server refused the download (403). The link may have expired."
        404, 410 -> "The file is not there any more ($code)."
        416 -> "The server would not send that part of the file (416)."
        429 -> "The server is busy. Try again in a minute (429)."
        else -> "The server refused the download ($code)."
    }

    /** What the first request learned. [whole] means the server sent the whole file and [bytes] is its size. */
    private class First(val total: Long, val bytes: Long, val whole: Boolean)

    private suspend fun probe(http: OkHttpClient, url: String, headers: Map<String, String>, end: Long, part: File, resume: Boolean): First {
        val req = request(url, headers).header("Range", "bytes=0-$end").build()
        val call = http.newCall(req)
        return cancellable(call) {
            call.execute().use { r ->
                when (r.code) {
                    206 -> {
                        val total = totalOf(r.header("Content-Range")) ?: throw Failed("The server did not say how big the file is.")
                        if (resume) First(total, 0, false)
                        else {
                            var n = 0L
                            RandomAccessFile(part, "rw").use { raf ->
                                raf.setLength(0)
                                val buf = ByteArray(64 * 1024)
                                r.body?.byteStream()?.use { input ->
                                    while (true) {
                                        val k = input.read(buf)
                                        if (k < 0) break
                                        raf.write(buf, 0, k); n += k
                                    }
                                }
                            }
                            First(total, n, false)
                        }
                    }
                    200 -> {
                        // No ranges here. The whole file comes in this one answer.
                        var n = 0L
                        part.outputStream().use { o -> r.body?.byteStream()?.use { input -> n = input.copyTo(o, 64 * 1024) } }
                        val expected = r.body?.contentLength() ?: -1
                        if (expected > 0 && n != expected) throw IOException("got $n of $expected bytes")
                        First(n, n, true)
                    }
                    416 -> First(totalOf(r.header("Content-Range")) ?: 0L, 0, false)
                    else -> throw HttpError(r.code)
                }
            }
        }
    }

    /**
     * Downloads bytes [start] to [end] (both included) of [source] into [ch], the first byte at [at]: a stretch of a
     * big file, like the part of a video a clip needs. Asked [chunk] bytes at a time, one after another, each piece
     * retried from where it stopped and the link refreshed on 403 or 410, like [download]. [wrote] gets each write's
     * size. Throws [Failed] when the server refuses or keeps failing.
     */
    suspend fun range(
        http: OkHttpClient, source: Source, start: Long, end: Long, ch: FileChannel, at: Long = 0,
        chunk: Long = CHUNK, retries: Int = 4, wrote: (Int) -> Unit = {},
    ) = withContext(Dispatchers.IO) {
        val state = State(source)
        var from = start
        while (from <= end) {
            val to = minOf(end, from + chunk.coerceAtLeast(1) - 1)
            var pos = from
            withRetry(state, retries) { url ->
                fetch(http, url, source.headers, pos, to, ch, at + (pos - start)) { n -> pos += n; wrote(n) }
                if (pos <= to) throw IOException("stopped at $pos of $to")
            }
            from = to + 1
        }
    }

    /**
     * The bytes [start] to [end] of [source], held in memory: the start of a stream, to read its index. A file shorter
     * than [end] gives what it has. Retried like [download]. For small reads only (a few megabytes at most).
     */
    suspend fun bytes(http: OkHttpClient, source: Source, start: Long, end: Long, retries: Int = 4): ByteArray = withContext(Dispatchers.IO) {
        val state = State(source)
        withRetry(state, retries) { url ->
            val call = http.newCall(request(url, source.headers).header("Range", "bytes=$start-$end").build())
            cancellable(call) {
                call.execute().use { r ->
                    // 200: the server ignored the range. Its first bytes are still the ones asked, when asked from 0.
                    if (r.code != 206 && !(r.code == 200 && start == 0L)) throw HttpError(r.code)
                    val want = (end - start + 1).toInt()
                    val out = java.io.ByteArrayOutputStream(minOf(want, 1 shl 20))
                    val buf = ByteArray(64 * 1024)
                    r.body?.byteStream()?.use { input ->
                        while (out.size() < want) {
                            val k = input.read(buf, 0, minOf(buf.size, want - out.size()))
                            if (k < 0) break
                            out.write(buf, 0, k)
                        }
                    }
                    out.toByteArray()
                }
            }
        }
    }

    /**
     * Downloads bytes [start] to [end] into [ch], the first one at file position [to] (their own place by default).
     * [wrote] gets each write's size.
     */
    private suspend fun fetch(http: OkHttpClient, url: String, headers: Map<String, String>, start: Long, end: Long, ch: FileChannel, to: Long = start, wrote: (Int) -> Unit) {
        if (start > end) return
        val req = request(url, headers).header("Range", "bytes=$start-$end").build()
        val call = http.newCall(req)
        cancellable(call) {
            call.execute().use { r ->
                if (r.code != 206) throw HttpError(if (r.code == 200) 416 else r.code)
                val from = startOf(r.header("Content-Range"))
                if (from != null && from != start) throw IOException("asked for $start, got $from")
                val input = r.body?.byteStream() ?: throw IOException("no body")
                val buf = ByteArray(64 * 1024)
                var pos = start
                val limit = end + 1
                input.use {
                    while (pos < limit) {
                        val want = minOf(buf.size.toLong(), limit - pos).toInt()
                        val k = it.read(buf, 0, want)
                        if (k < 0) break
                        val bb = ByteBuffer.wrap(buf, 0, k)
                        var p = pos - start + to
                        while (bb.hasRemaining()) p += ch.write(bb, p)
                        pos += k
                        wrote(k)
                    }
                }
            }
        }
    }

    private fun request(url: String, headers: Map<String, String>): Request.Builder =
        Request.Builder().url(url).apply { headers.forEach { (k, v) -> header(k, v) } }
            // A stream piece must arrive as is: a gzip layer would hide the real byte count.
            .header("Accept-Encoding", "identity")

    /** Runs the blocking [block] for [call], and cancels the call the moment the coroutine is cancelled. */
    private suspend fun <T> cancellable(call: Call, block: () -> T): T = coroutineScope {
        val watch = launch(start = CoroutineStart.UNDISPATCHED) {
            try { awaitCancellation() } finally { call.cancel() }
        }
        try {
            withContext(Dispatchers.IO) { block() }
        } catch (e: IOException) {
            coroutineContext.ensureActive()
            throw e
        } finally {
            watch.cancel()
        }
    }
}
