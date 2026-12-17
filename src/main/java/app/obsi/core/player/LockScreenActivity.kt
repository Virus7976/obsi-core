package app.obsi.core.player

import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.core.content.ContextCompat
import app.obsi.core.ui.LockScreen
import app.obsi.core.ui.MarginaliaTheme

/**
 * The lock screen player. It shows over the keyguard while audio plays, like a music app's own lock screen.
 * Look and feel come from Settings > Lock screen. Shared by every Obsi app with a player; the app's
 * Application is a [PlayerApp].
 */
class LockScreenActivity : ComponentActivity() {
    private val unlocked = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = finish()
    }

    private val host get() = application as PlayerApp

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Shown when you wake the phone, like a music app. It never turns the screen on by itself: it opens as the
        // screen goes off, so turning it on made the screen time out, open it again and light up, over and over.
        setShowWhenLocked(true)
        enableEdgeToEdge()
        val h = host
        h.player.connectService(this)
        ContextCompat.registerReceiver(this, unlocked, IntentFilter(Intent.ACTION_USER_PRESENT), ContextCompat.RECEIVER_NOT_EXPORTED)
        setContent {
            val settings by h.settings.state.collectAsState()
            MarginaliaTheme(settings) {
                LockScreen(h.lockHost, onUnlock = ::unlock, onClose = { finish() })
            }
        }
    }

    // The lock screen always starts locked, so a phone that wakes up in a pocket cannot skip or pause.
    override fun onStart() {
        super.onStart()
        host.player.setLocked(true)
    }

    // The screen went off: lock again for the next time it wakes.
    override fun onStop() {
        if (getSystemService(KeyguardManager::class.java).isKeyguardLocked) host.player.setLocked(true)
        super.onStop()
    }

    /** Asks Android to show the PIN or fingerprint prompt, then leaves. */
    private fun unlock() {
        val km = getSystemService(KeyguardManager::class.java)
        if (!km.isKeyguardLocked) { finish(); return }
        km.requestDismissKeyguard(this, object : KeyguardManager.KeyguardDismissCallback() {
            override fun onDismissSucceeded() = finish()
        })
    }

    override fun onDestroy() {
        runCatching { unregisterReceiver(unlocked) }
        super.onDestroy()
    }

    companion object {
        /** Shows the lock screen. Android may refuse from the background unless "display over other apps" is allowed. */
        fun launch(context: Context) {
            val i = Intent(context, LockScreenActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_NO_ANIMATION or Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS)
            runCatching { context.startActivity(i) }
        }
    }
}
