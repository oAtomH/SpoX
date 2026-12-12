package io.github.oatomh.spox

import android.content.Context
import io.github.oatomh.spox.engine.Engine
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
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
    /** Goes up with every tap and every answer to one: an "is it liked?" answer that was asked
     *  for before that is out of date and must not undo the tap. */
    private val taps = AtomicInteger()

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

    private fun save(ctx: Context) {
        runCatching { prefs(ctx).edit().putString("wants", JSONObject(wants.toMap()).toString()).apply() }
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
    fun waiting() = wants.size

    private fun ready(now: Long = System.currentTimeMillis()) = wants.keys.firstOrNull { (notBefore[it] ?: 0) <= now }

    /** Liked? Cached; asks Spotify when the song changes or every 10 minutes (each request uses the
     *  Client ID's Spotify allowance, shared with the PC), then redraws the player. */
    fun liked(ctx: Context): Boolean? {
        val uri = trackUri(ctx) ?: return null
        load(ctx)
        // likes still waiting for Spotify: try again when their wait is over
        if (wants.isNotEmpty() && !working.get() && ready() != null) work(ctx)
        // what you pressed is what shows, until Spotify has it
        wants[uri]?.let { return it }
        val now = System.currentTimeMillis()
        if (uri != likedFor || now - likedAt > 600_000) {
            if (uri != likedFor) liked = null
            likedFor = uri; likedAt = now
            val asked = taps.get()
            thread { runCatching {
                val r = Web.isLiked(uri.substringAfterLast(':'))
                if (r != null && likedFor == uri && taps.get() == asked && !wants.containsKey(uri) && r != liked) { liked = r; show(ctx) }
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
        taps.incrementAndGet()
        wants[uri] = !known
        notBefore.remove(uri); tries.remove(uri); told.remove(uri)
        save(ctx)
        show(ctx)
        work(ctx)
    }

    /** Sends what's waiting, one after the other (taps while Spotify answers: the last one wins). */
    private fun work(ctx: Context) {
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
                            taps.incrementAndGet()
                            if (likedFor == uri) { liked = want; likedAt = System.currentTimeMillis() }
                            // pressed again while Spotify answered: it stays, and the loop sends the newer one
                            if (wants.remove(uri, want)) {
                                notBefore.remove(uri); tries.remove(uri)
                                if (!told.remove(uri)) PlayerView.say(ctx, if (want) "Saved to Liked Songs" else "Removed from Liked Songs")
                            }
                        }
                        !still -> {}
                        r.later -> {
                            // Spotify's limit or no connection: keep it, the heart stays, send it later
                            val n = tries.merge(uri, 1) { a, b -> a + b } ?: 1
                            val wait = if (r.code == 429) r.waitS.coerceAtLeast(5) * 1000 + 500 else (30_000L shl n.coerceAtMost(7)).coerceAtMost(3600_000)
                            notBefore[uri] = System.currentTimeMillis() + wait
                            if (told.add(uri)) PlayerView.say(ctx, (if (want) "Liked here: " else "Removed here: ") + when (r.code) {
                                429 -> "Spotify's limit, sent in ${Web.waitWords(r.waitS)}"
                                0 -> "no connection, sent later"
                                else -> "Spotify has trouble, sent later"
                            })
                        }
                        else -> {
                            // a real no (signed out, not allowed): the heart goes back, with Spotify's reason
                            wants.remove(uri, want); notBefore.remove(uri); tries.remove(uri); told.remove(uri)
                            taps.incrementAndGet()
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
            // a tap that came in just as the loop ended
            if (ready() != null) work(ctx)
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
