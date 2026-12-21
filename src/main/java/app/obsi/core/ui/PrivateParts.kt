package app.obsi.core.ui

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Backspace
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Fingerprint
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.LockOpen
import androidx.compose.material.icons.rounded.Password
import androidx.compose.material.icons.rounded.Pin
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import app.obsi.core.Brand
import app.obsi.core.ObsiHost
import app.obsi.core.lock.LockMath
import app.obsi.core.lock.PrivateItem
import app.obsi.core.lock.PrivateLock
import app.obsi.core.lock.PrivateMarks
import app.obsi.core.lock.PrivateUi
import app.obsi.core.lock.TryResult
import coil3.compose.AsyncImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

/*
 * Private: things only you can open, behind a PIN or password (and, if you like, the phone's fingerprint,
 * face or screen lock). The lock itself is app.obsi.core.lock.PrivateLock; this file is what you see.
 */

/** The one line that says what Private does not do. Shown once, where the lock is set up. */
private const val VAULT_NOTE = "Notes already in your vault stay there: Private does not hide them. New highlights in something private are not written to Obsidian."

private tailrec fun Context.activity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.activity()
    else -> null
}

// ---------- the PIN pad and the password box ----------

/** The dots that fill as a PIN is typed. [size] dots, [filled] of them full. */
@Composable
private fun PinDots(size: Int, filled: Int, error: Boolean, modifier: Modifier = Modifier) {
    val scheme = MaterialTheme.colorScheme
    Row(modifier.height(24.dp), horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
        repeat(size) { i ->
            val full = i < filled
            val tone = if (error) scheme.error else scheme.primary
            Box(
                Modifier.size(14.dp).clip(CircleShape)
                    .then(if (full) Modifier.background(tone) else Modifier.border(1.5.dp, scheme.outline, CircleShape)),
            )
        }
    }
}

/** One round key of the PIN pad. */
@Composable
private fun PadKey(onClick: () -> Unit, label: String, content: @Composable () -> Unit) {
    Box(
        Modifier.size(72.dp).clip(CircleShape).background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .clickable(onClickLabel = label, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) { content() }
}

/** 1 to 9, then [extra] (the fingerprint, or nothing), 0 and delete. */
@Composable
private fun PinPad(onDigit: (Char) -> Unit, onDelete: () -> Unit, extra: (@Composable () -> Unit)? = null) {
    Column(verticalArrangement = Arrangement.spacedBy(14.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        for (row in listOf("123", "456", "789")) {
            Row(horizontalArrangement = Arrangement.spacedBy(22.dp)) {
                row.forEach { c -> PadKey({ onDigit(c) }, c.toString()) { Text(c.toString(), style = MaterialTheme.typography.headlineSmall) } }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(22.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(72.dp), contentAlignment = Alignment.Center) { extra?.invoke() }
            PadKey({ onDigit('0') }, "0") { Text("0", style = MaterialTheme.typography.headlineSmall) }
            Box(Modifier.size(72.dp).clip(CircleShape).clickable(onClickLabel = "Delete", onClick = onDelete), contentAlignment = Alignment.Center) {
                Icon(Icons.AutoMirrored.Rounded.Backspace, "Delete", tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

/** A password box with a show/hide eye. Done submits. */
@Composable
private fun WordBox(value: String, onValue: (String) -> Unit, label: String, enabled: Boolean, onDone: () -> Unit) {
    var show by remember { mutableStateOf(false) }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { delay(250); runCatching { focus.requestFocus() } }
    OutlinedTextField(
        value = value, onValueChange = onValue, label = { Text(label) }, singleLine = true, enabled = enabled,
        visualTransformation = if (show) VisualTransformation.None else PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
        keyboardActions = KeyboardActions(onDone = { onDone() }),
        trailingIcon = {
            IconButton(onClick = { show = !show }) {
                Icon(if (show) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility, if (show) "Hide" else "Show")
            }
        },
        modifier = Modifier.fillMaxWidth().focusRequester(focus),
    )
}

/** A short shake, for a wrong PIN. */
@Composable
private fun rememberShake(tick: Int): Animatable<Float, androidx.compose.animation.core.AnimationVector1D> {
    val shake = remember { Animatable(0f) }
    LaunchedEffect(tick) {
        if (tick == 0) return@LaunchedEffect
        for (x in listOf(16f, -14f, 10f, -7f, 4f, 0f)) shake.animateTo(x, tween(45))
    }
    return shake
}

/** A page's content in the middle of the screen, and scrolling when it does not fit (a small phone, the keyboard up). */
@Composable
private fun CenteredColumn(modifier: Modifier, content: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit) {
    BoxWithConstraints(modifier.fillMaxSize().imePadding()) {
        val tall = if (constraints.hasBoundedHeight) maxHeight else 0.dp
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).heightIn(min = tall).padding(horizontal = Space.xl, vertical = Space.xl),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
            content = content,
        )
    }
}

/** True under the whole-app lock's cover: a lock page there must not ask for the fingerprint by itself. */
private val LocalCovered = compositionLocalOf { false }

/** The round lock at the top of every lock page. */
@Composable
private fun LockBadge(open: Boolean = false) {
    Box(Modifier.size(64.dp).clip(CircleShape).background(MaterialTheme.colorScheme.primaryContainer), contentAlignment = Alignment.Center) {
        Icon(if (open) Icons.Rounded.LockOpen else Icons.Rounded.Lock, null, Modifier.size(28.dp), tint = MaterialTheme.colorScheme.onPrimaryContainer)
    }
}

/**
 * Confirms it is you with the phone's own lock: fingerprint, face or screen lock on Android 10 and up, the
 * screen lock page below that. Returns a function that starts it; [onDone] gets true when it was you.
 */
@Composable
private fun rememberPhoneCheck(title: String, onDone: (Boolean) -> Unit): () -> Unit {
    val context = LocalContext.current
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        onDone(r.resultCode == Activity.RESULT_OK)
    }
    return {
        if (android.os.Build.VERSION.SDK_INT >= 29) PrivateLock.askPhone(context.activity() ?: context, title, onDone)
        else {
            val km = context.getSystemService(Context.KEYGUARD_SERVICE) as? android.app.KeyguardManager
            @Suppress("DEPRECATION")
            val intent = km?.createConfirmDeviceCredentialIntent(title, null)
            if (intent == null) onDone(false) else runCatching { launcher.launch(intent) }.onFailure { onDone(false) }
        }
    }
}

// ---------- unlock ----------

/** Asks for the PIN or password, or the phone's fingerprint. When it is right, [PrivateLock.unlocked] turns true. */
@Composable
fun UnlockPanel(modifier: Modifier = Modifier, title: String = "Private") {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val haptic = LocalHapticFeedback.current
    val setup by PrivateLock.setup.collectAsState()
    var typed by remember { mutableStateOf("") }
    var message by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var wrongTick by remember { mutableIntStateOf(0) }
    var waitMs by remember { mutableLongStateOf(PrivateLock.waitLeft()) }
    var forgot by remember { mutableStateOf(false) }
    val usePhone = setup.phone && PrivateLock.phoneCanUnlock(context)
    val what = if (setup.isPin) "PIN" else "password"

    if (forgot) {
        SetupPanel(onDone = { forgot = false }, onCancel = { forgot = false }, forgot = true, modifier = modifier)
        return
    }

    // The wait after too many wrong tries counts down on screen.
    LaunchedEffect(waitMs > 0) {
        while (true) {
            val left = PrivateLock.waitLeft()
            waitMs = left
            if (left <= 0) break
            delay(1000)
        }
    }
    val phone = rememberPhoneCheck("Open $title") { ok -> if (ok) PrivateLock.unlockedByPhone() }
    // The phone's prompt comes up by itself once, when the app is on screen.
    // Again each time the lock closes (the app went to the background), but not after a cancelled prompt.
    val owner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    val covered = LocalCovered.current
    val locks by PrivateLock.locks.collectAsState()
    LaunchedEffect(usePhone, locks, covered) {
        if (!usePhone || covered) return@LaunchedEffect
        owner.lifecycle.currentStateFlow.first { it.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED) }
        phone()
    }

    fun submit(secret: String) {
        if (busy || secret.isEmpty()) return
        busy = true
        scope.launch {
            when (val r = PrivateLock.tryUnlock(secret)) {
                TryResult.Right -> message = null
                is TryResult.Wrong -> {
                    wrongTick++
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    message = when {
                        r.waitMs > 0 -> "Wrong $what. Try again in ${LockMath.waitText(r.waitMs)}."
                        r.triesLeft <= 2 -> "Wrong $what. ${r.triesLeft} ${if (r.triesLeft == 1) "try" else "tries"} before a wait."
                        else -> "Wrong $what."
                    }
                    waitMs = r.waitMs
                }
                is TryResult.Wait -> { waitMs = r.ms; message = null }
            }
            typed = ""
            busy = false
        }
    }

    val shake = rememberShake(wrongTick)
    val waiting = waitMs > 0
    CenteredColumn(modifier) {
        LockBadge()
        Spacer(Modifier.height(Space.l))
        Text(title, style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.SemiBold))
        Spacer(Modifier.height(Space.xs))
        Text(
            when {
                waiting -> "Too many wrong tries. Try again in ${LockMath.waitText(waitMs)}."
                message != null -> message!!
                else -> "Enter your $what"
            },
            style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center,
            color = if (message != null || waiting) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(Space.xl))
        Box(Modifier.offset { IntOffset(shake.value.roundToInt(), 0) }) {
            if (setup.isPin) PinDots(setup.digits.coerceIn(LockMath.PIN_MIN, LockMath.PIN_MAX), typed.length, message != null && typed.isEmpty())
            else Box(Modifier.widthIn(max = 360.dp)) {
                WordBox(typed, { typed = it; message = null }, "Password", enabled = !busy && !waiting, onDone = { submit(typed) })
            }
        }
        Spacer(Modifier.height(Space.xl))
        if (setup.isPin) {
            PinPad(
                onDigit = { c ->
                    if (busy || waiting || typed.length >= setup.digits.coerceAtLeast(LockMath.PIN_MIN)) return@PinPad
                    typed += c
                    message = null
                    if (typed.length == setup.digits.coerceAtLeast(LockMath.PIN_MIN)) submit(typed)
                },
                onDelete = { if (!busy) typed = typed.dropLast(1) },
                extra = {
                    if (usePhone) IconButton(onClick = phone, modifier = Modifier.size(72.dp)) {
                        Icon(Icons.Rounded.Fingerprint, "Use fingerprint or screen lock", Modifier.size(32.dp))
                    }
                },
            )
        } else {
            Button(onClick = { submit(typed) }, enabled = !busy && !waiting && typed.isNotEmpty()) { Text("Open") }
            if (usePhone) TextButton(onClick = phone) {
                Icon(Icons.Rounded.Fingerprint, null, Modifier.size(20.dp))
                Spacer(Modifier.width(Space.s))
                Text("Use fingerprint or screen lock")
            }
        }
        Spacer(Modifier.height(Space.l))
        Box(Modifier.height(40.dp), contentAlignment = Alignment.Center) {
            if (busy) CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp)
            else TextButton(onClick = { forgot = true }) { Text("Forgot your $what?") }
        }
    }
}

// ---------- set up, change, forgot ----------

/**
 * Sets a PIN or a password. With [forgot], or when private things came from a backup or another phone and
 * no lock is set here yet, the phone's own screen lock must confirm it is you first. Private things stay
 * private: only the PIN or password is new.
 */
@Composable
fun SetupPanel(onDone: () -> Unit, onCancel: () -> Unit, modifier: Modifier = Modifier, forgot: Boolean = false, change: Boolean = false) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val haptic = LocalHapticFeedback.current
    val hasScreenLock = remember { PrivateLock.phoneHasScreenLock(context) }
    // Private things here, and no lock: they came from a backup or another phone. Only the phone's owner may set one.
    val inherited = remember { !PrivateLock.setup.value.isSet && PrivateMarks.count() > 0 }
    val mustConfirm = forgot || (inherited && hasScreenLock)
    var step by remember { mutableStateOf(if (mustConfirm) "confirm-phone" else if (change) "choose" else "intro") }
    var pin by remember { mutableStateOf(true) }
    var first by remember { mutableStateOf("") }
    var typed by remember { mutableStateOf("") }
    var message by remember { mutableStateOf<String?>(null) }
    var wrongTick by remember { mutableIntStateOf(0) }
    var saving by remember { mutableStateOf(false) }
    val shake = rememberShake(wrongTick)

    val confirm = rememberPhoneCheck("Confirm it is you") { ok ->
        if (ok) { step = "choose"; message = null } else { message = "Not confirmed. Try again." }
    }

    fun save() {
        saving = true
        scope.launch {
            PrivateLock.setUp(first, pin)
            saving = false
            if (PrivateLock.phoneCanUnlock(context) && !PrivateLock.setup.value.phone && !change) step = "phone" else onDone()
        }
    }

    fun next(value: String) {
        when (step) {
            "enter" -> {
                val ok = if (pin) LockMath.validPin(value) else LockMath.validPassword(value)
                if (!ok) {
                    message = if (pin) "Use ${LockMath.PIN_MIN} to ${LockMath.PIN_MAX} numbers." else "Use at least ${LockMath.PASSWORD_MIN} characters."
                    return
                }
                first = value; typed = ""; message = null; step = "again"
            }
            "again" -> {
                if (value != first) {
                    wrongTick++
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    message = "They do not match. Start again."
                    first = ""; typed = ""; step = "enter"
                    return
                }
                save()
            }
        }
    }

    BackHandler(enabled = step == "enter" || step == "again") { typed = ""; first = ""; message = null; step = "choose" }

    CenteredColumn(modifier) {
        AnimatedContent(step, transitionSpec = { fadeIn(tween(180)) togetherWith fadeOut(tween(120)) }, label = "setup") { at ->
            Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                when (at) {
                    "confirm-phone" -> {
                        LockBadge()
                        Spacer(Modifier.height(Space.l))
                        Title(if (forgot) "Forgot it?" else "Set a new lock")
                        Body(
                            when {
                                !hasScreenLock -> "Your phone has no screen lock, so ${Brand.name} cannot check it is you. Set a screen lock in the phone's settings, then come back."
                                forgot -> "Confirm it is you with your phone's screen lock or fingerprint. Then set a new PIN or password. Your private things stay private."
                                else -> "This app has private things from a backup or another phone. Confirm it is you with your phone's screen lock, then set a PIN or password."
                            },
                        )
                        message?.let { Spacer(Modifier.height(Space.s)); Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium) }
                        Spacer(Modifier.height(Space.xl))
                        if (hasScreenLock) Button(onClick = confirm) { Text("Confirm it is you") }
                        TextButton(onClick = onCancel) { Text("Cancel") }
                    }
                    "intro" -> {
                        LockBadge()
                        Spacer(Modifier.height(Space.l))
                        Title("Keep things private")
                        Body("Private things leave every list, search and home row. They open only in Settings › Private, with your PIN or password.")
                        Spacer(Modifier.height(Space.s))
                        Body(VAULT_NOTE)
                        Spacer(Modifier.height(Space.xl))
                        Button(onClick = { step = "choose" }) { Text("Set a lock") }
                        TextButton(onClick = onCancel) { Text("Not now") }
                    }
                    "choose" -> {
                        LockBadge()
                        Spacer(Modifier.height(Space.l))
                        Title(if (change) "Change the lock" else "Pick a lock")
                        Spacer(Modifier.height(Space.l))
                        Box(Modifier.widthIn(max = 420.dp)) {
                            GroupCard {
                                ListRow("PIN", "${LockMath.PIN_MIN} to ${LockMath.PIN_MAX} numbers", icon = Icons.Rounded.Pin, onClick = { pin = true; typed = ""; message = null; step = "enter" })
                                ListRow("Password", "Letters, numbers, anything", icon = Icons.Rounded.Password, onClick = { pin = false; typed = ""; message = null; step = "enter" })
                            }
                        }
                        Spacer(Modifier.height(Space.m))
                        TextButton(onClick = onCancel) { Text("Cancel") }
                    }
                    "enter", "again" -> {
                        val again = at == "again"
                        Title(if (again) "Again, to check" else if (pin) "Type a PIN" else "Type a password")
                        Text(
                            message ?: if (again) "Type it once more." else if (pin) "${LockMath.PIN_MIN} to ${LockMath.PIN_MAX} numbers." else "At least ${LockMath.PASSWORD_MIN} characters.",
                            style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center,
                            color = if (message != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(Modifier.height(Space.xl))
                        Box(Modifier.offset { IntOffset(shake.value.roundToInt(), 0) }) {
                            if (pin) PinDots(if (again) first.length else maxOf(LockMath.PIN_MIN, typed.length), typed.length, false)
                            else Box(Modifier.widthIn(max = 360.dp)) {
                                WordBox(typed, { typed = it; message = null }, if (again) "Password again" else "Password", enabled = !saving, onDone = { next(typed) })
                            }
                        }
                        Spacer(Modifier.height(Space.xl))
                        if (pin) {
                            PinPad(
                                onDigit = { c ->
                                    if (saving) return@PinPad
                                    val max = if (again) first.length else LockMath.PIN_MAX
                                    if (typed.length >= max) return@PinPad
                                    typed += c
                                    message = null
                                    if (again && typed.length == first.length) next(typed)
                                },
                                onDelete = { typed = typed.dropLast(1) },
                            )
                            Spacer(Modifier.height(Space.l))
                        }
                        Box(Modifier.height(48.dp), contentAlignment = Alignment.Center) {
                            when {
                                saving -> CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp)
                                !again || !pin -> Button(onClick = { next(typed) }, enabled = typed.isNotEmpty()) { Text(if (again) "Save" else "Next") }
                            }
                        }
                        TextButton(onClick = { typed = ""; first = ""; message = null; step = "choose" }, enabled = !saving) { Text("Back") }
                    }
                    "phone" -> {
                        LockBadge(open = true)
                        Spacer(Modifier.height(Space.l))
                        Title("Use your fingerprint too?")
                        Body("Open Private with the phone's fingerprint, face or screen lock. Your ${if (pin) "PIN" else "password"} always works too.")
                        Spacer(Modifier.height(Space.xl))
                        Button(onClick = { PrivateLock.setPhone(true); onDone() }) { Text("Use it") }
                        TextButton(onClick = onDone) { Text("Not now") }
                    }
                }
            }
        }
    }
}

@Composable
private fun Title(text: String) = Text(text, style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.SemiBold), textAlign = TextAlign.Center)

@Composable
private fun Body(text: String) = Text(
    text, Modifier.widthIn(max = 420.dp).padding(top = Space.s), style = MaterialTheme.typography.bodyMedium,
    color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center,
)

// ---------- gates ----------

/**
 * Shows [content] only while unlocked. Without a lock it offers to set one; locked, it asks for it.
 * Locks again after [PrivateLock.IDLE_MS] without a touch here.
 */
@Composable
fun PrivateGate(onCancel: () -> Unit, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    val setup by PrivateLock.setup.collectAsState()
    val unlocked by PrivateLock.unlocked.collectAsState()
    LaunchedEffect(unlocked) {
        if (!unlocked) return@LaunchedEffect
        PrivateLock.touch()
        while (true) {
            val left = PrivateLock.idleLeft()
            if (left <= 0) { PrivateLock.lock(); break }
            delay(left)
        }
    }
    when {
        !setup.isSet -> SetupPanel(onDone = {}, onCancel = onCancel, modifier = modifier)
        !unlocked -> UnlockPanel(modifier)
        else -> {
            // Open: private things join the library's lists too, with every action, until it locks.
            LaunchedEffect(Unit) { PrivateLock.reveal() }
            Box(
                modifier.fillMaxSize().pointerInput(Unit) {
                    awaitPointerEventScope {
                        while (true) { awaitPointerEvent(PointerEventPass.Initial); PrivateLock.touch() }
                    }
                },
            ) { content() }
        }
    }
}

/**
 * Wraps a whole app, outside its theme: put it around the app's root in setContent. With "Lock the whole
 * app" on, it covers the app until the lock is opened; the app underneath keeps its place. It also opens
 * the lock setup when "Make private" is tapped before any lock exists, and marks the item once the lock
 * is set.
 */
@Composable
fun AppLockGate(settings: app.obsi.core.data.SettingsStore, content: @Composable () -> Unit) {
    val context = LocalContext.current
    val setup by PrivateLock.setup.collectAsState()
    val unlocked by PrivateLock.unlocked.collectAsState()
    val pending by PrivateUi.pendingMark.collectAsState()
    val covered = setup.isSet && setup.wholeApp && !unlocked
    // Private things in the library's lists (Private was opened): a touch anywhere keeps them there, and
    // [PrivateLock.IDLE_MS] without one takes them out again, like sitting idle in Settings › Private.
    val revealed by PrivateLock.revealed.collectAsState()
    LaunchedEffect(revealed) {
        if (!revealed) return@LaunchedEffect
        while (true) {
            val left = PrivateLock.idleLeft()
            if (left <= 0) { PrivateLock.idleOut(); break }
            delay(left)
        }
    }
    Box(Modifier.fillMaxSize()) {
        Box(
            Modifier.fillMaxSize()
                .pointerInput(Unit) {
                    awaitPointerEventScope {
                        while (true) { awaitPointerEvent(PointerEventPass.Initial); if (PrivateLock.revealed.value) PrivateLock.touch() }
                    }
                }
                .then(if (covered) Modifier.clearAndSetSemantics {} else Modifier),
        ) {
            CompositionLocalProvider(LocalCovered provides covered) { content() }
        }
        if (covered) {
            val s by settings.state.collectAsState()
            MarginaliaTheme(s) {
                BackHandler { context.activity()?.moveTaskToBack(true) }
                Surface(
                    Modifier.fillMaxSize().pointerInput(Unit) {
                        awaitPointerEventScope { while (true) awaitPointerEvent().changes.forEach { it.consume() } }
                    },
                    color = MaterialTheme.colorScheme.background,
                ) {
                    UnlockPanel(Modifier.statusBarsPadding().navigationBarsPadding(), title = Brand.name)
                }
            }
        }
    }
    val waiting = pending
    if (waiting != null) {
        Dialog(onDismissRequest = { PrivateUi.pendingMark.value = null }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
            val s by settings.state.collectAsState()
            MarginaliaTheme(s) {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    SetupPanel(
                        onDone = {
                            PrivateMarks.setMany(waiting.first, waiting.second, true)
                            PrivateUi.pendingMark.value = null
                            val what = if (waiting.second.size == 1) "it" else "them"
                            Toast.makeText(context, "Made private. Find $what in Settings › Private.", Toast.LENGTH_SHORT).show()
                        },
                        onCancel = { PrivateUi.pendingMark.value = null },
                        modifier = Modifier.statusBarsPadding().navigationBarsPadding(),
                    )
                }
            }
        }
    }
}

// ---------- hold menu rows ----------

/** "Make private" for a hold menu. Says where it went. [after] closes the menu. */
fun makePrivateNow(context: Context, kind: String, id: String, after: () -> Unit = {}) {
    if (PrivateUi.makePrivate(kind, id)) {
        // While Private is open it stays in the list, so say when it goes.
        val said = if (PrivateLock.revealed.value) "Made private. It hides when Private locks." else "Made private. Find it in Settings › Private."
        Toast.makeText(context, said, Toast.LENGTH_SHORT).show()
    }
    after()
}

/** "Make not private" from a hold menu, on a private item shown while Private is open. */
fun makeNotPrivateNow(context: Context, kind: String, id: String, after: () -> Unit = {}) {
    PrivateUi.makeNotPrivate(kind, id)
    Toast.makeText(context, "Not private any more.", Toast.LENGTH_SHORT).show()
    after()
}

/**
 * The "Make private" row of a ⋮ or hold menu (a [DrawerMenu]). On an item that is private already (seen while
 * Private is open) it is "Make not private".
 */
@Composable
fun PrivateMenuItem(kind: String, id: String, onDone: () -> Unit) {
    val context = LocalContext.current
    val hidden by PrivateMarks.hidden.collectAsState()
    val revealed by PrivateLock.revealed.collectAsState()
    if (app.obsi.core.lock.PrivateMark.keyOf(kind, id) in hidden) {
        // Only with Private open: without the PIN nobody may undo it.
        if (!revealed) return
        MenuItem(
            text = { Text("Make not private") },
            leadingIcon = { Icon(Icons.Rounded.LockOpen, null) },
            onClick = { makeNotPrivateNow(context, kind, id, onDone) },
        )
        return
    }
    MenuItem(
        text = { Text("Make private") },
        leadingIcon = { Icon(Icons.Rounded.Lock, null) },
        onClick = { makePrivateNow(context, kind, id, onDone) },
    )
}

/** The "Make private" row of a hold sheet (a list of [ListRow]s). "Make not private" on an item already private. */
@Composable
fun PrivateListRow(kind: String, id: String, onDone: () -> Unit) {
    val context = LocalContext.current
    val hidden by PrivateMarks.hidden.collectAsState()
    val revealed by PrivateLock.revealed.collectAsState()
    if (app.obsi.core.lock.PrivateMark.keyOf(kind, id) in hidden) {
        // Only with Private open: without the PIN nobody may undo it.
        if (!revealed) return
        ListRow(Icons.Rounded.LockOpen, "Make not private", subtitle = "It stays in your lists when Private locks.") { makeNotPrivateNow(context, kind, id, onDone) }
        return
    }
    ListRow(Icons.Rounded.Lock, "Make private", subtitle = "Hide it here. Open it in Settings › Private.") { makePrivateNow(context, kind, id, onDone) }
}

/**
 * [this] without what is private for [kind], and again whenever something is made private or not. While
 * Private is open nothing is left out: private things show like any other (see [PrivateMarks.inLists]).
 */
@Composable
fun <T> List<T>.notPrivate(kind: String, idOf: (T) -> String): List<T> {
    val hidden by PrivateMarks.inLists.collectAsState()
    val list = this
    return remember(list, hidden, kind) { app.obsi.core.lock.PrivateRules.shown(list, hidden, kind, idOf) }
}

/** Playlists and folders without the private ones and what sits inside a private folder. All of them while Private is open. */
@Composable
fun List<app.obsi.core.data.Playlist>.notPrivatePlaylists(): List<app.obsi.core.data.Playlist> {
    val hidden by PrivateMarks.inLists.collectAsState()
    val list = this
    return remember(list, hidden) { app.obsi.core.lock.PrivateRules.playlists(list, hidden) }
}

// ---------- the Private place ----------

/** Settings › Private: everything private in this app, and the lock's own settings. Asks for the lock first. */
@Composable
fun PrivatePlace(onBack: () -> Unit) {
    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        BackRow("Private", onBack)
        PrivateGate(onCancel = onBack, modifier = Modifier.navigationBarsPadding()) { PrivateContents(onBack) }
    }
}

@Composable
private fun PrivateContents(onBack: () -> Unit) {
    val context = LocalContext.current
    val host = context.applicationContext as? ObsiHost
    val setup by PrivateLock.setup.collectAsState()
    val hidden by PrivateMarks.hidden.collectAsState()
    val items by produceState<List<PrivateItem>?>(null, hidden) {
        value = withContext(Dispatchers.IO) { runCatching { host?.privateItems().orEmpty() }.getOrDefault(emptyList()) }
    }
    var changing by remember { mutableStateOf(false) }
    var askOff by remember { mutableStateOf(false) }
    var open by remember { mutableStateOf(setOf<String>()) }
    val what = if (setup.isPin) "PIN" else "password"
    // Hold a row to pick several, then Make not private for all of them at once, with Undo.
    var picked by remember { mutableStateOf(listOf<String>()) }
    val notices = remember { androidx.compose.material3.SnackbarHostState() }
    val scope = rememberCoroutineScope()
    fun togglePick(k: String) { picked = if (k in picked) picked - k else picked + k }

    if (changing) {
        BackHandler { changing = false }
        SetupPanel(onDone = { changing = false }, onCancel = { changing = false }, change = true)
        return
    }

    if (picked.isNotEmpty()) BackHandler { picked = emptyList() }
    Box(Modifier.fillMaxSize()) {
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 40.dp)) {
        val list = items
        if (list == null) item("loading") {
            Box(Modifier.fillMaxWidth().padding(Space.xxl), contentAlignment = Alignment.Center) { CircularProgressIndicator(Modifier.size(28.dp), strokeWidth = 2.dp) }
        } else if (list.isEmpty()) item("empty") {
            EmptyState(
                Icons.Rounded.Lock, "Nothing private yet",
                "Hold anything in your library and tap Make private. It leaves every list, search and home row, and shows only here.",
            )
        } else {
            item("open-note") {
                Text(
                    "While Private is open, these show in your library too, with play, queue and everything else. They hide again when it locks.",
                    Modifier.padding(horizontal = Space.gutter, vertical = Space.s),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            list.groupBy { it.group }.forEach { (group, rows) ->
                item("g-$group") { GroupLabel(group, Modifier.padding(horizontal = Space.gutter, vertical = Space.xs), trailing = rows.size.toString()) }
                item("c-$group") {
                    Box(Modifier.padding(horizontal = Space.gutter, vertical = Space.xs)) {
                        GroupCard {
                            rows.forEach { p ->
                                val k = p.kind + ":" + p.id
                                PrivateRow(
                                    p, expanded = k in open,
                                    onToggle = if (p.children.isNotEmpty()) ({ open = if (k in open) open - k else open + k }) else null,
                                    onUnmark = {
                                        PrivateUi.makeNotPrivate(p.kind, p.id)
                                        scope.undoNotice(notices, BulkWords.madeNotPrivate(1)) { PrivateMarks.set(p.kind, p.id, true) }
                                    },
                                    picking = picked.isNotEmpty(), picked = k in picked,
                                    onPick = { togglePick(k) },
                                )
                                if (k in open) p.children.forEach { c -> PrivateRow(c, child = true) }
                            }
                        }
                    }
                }
            }
        }
        item("lock") {
            Section("Lock", footer = VAULT_NOTE) {
                ListRow("Lock now", "Private things leave your library again.", icon = Icons.Rounded.Lock, onClick = { onBack(); PrivateLock.lock() })
                ListRow("Change $what", icon = Icons.Rounded.Password, onClick = { changing = true })
                if (PrivateLock.phoneCanUnlock(context)) ListRow(
                    "Use fingerprint or screen lock", "Opens Private without typing.", icon = Icons.Rounded.Fingerprint,
                    onClick = { PrivateLock.setPhone(!setup.phone) },
                ) { Switch(checked = setup.phone, onCheckedChange = { PrivateLock.setPhone(it) }) }
                ListRow(
                    "Lock the whole app", "Asks each time you open ${Brand.name}.", icon = Icons.Rounded.Lock,
                    onClick = { PrivateLock.setWholeApp(!setup.wholeApp) },
                ) { Switch(checked = setup.wholeApp, onCheckedChange = { PrivateLock.setWholeApp(it) }) }
                ListRow(
                    "Turn off the lock", "Everything private shows in your lists again.", icon = Icons.Rounded.LockOpen,
                    titleColor = MaterialTheme.colorScheme.error, onClick = { askOff = true },
                )
            }
        }
    }

    SelectBar(
        picking = picked.isNotEmpty(), count = picked.size, onCancel = { picked = emptyList() },
        actions = BulkActions(
            makeNotPrivate = {
                // Keys are "kind:id"; each kind is undone with its own ids.
                val byKind = picked.groupBy({ it.substringBefore(':') }, { it.substringAfter(':') })
                byKind.forEach { (kind, ids) -> PrivateMarks.setMany(kind, ids, false) }
                val n = picked.size
                picked = emptyList()
                scope.undoNotice(notices, BulkWords.madeNotPrivate(n)) { byKind.forEach { (kind, ids) -> PrivateMarks.setMany(kind, ids, true) } }
            },
            selectAll = { picked = items.orEmpty().map { it.kind + ":" + it.id } },
        ).toSelectActions(),
        modifier = Modifier.align(Alignment.TopCenter),
    )
    androidx.compose.material3.SnackbarHost(notices, Modifier.align(Alignment.BottomCenter).padding(bottom = 8.dp)) { ObsiSnackbar(it) }
    }

    if (askOff) AlertDialog(
        onDismissRequest = { askOff = false },
        title = { Text("Turn off the lock?") },
        text = { Text("Everything private shows in your lists, search and home rows again. You can set a lock again any time.") },
        confirmButton = { TextButton(onClick = { askOff = false; PrivateLock.turnOff() }) { Text("Turn off", color = MaterialTheme.colorScheme.error) } },
        dismissButton = { TextButton(onClick = { askOff = false }) { Text("Keep it") } },
    )
}

/** One private thing: its picture, name and line under it. A tap opens it. */
@Composable
private fun PrivateRow(
    p: PrivateItem, child: Boolean = false, expanded: Boolean = false, onToggle: (() -> Unit)? = null, onUnmark: (() -> Unit)? = null,
    /** Picking several: a tap picks, and hold starts picking. Null for a row inside another, which is not marked itself. */
    picking: Boolean = false, picked: Boolean = false, onPick: (() -> Unit)? = null,
) {
    val scheme = MaterialTheme.colorScheme
    Row(
        Modifier.fillMaxWidth().groupGap()
            .background(if (picked) scheme.secondaryContainer else androidx.compose.ui.graphics.Color.Transparent)
            .combinedClickable(
                onLongClick = onPick,
                onClick = { if (picking && onPick != null) onPick() else if (p.opens) { PrivateUi.opening.value = p } else { onToggle?.invoke() } },
            )
            .padding(start = if (child) Space.xxl else Space.l, end = Space.xs, top = 10.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val w = if (child) 56.dp else 72.dp
        Box(Modifier.width(w).height(w * 9 / 16).clip(RoundedCornerShape(Radius.thumb)).background(scheme.surfaceContainerHigh), contentAlignment = Alignment.Center) {
            if (p.thumb.isNotEmpty()) AsyncImage(p.thumb, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
            else Icon(Icons.Rounded.Lock, null, Modifier.size(18.dp), tint = scheme.onSurfaceVariant)
        }
        Spacer(Modifier.width(Space.m))
        Column(Modifier.weight(1f)) {
            Text(p.title, style = MaterialTheme.typography.bodyLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (p.subtitle.isNotEmpty()) Text(p.subtitle, style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (onToggle != null) IconButton(onClick = onToggle) {
            Icon(if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore, if (expanded) "Hide what is inside" else "Show what is inside")
        }
        if (onUnmark != null && !picking) IconButton(onClick = onUnmark) { Icon(Icons.Rounded.LockOpen, "Make not private", tint = scheme.onSurfaceVariant) }
    }
}
