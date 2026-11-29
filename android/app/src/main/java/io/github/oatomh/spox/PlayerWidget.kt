package io.github.oatomh.spox

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.widget.RemoteViews

/**
 * Home-screen (and lock-screen, where allowed) widget: the taskbar player from the desktop app,
 * drawn as one pixel-art picture with invisible buttons on top.
 */
class PlayerWidget : AppWidgetProvider() {
    override fun onUpdate(ctx: Context, mgr: AppWidgetManager, ids: IntArray) = updateAll(ctx)

    override fun onReceive(ctx: Context, intent: Intent) {
        when (intent.action) {
            "w_prev" -> Player.prev()
            "w_next" -> Player.next()
            "w_play" -> Player.playPause()
            "w_like" -> Quick.toggleLike(ctx.applicationContext)
            "w_plus" -> Quick.togglePlaylist(ctx.applicationContext)
            "w_shuffle" -> Player.toggleShuffle()
            else -> super.onReceive(ctx, intent)
        }
    }

    companion object {
        // layout in 1x pixels: art 16 | gap 2 | text 92 | gap 2 | 3 buttons of 16 = 160 x 16 (10 parts of 16)
        private const val TW = 92
        private const val W = 16 + 2 + TW + 2 + 48
        private const val H = 16
        private const val S = 8

        private var lastKey = ""

        fun render(ctx: Context): Bitmap {
            val skin = Skin.get(ctx)
            val st = Player.state
            val bmp = Bitmap.createBitmap(W * S, H * S, Bitmap.Config.ARGB_8888)
            val cv = Canvas(bmp)
            val s = S.toFloat()
            skin.nine(cv, "tb_bg", 0f, 0f, W.toFloat(), H.toFloat(), s, 4)
            val art = st.art
            if (art != null) {
                val px = Bitmap.createScaledBitmap(art, 16, 16, true)
                cv.drawBitmap(px, null, RectF(0f, 0f, 16 * s, 16 * s), Paint().apply { isFilterBitmap = false })
            } else skin.draw(cv, "tb_art_empty", 0f, 0f, s)
            cv.save()
            cv.clipRect(18 * s, 0f, (18 + TW) * s, H * s)
            // text at half the scale, so two lines fit in the 16 px row (coordinates in half pixels)
            val t1 = if (st.hasTrack) skin.fit(st.title, TW * 2) else "SpoX"
            val t2 = if (st.hasTrack) skin.fit(st.artist, TW * 2) else if (Player.hasAccess(ctx)) "Nothing playing" else "Open SpoX to set up"
            skin.text(cv, t1, 36f, 7f, s / 2, skin.color("tb_title", skin.color("title")))
            skin.text(cv, t2, 36f, 18f, s / 2, skin.color("tb_artist", skin.color("info")))
            cv.restore()
            val bx = 18f + TW + 2
            skin.draw(cv, "tb_prev", bx, 0f, s)
            skin.draw(cv, if (st.playing) "tb_pause" else "tb_play", bx + 16, 0f, s)
            skin.draw(cv, "tb_next", bx + 32, 0f, s)
            skin.nine(cv, "tb_frame", 0f, 0f, W.toFloat(), H.toFloat(), s, 2)
            return bmp
        }

        fun updateAll(ctx: Context) {
            val mgr = AppWidgetManager.getInstance(ctx)
            updateBig(ctx, mgr)
            val ids = mgr.getAppWidgetIds(ComponentName(ctx, PlayerWidget::class.java))
            if (ids.isEmpty()) return
            val st = Player.state
            // the colour pack and font are part of it: changing them redraws the widget straight away
            val key = "${st.title}|${st.artist}|${st.playing}|${st.art?.generationId}|${Skin.packName(ctx)}|${Skin.fontMode(ctx)}"
            if (key == lastKey) return
            lastKey = key
            mgr.updateAppWidget(ids, views(ctx))
        }

        // ---- the big player: cover, song, heart / prev / play / next / + -. Only there with music ----

        // 1x pixels: frame 2 | cover 32 | gap 4 | song text and five 16 px buttons (80) | frame 2
        private const val BW = 120
        private const val BH = 36
        private const val HIDE_AFTER = 5 * 60_000L
        private var bigKey = ""
        private var pausedAt = 0L
        private val main = android.os.Handler(android.os.Looper.getMainLooper())
        private var hideLater: Runnable? = null

        /** Heart and + / - when SpoX Engine plays and you're signed in; else shuffle on the left. */
        private fun likeButtons() = Player.fromEngine && Web.signedIn

        /** Showing? While music plays, and for 5 minutes after a pause (so you can carry on). */
        private fun bigVisible(ctx: Context): Boolean {
            val st = Player.state
            if (!st.hasTrack) { pausedAt = 0; return false }
            if (ctx.getSharedPreferences("spox", 0).getBoolean("widget_always", false)) return true
            val now = android.os.SystemClock.elapsedRealtime()
            if (st.playing) { pausedAt = 0; hideLater?.let { main.removeCallbacks(it) }; hideLater = null; return true }
            if (pausedAt == 0L) pausedAt = now
            val left = HIDE_AFTER - (now - pausedAt)
            if (left <= 0) return false
            if (hideLater == null) hideLater = Runnable { hideLater = null; updateAll(ctx.applicationContext) }.also { main.postDelayed(it, left + 500) }
            return true
        }

        private fun renderBig(ctx: Context): Bitmap {
            val skin = Skin.get(ctx)
            val st = Player.state
            val s = S.toFloat()
            val bmp = Bitmap.createBitmap(BW * S, BH * S, Bitmap.Config.ARGB_8888)
            val cv = Canvas(bmp)
            skin.nine(cv, "tb_bg", 0f, 0f, BW.toFloat(), BH.toFloat(), s, 4)
            val art = st.art
            if (art != null) {
                val px = Bitmap.createScaledBitmap(art, 32, 32, true)
                cv.drawBitmap(px, null, RectF(2 * s, 2 * s, 34 * s, 34 * s), Paint().apply { isFilterBitmap = false })
            } else skin.sprite("art_empty")?.let { cv.drawBitmap(it, null, RectF(2 * s, 2 * s, 34 * s, 34 * s), Paint().apply { isFilterBitmap = false }) }
            // song and artist at half the scale (coordinates in half pixels), like the small widget
            cv.save()
            cv.clipRect(38 * s, 0f, 118 * s, 18 * s)
            skin.text(cv, skin.fit(st.title, 80 * 2), 76f, 8f, s / 2, skin.color("tb_title", skin.color("title")))
            skin.text(cv, skin.fit(st.artist, 80 * 2), 76f, 20f, s / 2, skin.color("tb_artist", skin.color("info")))
            cv.restore()
            val like = likeButtons()
            val left = when {
                like -> if (Quick.liked(ctx) == true) "tb_like_on" else "tb_like"
                st.shuffle -> "tb_shuffle_on"
                else -> "tb_shuffle"
            }
            val inPl = if (like) Quick.inList(ctx) else null
            skin.draw(cv, left, 38f, 18f, s)
            skin.draw(cv, "tb_prev", 54f, 18f, s)
            skin.draw(cv, if (st.playing) "tb_pause" else "tb_play", 70f, 18f, s)
            skin.draw(cv, "tb_next", 86f, 18f, s)
            // + / - only when the song comes from one of your playlists
            if (inPl != null) skin.draw(cv, if (inPl) "tb_remove" else "tb_add", 102f, 18f, s)
            skin.nine(cv, "tb_frame", 0f, 0f, BW.toFloat(), BH.toFloat(), s, 2)
            return bmp
        }

        private fun updateBig(ctx: Context, mgr: AppWidgetManager) {
            val ids = mgr.getAppWidgetIds(ComponentName(ctx, PlayerWidgetBig::class.java))
            if (ids.isEmpty()) return
            val st = Player.state
            val vis = bigVisible(ctx)
            val like = likeButtons()
            val key = if (!vis) "hidden" else "${st.title}|${st.artist}|${st.playing}|${st.art?.generationId}|${Skin.packName(ctx)}|${Skin.fontMode(ctx)}|" +
                "$like|${st.shuffle}|${if (like) Quick.liked(ctx) else null}|${if (like) Quick.inList(ctx) else null}"
            if (key == bigKey) return
            bigKey = key
            val rv = RemoteViews(ctx.packageName, R.layout.widget_big)
            if (!vis) {
                // nothing playing: an empty spot (a tap there still opens SpoX)
                rv.setViewVisibility(R.id.wb_image, android.view.View.INVISIBLE)
                rv.setViewVisibility(R.id.wb_zones, android.view.View.GONE)
                rv.setOnClickPendingIntent(R.id.wb_root, PendingIntent.getActivity(ctx, 1, Intent(ctx, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE))
                mgr.updateAppWidget(ids, rv)
                return
            }
            rv.setViewVisibility(R.id.wb_image, android.view.View.VISIBLE)
            rv.setViewVisibility(R.id.wb_zones, android.view.View.VISIBLE)
            rv.setImageViewBitmap(R.id.wb_image, renderBig(ctx))
            fun pi(a: String) = PendingIntent.getBroadcast(ctx, a.hashCode(), Intent(ctx, PlayerWidget::class.java).setAction(a), PendingIntent.FLAG_IMMUTABLE)
            val open = PendingIntent.getActivity(ctx, 1, Intent(ctx, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
            rv.setOnClickPendingIntent(R.id.wb_open, open)
            rv.setOnClickPendingIntent(R.id.wb_open2, open)
            rv.setOnClickPendingIntent(R.id.wb_left, pi(if (like) "w_like" else "w_shuffle"))
            rv.setOnClickPendingIntent(R.id.wb_prev, pi("w_prev"))
            rv.setOnClickPendingIntent(R.id.wb_play, pi("w_play"))
            rv.setOnClickPendingIntent(R.id.wb_next, pi("w_next"))
            rv.setOnClickPendingIntent(R.id.wb_right, if (like) pi("w_plus") else open)
            mgr.updateAppWidget(ids, rv)
        }

        /** A big player was just put on the screen, or its setting changed: draw it afresh. */
        fun redrawBig(ctx: Context) { bigKey = ""; updateAll(ctx) }

        /** SpoX is quitting: no player left behind on the home / lock screen. */
        fun hideBig(ctx: Context) {
            val mgr = AppWidgetManager.getInstance(ctx)
            val ids = mgr.getAppWidgetIds(ComponentName(ctx, PlayerWidgetBig::class.java))
            if (ids.isEmpty() || ctx.getSharedPreferences("spox", 0).getBoolean("widget_always", false)) return
            bigKey = "hidden"
            val rv = RemoteViews(ctx.packageName, R.layout.widget_big)
            rv.setViewVisibility(R.id.wb_image, android.view.View.INVISIBLE)
            rv.setViewVisibility(R.id.wb_zones, android.view.View.GONE)
            rv.setOnClickPendingIntent(R.id.wb_root, PendingIntent.getActivity(ctx, 1, Intent(ctx, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE))
            mgr.updateAppWidget(ids, rv)
        }

        /** The pixel player picture with its four touch zones (widget and pixel notification). */
        fun views(ctx: Context): RemoteViews {
            val rv = RemoteViews(ctx.packageName, R.layout.widget)
            rv.setImageViewBitmap(R.id.w_image, render(ctx))
            fun pi(a: String) = PendingIntent.getBroadcast(ctx, a.hashCode(), Intent(ctx, PlayerWidget::class.java).setAction(a), PendingIntent.FLAG_IMMUTABLE)
            rv.setOnClickPendingIntent(R.id.w_prev, pi("w_prev"))
            rv.setOnClickPendingIntent(R.id.w_play, pi("w_play"))
            rv.setOnClickPendingIntent(R.id.w_next, pi("w_next"))
            rv.setOnClickPendingIntent(R.id.w_open, PendingIntent.getActivity(ctx, 1, Intent(ctx, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE))
            return rv
        }
    }
}

/**
 * The big player for the home screen or the lock screen (Samsung: Good Lock > LockStar): cover,
 * song, and heart / previous / play / next / + -. It hides itself while nothing plays.
 */
class PlayerWidgetBig : AppWidgetProvider() {
    override fun onUpdate(ctx: Context, mgr: AppWidgetManager, ids: IntArray) {
        PlayerWidget.redrawBig(ctx)
    }
}
