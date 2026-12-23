package app.obsi.core.export

import java.io.FileNotFoundException
import java.io.IOException
import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLException

/**
 * Why an export failed, in words a person can act on. "Unable to resolve host rr3---sn-ab5l6n7s.googlevideo.com" says
 * nothing; "No connection. Check your internet and try again." does. Looks through the whole chain of causes, so a
 * download that kept failing for want of a signal still says so. Pure, tested on the computer.
 */
object ExportErrors {
    /** The longest message of our own shown as it is. Longer ones are someone else's stack talk. */
    private const val MAX_OWN = 200

    /** The line to show for [e]. */
    fun plain(e: Throwable): String {
        val chain = generateSequence(e) { it.cause.takeIf { c -> c !== it } }.take(8).toList()
        fun has(test: (Throwable) -> Boolean) = chain.any(test)
        val words = chain.mapNotNull { it.message?.lowercase() }
        return when {
            words.any { "enospc" in it || "no space left" in it } -> "The phone is out of space. Free some up and try again."
            has { it is UnknownHostException || it is NoRouteToHostException || it is ConnectException } ->
                "No connection. Check your internet and try again."
            has { it is SocketTimeoutException } -> "The server took too long to answer. Try again."
            has { it is SSLException } -> "A secure connection failed. Try again on another network."
            // Our own refusals (a 403, an expired link) already say it plainly.
            e is ChunkDownload.Failed && (e.code != null || e.cause == null) -> e.message.orEmpty().ifBlank { "The download failed." }
            has { it is FileNotFoundException } -> "The file is not there any more. It may have been moved or deleted."
            has { it is SecurityException } -> "This app may not write there. Hold the row to pick another place."
            has { it is SocketException } || words.any { "connection reset" in it || "unexpected end of stream" in it } ->
                "The connection dropped. Try again."
            has { it is InterruptedIOException } -> "The server took too long to answer. Try again."
            has { it is OutOfMemoryError } -> "This is too big for the phone to make in one go."
            else -> own(e) ?: own(chain.last()) ?: "Something went wrong (${e.javaClass.simpleName.ifBlank { "error" }})."
        }
    }

    /** [e]'s own message when it reads like a sentence for people (ours are), else null. */
    private fun own(e: Throwable): String? {
        val m = e.message?.trim().orEmpty()
        if (m.isEmpty() || m.length > MAX_OWN) return null
        // An exception class name or a bare code ("HTTP 500", "java.io.EOFException") is not for people.
        if (m.startsWith("java.") || m.startsWith("android.") || m.startsWith("kotlin.")) return null
        if (e is IOException && m.matches(Regex("HTTP \\d+"))) return "The server refused (${m.removePrefix("HTTP ")})."
        return m
    }
}
