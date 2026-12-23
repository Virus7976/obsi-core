package app.obsi.core.nfc

/**
 * NDEF, the format on an NFC tag, read and written by hand: the bytes of a message are the same ones Android's
 * NdefMessage takes and gives (NdefMessage(bytes), message.toByteArray()). No Android here, so it is unit tested.
 *
 * An Obsi tag holds two records: a URI record with the tag's link, obsi://nfc/<id>, and an Android Application
 * Record naming the app to open, so a tap goes straight to that app with no chooser, even when it is closed.
 */
object NdefCodec {
    /** A record: its type name format (TNF), type, id and payload. */
    class Record(val tnf: Int, val type: ByteArray, val payload: ByteArray, val id: ByteArray = ByteArray(0)) {
        val typeText: String get() = String(type, Charsets.US_ASCII)
    }

    const val TNF_WELL_KNOWN = 1
    const val TNF_ABSOLUTE_URI = 3
    const val TNF_EXTERNAL = 4

    const val SCHEME = "obsi"
    const val HOST = "nfc"
    private const val AAR_TYPE = "android.com:pkg"

    /** The link an Obsi tag carries. */
    fun link(tagId: String): String = "$SCHEME://$HOST/$tagId"

    private val linkRe = Regex("^obsi://nfc/([A-Za-z0-9_-]{1,40})(?:[/?#].*)?$", RegexOption.IGNORE_CASE)

    /** The tag id in an Obsi link, or null for any other text. */
    fun idOf(link: String?): String? = link?.trim()?.let { linkRe.find(it)?.groupValues?.get(1) }

    // ------------------------------------------------------------------ records

    /** The URI prefixes of the NFC Forum URI record, by their code. */
    private val prefixes = listOf(
        "", "http://www.", "https://www.", "http://", "https://", "tel:", "mailto:", "ftp://anonymous:anonymous@",
        "ftp://ftp.", "ftps://", "sftp://", "smb://", "nfs://", "ftp://", "dav://", "news:", "telnet://", "imap:",
        "rtsp://", "urn:", "pop:", "sip:", "sips:", "tftp:", "btspp://", "btl2cap://", "btgoep://", "tcpobex://",
        "irdaobex://", "file://", "urn:epc:id:", "urn:epc:tag:", "urn:epc:pat:", "urn:epc:raw:", "urn:epc:", "urn:nfc:",
    )

    /** A URI record, with the shortest prefix code that fits. */
    fun uriRecord(uri: String): Record {
        val code = prefixes.indices.drop(1).filter { uri.startsWith(prefixes[it]) }.maxByOrNull { prefixes[it].length } ?: 0
        val rest = uri.substring(prefixes[code].length).toByteArray(Charsets.UTF_8)
        return Record(TNF_WELL_KNOWN, byteArrayOf('U'.code.toByte()), byteArrayOf(code.toByte()) + rest)
    }

    /** The Android Application Record for [pkg]. */
    fun aarRecord(pkg: String): Record = Record(TNF_EXTERNAL, AAR_TYPE.toByteArray(Charsets.US_ASCII), pkg.toByteArray(Charsets.US_ASCII))

    /** The URI in a record, or null when it holds none (a URI record, an absolute URI, or a smart poster's). */
    fun uriOf(r: Record): String? = runCatching {
        when {
            r.tnf == TNF_WELL_KNOWN && r.typeText == "U" && r.payload.isNotEmpty() -> {
                val code = r.payload[0].toInt() and 0xFF
                prefixes.getOrElse(code) { "" } + String(r.payload, 1, r.payload.size - 1, Charsets.UTF_8)
            }
            r.tnf == TNF_ABSOLUTE_URI -> r.typeText
            r.tnf == TNF_WELL_KNOWN && r.typeText == "Sp" -> parse(r.payload)?.firstNotNullOfOrNull { uriOf(it) }
            else -> null
        }
    }.getOrNull()

    /** The package an Android Application Record names, or null. */
    fun aarOf(r: Record): String? =
        if (r.tnf == TNF_EXTERNAL && r.typeText == AAR_TYPE) String(r.payload, Charsets.US_ASCII) else null

    // ------------------------------------------------------------------ messages

    /** The bytes of a message with [records], in order. */
    fun encode(records: List<Record>): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        records.forEachIndexed { i, r ->
            val short = r.payload.size < 256
            val hasId = r.id.isNotEmpty()
            var header = r.tnf and 0x07
            if (i == 0) header = header or 0x80
            if (i == records.lastIndex) header = header or 0x40
            if (short) header = header or 0x10
            if (hasId) header = header or 0x08
            out.write(header)
            out.write(r.type.size)
            if (short) out.write(r.payload.size)
            else {
                val n = r.payload.size
                out.write(n ushr 24 and 0xFF); out.write(n ushr 16 and 0xFF); out.write(n ushr 8 and 0xFF); out.write(n and 0xFF)
            }
            if (hasId) out.write(r.id.size)
            out.write(r.type)
            if (hasId) out.write(r.id)
            out.write(r.payload)
        }
        return out.toByteArray()
    }

    /** The records in [bytes]. Null when they are not a whole, well formed message. Chunked records are skipped. */
    fun parse(bytes: ByteArray): List<Record>? {
        val out = ArrayList<Record>()
        var i = 0
        fun b(at: Int): Int = if (at < bytes.size) bytes[at].toInt() and 0xFF else throw IndexOutOfBoundsException()
        return runCatching {
            while (i < bytes.size) {
                val header = b(i++)
                val tnf = header and 0x07
                val short = header and 0x10 != 0
                val hasId = header and 0x08 != 0
                val chunked = header and 0x20 != 0
                val typeLen = b(i++)
                val payloadLen = if (short) b(i++) else ((b(i).toLong() shl 24) or (b(i + 1).toLong() shl 16) or (b(i + 2).toLong() shl 8) or b(i + 3).toLong()).also { i += 4 }.toInt()
                if (payloadLen < 0) return null
                val idLen = if (hasId) b(i++) else 0
                if (i + typeLen + idLen + payloadLen > bytes.size) return null
                val type = bytes.copyOfRange(i, i + typeLen); i += typeLen
                val id = bytes.copyOfRange(i, i + idLen); i += idLen
                val payload = bytes.copyOfRange(i, i + payloadLen); i += payloadLen
                if (!chunked && tnf != 6) out += Record(tnf, type, payload, id)
                if (header and 0x40 != 0) break
            }
            out
        }.getOrNull()
    }

    /** The message an Obsi tag carries: its link, and the app to open when [pkg] is given. */
    fun obsiMessage(tagId: String, pkg: String?): ByteArray =
        encode(listOfNotNull(uriRecord(link(tagId)), pkg?.takeIf { it.isNotBlank() }?.let { aarRecord(it) }))

    /** What a message says to the Obsi apps. */
    data class Read(
        /** The Obsi tag id, when the tag was written by an Obsi app. */
        val obsiId: String?,
        /** The first other link on the tag (a web page), so a tag set up for something else can still open it. */
        val link: String?,
        /** The app the tag asks for. */
        val pkg: String?,
        val empty: Boolean,
    )

    fun read(bytes: ByteArray?): Read {
        val records = bytes?.let { parse(it) }.orEmpty()
        val uris = records.mapNotNull { uriOf(it) }
        return Read(
            obsiId = uris.firstNotNullOfOrNull { idOf(it) },
            link = uris.firstOrNull { idOf(it) == null },
            pkg = records.firstNotNullOfOrNull { aarOf(it) },
            empty = records.none { it.tnf != 0 },
        )
    }

    // ------------------------------------------------------------------ hardware ids

    /** A tag's hardware id as hex, "04A2F31C". */
    fun hex(id: ByteArray?): String = id?.joinToString("") { "%02X".format(it.toInt() and 0xFF) }.orEmpty()

    /** "04:A2:F3:1C", for people. */
    fun pretty(hex: String): String = hex.uppercase().chunked(2).joinToString(":")
}
