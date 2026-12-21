package app.obsi.core.lock

import android.content.Context
import android.os.Build
import app.obsi.core.data.storeJson
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import java.io.File

/**
 * How the Private lock is set up. Stored in private-lock.json in the app's own folder, so a backup keeps it.
 * Holds only a salted hash: the PIN or password itself is never saved anywhere.
 *
 * Field names avoid "key", "token", "secret" and "password": a backup blanks fields with those names.
 */
@Serializable
data class LockSetup(
    /** "pin" or "word" (a password). Empty: no lock set up. */
    val kind: String = "",
    val salt: String = "",
    val hash: String = "",
    val rounds: Int = LockMath.ROUNDS,
    /** The PIN's length, so the PIN pad knows when it is full. 0 for a password. */
    val digits: Int = 0,
    /** Also unlock with the phone's fingerprint, face or screen lock. */
    val phone: Boolean = false,
    /** Ask for the lock each time the app opens, not only for the Private place. */
    val wholeApp: Boolean = false,
) {
    val isSet: Boolean get() = kind.isNotEmpty() && hash.isNotEmpty()
    val isPin: Boolean get() = kind == PIN
    companion object {
        const val PIN = "pin"
        const val WORD = "word"
    }
}

/** What a try at the PIN or password came to. */
sealed interface TryResult {
    data object Right : TryResult
    /** Wrong. [triesLeft] before a wait starts; [waitMs] is the wait that starts now, or 0. */
    data class Wrong(val triesLeft: Int, val waitMs: Long) : TryResult
    /** Too many wrong tries: wait this long first. Nothing was checked. */
    data class Wait(val ms: Long) : TryResult
}

/**
 * The Private lock: a PIN or password, and optionally the phone's own fingerprint, face or screen lock.
 *
 * Unlocked lasts until the app goes to the background, or [IDLE_MS] without a touch in the Private place.
 * Wrong tries are counted on the phone (not in a backup), and after 5 each one makes the next wait longer.
 */
object PrivateLock {
    /** Locks again after this long without a touch. */
    const val IDLE_MS = 3L * 60 * 1000

    private var file: File? = null
    private var prefs: android.content.SharedPreferences? = null

    private val _setup = MutableStateFlow(LockSetup())
    val setup: StateFlow<LockSetup> = _setup.asStateFlow()

    private val _unlocked = MutableStateFlow(false)
    /** True while the person has unlocked, until the app goes to the background or sits idle. */
    val unlocked: StateFlow<Boolean> = _unlocked.asStateFlow()

    private val _revealed = MutableStateFlow(false)
    /**
     * True once Settings › Private was opened with the lock, until it locks again: private things then show in
     * the library's lists (All, search, folders) with every normal action. Opening the whole-app lock alone does
     * not do this. See [PrivateMarks.inLists].
     */
    val revealed: StateFlow<Boolean> = _revealed.asStateFlow()

    @Volatile private var lastTouch = 0L

    private val _locks = MutableStateFlow(0)
    /** Goes up each time an open lock closes. The lock page asks for the fingerprint again then. */
    val locks: StateFlow<Int> = _locks.asStateFlow()

    /** Reads the setup and locks whenever the app leaves the screen. Called once by ObsiStart. */
    fun init(context: Context) {
        if (file != null) return
        val app = context.applicationContext
        file = File(app.filesDir, "private-lock.json")
        prefs = app.getSharedPreferences("obsi-private", Context.MODE_PRIVATE)
        _setup.value = read()
        runCatching {
            androidx.lifecycle.ProcessLifecycleOwner.get().lifecycle.addObserver(object : androidx.lifecycle.DefaultLifecycleObserver {
                override fun onStop(owner: androidx.lifecycle.LifecycleOwner) = lock()
            })
        }
    }

    private fun read(): LockSetup = runCatching {
        file?.takeIf { it.exists() }?.readText()?.let { storeJson.decodeFromString(LockSetup.serializer(), it) }
    }.getOrNull() ?: LockSetup()

    private fun write(s: LockSetup) {
        _setup.value = s
        val f = file ?: return
        runCatching {
            if (!s.isSet) { f.delete(); return }
            val tmp = File(f.path + ".tmp")
            tmp.writeText(storeJson.encodeToString(LockSetup.serializer(), s))
            if (!tmp.renameTo(f)) { tmp.copyTo(f, overwrite = true); tmp.delete() }
        }
    }

    // ---------- unlocked or not ----------

    fun lock() {
        hide()
        if (_unlocked.value) {
            _unlocked.value = false
            _locks.value = _locks.value + 1
        }
    }

    /** Private was opened: its things join the library's lists until it locks. Only while unlocked. */
    fun reveal() {
        if (!_unlocked.value || _revealed.value) return
        touch()
        _revealed.value = true
        PrivateMarks.refreshLists()
    }

    /** Private things leave the library's lists again. The lock itself stays as it is. */
    fun hide() {
        if (!_revealed.value) return
        _revealed.value = false
        PrivateMarks.refreshLists()
    }

    /** Idle too long with private things in the lists: lock, or with the whole-app lock on only hide them. */
    fun idleOut() {
        if (PrivateRules.idleLocks(_setup.value.wholeApp)) lock() else hide()
    }

    private fun open() {
        touch()
        prefs?.edit()?.putInt("wrong", 0)?.putLong("until", 0L)?.apply()
        _unlocked.value = true
    }

    /** A touch in a locked place: the idle time starts again. */
    fun touch() { lastTouch = System.currentTimeMillis() }

    /** Milliseconds before an open lock closes for sitting idle. The Private place checks it (PrivateGate). */
    fun idleLeft(): Long = IDLE_MS - (System.currentTimeMillis() - lastTouch)

    /** The phone's own unlock succeeded (fingerprint, face or screen lock). */
    fun unlockedByPhone() = open()

    // ---------- tries ----------

    /** Milliseconds before the next try is allowed. */
    fun waitLeft(): Long = LockMath.waitLeft(prefs?.getLong("until", 0L) ?: 0L, System.currentTimeMillis())

    /** Checks a PIN or password. Slow (the hash is slow on purpose): runs off the main thread. */
    suspend fun tryUnlock(secret: String): TryResult {
        val wait = waitLeft()
        if (wait > 0) return TryResult.Wait(wait)
        val s = _setup.value
        val right = withContext(Dispatchers.Default) { LockMath.matches(secret, s.salt, s.rounds, s.hash) }
        if (right) { open(); return TryResult.Right }
        val p = prefs
        val wrong = (p?.getInt("wrong", 0) ?: 0) + 1
        val waitMs = LockMath.waitAfter(wrong)
        p?.edit()?.putInt("wrong", wrong)?.putLong("until", if (waitMs > 0) System.currentTimeMillis() + waitMs else 0L)?.apply()
        return TryResult.Wrong((LockMath.FREE_TRIES - wrong).coerceAtLeast(0), waitMs)
    }

    // ---------- set up, change, turn off ----------

    /** Sets a new PIN ([pin] true) or password. Keeps the other choices. Leaves the lock open. */
    suspend fun setUp(secret: String, pin: Boolean) {
        val salt = LockMath.newSalt()
        val hash = withContext(Dispatchers.Default) { LockMath.hash(secret, salt) }
        val old = _setup.value
        write(old.copy(
            kind = if (pin) LockSetup.PIN else LockSetup.WORD, salt = salt, hash = hash, rounds = LockMath.ROUNDS,
            digits = if (pin) secret.length else 0,
        ))
        open()
    }

    fun setPhone(on: Boolean) { if (_setup.value.isSet) write(_setup.value.copy(phone = on)) }
    fun setWholeApp(on: Boolean) { if (_setup.value.isSet) write(_setup.value.copy(wholeApp = on)) }

    /** Turns the lock off. Everything private becomes normal again first, so nothing is left out of reach. */
    fun turnOff() {
        PrivateMarks.clearAll()
        write(LockSetup())
        lock()
    }

    // ---------- the phone's own lock ----------

    /** True when this phone can confirm it is you with its fingerprint, face or screen lock. Android 10 and up. */
    fun phoneCanUnlock(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < 29) return false
        val km = context.getSystemService(Context.KEYGUARD_SERVICE) as? android.app.KeyguardManager ?: return false
        return km.isDeviceSecure
    }

    /** True when the phone has a screen lock at all (PIN, pattern, password). */
    fun phoneHasScreenLock(context: Context): Boolean {
        val km = context.getSystemService(Context.KEYGUARD_SERVICE) as? android.app.KeyguardManager ?: return false
        return km.isDeviceSecure
    }

    /**
     * Shows the phone's own prompt: fingerprint or face, or the screen lock. Calls [onDone] with true when it
     * was you. Android 10 and up; below that, [onDone] gets false at once. [context] should be the Activity.
     */
    fun askPhone(context: Context, title: String, onDone: (Boolean) -> Unit) {
        if (Build.VERSION.SDK_INT >= 29) runCatching { askPhone29(context, title, onDone) }.onFailure { onDone(false) }
        else onDone(false)
    }

    @androidx.annotation.RequiresApi(29)
    private fun askPhone29(context: Context, title: String, onDone: (Boolean) -> Unit) {
        val b = android.hardware.biometrics.BiometricPrompt.Builder(context).setTitle(title)
        if (Build.VERSION.SDK_INT >= 30) {
            b.setAllowedAuthenticators(
                android.hardware.biometrics.BiometricManager.Authenticators.BIOMETRIC_STRONG or
                    android.hardware.biometrics.BiometricManager.Authenticators.DEVICE_CREDENTIAL,
            )
        } else {
            @Suppress("DEPRECATION")
            b.setDeviceCredentialAllowed(true)
        }
        var answered = false
        fun answer(ok: Boolean) { if (!answered) { answered = true; onDone(ok) } }
        b.build().authenticate(
            android.os.CancellationSignal(), context.mainExecutor,
            object : android.hardware.biometrics.BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: android.hardware.biometrics.BiometricPrompt.AuthenticationResult?) = answer(true)
                override fun onAuthenticationError(errorCode: Int, errString: CharSequence?) = answer(false)
                // A finger not recognised: the prompt stays open and says so itself.
                override fun onAuthenticationFailed() {}
            },
        )
    }
}
