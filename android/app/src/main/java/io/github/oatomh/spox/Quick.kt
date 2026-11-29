package io.github.oatomh.spox

import android.content.Context
import io.github.oatomh.spox.engine.Engine
import kotlin.concurrent.thread

/**
 * Heart and + / - for the song SpoX Engine plays. One place for the app, the notification and the
 * lock screen, so they always show the same thing and Spotify is asked once, not once per screen.
 */
object Quick {
    @Volatile private var likedFor = ""
    @Volatile private var liked: Boolean? = null
    @Volatile private var likedAt = 0L
    @Volatile private var busy = false
    @Volatile private var want: Boolean? = null

    /** The heart as last known (no request): part of the player's "did anything change" check. */
    fun likedNow(): Boolean? = liked

    private fun trackUri(ctx: Context) = Engine.get(ctx).now.track?.uri

    /** The heart changed: the notification / lock screen and the open app both redraw. */
    private fun show(ctx: Context) {
        SpoxNotification.refresh(ctx)
        PlayerWidget.updateAll(ctx)
        PlayerView.current?.postInvalidate()
    }

    /** Liked? Cached; asks Spotify when the song changes or every 10 minutes (each request uses the
     *  Client ID's Spotify allowance, shared with the PC), then redraws the player. */
    fun liked(ctx: Context): Boolean? {
        val uri = trackUri(ctx) ?: return null
        val now = System.currentTimeMillis()
        if (!busy && (uri != likedFor || now - likedAt > 600_000)) {
            if (uri != likedFor) liked = null
            likedFor = uri; likedAt = now
            thread { runCatching {
                val r = Web.isLiked(uri.substringAfterLast(':'))
                if (likedFor == uri && !busy && r != null && r != liked) { liked = r; show(ctx) }
            } }
        }
        return if (uri == likedFor) liked else null
    }

    /** Flips at once; taps while Spotify is still answering are kept (the last one wins). */
    fun toggleLike(ctx: Context) {
        val uri = trackUri(ctx) ?: return
        val id = uri.substringAfterLast(':')
        val known = if (likedFor == uri) liked else null
        if (known == null && !busy) {
            // not asked yet (a tap right as the song started): find out first, then flip
            thread { runCatching {
                val cur = Web.isLiked(id) ?: false
                if (trackUri(ctx) == uri && !busy) { liked = cur; likedFor = uri; likedAt = System.currentTimeMillis(); toggleLike(ctx) }
            } }
            return
        }
        val on = known != true
        liked = on; likedFor = uri; likedAt = System.currentTimeMillis()
        want = on
        show(ctx)
        if (busy) return
        busy = true
        thread {
            var sent: Boolean? = null
            var ok = true
            runCatching {
                while (want != sent) {
                    val w = want ?: break
                    ok = Web.setLiked(id, w)
                    sent = w
                    if (!ok) break
                }
            }.onFailure { ok = false }
            busy = false
            likedAt = System.currentTimeMillis()
            if (!ok) { if (likedFor == uri) liked = sent != true }
            show(ctx)
            PlayerView.say(ctx, if (!ok) "Couldn't change Liked Songs (sign in again in Settings?)" else if (sent == true) "Saved to Liked Songs" else "Removed from Liked Songs")
        }
    }

    /** The playlist + / - works on: SpoX's list, else the playlist playing. */
    fun listUri(ctx: Context): String = Smart.listUri.takeIf { Smart.on && it.startsWith("spotify:playlist:") } ?: Engine.get(ctx).now.contextUri

    /** In the playing playlist? null while loading or not a playlist of yours. */
    fun inList(ctx: Context): Boolean? {
        val uri = trackUri(ctx) ?: return null
        return Web.inPlaylist(listUri(ctx), uri)
    }

    fun togglePlaylist(ctx: Context) {
        val uri = trackUri(ctx) ?: return
        val list = listUri(ctx)
        val name = (if (Smart.on) Smart.listName else Engine.get(ctx).now.contextName).ifEmpty { "the playlist" }
        thread { runCatching {
            var inPl = Web.inPlaylist(list, uri)
            var tries = 0
            while (inPl == null && tries++ < 15 && list.startsWith("spotify:playlist:")) { Thread.sleep(200); inPl = Web.inPlaylist(list, uri) }
            if (inPl == null) { PlayerView.say(ctx, "Play one of your playlists first"); return@thread }
            Web.markInPlaylist(list, uri, !inPl)
            show(ctx)
            val ok = if (inPl) Web.removeFrom(list, uri) else Web.addTo(list, uri)
            if (!ok) { Web.markInPlaylist(list, uri, inPl); show(ctx) }
            PlayerView.say(ctx, if (!ok) "Couldn't change $name (is it yours?)" else if (inPl) "Removed from $name" else "Added to $name")
        } }
    }
}
