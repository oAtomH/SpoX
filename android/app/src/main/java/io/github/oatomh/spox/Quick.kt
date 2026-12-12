package io.github.oatomh.spox

import android.content.Context
import io.github.oatomh.spox.engine.Engine
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/**
 * Heart and + / - for the song SpoX Engine plays. One place for the app, the notification and the
 * lock screen, so they always show the same thing and Spotify is asked once, not once per screen.
 *
 * A tap on the heart always counts. It shows at once and is sent to Spotify; when Spotify can't
 * take it right now (its request limit, no connection) it is kept on the phone and sent by itself
 * later, instead of being thrown away with "couldn't change Liked Songs".
 */
object Quick {
    // what Spotify last said about the playing song
    @Volatile private var likedFor = ""
    @Volatile private var liked: Boolean? = null
    @Volatile private var likedAt = 0L
    /** When each song's heart was last changed here (a tap, or Spotify's answer to one): an
     *  "is it liked?" answer that was asked for before that is out of date and must not undo it.
     *  Per song, so a tap on one song never throws away the answer for another. */
    private val touched = ConcurrentHashMap<String, Long>()
    private fun touch(uri: String) { touched[uri] = android.os.SystemClock.elapsedRealtime() }

    // What you pressed and Spotify hasn't confirmed yet: song -> liked or not. Kept on the phone
    // (also across restarts) until Spotify has it.
    private val wants = ConcurrentHashMap<String, Boolean>()
    /** Songs Spotify couldn't take just now: not before this time again. */
    private val notBefore = ConcurrentHashMap<String, Long>()
    private val tries = ConcurrentHashMap<String, Int>()
    /** Songs whose "sent later" message was shown (no second message when it goes through). */
    private val told: MutableSet<String> = ConcurrentHashMap.newKeySet()
    private val working = AtomicBoolean(false)
    @Volatile private var loaded = false

    private val main by lazy { android.os.Handler(android.os.Looper.getMainLooper()) }

    private fun trackUri(ctx: Context) = Engine.get(ctx).now.track?.uri

    private fun prefs(ctx: Context) = ctx.applicationContext.getSharedPreferences("quick", 0)

    private fun load(ctx: Context) {
        if (loaded) return
        synchronized(this) {
            if (loaded) return
            runCatching {
                val o = JSONObject(prefs(ctx).getString("wants", "{}") ?: "{}")
                for (k in o.keys()) if (k.startsWith("spotify:track:")) wants.putIfAbsent(k, o.optBoolean(k))
            }
            loaded = true
        }
    }

    private val saveLock = Any()
    /** One after the other, so an older copy can never be written over a newer one. */
    private fun save(ctx: Context) = synchronized(saveLock) {
        runCatching { prefs(ctx).edit().putString("wants", JSONObject(wants.toMap()).toString()).apply() }
    }

    /** SpoX started, or you signed in: send the likes that were still waiting. */
    fun wake(ctx: Context) {
        val app = ctx.applicationContext
        thread { runCatching { load(app); if (wants.isNotEmpty()) work(app) } }
    }

    private val retry = java.util.concurrent.atomic.AtomicReference<Runnable?>()
    /** Something is still waiting: come back when its wait is over (also with the screen off or
     *  the app in the background, as long as SpoX runs). */
    private fun comeBack(ctx: Context) {
        val next = wants.keys.minOfOrNull { notBefore[it] ?: 0L } ?: return
        val wait = (next - System.currentTimeMillis()).coerceIn(5_000, 3600_000)
        val r = Runnable { work(ctx) }
        retry.getAndSet(r)?.let { main.removeCallbacks(it) }
        main.postDelayed(r, wait)
    }

    /** The heart changed: the notification / lock screen and the open app redraw. Always on the
     *  main thread (the notification is built there), and a problem there never stops a like. */
    private fun show(ctx: Context) {
        val r = Runnable {
            runCatching { SpoxNotification.refresh(ctx) }
            runCatching { PlayerWidget.updateAll(ctx) }
            PlayerView.current?.postInvalidate()
        }
        if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) r.run() else main.post(r)
    }

    /** Likes Spotify hasn't taken yet (for Settings). */
    fun waiting(ctx: Context): Int { load(ctx); return wants.size }

    private fun ready(now: Long = System.currentTimeMillis()) = wants.keys.firstOrNull { (notBefore[it] ?: 0) <= now }

    /** Liked? Cached; asks Spotify when the song changes or every 10 minutes (each request uses the
     *  Client ID's Spotify allowance, shared with the PC), then redraws the player. */
    fun liked(ctx: Context): Boolean? {
        val uri = trackUri(ctx) ?: return null
        load(ctx)
        // likes still waiting for Spotify: try again when their wait is over
        if (wants.isNotEmpty() && !working.get() && ready() != null) work(ctx)
        val now = System.currentTimeMillis()
        // what you pressed is what shows, until Spotify has it
        wants[uri]?.let { w ->
            if (likedFor != uri) { likedFor = uri; liked = w; likedAt = now }
            return w
        }
        if (uri != likedFor || now - likedAt > 600_000) {
            if (uri != likedFor) liked = null
            likedFor = uri; likedAt = now
            val asked = android.os.SystemClock.elapsedRealtime()
            thread { runCatching {
                val r = Web.isLiked(uri.substringAfterLast(':'))
                if (likedFor != uri) return@thread
                when {
                    // Spotify didn't answer: ask again in a minute, not in ten
                    r == null -> likedAt = System.currentTimeMillis() - 540_000
                    (touched[uri] ?: 0L) >= asked || wants.containsKey(uri) -> {}
                    r != liked -> { liked = r; show(ctx) }
                }
            } }
        }
        return if (uri == likedFor) liked else null
    }

    /** Flips at once. Not known yet (a tap right as the song starts, or Spotify isn't answering):
     *  the heart is empty, so the tap likes. */
    fun toggleLike(ctx: Context) {
        val uri = trackUri(ctx) ?: return
        load(ctx)
        val known = wants[uri] ?: (if (likedFor == uri) liked else null) ?: false
        touch(uri)
        wants[uri] = !known
        notBefore.remove(uri); tries.remove(uri); told.remove(uri)
        save(ctx)
        show(ctx)
        work(ctx)
    }

    /** Sends what's waiting, one after the other (taps while Spotify answers: the last one wins). */
    private fun work(ctx0: Context) {
        val ctx = ctx0.applicationContext
        if (!working.compareAndSet(false, true)) return
        thread {
            try {
                while (true) {
                    val uri = ready() ?: break
                    val want = wants[uri] ?: continue
                    val r = runCatching { Web.setLiked(uri.substringAfterLast(':'), want) }.getOrElse { Web.Reply(0, error = it.javaClass.simpleName) }
                    val still = wants[uri] == want
                    when {
                        r.ok -> {
                            touch(uri)
                            if (likedFor == uri) { liked = want; likedAt = System.currentTimeMillis() }
                            // pressed again while Spotify answered: it stays, and the loop sends the newer one
                            if (wants.remove(uri, want)) {
                                notBefore.remove(uri); tries.remove(uri)
                                if (!told.remove(uri)) PlayerView.say(ctx, if (want) "Saved to Liked Songs" else "Removed from Liked Songs")
                            }
                        }
                        !still -> {}
                        r.code == -1 -> {
                            // signed out: every like waits for the sign-in, said once, nothing thrown away
                            val at = System.currentTimeMillis() + 60_000
                            wants.keys.forEach { notBefore[it] = at }
                            if (told.add(uri)) PlayerView.say(ctx, "Sign in to Spotify (Settings) and SpoX sends your likes")
                        }
                        r.later -> {
                            // Spotify's limit or no connection: keep it, the heart stays, send it later.
                            // Each try waits longer (also when Spotify keeps saying "in a few seconds").
                            val n = tries.merge(uri, 1) { a, b -> a + b } ?: 1
                            val step = if (r.code == 429) (5_000L shl (n - 1).coerceIn(0, 9)) else (30_000L shl n.coerceAtMost(7))
                            val wait = maxOf(if (r.code == 429) r.waitS * 1000 + 500 else 0L, step).coerceAtMost(if (r.code == 429) 24 * 3600_000L else 3600_000L)
                            notBefore[uri] = System.currentTimeMillis() + wait
                            if (told.add(uri)) PlayerView.say(ctx, (if (want) "Liked here: " else "Removed here: ") + when (r.code) {
                                429 -> "Spotify's limit, sent in ${Web.waitWords(r.waitS)}"
                                0 -> "no connection, sent later"
                                else -> "Spotify has trouble, sent later"
                            })
                        }
                        else -> {
                            // a real no (not allowed): the heart goes back, with Spotify's reason
                            wants.remove(uri, want); notBefore.remove(uri); tries.remove(uri); told.remove(uri)
                            touch(uri)
                            if (likedFor == uri) liked = !want
                            PlayerView.say(ctx, "Couldn't change Liked Songs: ${r.why()}")
                        }
                    }
                    save(ctx)
                    show(ctx)
                }
            } finally {
                working.set(false)
            }
            // a tap that came in just as the loop ended; else come back when the waiting ones are due
            if (ready() != null) work(ctx) else comeBack(ctx)
        }
    }

    /** The playlist + / - works on: SpoX's list, else the playlist playing. */
    fun listUri(ctx: Context): String = Smart.listUri.takeIf { Smart.on && it.startsWith("spotify:playlist:") } ?: Engine.get(ctx).now.contextUri

    /** In the playing playlist? null while loading or not a playlist of yours. */
    fun inList(ctx: Context): Boolean? {
        val uri = trackUri(ctx) ?: return null
        return Web.inPlaylist(listUri(ctx), uri)
    }

    private val plusLock = Any()

    fun togglePlaylist(ctx: Context) {
        val uri = trackUri(ctx) ?: return
        val list = listUri(ctx)
        val name = (if (Smart.on) Smart.listName else Engine.get(ctx).now.contextName).ifEmpty { "the playlist" }
        thread {
            // one after the other: a second tap waits for the first, so "add" and "remove" can't overtake each other
            synchronized(plusLock) {
                try {
                    var inPl = Web.inPlaylist(list, uri)
                    var n = 0
                    while (inPl == null && n++ < 15 && list.startsWith("spotify:playlist:")) { Thread.sleep(200); inPl = Web.inPlaylist(list, uri) }
                    if (inPl == null) {
                        val hold = Web.holdSeconds("/playlists/")
                        PlayerView.say(ctx, when {
                            !list.startsWith("spotify:playlist:") -> "Play one of your playlists first"
                            hold > 0 -> "Spotify's limit: $name can't be read for ${Web.waitWords(hold)}"
                            else -> "Couldn't read $name yet, try again"
                        })
                        return@thread
                    }
                    Web.markInPlaylist(list, uri, !inPl)
                    show(ctx)
                    val r = if (inPl) Web.removeFrom(list, uri) else Web.addTo(list, uri)
                    if (!r.ok) { Web.markInPlaylist(list, uri, inPl); show(ctx) }
                    PlayerView.say(ctx, when {
                        r.ok -> if (inPl) "Removed from $name" else "Added to $name"
                        r.code == 403 -> "Couldn't change $name (is it yours?)"
                        else -> "Couldn't change $name: ${r.why()}"
                    })
                } catch (e: Throwable) {
                    PlayerView.say(ctx, "Couldn't change $name (${e.javaClass.simpleName})")
                }
            }
        }
    }
}
