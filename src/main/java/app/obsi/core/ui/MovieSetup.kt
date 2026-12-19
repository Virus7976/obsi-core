@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package app.obsi.core.ui

import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import app.obsi.core.data.Secrets
import app.obsi.core.movie.Movies
import app.obsi.core.movie.OpenSubtitles
import app.obsi.core.movie.SubtitleSources
import app.obsi.core.movie.Tmdb
import app.obsi.core.movie.Wyzie
import kotlinx.coroutines.launch

/**
 * The one text box of the movie screens: a soft rounded field, like Search, with a grey hint inside.
 * [lines] above 1 makes it grow for longer text.
 */
@Composable
fun ObsiField(
    value: String,
    onValue: (String) -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier,
    mono: Boolean = false,
    password: Boolean = false,
    lines: Int = 1,
    focus: FocusRequester? = null,
) {
    val scheme = MaterialTheme.colorScheme
    val style = (if (mono) MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace) else MaterialTheme.typography.bodyLarge)
        .copy(color = scheme.onSurface)
    BasicTextField(
        value = value, onValueChange = onValue, singleLine = lines == 1, minLines = lines, textStyle = style,
        cursorBrush = SolidColor(scheme.primary),
        visualTransformation = if (password) PasswordVisualTransformation() else VisualTransformation.None,
        keyboardOptions = if (password) KeyboardOptions(keyboardType = KeyboardType.Password) else KeyboardOptions.Default,
        modifier = modifier.fillMaxWidth().heightIn(min = 48.dp).clip(RoundedCornerShape(Radius.tile)).background(scheme.surfaceContainerHigh)
            .then(if (focus != null) Modifier.focusRequester(focus) else Modifier),
        decorationBox = { field ->
            Box(Modifier.padding(horizontal = 16.dp, vertical = 13.dp), contentAlignment = Alignment.CenterStart) {
                if (value.isEmpty()) Text(placeholder, style = style.copy(color = scheme.onSurfaceVariant), maxLines = lines)
                field()
            }
        },
    )
}

/** Asks the source with [key] for something it surely has. Null when the key works; else what went wrong. */
internal suspend fun checkKey(which: MovieKey, key: String): String? = runCatching {
    when (which) {
        MovieKey.TMDB -> Tmdb(key).search("Alien", 1979)
        MovieKey.WYZIE -> Wyzie(key).search(348, "en")
        MovieKey.OPEN -> OpenSubtitles(key).search("Alien", 1979, "en")
    }
    null
}.getOrElse { e -> (e as? OpenSubtitles.Problem)?.message ?: "That key did not work. Check it and try again." }

/** A key on the clipboard that looks like one, so Paste can offer it. */
private fun clipKey(ctx: Context): String? {
    val cm = ctx.getSystemService(ClipboardManager::class.java) ?: return null
    val t = runCatching { cm.primaryClip?.getItemAt(0)?.coerceToText(ctx)?.toString() }.getOrNull()?.trim().orEmpty()
    return t.takeIf { it.length in 16..400 && !it.contains(' ') && !it.contains('\n') }
}

/**
 * Sets one key, the easy way: a button to the free key page, Paste, and a check that it works before
 * it is kept. A key the app came with shows as built in; your own key is used before it.
 */
@Composable
internal fun KeySheet(which: MovieKey, onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    val st = Movies.store(ctx)
    val s = st.settings.value
    val saved = Secrets.open(when (which) { MovieKey.TMDB -> s.tmdbKey; MovieKey.WYZIE -> s.wyzieKey; MovieKey.OPEN -> s.apiKey })
    val builtIn = SubtitleSources.hasBuiltIn(ctx, when (which) { MovieKey.TMDB -> "obsi_tmdb_key"; MovieKey.WYZIE -> "obsi_wyzie_key"; MovieKey.OPEN -> "obsi_os_key" })
    var key by remember { mutableStateOf(saved) }
    var checking by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf<String?>(null) }
    var works by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val resumed = rememberResumeTick()
    // Back from the key page with a key copied: it is offered at once.
    val onClip = remember(resumed) { clipKey(ctx)?.takeIf { it != key } }
    fun store(v: String) = st.setSettings {
        val sealed = if (v.isBlank()) "" else Secrets.seal(v.trim())
        when (which) { MovieKey.TMDB -> it.copy(tmdbKey = sealed); MovieKey.WYZIE -> it.copy(wyzieKey = sealed); MovieKey.OPEN -> it.copy(apiKey = sealed) }
    }
    fun save() {
        val v = key.trim()
        if (v.isEmpty()) { store(""); onDismiss(); return }
        checking = true; problem = null
        scope.launch {
            val p = checkKey(which, v)
            checking = false
            if (p == null) { works = true; store(v); kotlinx.coroutines.delay(600); onDismiss() } else problem = p
        }
    }
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    SmoothSheet(onDismissRequest = onDismiss, sheetState = sheet) {
        Column(
            Modifier.imePadding().navigationBarsPadding().padding(horizontal = Space.gutter).padding(bottom = Space.l),
            verticalArrangement = Arrangement.spacedBy(Space.m),
        ) {
            SheetHeader(which.title, if (builtIn && saved.isBlank()) "Built in. Your own key is used first." else null)
            Caption(which.help)
            PillButton("Get a free key", onClick = { openLink(ctx, which.page) }, tone = PillTone.Quiet)
            ObsiField(key, { key = it; problem = null; works = false }, "Paste the key here", mono = true)
            if (onClip != null && key.isBlank()) Row(verticalAlignment = Alignment.CenterVertically) {
                Text("A key is copied.", Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                RowAction("Paste", { key = onClip; problem = null })
            }
            when {
                checking -> Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                    Text("Checking the key…", Modifier.padding(start = Space.s), style = MaterialTheme.typography.bodyMedium)
                }
                works -> Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Rounded.CheckCircle, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.primary)
                    Text("It works.", Modifier.padding(start = Space.s), style = MaterialTheme.typography.bodyMedium)
                }
                problem != null -> Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Rounded.ErrorOutline, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.error)
                    Text(problem!!, Modifier.padding(start = Space.s), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                if (saved.isNotBlank()) PillButton("Remove", onClick = { store(""); onDismiss() }, Modifier.weight(1f), tone = PillTone.Quiet)
                PillButton(if (problem != null) "Try again" else "Save", onClick = { save() }, Modifier.weight(1f), enabled = !checking)
            }
        }
    }
}

/** Your OpenSubtitles name and password, for 20 downloads a day. The password is locked on the phone. */
@Composable
internal fun AccountSheet(onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    val st = Movies.store(ctx)
    var user by remember { mutableStateOf(st.settings.value.osUser) }
    var pass by remember { mutableStateOf(Secrets.open(st.settings.value.osPass)) }
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    SmoothSheet(onDismissRequest = onDismiss, sheetState = sheet) {
        Column(
            Modifier.imePadding().navigationBarsPadding().padding(horizontal = Space.gutter).padding(bottom = Space.l),
            verticalArrangement = Arrangement.spacedBy(Space.m),
        ) {
            SheetHeader("OpenSubtitles account", "Signed in, you get 20 a day instead of 5.")
            ObsiField(user, { user = it }, "User name")
            ObsiField(pass, { pass = it }, "Password", password = true)
            Caption("Leave both empty to sign out.")
            PillButton("Save", onClick = { st.setSettings { it.copy(osUser = user.trim(), osPass = Secrets.seal(pass)) }; onDismiss() })
        }
    }
}

/**
 * Says plainly what works now and what needs one step, for the start sheet and the movie page.
 * Finding films needs nothing; subtitles need one free key unless the app came with one.
 */
@Composable
fun SubtitlesSetupCard(modifier: Modifier = Modifier) {
    val ctx = LocalContext.current
    val s by Movies.store(ctx).settings.collectAsState()
    val ready = remember(s) { SubtitleSources.any(ctx) }
    var open by remember { mutableStateOf(false) }
    if (ready) return
    GroupCard(modifier) {
        ListRow(
            "Subtitles need one free key", "It takes a minute. Without it, the app listens instead.", null,
            onClick = { open = true }, trailing = { RowAction("Set up", { open = true }) },
        )
    }
    if (open) KeySheet(MovieKey.WYZIE, onDismiss = { open = false })
}

/** Counts each return to the app, so what depends on the clipboard or a setting is read again. */
@Composable
internal fun rememberResumeTick(): Int {
    var n by remember { mutableStateOf(0) }
    val owner = androidx.compose.ui.platform.LocalLifecycleOwner.current
    androidx.compose.runtime.DisposableEffect(owner) {
        val o = androidx.lifecycle.LifecycleEventObserver { _, e -> if (e == androidx.lifecycle.Lifecycle.Event.ON_RESUME) n++ }
        owner.lifecycle.addObserver(o)
        onDispose { owner.lifecycle.removeObserver(o) }
    }
    return n
}
