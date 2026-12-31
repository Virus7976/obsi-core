package app.obsi.core.movie

import android.app.Activity
import android.app.AlertDialog
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionConfig
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.DisplayMetrics
import android.view.Display
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import app.obsi.core.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The see-through screen every Save scene tap goes through: it finds the moment, tries the sources that need
 * no question (the movie's own frame, from its link), and only when the movie plays on this phone with no link
 * to it asks Android for one screen grab. The first time, it first says why Android asks.
 *
 * The grab itself is [SceneCaptureService]: Android 14 and up only lets a foreground service of the
 * "mediaProjection" kind take it. This screen then steps aside, so the movie, not this app, is on screen.
 */
class SceneActivity : ComponentActivity() {
    private var token: String? = null
    private val fromApp get() = intent.getBooleanExtra(SceneSaver.EXTRA_FROM_APP, false)

    private val ask = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { r -> answered(r.resultCode, r.data) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState != null) {
            // Made again while Android's question was up: its answer still comes here.
            token = savedInstanceState.getString("token")
            if (token == null) finish()
            return
        }
        val quote = intent.getBooleanExtra(SceneSaver.EXTRA_QUOTE, false)
        val app = applicationContext
        SceneSaver.scope.launch {
            val mo = runCatching { SceneSaver.begin(app, quote) }.getOrNull()
            if (mo == null) {
                withContext(Dispatchers.Main) { tell("No movie is on."); finish() }
                return@launch
            }
            val r = runCatching { SceneSaver.quiet(app, mo) }.getOrElse { SceneSaver.Try("Not saved.") }
            withContext(Dispatchers.Main) {
                if (r.needScreen && !isFinishing && !isDestroyed) { token = mo.token; explain() }
                else { if (!fromApp) tell(r.said); finish() }
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        token?.let { outState.putString("token", it) }
    }

    private fun tell(said: String) { if (said.isNotBlank()) Toast.makeText(applicationContext, said, Toast.LENGTH_SHORT).show() }

    /** The first time only: one line on why Android asks. Then Android's own question. */
    private fun explain() {
        val prefs = getSharedPreferences("obsi-movie", Context.MODE_PRIVATE)
        if (prefs.getBoolean("sceneAsked", false)) return askAndroid()
        val name = runCatching { packageManager.getApplicationLabel(applicationInfo).toString() }.getOrDefault("This app")
        AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle("Save scene")
            .setMessage("Android asks once each time so $name can grab this frame.")
            .setPositiveButton("Continue") { _, _ -> prefs.edit().putBoolean("sceneAsked", true).apply(); askAndroid() }
            .setNegativeButton("Cancel") { _, _ -> cancelled() }
            .setOnCancelListener { cancelled() }
            .show()
    }

    private fun cancelled() { token?.let { SceneSaver.drop(it) }; finish() }

    private fun askAndroid() {
        val mpm = getSystemService(MediaProjectionManager::class.java)
        // The whole screen, not one app: the movie is in another app's window, and only one picture is taken.
        val i = if (Build.VERSION.SDK_INT >= 34) mpm?.createScreenCaptureIntent(MediaProjectionConfig.createConfigForDefaultDisplay())
        else mpm?.createScreenCaptureIntent()
        if (i == null || runCatching { ask.launch(i) }.isFailure) answered(Activity.RESULT_CANCELED, null)
    }

    private fun answered(code: Int, data: Intent?) {
        val t = token ?: return finish()
        val app = applicationContext
        if (code == Activity.RESULT_OK && data != null) {
            val i = Intent(this, SceneCaptureService::class.java)
                .putExtra(SceneCaptureService.EXTRA_TOKEN, t).putExtra(SceneCaptureService.EXTRA_CODE, code)
                .putExtra(SceneCaptureService.EXTRA_DATA, data).putExtra(SceneSaver.EXTRA_FROM_APP, fromApp)
            val started = runCatching { ContextCompat.startForegroundService(this, i) }.isSuccess
            if (started) {
                // Step aside: the movie must be on screen when the picture is taken.
                moveTaskToBack(true)
                finish()
                return
            }
        }
        // No yes, or no grab to be had: nothing is kept (never a stand-in picture).
        SceneSaver.scope.launch {
            val said = runCatching { SceneSaver.afterScreen(app, t, null) }.getOrDefault("Not saved.")
            if (!fromApp) withContext(Dispatchers.Main) { tell(said) }
        }
        finish()
    }
}

/**
 * Takes one picture of the screen, then stops: never a recording. Runs as a foreground service of the
 * "mediaProjection" kind, as Android 14 and up wants, for the second or two it takes. The status and buttons
 * bars and a letterbox are cropped away (see [Scenes.cropRect]).
 */
class SceneCaptureService : Service() {
    companion object {
        const val EXTRA_TOKEN = "app.obsi.scene.TOKEN"
        const val EXTRA_CODE = "app.obsi.scene.CODE"
        const val EXTRA_DATA = "app.obsi.scene.DATA"
        private const val NOTE_ID = app.obsi.core.notify.NoticeIds.SCENE
        /** Time for Android's question and this app to leave the screen before the picture. */
        private const val SETTLE_MS = 650L
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val token = intent?.getStringExtra(EXTRA_TOKEN)
        val n = NotificationCompat.Builder(this, MovieMarker.quietChannel(this))
            .setSmallIcon(R.drawable.obsi_ic_quote)
            .setContentTitle("Saving the scene")
            .setSilent(true).setOngoing(true).setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
        val type = if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION else 0
        val up = runCatching { ServiceCompat.startForeground(this, NOTE_ID, n, type) }.isSuccess
        val code = intent?.getIntExtra(EXTRA_CODE, 0) ?: 0
        val data = intent?.let { IntentCompat.getParcelableExtra(it, EXTRA_DATA, Intent::class.java) }
        val fromApp = intent?.getBooleanExtra(SceneSaver.EXTRA_FROM_APP, false) ?: false
        val app = applicationContext
        if (token == null) { done(); return START_NOT_STICKY }
        val movieId = SceneSaver.moment(token)?.movieId
        SceneSaver.scope.launch {
            val full = if (up && data != null) runCatching { withContext(Dispatchers.Main) { grab(code, data) } }.getOrNull() else null
            // Cropping reads every pixel: off the main thread.
            val shot = full?.let { runCatching { crop(it) }.getOrNull() }
            val said = runCatching { SceneSaver.afterScreen(app, token, shot) }.getOrDefault("Not saved.")
            withContext(Dispatchers.Main) {
                if (fromApp && movieId != null) comeBack(movieId) else Toast.makeText(app, said, Toast.LENGTH_SHORT).show()
                done()
            }
        }
        return START_NOT_STICKY
    }

    private fun done() {
        runCatching { ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE) }
        stopSelf()
    }

    /** Back to the movie's page in this app, when the tap was made there. */
    private fun comeBack(movieId: String) = runCatching {
        packageManager.getLaunchIntentForPackage(packageName)
            ?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            ?.putExtra(Movies.EXTRA_MOVIE, movieId)
            ?.let { startActivity(it) }
    }

    /** One picture of the whole screen, then the grab ends. Null when none came. */
    private suspend fun grab(code: Int, data: Intent): Bitmap? {
        val mpm = getSystemService(MediaProjectionManager::class.java) ?: return null
        val projection = mpm.getMediaProjection(code, data) ?: return null
        val main = Handler(Looper.getMainLooper())
        // Android 14 wants a callback before the picture is taken.
        projection.registerCallback(object : MediaProjection.Callback() {}, main)
        var reader: ImageReader? = null
        var display: android.hardware.display.VirtualDisplay? = null
        try {
            delay(SETTLE_MS)
            val d = getSystemService(DisplayManager::class.java)?.getDisplay(Display.DEFAULT_DISPLAY) ?: return null
            val dm = DisplayMetrics()
            @Suppress("DEPRECATION") d.getRealMetrics(dm)
            val w = dm.widthPixels
            val h = dm.heightPixels
            val r = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 2).also { reader = it }
            display = projection.createVirtualDisplay("obsi-scene", w, h, dm.densityDpi, DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, r.surface, null, main)
            // The first picture can come before the screen is drawn into it: wait a moment, then take the newest.
            delay(250)
            var image = r.acquireLatestImage()
            var waited = 0
            while (image == null && waited < 2_500) { delay(50); waited += 50; image = r.acquireLatestImage() }
            val full = image?.use { img ->
                val plane = img.planes[0]
                val pixel = plane.pixelStride
                val padded = Bitmap.createBitmap(plane.rowStride / pixel, h, Bitmap.Config.ARGB_8888)
                // Some phones leave the last row short of its padding: copy into a buffer of the full size then.
                val buf = plane.buffer
                if (buf.remaining() >= padded.byteCount) padded.copyPixelsFromBuffer(buf)
                else padded.copyPixelsFromBuffer(java.nio.ByteBuffer.allocate(padded.byteCount).put(buf).also { it.rewind() })
                if (padded.width == w) padded else Bitmap.createBitmap(padded, 0, 0, w, h).also { padded.recycle() }
            }
            return full
        } finally {
            runCatching { display?.release() }
            runCatching { reader?.close() }
            runCatching { projection.stop() }
        }
    }

    /** The grab without the bars and a letterbox (see [Scenes.cropRect]). Null when it is all black (a protected player). */
    private fun crop(b: Bitmap): Bitmap? {
        val w = b.width
        val h = b.height
        val px = IntArray(w * h)
        b.getPixels(px, 0, w, 0, 0, w, h)
        fun dark(c: Int): Boolean {
            val r = (c shr 16) and 0xFF; val g = (c shr 8) and 0xFF; val bl = c and 0xFF
            return r * 299 + g * 587 + bl * 114 < 20_000
        }
        val step = 4
        val rows = BooleanArray(h) { y ->
            var n = 0; var all = 0
            var x = 0
            while (x < w) { all++; if (dark(px[y * w + x])) n++; x += step }
            n >= all * 0.97
        }
        val cols = BooleanArray(w) { x ->
            var n = 0; var all = 0
            var y = 0
            while (y < h) { all++; if (dark(px[y * w + x])) n++; y += step }
            n >= all * 0.97
        }
        fun bar(name: String): Int = resources.getIdentifier(name, "dimen", "android").let { if (it == 0) 0 else resources.getDimensionPixelSize(it) }
        val r = Scenes.cropRect(w, h, rows, cols, bar("status_bar_height"), bar("navigation_bar_height"), portrait = h > w)
            ?: run { b.recycle(); return null }
        if (r[0] == 0 && r[1] == 0 && r[2] == w && r[3] == h) return b
        return Bitmap.createBitmap(b, r[0], r[1], r[2] - r[0], r[3] - r[1]).also { if (it !== b) b.recycle() }
    }
}
