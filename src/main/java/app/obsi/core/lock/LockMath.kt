package app.obsi.core.lock

import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

/**
 * The parts of the Private lock that need no phone: turning a PIN or password into a salted hash, checking
 * one, and how long to wait after wrong tries. Kept apart so unit tests can run them.
 *
 * Only the hash is ever stored, never the PIN or password itself.
 */
object LockMath {
    /** PBKDF2 rounds. Slow on purpose, so a copied file cannot be guessed quickly. Stored with each hash. */
    const val ROUNDS = 120_000
    private const val ALGO = "PBKDF2WithHmacSHA256"
    private const val BITS = 256

    const val PIN_MIN = 4
    const val PIN_MAX = 8
    const val PASSWORD_MIN = 4

    /** A PIN is 4 to 8 digits. */
    fun validPin(pin: String): Boolean = pin.length in PIN_MIN..PIN_MAX && pin.all { it in '0'..'9' }

    /** A password is at least 4 characters, not only spaces. */
    fun validPassword(p: String): Boolean = p.length >= PASSWORD_MIN && p.isNotBlank()

    fun newSalt(): String = ByteArray(16).also { SecureRandom().nextBytes(it) }.let { Base64.getEncoder().encodeToString(it) }

    /** The hash of [secret] with [salt] (Base64), as Base64. */
    fun hash(secret: String, salt: String, rounds: Int = ROUNDS): String {
        val spec = PBEKeySpec(secret.toCharArray(), Base64.getDecoder().decode(salt), rounds, BITS)
        try {
            val bytes = SecretKeyFactory.getInstance(ALGO).generateSecret(spec).encoded
            return Base64.getEncoder().encodeToString(bytes)
        } finally {
            spec.clearPassword()
        }
    }

    /** True when [secret] gives [expected]. Compares in constant time. */
    fun matches(secret: String, salt: String, rounds: Int, expected: String): Boolean {
        if (expected.isEmpty() || salt.isEmpty()) return false
        val got = runCatching { hash(secret, salt, rounds) }.getOrNull() ?: return false
        return MessageDigest.isEqual(got.toByteArray(), expected.toByteArray())
    }

    /** Wrong tries allowed before the first wait. */
    const val FREE_TRIES = 5
    private const val FIRST_WAIT_MS = 30_000L
    const val MAX_WAIT_MS = 30L * 60 * 1000

    /**
     * How long to wait after [wrong] wrong tries in a row: nothing for the first 5, then 30 seconds,
     * doubling with each further wrong try, at most 30 minutes.
     */
    fun waitAfter(wrong: Int): Long {
        if (wrong < FREE_TRIES) return 0L
        val steps = (wrong - FREE_TRIES).coerceAtMost(10)
        return (FIRST_WAIT_MS shl steps).coerceAtMost(MAX_WAIT_MS)
    }

    /**
     * Milliseconds left before the next try is allowed. A stored time far in the future (the phone's clock
     * was moved back) is cut to the longest wait, so nobody is locked out for days.
     */
    fun waitLeft(until: Long, now: Long): Long = (until - now).coerceIn(0L, MAX_WAIT_MS)

    /** "30 seconds", "2 minutes": the wait, for people. Rounds up. */
    fun waitText(ms: Long): String {
        val s = (ms + 999) / 1000
        return if (s < 60) "$s second${if (s == 1L) "" else "s"}"
        else { val m = (s + 59) / 60; "$m minute${if (m == 1L) "" else "s"}" }
    }
}
