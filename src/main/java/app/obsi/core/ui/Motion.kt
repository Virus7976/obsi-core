package app.obsi.core.ui

import android.content.ContentResolver
import android.content.Context
import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.spring
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext

/** How bouncy our own animations are. The Material components follow the motion scheme. */
data class Spring(val damping: Float, val stiffness: Float) {
    fun <T> spec(): FiniteAnimationSpec<T> = spring(damping, stiffness)
}

val LocalSpring = staticCompositionLocalOf { Spring(0.62f, 380f) }

fun springFor(motion: String) = when (motion) {
    "calm" -> Spring(0.9f, 420f)
    "playful" -> Spring(0.42f, 300f)
    else -> Spring(0.62f, 380f)
}

/** The status bar icon colour a reader theme asks for: dark icons on a light page. Null means the app decides. */
object BarIcons {
    var light by androidx.compose.runtime.mutableStateOf<Boolean?>(null)
}

/**
 * True when the phone's "Remove animations" is on (animator duration scale 0). Then moves land at once instead
 * of sliding or springing, and nothing leans after a finger. It follows the setting while the app runs: change
 * it in the phone's settings and every screen picks it up, no restart. Every Obsi gesture and pop-out asks this
 * one function.
 */
@Composable
fun reduceMotion(): Boolean {
    val context = LocalContext.current
    remember(context) { MotionSetting.watch(context) }
    return MotionSetting.still
}

/**
 * The "Remove animations" setting, read once and then kept up to date by one watcher for the whole app (not one
 * per row of a list). Use [reduceMotion] in a screen; this is for code outside one.
 */
object MotionSetting {
    /** True while animations are off. A snapshot state: a screen that reads it redraws when it changes. */
    var still by mutableStateOf(false)
        private set

    private var watching = false

    /** Starts watching the setting, once per app. Safe to call often; call it on the main thread. */
    fun watch(context: Context) {
        if (watching) return
        val resolver = runCatching { context.applicationContext?.contentResolver ?: context.contentResolver }.getOrNull() ?: return
        watching = true
        still = animationsOff(resolver)
        runCatching {
            resolver.registerContentObserver(
                Settings.Global.getUriFor(Settings.Global.ANIMATOR_DURATION_SCALE), false,
                object : ContentObserver(Handler(Looper.getMainLooper())) {
                    override fun onChange(selfChange: Boolean) { still = animationsOff(resolver) }
                },
            )
        }
    }

    /** Reads the setting now. */
    fun animationsOff(resolver: ContentResolver): Boolean =
        runCatching { Settings.Global.getFloat(resolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f }.getOrDefault(false)
}
