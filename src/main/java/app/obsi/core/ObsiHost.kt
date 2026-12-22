package app.obsi.core

import android.content.Context
import app.obsi.core.data.AppSettings
import app.obsi.core.data.SettingsStore
import app.obsi.core.data.VaultStore
import app.obsi.core.update.SelfUpdate
import kotlinx.coroutines.flow.StateFlow

/** What the shared screens need from the app. Each app's Application class is one. */
interface ObsiHost {
    val settings: SettingsStore
    val vaults: VaultStore
    val updates: SelfUpdate
    /** Tags picked lately, newest first. */
    val recentTags: StateFlow<List<String>>

    /**
     * The template data of the video or article you used last, so the template editor shows what each
     * kind of data really holds. Empty when the library is empty. Called off the main thread.
     */
    fun sampleVariables(s: AppSettings): Map<String, String>

    /**
     * The light and dark colours for core's widgets (the daily highlight, Review, Continue), when this app's own
     * widgets have a look of their own: then every widget on the home screen matches. Null: the app's theme.
     */
    fun widgetLooks(context: Context): Pair<app.obsi.core.widget.WidgetLook.Colors, app.obsi.core.widget.WidgetLook.Colors>? = null

    /** The app icon choices. Each app has its own icons. */
    @androidx.compose.runtime.Composable
    fun IconPicker()

    /** What Settings › Export offers: highlights, the library, feeds. Empty hides it. Called when Export opens. */
    fun exportChoices(): List<app.obsi.core.ui.ExportChoice> = emptyList()

    /** Shows the lock screen player now. An app without one does nothing. */
    fun previewLockScreen(context: Context) {}

    /**
     * Plays a YouTube video inside the app, like a film's trailer, without saving it to the library.
     * False when the app has no player of its own: then the caller opens the link elsewhere.
     */
    fun playVideo(context: Context, videoId: String): Boolean = false

    /** The first YouTube video for a search, like a film's trailer, as its id. Null when the app cannot search. */
    suspend fun findVideo(query: String): String? = null

    /**
     * Everything marked private in this app, for the Private place in Settings: one [app.obsi.core.lock.PrivateItem]
     * per marked item that still exists. Called off the main thread. Tapping one sets
     * [app.obsi.core.lock.PrivateUi.opening]; the app opens it.
     */
    fun privateItems(): List<app.obsi.core.lock.PrivateItem> = emptyList()

    /**
     * YouTube videos for a search, best first, for "Find the source". Empty when the app cannot search
     * YouTube: then only Wikiquote is asked. Called off the main thread.
     */
    suspend fun findVideos(query: String, max: Int = 8): List<app.obsi.core.data.VideoHit> = emptyList()

    /** The captions of a YouTube video, to check where a quote is said in it. Null when the app cannot get them. */
    suspend fun captionsOf(videoId: String): List<app.obsi.core.data.Cue>? = null
}
