package app.obsi.core.notify

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.DefaultMediaNotificationProvider
import androidx.media3.session.MediaSessionService
import app.obsi.core.R

/**
 * The media notification (video, lesson, read aloud) in the family look: the app's own mark as its small
 * icon instead of a generic music note. Android draws the rest from the session: the cover, the title,
 * play and pause, the seek bar and the app's own buttons (back 10, forward 10, Highlight).
 */
@OptIn(UnstableApi::class)
object MediaNotice {
    /**
     * The provider to hand to setMediaNotificationProvider, first thing in the service's onCreate, before the
     * session is made. The service calls it itself: that method is protected. Null when it cannot be made.
     */
    fun provider(service: MediaSessionService): DefaultMediaNotificationProvider? = runCatching {
        DefaultMediaNotificationProvider.Builder(service).build().apply { setSmallIcon(R.drawable.obsi_ic_notify) }
    }.getOrNull()
}
