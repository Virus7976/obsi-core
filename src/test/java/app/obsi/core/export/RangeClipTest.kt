package app.obsi.core.export

import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File
import java.io.RandomAccessFile
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.file.Files
import java.util.Collections
import kotlin.random.Random

/** A tiny ranged HTTP server on a plain socket, for the clip downloads. */
private class RangeHttp(private val data: () -> ByteArray) {
    val asked: MutableList<String> = Collections.synchronizedList(ArrayList())
    private val socket = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
    private val pool = java.util.concurrent.Executors.newFixedThreadPool(4)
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
            input.readLine() ?: return@use
            var range: String? = null
            while (true) {
                val l = input.readLine() ?: break
                if (l.isEmpty()) break
                if (l.lowercase().startsWith("range:")) range = l.substringAfter(':').trim()
            }
            asked += range.orEmpty()
            val all = data()
            val m = Regex("bytes=(\\d+)-(\\d*)").find(range.orEmpty())
            val out = c.getOutputStream()
            if (m == null) {
                out.write("HTTP/1.1 403 X\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray()); return@use
            }
            val start = m.groupValues[1].toInt()
            if (start >= all.size) {
                out.write("HTTP/1.1 416 X\r\nContent-Range: bytes */${all.size}\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray()); return@use
            }
            val end = minOf(m.groupValues[2].toIntOrNull() ?: (all.size - 1), all.size - 1)
            val body = all.copyOfRange(start, end + 1)
            out.write("HTTP/1.1 206 X\r\nContent-Range: bytes $start-$end/${all.size}\r\nContent-Length: ${body.size}\r\nConnection: close\r\n\r\n".toByteArray(Charsets.ISO_8859_1))
            out.write(body)
            out.flush()
        }
    }
    fun stop() { runCatching { socket.close() }; pool.shutdownNow() }
}

class RangeClipTest {
    private lateinit var dir: File

    @Before fun up() { dir = Files.createTempDirectory("rangeclip").toFile() }
    @After fun down() { dir.deleteRecursively() }

    // ------------------------------------------------------------ a fake fragmented MP4

    private fun box(type: String, body: ByteArray): ByteArray {
        val o = ByteArrayOutputStream()
        DataOutputStream(o).apply { writeInt(8 + body.size); write(type.toByteArray(Charsets.ISO_8859_1)); write(body) }
        return o.toByteArray()
    }

    /** A sidx box: [timescale], segments of [sizes] bytes lasting [durs] ticks each, from [earliest]. */
    private fun sidx(timescale: Int, earliest: Long, firstOffset: Long, sizes: List<Int>, durs: List<Int>, version: Int = 0): ByteArray {
        val o = ByteArrayOutputStream()
        val d = DataOutputStream(o)
        d.writeInt(version shl 24) // version and flags
        d.writeInt(1) // reference id
        d.writeInt(timescale)
        if (version == 0) { d.writeInt(earliest.toInt()); d.writeInt(firstOffset.toInt()) } else { d.writeLong(earliest); d.writeLong(firstOffset) }
        d.writeShort(0)
        d.writeShort(sizes.size)
        sizes.forEachIndexed { i, s ->
            d.writeInt(s and 0x7FFFFFFF)
            d.writeInt(durs[i])
            d.writeInt(1 shl 31) // starts with a key frame
        }
        return box("sidx", o.toByteArray())
    }

    private class Fake(val bytes: ByteArray, val headerEnd: Int, val sidxEnd: Int, val segStarts: List<Int>, val sizes: List<Int>)

    /** ftyp + moov (padded to [moovPad]), a sidx of five 4-second segments, then the segments' bytes. */
    private fun fake(moovPad: Int = 600, version: Int = 0): Fake {
        val ftyp = box("ftyp", "isom\u0000\u0000\u0002\u0000isomiso6mp41".toByteArray(Charsets.ISO_8859_1))
        val moov = box("moov", Random(1).nextBytes(moovPad))
        val sizes = listOf(3000, 2500, 4000, 3500, 1800)
        val s = sidx(1000, 0, 0, sizes, List(5) { 4000 }, version)
        val head = ftyp + moov
        val segments = sizes.mapIndexed { i, n -> ByteArray(n) { ((i + 1) * 31 + it).toByte() } }
        val all = head + s + segments.fold(ByteArray(0)) { a, b -> a + b }
        val starts = ArrayList<Int>()
        var at = head.size + s.size
        sizes.forEach { starts += at; at += it }
        return Fake(all, head.size, head.size + s.size, starts, sizes)
    }

    // ------------------------------------------------------------ pure

    @Test fun boxesAreListedAndAShortOneTellsHowMuchMore() {
        val f = fake()
        val all = RangeClip.boxes(f.bytes)
        assertEquals(listOf("ftyp", "moov", "sidx"), all.take(3).map { it.type })
        assertEquals(f.headerEnd.toLong(), all[2].offset)
        // Cut inside moov: moov is listed with its full size, past the bytes there are.
        val cut = RangeClip.boxes(f.bytes.copyOfRange(0, 100))
        assertEquals("moov", cut.last().type)
        assertTrue(cut.last().end > 100)
    }

    @Test fun sidxGivesEachSegmentsBytesAndTimes() {
        for (version in listOf(0, 1)) {
            val f = fake(version = version)
            val s = RangeClip.parseSidx(f.bytes.copyOfRange(f.headerEnd, f.sidxEnd), f.headerEnd.toLong())
            assertEquals(5, s.size)
            s.forEachIndexed { i, seg ->
                assertEquals(f.segStarts[i].toLong(), seg.start)
                assertEquals(f.sizes[i].toLong(), seg.size)
                assertEquals(i * 4.0, seg.fromSec, 1e-9)
                assertEquals(4.0, seg.durSec, 1e-9)
            }
            assertEquals(f.bytes.size.toLong() - 1, s.last().end)
        }
    }

    @Test fun aSidxThatPointsToMoreIndexesIsNotUsed() {
        val o = sidx(1000, 0, 0, listOf(100), listOf(1000))
        // Set the reference type bit of the first reference (byte 8 + 24 of the box).
        o[8 + 24] = (o[8 + 24].toInt() or 0x80).toByte()
        assertTrue(RangeClip.parseSidx(o, 0).isEmpty())
        assertTrue(RangeClip.parseSidx(ByteArray(10), 0).isEmpty())
    }

    @Test fun spanCoversTheClipWithWholeSegments() {
        val segs = List(5) { i -> RangeClip.Segment(i * 100L, i * 100L + 99, i * 4.0, 4.0) }
        // 5.5 to 9.0 falls in segments 1 and 2.
        val a = RangeClip.span(segs, 5.5, 9.0)!!
        assertEquals(1, a.first); assertEquals(2, a.last)
        assertEquals(100L, a.start); assertEquals(299L, a.end)
        assertEquals(4.0, a.fromSec, 1e-9); assertEquals(12.0, a.toSec, 1e-9)
        // Exactly on a boundary: the segment that starts there, and nothing past the one it ends in.
        val b = RangeClip.span(segs, 8.0, 12.0)!!
        assertEquals(2, b.first); assertEquals(2, b.last)
        // Past the end: the last segment. Before the start: the first.
        assertEquals(4, RangeClip.span(segs, 30.0, 40.0)!!.first)
        assertEquals(0, RangeClip.span(segs, -3.0, 1.0)!!.first)
        // The whole video.
        val all = RangeClip.span(segs, 0.0, 20.0)!!
        assertEquals(0, all.first); assertEquals(4, all.last); assertEquals(500L, all.size)
        assertNull(RangeClip.span(emptyList(), 1.0, 2.0))
    }

    @Test fun timesMoveOnlyWhenThePhoneReadsFromZero() {
        assertEquals(0.0, RangeClip.shiftSec(120.03, 120.0), 1e-9)   // kept the stream's own times
        assertEquals(120.0, RangeClip.shiftSec(0.02, 120.0), 1e-9)   // read from 0
        assertEquals(0.0, RangeClip.shiftSec(0.0, 0.0), 1e-9)        // the first segment: nothing to move
    }

    @Test fun indexNeedsThreeSensibleNumbers() {
        assertNotNull(RangeClip.Index.of(740, 741, 1600))
        assertNull(RangeClip.Index.of(null, 741, 1600))
        assertNull(RangeClip.Index.of(0, 0, 0))
        assertNull(RangeClip.Index.of(740, 700, 1600))
    }

    @Test fun planSaysTheDownloadSize() {
        val f = fake()
        val segs = RangeClip.parseSidx(f.bytes.copyOfRange(f.headerEnd, f.sidxEnd), f.headerEnd.toLong())
        val plan = RangeClip.Plan(f.bytes.copyOfRange(0, f.headerEnd), segs)
        // 5 to 7 seconds: the header and segment 1 only.
        assertEquals(f.headerEnd.toLong() + f.sizes[1], plan.bytes(5.0, 7.0))
        assertEquals(2L * (f.headerEnd + f.sizes[1]), RangeClip.bytes(listOf(plan, plan), 5.0, 7.0))
    }

    // ------------------------------------------------------------ against a server

    @Test fun clipFetchesOnlyTheHeaderAndItsSegments() = runBlocking {
        val f = fake()
        val server = RangeHttp { f.bytes }
        try {
            val stream = RangeClip.Stream(ChunkDownload.Source("http://127.0.0.1:${server.port}/v"), key = "t1-${System.nanoTime()}")
            val dest = File(dir, "part.mp4")
            var last = 0L to 0L
            val got = RangeClip.fetch(ChunkDownload.client, stream, 9.0, 13.0, dest, measureShift = false) { d, t -> last = d to t }
            // 9 to 13 seconds: segments 2 and 3.
            val expected = f.bytes.copyOfRange(0, f.headerEnd) + f.bytes.copyOfRange(f.segStarts[2], f.segStarts[3] + f.sizes[3])
            assertArrayEquals(expected, dest.readBytes())
            assertEquals(8.0, got.fromSec, 1e-9)
            assertEquals(expected.size.toLong(), last.first)
            assertEquals(expected.size.toLong(), last.second)
            // Never asked for segment 0, 1 or 4.
            val firstSeg = Regex("bytes=(\\d+)-").findAll(server.asked.joinToString(" ")).map { it.groupValues[1].toInt() }.filter { it > 0 }.toList()
            assertEquals(listOf(f.segStarts[2]), firstSeg)
        } finally {
            server.stop()
        }
    }

    @Test fun indexIsFoundWhereTheServerSaysOrByLooking() = runBlocking {
        val f = fake(moovPad = 300_000) // a header bigger than the first look: it reads on
        val server = RangeHttp { f.bytes }
        try {
            val url = "http://127.0.0.1:${server.port}/v"
            val looked = RangeClip.plan(ChunkDownload.client, RangeClip.Stream(ChunkDownload.Source(url), key = "look-${System.nanoTime()}"))
            assertEquals(5, looked.segments.size)
            assertEquals(f.headerEnd, looked.header.size)
            server.asked.clear()
            val told = RangeClip.plan(
                ChunkDownload.client,
                RangeClip.Stream(ChunkDownload.Source(url), RangeClip.Index.of(f.headerEnd - 1L, f.headerEnd.toLong(), f.sidxEnd - 1L), key = "told-${System.nanoTime()}"),
            )
            assertEquals(5, told.segments.size)
            assertEquals(listOf("bytes=0-${f.sidxEnd - 1}"), server.asked.toList())
        } finally {
            server.stop()
        }
    }

    @Test fun aStreamWithNoIndexSaysSo() = runBlocking {
        // A progressive MP4: ftyp, moov, mdat. No sidx.
        val bytes = box("ftyp", ByteArray(8)) + box("moov", ByteArray(500)) + box("mdat", ByteArray(5000))
        val server = RangeHttp { bytes }
        try {
            val stream = RangeClip.Stream(ChunkDownload.Source("http://127.0.0.1:${server.port}/p"), key = "none-${System.nanoTime()}")
            try {
                RangeClip.plan(ChunkDownload.client, stream); fail("no index")
            } catch (e: RangeClip.NoIndex) { /* expected */ }
            // Remembered: the second ask does not go to the server.
            val before = server.asked.size
            try { RangeClip.plan(ChunkDownload.client, stream) } catch (e: RangeClip.NoIndex) { /* expected */ }
            assertEquals(before, server.asked.size)
        } finally {
            server.stop()
        }
    }

    @Test fun rangeWritesAStretchAtItsPlace() = runBlocking {
        val data = Random(3).nextBytes(100_000)
        val server = RangeHttp { data }
        try {
            val f = File(dir, "r.bin")
            RandomAccessFile(f, "rw").use { raf ->
                raf.setLength(10)
                ChunkDownload.range(ChunkDownload.client, ChunkDownload.Source("http://127.0.0.1:${server.port}/r"), 40_000, 69_999, raf.channel, at = 10, chunk = 7_000)
            }
            val b = f.readBytes()
            assertEquals(30_010, b.size)
            assertArrayEquals(data.copyOfRange(40_000, 70_000), b.copyOfRange(10, b.size))
            // Asked in 7000-byte pieces, one after another.
            assertEquals(5, server.asked.size)
        } finally {
            server.stop()
        }
    }
}
