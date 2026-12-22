package app.obsi.core.widget

import android.content.Context
import android.content.res.ColorStateList
import android.os.Build
import android.widget.RemoteViews
import androidx.compose.ui.graphics.toArgb
import app.obsi.core.ObsiHost
import app.obsi.core.data.AppSettings

/**
 * The widgets wear the app's own theme: the palette and accent picked in Settings › Look, light or dark the way
 * the app is (with "Auto", they follow the phone as it switches, with no redraw). So a widget looks like a
 * piece of the app on the home screen, not a stranger.
 *
 * Android 12 and up only: older phones keep the widget's built-in colours, which match the default theme.
 * Each widget says which of its views has which part ([Part]) and calls [paint] after it fills them in.
 */
object WidgetLook {
    enum class Part {
        /** The card itself. */
        Surface,
        /** Main text. */
        Text,
        /** Small text under it. */
        Muted,
        /** Text in the accent, like an answer. */
        AccentText,
        /** A soft accent pill with accent text: "3 to review", Add, Search. */
        Pill,
        /** A filled accent button with text on it: "Got it". */
        Button,
        /** An icon button in the accent. */
        Icon,
        /** A quiet icon, such as a widget's refresh: the muted text colour. */
        MutedIcon,
        /** A soft pill behind an accent icon: Play. */
        PillIcon,
        /** A progress bar. */
        Bar,
        /** The thin accent line beside a quote. */
        Rule,
    }

    /** The colours for one look, light or dark. */
    data class Colors(val surface: Int, val text: Int, val muted: Int, val accent: Int, val pill: Int, val onAccent: Int, val rule: Int)

    /** Paints [parts] in the app's theme. Does nothing before Android 12. */
    fun paint(context: Context, views: RemoteViews, parts: List<Pair<Int, Part>>) {
        if (Build.VERSION.SDK_INT < 31) return
        val (day, night) = looks(context)
        for ((id, part) in parts) apply(views, id, part, day, night)
    }

    /** The light and the dark look for the app's settings. With a fixed appearance both are the same. */
    fun looks(context: Context): Pair<Colors, Colors> {
        // An app whose own widgets have their own look (ObsiTime) gives it here, so all its widgets match.
        runCatching { (context.applicationContext as? ObsiHost)?.widgetLooks(context) }.getOrNull()?.let { return it }
        val s = runCatching { (context.applicationContext as? ObsiHost)?.settings?.value }.getOrNull() ?: AppSettings()
        val p = app.obsi.core.ui.paletteOf(s.themePreset, s.customPalettes)
        fun of(mode: String): Colors {
            val dark = mode != "light"
            val accent = if (s.accentOverride != 0L) s.accentOverride.toInt() else (if (dark) p.accent else p.accentLight).toArgb()
            return WidgetColors.of(
                surface = app.obsi.core.ui.backgroundFor(p, mode).toArgb(),
                text = (if (dark) p.textDark else p.textLight).toArgb(),
                accent = accent,
                dark = dark,
            )
        }
        return when (val mode = s.appearance) {
            "light", "dusk", "dark", "oled" -> of(mode).let { it to it }
            else -> of("light") to of("dark")
        }
    }

    @androidx.annotation.RequiresApi(31)
    private fun apply(v: RemoteViews, id: Int, part: Part, day: Colors, night: Colors) {
        fun text(pick: (Colors) -> Int) = v.setColorInt(id, "setTextColor", pick(day), pick(night))
        fun tint(method: String, pick: (Colors) -> Int) =
            v.setColorStateList(id, method, ColorStateList.valueOf(pick(day)), ColorStateList.valueOf(pick(night)))
        when (part) {
            Part.Surface -> tint("setBackgroundTintList") { it.surface }
            Part.Text -> text { it.text }
            Part.Muted -> text { it.muted }
            Part.AccentText -> text { it.accent }
            Part.Pill -> { tint("setBackgroundTintList") { it.pill }; text { it.accent } }
            Part.Button -> { tint("setBackgroundTintList") { it.accent }; text { it.onAccent } }
            Part.Icon -> tint("setImageTintList") { it.accent }
            Part.MutedIcon -> tint("setImageTintList") { it.muted }
            Part.PillIcon -> { tint("setBackgroundTintList") { it.pill }; tint("setImageTintList") { it.accent } }
            Part.Bar -> { tint("setProgressTintList") { it.accent }; tint("setProgressBackgroundTintList") { it.pill } }
            Part.Rule -> tint("setImageTintList") { it.rule }
        }
    }
}

/** The widget colours worked out from the theme's three, with no Android in them so they can be tested. */
object WidgetColors {
    fun of(surface: Int, text: Int, accent: Int, dark: Boolean): WidgetLook.Colors = WidgetLook.Colors(
        surface = opaque(surface),
        text = opaque(text),
        muted = mix(text, surface, 0.35f),
        accent = opaque(accent),
        pill = mix(surface, accent, if (dark) 0.22f else 0.14f),
        onAccent = if (luminance(accent) > 0.45f) 0xFF1A1512.toInt() else 0xFFFFFFFF.toInt(),
        rule = mix(surface, accent, 0.6f),
    )

    /** [a] moved toward [b] by [t] (0 is all [a], 1 is all [b]). Always opaque. */
    fun mix(a: Int, b: Int, t: Float): Int {
        val u = t.coerceIn(0f, 1f)
        fun ch(shift: Int) = Math.round(((a shr shift) and 0xFF) * (1 - u) + ((b shr shift) and 0xFF) * u).coerceIn(0, 255)
        return (0xFF shl 24) or (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
    }

    /** The same rough lightness the app's theme uses to pick text on its accent. */
    fun luminance(c: Int): Float =
        (0.2126f * ((c shr 16) and 0xFF) + 0.7152f * ((c shr 8) and 0xFF) + 0.0722f * (c and 0xFF)) / 255f

    private fun opaque(c: Int) = c or (0xFF shl 24)
}
