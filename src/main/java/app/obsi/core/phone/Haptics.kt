package app.obsi.core.phone

import android.os.Build
import android.view.HapticFeedbackConstants
import android.view.View

/**
 * Light ticks for the few taps that start or stop something, so the phone answers the hand. Uses the view's own
 * haptics: it follows the phone's "Touch feedback" setting and needs no permission. In Compose:
 * `Haptics.start(LocalView.current)`. Never on buttons the system already ticks (media controls, the keyboard).
 */
object Haptics {
    /** Something started (a timer, reading aloud) or was kept (a highlight): a confirm tick on Android 11+. */
    fun start(view: View) {
        view.performHapticFeedback(if (Build.VERSION.SDK_INT >= 30) HapticFeedbackConstants.CONFIRM else HapticFeedbackConstants.VIRTUAL_KEY)
    }

    /** Something stopped or was finished: a clock tick, a little softer than start. */
    fun stop(view: View) {
        view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
    }

    /** A hold opened a menu. */
    fun hold(view: View) {
        view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
    }

    /** Something was refused (nothing to stop, an empty field). */
    fun no(view: View) {
        view.performHapticFeedback(if (Build.VERSION.SDK_INT >= 30) HapticFeedbackConstants.REJECT else HapticFeedbackConstants.LONG_PRESS)
    }
}
