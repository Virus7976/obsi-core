package app.obsi.core.widget

import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import app.obsi.core.Brand
import app.obsi.core.ObsiApp
import app.obsi.core.ObsiHost
import app.obsi.core.ReviewCount
import app.obsi.core.link.Links
import app.obsi.core.share.SharedHighlight
import app.obsi.core.ui.MarginaliaTheme
import app.obsi.core.ui.QuoteActions
import app.obsi.core.ui.QuoteShare
import app.obsi.core.ui.QuoteShares
import app.obsi.core.ui.rememberQuoteShare

/**
 * The Highlight widget's tap: the highlight itself, over the home screen, with Share as a card, Share as
 * text and Copy, then Open where it is (its own app, at its place) and Review. Back or a tap outside closes it.
 */
class HighlightCardActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        val host = application as? ObsiHost
        val h = intent?.let { read(it) }
        if (host == null || h == null) { finish(); return }
        val q = quote(h)
        fun actions(due: Int) = QuoteActions(
            onOpen = { HighlightCard.openWhereItIs(this, h)?.let { runCatching { startActivity(it) } } },
            review = if (due > 0) "Review · $due due" else "Review",
            onReview = { HighlightCard.review(this)?.let { runCatching { startActivity(it) } } },
        )
        setContent {
            val s by host.settings.state.collectAsState()
            MarginaliaTheme(s) {
                val sharer = rememberQuoteShare()
                var shown by remember { mutableStateOf(false) }
                LaunchedEffect(Unit) {
                    val due = runCatching { ReviewCount.todayCached(this@HighlightCardActivity) }.getOrDefault(0)
                    sharer.menu(q, actions(due)); shown = true
                }
                // The sheet is gone (closed, or a row was used): so is this screen.
                if (shown && !sharer.busy) LaunchedEffect(Unit) { finish() }
            }
        }
    }

    companion object {
        /** The words on the card: the highlight, where it is from, and the video's picture in ObsiTube. */
        fun quote(h: SharedHighlight): QuoteShare = QuoteShare(
            text = h.text, title = h.itemTitle, time = h.place,
            imageUrl = if (h.app == ObsiApp.Tube) QuoteShares.youTubePicture(h.itemId) else "",
        )

        fun intent(context: Context, h: SharedHighlight): Intent = Intent(context, HighlightCardActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
            .putExtra(X_APP, h.app.name).putExtra(X_ITEM, h.itemId).putExtra(X_TITLE, h.itemTitle)
            .putExtra(X_TEXT, h.text).putExtra(X_AT, h.at).putExtra(X_PLACE, h.place)

        fun read(i: Intent): SharedHighlight? {
            val app = i.getStringExtra(X_APP)?.let { n -> ObsiApp.entries.firstOrNull { it.name == n } } ?: return null
            val text = i.getStringExtra(X_TEXT).orEmpty().takeIf { it.isNotBlank() } ?: return null
            return SharedHighlight(app, i.getStringExtra(X_ITEM).orEmpty(), i.getStringExtra(X_TITLE).orEmpty(), text, "", 0L,
                i.getStringExtra(X_AT).orEmpty(), i.getStringExtra(X_PLACE).orEmpty(), 0L)
        }

        private const val X_APP = "app.obsi.card.APP"
        private const val X_ITEM = "app.obsi.card.ITEM"
        private const val X_TITLE = "app.obsi.card.TITLE"
        private const val X_TEXT = "app.obsi.card.TEXT"
        private const val X_AT = "app.obsi.card.AT"
        private const val X_PLACE = "app.obsi.card.PLACE"
    }
}

/** Where the card's rows go. */
internal object HighlightCard {
    /** The highlight in its own app, at its place. */
    fun openWhereItIs(context: Context, h: SharedHighlight): Intent? =
        context.packageManager.getLaunchIntentForPackage(h.app.pkg)?.apply {
            putExtra(Links.EXTRA_OPEN_ID, h.itemId).putExtra(Links.EXTRA_OPEN_AT, h.at).putExtra(Links.EXTRA_FROM, Brand.app.pkg)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }

    /** This app's Review. */
    fun review(context: Context): Intent? =
        context.packageManager.getLaunchIntentForPackage(context.packageName)?.apply {
            putExtra("review", true)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }
}
