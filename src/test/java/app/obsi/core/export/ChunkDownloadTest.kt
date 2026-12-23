package app.obsi.core.export

import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.file.Files
import java.util.Collections
import kotlin.random.Random

/** A tiny HTTP/1.1 server on a plain socket (com.sun.net.httpserver is not on the Android unit-test classpath). */
private class MiniHttp(private val handle: (path: String, headers: Map<String, String>) -> MiniHttp.Reply) {
    class Reply(val code: Int, val headers: Map<String, String> = emptyMap(), val body: ByteArray? = null)
    private val socket = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
    private val pool = java.util.concurrent.Executors.newFixedThreadPool(6)
    val port get() = socket.localPort
    init {
        Thread {
            while (!socket.isClosed) {
                val c = runCatching { socket.accept() }.getOrNull() ?: break
                pool.execute { serve(c) }
            }
        }.apply { isDaemon = true }.start()
    }
    private fun serve(c: Socket) = runCatching {
        c.use {
            val input = c.getInputStream().bufferedReader(Charsets.ISO_8859_1)
            val first = input.readLine() ?: return@use
            val path = first.split(" ").getOrNull(1)?.substringBefore('?').orEmpty()
            val headers = HashMap<String, String>()
            while (true) {
                val l = input.readLine() ?: break
                if (l.isEmpty()) break
                val i = l.indexOf(':')
                if (i > 0) headers[l.substring(0, i).trim().lowercase()] = l.substring(i + 1).trim()
            }
            val r = handle(path, headers)
            val body = r.body ?: ByteArray(0)
            val out = c.getOutputStream()
            val sb = StringBuilder("HTTP/1.1 ${r.code} X\r\n")
            r.headers.forEach { (k, v) -> sb.append("$k: $v\r\n") }
            sb.append("Content-Length: ${body.size}\r\nConnection: close\r\n\r\n")
            out.write(sb.toString().toByteArray(Charsets.ISO_8859_1))
            out.write(body)
            out.flush()
        }
    }
    fun stop() { runCatching { socket.close() }; pool.shutdownNow() }
}

class ChunkDownloadTest {
    private val data = Random(7).nextBytes(250_000)
    private lateinit var server: MiniHttp
    private lateinit var dir: File
    private val asked = Collections.synchronizedList(ArrayList<String>())
    @Volatile private var failPieceAt: Long = -1

    private val base get() = "http://127.0.0.1:${server.port}"

    @Before fun up() {
        dir = Files.createTempDirectory("chunks").toFile()
        server = MiniHttp { path, headers ->
            when (path) {
                "/ranged" -> ranged(path, headers, refuseAfterFirst = false)
                "/expires" -> ranged(path, headers, refuseAfterFirst = true)
                "/whole" -> MiniHttp.Reply(200, body = data)
                else -> MiniHttp.Reply(404)
            }
        }
    }

    @After fun down() {
        server.stop()
        dir.deleteRecursively()
    }

    private fun ranged(path: String, headers: Map<String, String>, refuseAfterFirst: Boolean): MiniHttp.Reply {
        val range = headers["range"]
        asked += "$path $range"
        val m = Regex("bytes=(\\d+)-(\\d*)").find(range ?: "") ?: return MiniHttp.Reply(403)
        val start = m.groupValues[1].toLong()
        if (refuseAfterFirst && start > 0) return MiniHttp.Reply(403)
        if (start == failPieceAt) return MiniHttp.Reply(500)
        val end = minOf(m.groupValues[2].toLongOrNull() ?: (data.size - 1L), data.size - 1L)
        return MiniHttp.Reply(206, mapOf("Content-Range" to "bytes $start-$end/${data.size}"), data.copyOfRange(start.toInt(), end.toInt() + 1))
    }

    @Test fun rangesCoverTheFileExactly() {
        assertEquals(listOf(ChunkDownload.Piece(0, 0, 9), ChunkDownload.Piece(1, 10, 19), ChunkDownload.Piece(2, 20, 24)), ChunkDownload.ranges(25, 10))
        assertEquals(listOf(ChunkDownload.Piece(0, 0, 9)), ChunkDownload.ranges(10, 10))
        assertTrue(ChunkDownload.ranges(0).isEmpty())
        val big = ChunkDownload.ranges(1_000_000_007L, ChunkDownload.CHUNK)
        assertEquals(0L, big.first().start)
        assertEquals(1_000_000_006L, big.last().end)
        big.zipWithNext().forEach { (a, b) -> assertEquals(a.end + 1, b.start) }
        assertEquals(1_000_000_007L, big.sumOf { it.size })
    }

    @Test fun contentRangeHeaders() {
        assertEquals(12345L, ChunkDownload.totalOf("bytes 0-9/12345"))
        assertEquals(null, ChunkDownload.totalOf("bytes 0-9/*"))
        assertEquals(100L, ChunkDownload.startOf("bytes 100-199/12345"))
    }

    @Test fun downloadsInPiecesInParallel() = runBlocking {
        val dest = File(dir, "a.bin")
        var lastDone = 0L
        val n = ChunkDownload.download(ChunkDownload.client, ChunkDownload.Source("$base/ranged"), dest, chunk = 30_000, parallel = 3) { d, t ->
            assertEquals(data.size.toLong(), t); lastDone = d
        }
        assertEquals(data.size.toLong(), n)
        assertArrayEquals(data, dest.readBytes())
        assertEquals(data.size.toLong(), lastDone)
        assertFalse(File(dir, "a.bin.part").exists())
        assertFalse(File(dir, "a.bin.part.done").exists())
        // The first piece was the probe: never asked for twice.
        assertEquals(1, asked.count { it == "/ranged bytes=0-29999" })
        assertEquals(9, asked.size)
    }

    @Test fun serverWithoutRangesGivesTheWholeFile() = runBlocking {
        val dest = File(dir, "w.bin")
        ChunkDownload.download(ChunkDownload.client, ChunkDownload.Source("$base/whole"), dest, chunk = 30_000)
        assertArrayEquals(data, dest.readBytes())
    }

    @Test fun expiredLinkIsRefreshed() = runBlocking {
        val dest = File(dir, "e.bin")
        var refreshed = 0
        ChunkDownload.download(ChunkDownload.client, ChunkDownload.Source("$base/expires") { refreshed++; "$base/ranged" }, dest, chunk = 50_000, parallel = 2, retries = 1)
        assertArrayEquals(data, dest.readBytes())
        assertEquals(1, refreshed)
    }

    @Test fun refusalFailsAtOnce() = runBlocking {
        try {
            ChunkDownload.download(ChunkDownload.client, ChunkDownload.Source("$base/gone"), File(dir, "g.bin"), retries = 3)
            fail("should fail")
        } catch (e: ChunkDownload.Failed) {
            assertEquals(404, e.code)
        }
    }

    @Test fun stoppedDownloadResumes() = runBlocking {
        val dest = File(dir, "r.bin")
        failPieceAt = 120_000
        try {
            ChunkDownload.download(ChunkDownload.client, ChunkDownload.Source("$base/ranged"), dest, chunk = 30_000, parallel = 1, retries = 0)
            fail("piece 4 always fails")
        } catch (e: ChunkDownload.Failed) {
            assertEquals(500, e.code)
        }
        assertTrue(File(dir, "r.bin.part.done").readLines().drop(1).map { it.toInt() }.containsAll(listOf(0, 1, 2, 3)))
        failPieceAt = -1
        asked.clear()
        ChunkDownload.download(ChunkDownload.client, ChunkDownload.Source("$base/ranged"), dest, chunk = 30_000, parallel = 1)
        assertArrayEquals(data, dest.readBytes())
        // Pieces 0 to 3 were on disk already: only the one-byte probe and pieces 4 to 8 were asked for.
        assertEquals(listOf("/ranged bytes=0-0") + (4..8).map { "/ranged bytes=${it * 30_000}-${minOf(data.size - 1, it * 30_000 + 29_999)}" }, asked.toList())
    }
}
