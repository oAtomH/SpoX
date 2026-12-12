package io.github.oatomh.spox

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.SystemClock
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.ServerSocket
import java.net.URL
import java.net.URLEncoder
import java.security.MessageDigest
import java.security.SecureRandom
import kotlin.concurrent.thread

/**
 * Your Spotify account (Spotify's Web API), the same way SpoX on Windows does it: your own
 * developer app's Client ID, signed in once in the browser. Gives the library (playlists, Liked
 * Songs), search and liking. Playing itself always goes through SpoX Engine.
 */
object Web {
    const val REDIRECT = "http://127.0.0.1:43821/callback"
    private const val PORT = 43821
    private const val API = "https://api.spotify.com/v1"
    private const val SCOPES = "playlist-read-private playlist-read-collaborative playlist-modify-private playlist-modify-public " +
        "user-library-read user-library-modify user-read-private user-read-playback-state user-modify-playback-state"

    /** A song, list or artist. For songs: sub = artists, plus album, length and when it was added. */
    class Item(val uri: String, val title: String, val sub: String, val kind: String, val id: String = "",
               val album: String = "", val durationMs: Long = 0, val added: Long = 0, val order: Int = 0)

    private lateinit var app: Context
    private val prefs get() = app.getSharedPreferences("web", 0)

    @Volatile var status = ""
    val listeners = java.util.concurrent.CopyOnWriteArrayList<() -> Unit>()
    private fun changed() = listeners.forEach { it() }

    fun init(c: Context) { if (!::app.isInitialized) app = c.applicationContext }

    fun clientId() = prefs.getString("client_id", "").orEmpty()
    fun setClientId(id: String) = prefs.edit().putString("client_id", id.trim()).apply()
    val signedIn get() = ::app.isInitialized && prefs.getString("refresh", "").orEmpty().isNotEmpty()
    fun userName() = prefs.getString("name", "").orEmpty()

    fun signOut() {
        prefs.edit().remove("refresh").remove("access").remove("name").remove("uid").remove("pfp_at").apply()
        runCatching { pfpFile().delete() }
        pfp = null; pfpTried = 0
        changed()
    }

    // ---- your profile picture: the Settings tab, like the menu button of SpoX on the PC ---------

    /** Pixels across (the tab icon is 16: the picture plus a 1-pixel outline). */
    private const val PFP = 14
    @Volatile private var pfp: android.graphics.Bitmap? = null
    @Volatile private var pfpTried = 0L
    /** How long until the next try while the profile was never read since you signed in
     *  (2 min, doubling to 30 min; back to 2 min once it worked). */
    @Volatile private var pfpEvery = 2 * 60_000L
    private fun pfpFile() = java.io.File(app.filesDir, "pfp.img")

    /** Your Spotify picture as small pixel art, or null (none set, or not loaded yet). Shown from
     *  the phone's own copy at once; Spotify is asked for a newer one once a day. */
    fun profilePicture(): android.graphics.Bitmap? {
        if (!signedIn) return null
        val now = System.currentTimeMillis()
        // never read since you signed in (Spotify was on a limit just then): try again soon, not
        // in half an hour. While Spotify's wait runs, a try sends nothing.
        val never = prefs.getLong("pfp_at", 0) == 0L
        if (now - pfpTried > (if (never) pfpEvery else 30 * 60_000L)) {
            pfpTried = now
            thread { runCatching {
                if (pfp == null) { pfp = pixelPfp(); if (pfp != null) changed() }
                if (now - prefs.getLong("pfp_at", 0) > 24 * 3600_000L) {
                    loadProfile()
                    pfpEvery = if (prefs.getLong("pfp_at", 0) == 0L) minOf(pfpEvery * 2, 30 * 60_000L) else 2 * 60_000L
                }
            } }
        }
        return pfp
    }

    private fun pixelPfp(): android.graphics.Bitmap? {
        val f = pfpFile()
        if (!f.exists()) return null
        val src = android.graphics.BitmapFactory.decodeFile(f.path) ?: return null
        // the middle square, then down to a few pixels
        val side = minOf(src.width, src.height)
        val sq = android.graphics.Bitmap.createBitmap(src, (src.width - side) / 2, (src.height - side) / 2, side, side)
        return android.graphics.Bitmap.createScaledBitmap(sq, PFP, PFP, true)
    }

    /** Name and picture from Spotify (one request; the picture itself comes from Spotify's image server). */
    private fun loadProfile() {
        val r = ask("GET", "/me", null)
        if (!r.ok) {
            // in the report, so "no picture" can be told from "Spotify's limit"
            note("profile: ${r.code} ${r.error}".trim() + if (r.code == 429) " (wait ${waitWords(r.waitS)})" else "")
            return
        }
        val me = parse(r.text)
        // "read" is only written down once the picture is here too: a picture that didn't
        // download used to stay away for a whole day
        prefs.edit().putString("name", me.optString("display_name", me.optString("id"))).putString("uid", me.optString("id")).apply()
        // the smallest picture is plenty for 14 pixels
        val imgs = me.optJSONArray("images")
        val url = (0 until (imgs?.length() ?: 0)).mapNotNull { imgs?.optJSONObject(it) }
            .filter { it.optString("url").startsWith("http") }
            .minByOrNull { it.optInt("width", 9999).let { w -> if (w <= 0) 9999 else w } }?.optString("url")
        if (url == null) {
            runCatching { pfpFile().delete() }; pfp = null
            prefs.edit().putLong("pfp_at", System.currentTimeMillis()).apply()
            changed(); return
        }
        runCatching {
            val c = URL(url).openConnection() as HttpURLConnection
            c.connectTimeout = 10000; c.readTimeout = 15000
            val bytes = c.inputStream.use { it.readBytes() }
            if (bytes.size in 1..(4 shl 20)) {
                val tmp = java.io.File(app.filesDir, "pfp.tmp")
                tmp.writeBytes(bytes)
                tmp.renameTo(pfpFile())
                pixelPfp()?.let { pfp = it; prefs.edit().putLong("pfp_at", System.currentTimeMillis()).apply() }
            }
        }.onFailure { note("profile picture: ${it.javaClass.simpleName}") }
        changed()
    }

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")
    private fun b64(b: ByteArray) = android.util.Base64.encodeToString(b, android.util.Base64.URL_SAFE or android.util.Base64.NO_PADDING or android.util.Base64.NO_WRAP)

    // ---- sign in (PKCE): browser -> Spotify -> back to a tiny server inside SpoX -------------------

    fun signIn(ctx: Context) {
        val id = clientId()
        if (id.isEmpty()) { status = "add your Client ID first"; changed(); return }
        val verifier = b64(ByteArray(48).also { SecureRandom().nextBytes(it) })
        val challenge = b64(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray()))
        val state = b64(ByteArray(12).also { SecureRandom().nextBytes(it) })
        val server = runCatching { ServerSocket(PORT, 4, java.net.InetAddress.getByName("127.0.0.1")) }.getOrElse {
            status = "sign-in port busy, try again"; changed(); return
        }
        status = "signing in in the browser..."
        changed()
        thread(name = "spotify-sign-in") {
            server.soTimeout = 5 * 60 * 1000
            try {
                server.accept().use { s ->
                    val line = s.getInputStream().bufferedReader().readLine().orEmpty()
                    val q = Uri.parse("http://x" + line.substringAfter("GET ").substringBefore(" HTTP"))
                    val code = q.getQueryParameter("code")
                    val ok = code != null && q.getQueryParameter("state") == state
                    // back to SpoX by itself
                    val page = "<html><head><meta name=viewport content='width=device-width'><meta http-equiv=refresh content='0;url=spox://signed-in'></head>" +
                        "<body style='background:#0a0a0b;color:#5be38e;font-family:monospace;padding:24px'>" +
                        (if (ok) "Signed in. <a style='color:#5be38e' href='spox://signed-in'>Back to SpoX</a>" else "Sign-in failed: ${q.getQueryParameter("error") ?: "?"}") + "</body></html>"
                    s.getOutputStream().write("HTTP/1.1 200 OK\r\nContent-Type: text/html\r\nConnection: close\r\n\r\n$page".toByteArray())
                    if (ok) exchange(code!!, verifier) else status = "sign-in failed"
                }
            } catch (e: Throwable) {
                status = "sign-in stopped (${e.javaClass.simpleName})"
            } finally {
                runCatching { server.close() }
                changed()
            }
        }
        val url = "https://accounts.spotify.com/authorize?client_id=${enc(id)}&response_type=code&redirect_uri=${enc(REDIRECT)}" +
            "&code_challenge_method=S256&code_challenge=$challenge&scope=${enc(SCOPES)}&state=$state"
        ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    /** Spotify's sign-in server said this sign-in is no longer valid (not: no connection). */
    @Volatile private var revoked = false

    private fun form(url: String, fields: Map<String, String>): JSONObject? = runCatching {
        val c = URL(url).openConnection() as HttpURLConnection
        c.requestMethod = "POST"
        c.doOutput = true
        // without these a sign-in server that never answers would hold up every later request
        c.connectTimeout = 10000; c.readTimeout = 15000
        c.setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
        c.outputStream.write(fields.entries.joinToString("&") { "${it.key}=${enc(it.value)}" }.toByteArray())
        val code = c.responseCode
        if (code in 200..299) JSONObject(c.inputStream.bufferedReader().readText())
        else {
            val body = runCatching { c.errorStream?.bufferedReader()?.readText() }.getOrNull().orEmpty()
            if (code == 400 && body.contains("invalid_grant")) revoked = true
            note("sign-in server: $code ${errorWords(body)}")
            null
        }
    }.getOrNull()

    private fun exchange(code: String, verifier: String) {
        val v = form("https://accounts.spotify.com/api/token", mapOf("grant_type" to "authorization_code", "code" to code,
            "redirect_uri" to REDIRECT, "client_id" to clientId(), "code_verifier" to verifier))
        if (v == null) { status = "sign-in failed (check the Client ID and that $REDIRECT is in your Spotify app)"; return }
        store(v)
        loadProfile()
        status = ""
    }

    private fun store(v: JSONObject) {
        val e = prefs.edit().putString("access", v.optString("access_token"))
            .putLong("expires", System.currentTimeMillis() + v.optLong("expires_in", 3600) * 1000 - 60_000)
        v.optString("refresh_token").takeIf { it.isNotEmpty() }?.let { e.putString("refresh", it) }
        e.apply()
    }

    @Synchronized
    private fun token(): String? {
        if (!signedIn) return null
        if (System.currentTimeMillis() < prefs.getLong("expires", 0)) return prefs.getString("access", null)
        revoked = false
        val v = form("https://accounts.spotify.com/api/token", mapOf("grant_type" to "refresh_token",
            "refresh_token" to prefs.getString("refresh", "").orEmpty(), "client_id" to clientId()))
        if (v == null) {
            // Spotify threw the sign-in away (they last about 6 months, or you removed SpoX's access):
            // show "sign in..." instead of failing quietly on everything
            if (revoked) { signOut(); status = "Spotify signed SpoX out: sign in again"; changed() }
            return null
        }
        store(v)
        return v.optString("access_token")
    }

    // ---- what happened, for the report (Settings > SpoX Engine > copy report) ------------------

    private val notes = java.util.ArrayDeque<String>()

    /** One line about a Spotify request that mattered (a like, + / -, a "slow down"), newest last. */
    fun note(s: String) {
        val line = java.text.SimpleDateFormat("MM-dd HH:mm:ss", java.util.Locale.ROOT).format(java.util.Date()) + " " + s
        synchronized(notes) { notes.addLast(line); while (notes.size > 60) notes.removeFirst() }
    }
    fun notesText(): String = synchronized(notes) { notes.joinToString("\n") }

    private fun errorWords(body: String): String = runCatching {
        val o = JSONObject(body)
        (o.optJSONObject("error")?.optString("message") ?: o.optString("error_description").ifEmpty { o.optString("error") }).take(80)
    }.getOrDefault("")

    /** 51770 -> "14h 22m" */
    fun waitWords(s: Long): String = when { s < 120 -> "${s.coerceAtLeast(1)}s"; s < 7200 -> "${s / 60}m"; else -> "${s / 3600}h ${s % 3600 / 60}m" }

    /** What Spotify answered to something you pressed: its code (0: it never got there), its own
     *  words when it said no, and how long it asked SpoX to wait. */
    class Reply(val code: Int, val text: String = "", val error: String = "", val waitS: Long = 0) {
        val ok get() = code in 200..299
        /** Not a "no": no connection, Spotify's limit or trouble on Spotify's side. Worth sending again. */
        val later get() = code == 0 || code == 429 || code >= 500
        /** A few words for the message on screen. */
        fun why(): String = when {
            code == 0 -> "no connection"
            code == 429 -> "Spotify's limit, try again in ${waitWords(waitS)}"
            code == 401 || code == -1 -> "sign in again in Settings"
            code >= 500 -> "Spotify has trouble ($code)"
            error.isNotEmpty() -> "$error ($code)"
            else -> "Spotify said $code"
        }
    }

    // ---- requests (call these off the main thread) ------------------------------------------

    // ---- Spotify's request limit ---------------------------------------------------------------
    // Spotify answers "429: too many requests, wait N s" when an app asks too much (SpoX on the PC
    // and on the phone share one limit). Then EVERY request fails for a while, also "play". So:
    // after a 429 nothing is sent until the wait is over; background work (finding new songs)
    // goes one request at a time, spaced out, and gives way to everything you press.

    // Spotify counts requests per developer account in separate buckets (searching is one) and,
    // when one runs out, answers 429 "QUOTA_EXCEEDED" for a long time. A wait applies only to the
    // kind of request that got it: an empty search budget no longer holds up likes or playing.
    private val cools = java.util.concurrent.ConcurrentHashMap<String, Long>()
    private val bgLock = Any()
    @Volatile private var lastBg = 0L
    /** For the engine report / Settings: when Spotify last asked SpoX to slow down. */
    @Volatile var lastLimit = ""

    /** The kind of request: the first part of its path (search, me/library, playlists...).
     *  Changes (a like, + / -, play) are their own kind: when Spotify puts *asking* on hold
     *  ("is this song liked?", reading a playlist), the like you press is still sent. Before,
     *  one "slow down" on a check made SpoX refuse every like by itself for the whole wait. */
    private fun bucket(path: String, method: String = "GET"): String {
        val p = path.removePrefix(API).trimStart('/')
        val parts = p.split('/', '?')
        val kind = if (parts.firstOrNull() == "me") parts.take(2).joinToString("/") else parts.firstOrNull().orEmpty()
        return if (method == "GET") kind else "$kind changes"
    }

    private fun coolUntil(path: String, method: String = "GET") = cools[bucket(path, method)] ?: 0L
    private fun cooling(path: String) = System.currentTimeMillis() < coolUntil(path)
    /** Seconds Spotify still wants SpoX to wait before asking this kind of thing again (0: none). */
    fun holdSeconds(path: String, method: String = "GET") = ((coolUntil(path, method) - System.currentTimeMillis() + 999) / 1000).coerceAtLeast(0)
    /** Searching is on hold. */
    fun searchOnHold() = cooling("/search")

    /** A kind of request in everyday words, for Settings. */
    fun plainKind(b: String) = when (b) {
        "me/library changes" -> "likes"
        "me/library" -> "like checks"
        "me/tracks" -> "Liked Songs list"
        "me/playlists" -> "your playlists"
        "playlists" -> "playlists"
        "playlists changes" -> "+ / -"
        "me/player" -> "other devices"
        "me/player changes" -> "play on a device"
        "me" -> "your profile"
        else -> b
    }

    /** The longest wait still running, for Settings: (seconds, what). */
    fun limitLeft(): Pair<Long, String> {
        val now = System.currentTimeMillis()
        return cools.entries.map { (it.value - now) / 1000 to it.key }.filter { it.first > 0 }.maxByOrNull { it.first } ?: (0L to "")
    }

    private fun limited(c: HttpURLConnection, path: String, method: String, body: String) {
        val raw = c.getHeaderField("Retry-After")?.toLongOrNull()
        val quota = body.contains("QUOTA_EXCEEDED")
        // a used-up quota without a number: leave that kind of request alone for 6 hours
        val wait = raw?.coerceIn(2, 24 * 3600) ?: if (quota) 6 * 3600L else 5L
        val b = bucket(path, method)
        cools.merge(b, System.currentTimeMillis() + wait * 1000) { a, z -> maxOf(a, z) }
        lastLimit = "Spotify said wait for $b (${if (quota) "quota used up" else "too fast"}) ${wait}s at " +
            java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.ROOT).format(java.util.Date())
        note("Spotify said wait for $b (${if (quota) "quota used up" else "too fast"}): ${waitWords(wait)}")
    }

    /** Waits out a cool-down for this kind of request (up to [maxMs]) before something you pressed. */
    private fun waitCool(path: String, method: String = "GET", maxMs: Long = 30_000) {
        val until = minOf(coolUntil(path, method), System.currentTimeMillis() + maxMs)
        while (System.currentTimeMillis() < until) Thread.sleep(250)
    }

    /** A long wait for this kind of request: don't sit through it. */
    private fun longWait(path: String, method: String = "GET") = coolUntil(path, method) - System.currentTimeMillis() > 60_000

    private fun raw(method: String, path: String, body: JSONObject?): Reply {
        // no token: signed out (-1), or the sign-in server couldn't be reached (0: try again later)
        val t = token() ?: return Reply(if (signedIn) 0 else -1)
        val c = URL(if (path.startsWith("http")) path else API + path).openConnection() as HttpURLConnection
        c.requestMethod = method
        c.setRequestProperty("Authorization", "Bearer $t")
        c.connectTimeout = 10000; c.readTimeout = 15000
        if (body != null) {
            c.doOutput = true
            c.setRequestProperty("Content-Type", "application/json")
            c.outputStream.write(body.toString().toByteArray())
        } else if (method == "PUT" || method == "POST") { c.doOutput = true; c.setFixedLengthStreamingMode(0) }
        val code = c.responseCode
        if (code in 200..299) return Reply(code, c.inputStream.bufferedReader().readText())
        // keep Spotify's own words ("Insufficient client scope", "API rate limit exceeded"...)
        val err = runCatching { c.errorStream?.bufferedReader()?.readText() }.getOrNull().orEmpty()
        if (code == 429) limited(c, path, method, err)
        return Reply(code, error = errorWords(err), waitS = if (code == 429) holdSeconds(path, method) else 0)
    }

    /** One request, with what goes wrong on the way dealt with: an access token that ran out
     *  early (a new one, once), and a short "slow down" (waits it out, once). */
    private fun ask(method: String, path: String, body: JSONObject?): Reply = runCatching {
        val left = holdSeconds(path, method)
        if (left > 60) return Reply(429, error = "on hold", waitS = left)
        waitCool(path, method)
        var r = raw(method, path, body)
        if (r.code == 401) {
            prefs.edit().putLong("expires", 0).apply()
            r = raw(method, path, body)
        }
        if (r.code == 429 && !longWait(path, method)) { waitCool(path, method); r = raw(method, path, body) }
        r
    }.getOrElse { Reply(0, error = it.javaClass.simpleName) }

    private fun parse(text: String): JSONObject =
        if (text.isBlank()) JSONObject() else if (text.trim().startsWith("[")) JSONObject().put("list", JSONArray(text)) else JSONObject(text)

    /** Something you asked for: waits out a cool-down, and tries once more after a 429. */
    fun get(path: String): JSONObject? = runCatching {
        val r = ask("GET", path, null)
        lastCode.set(r.code)
        if (r.ok) parse(r.text) else null
    }.getOrNull()

    /** How Spotify answered this thread's last [get] (to tell "not now" from "no"). */
    private val lastCode = ThreadLocal<Int>()
    fun lastWasLater() = (lastCode.get() ?: 0).let { it == 0 || it == 429 || it >= 500 }

    fun send(method: String, path: String, body: JSONObject? = null): Boolean = ask(method, path, body).ok

    /** A change you pressed (like, + / -): the answer with Spotify's reason, written to the report. */
    private fun change(what: String, method: String, path: String, body: JSONObject? = null): Reply {
        val r = ask(method, path, body)
        note("$what: " + if (r.ok) "ok" else "${r.code} ${r.error}".trim() + if (r.code == 429) " (wait ${waitWords(r.waitS)})" else "")
        return r
    }

    /** Background work (finding new songs): one at a time, at least 1.5 s apart, and nothing at
     *  all while Spotify asks to slow down (it just tries later). */
    fun getBg(path: String): JSONObject? = synchronized(bgLock) {
        if (cooling(path)) return null
        val gap = 1500 - (System.currentTimeMillis() - lastBg)
        if (gap > 0) Thread.sleep(gap)
        lastBg = System.currentTimeMillis()
        runCatching { val r = raw("GET", path, null); if (r.ok) parse(r.text) else null }.getOrNull()
    }

    private fun artists(t: JSONObject) = t.optJSONArray("artists")?.let { a -> (0 until a.length()).joinToString(", ") { a.optJSONObject(it)?.optString("name").orEmpty() } }.orEmpty()

    fun track(t: JSONObject?, added: Long = 0, order: Int = 0): Item? {
        if (t == null || !t.has("uri")) return null
        return Item(t.optString("uri"), t.optString("name"), artists(t), "track", t.optString("id"),
            t.optJSONObject("album")?.optString("name").orEmpty(), t.optLong("duration_ms"), added, order)
    }

    /** "2025-03-01T12:00:00Z" -> epoch ms (0 if missing). */
    private fun time(s: String?): Long = runCatching {
        if (s.isNullOrEmpty() || s == "null") 0L else java.time.Instant.parse(s).toEpochMilli()
    }.getOrDefault(0L)

    fun playlists(): List<Item> = readPlaylists(false).orEmpty()

    /** All your playlists, or null when Spotify didn't answer for (part of) them. */
    fun playlistsOrNull(): List<Item>? = readPlaylists(true)

    private fun readPlaylists(whole: Boolean): List<Item>? {
        val out = mutableListOf(Item("liked", "Liked Songs", "your saved songs", "liked"))
        var next: String? = "/me/playlists?limit=50"
        while (next != null) {
            val v = get(next) ?: if (whole) return null else break
            val items = v.optJSONArray("items") ?: if (whole) return null else break
            for (i in 0 until items.length()) {
                val p = items.optJSONObject(i) ?: continue
                val total = p.optJSONObject("items")?.optInt("total") ?: p.optJSONObject("tracks")?.optInt("total") ?: 0
                out += Item(p.optString("uri"), p.optString("name"), "${p.optJSONObject("owner")?.optString("display_name").orEmpty()} · $total songs", "playlist", p.optString("id"))
            }
            next = v.optString("next").takeIf { it.isNotEmpty() && it != "null" }
        }
        return out
    }

    fun tracks(list: Item): List<Item> = readTracks(list, false).orEmpty()

    /** The whole list, or null when Spotify didn't answer for (part of) it. */
    fun tracksOrNull(list: Item): List<Item>? = readTracks(list, true)

    private fun readTracks(list: Item, whole: Boolean): List<Item>? {
        val out = mutableListOf<Item>()
        var next: String? = when (list.kind) {
            "liked" -> "/me/tracks?limit=50"
            "album" -> "/albums/${list.id}/tracks?limit=50"
            else -> "/playlists/${list.id}/items?limit=100"
        }
        while (next != null && out.size < 1000) {
            val v = get(next) ?: if (whole) return null else break
            val items = v.optJSONArray("items") ?: if (whole) return null else break
            for (i in 0 until items.length()) {
                val e = items.optJSONObject(i) ?: continue
                val at = time(e.optString("added_at"))
                (track(e.optJSONObject("item") ?: e.optJSONObject("track"), at, out.size) ?: track(e, at, out.size))?.let { out += it }
            }
            next = v.optString("next").takeIf { it.isNotEmpty() && it != "null" }
        }
        return out
    }

    fun search(q: String): List<Item> {
        val v = get("/search?type=track,album,playlist,artist&limit=10&q=${enc(q)}") ?: return emptyList()
        val out = mutableListOf<Item>()
        v.optJSONObject("tracks")?.optJSONArray("items")?.let { a -> for (i in 0 until a.length()) track(a.optJSONObject(i))?.let { out += it } }
        v.optJSONObject("artists")?.optJSONArray("items")?.let { a ->
            for (i in 0 until minOf(3, a.length())) a.optJSONObject(i)?.let { out += Item(it.optString("uri"), it.optString("name"), "Artist", "artist", it.optString("id")) }
        }
        v.optJSONObject("albums")?.optJSONArray("items")?.let { a ->
            for (i in 0 until a.length()) a.optJSONObject(i)?.let { out += Item(it.optString("uri"), it.optString("name"), "Album · ${artists(it)}", "album", it.optString("id")) }
        }
        v.optJSONObject("playlists")?.optJSONArray("items")?.let { a ->
            for (i in 0 until a.length()) a.optJSONObject(i)?.let { out += Item(it.optString("uri"), it.optString("name"), "Playlist · ${it.optJSONObject("owner")?.optString("display_name").orEmpty()}", "playlist", it.optString("id")) }
        }
        return out
    }

    // Spotify's February 2026 API: one "library" endpoint for every kind of thing, by uri
    // (the old /me/tracks/contains and PUT /me/tracks were removed, which broke liking)
    fun isLiked(trackId: String): Boolean? {
        val uri = enc("spotify:track:$trackId")
        return get("/me/library/contains?uris=$uri")?.optJSONArray("list")?.let { if (it.length() > 0) it.optBoolean(0) else null }
    }
    fun setLiked(trackId: String, on: Boolean): Reply {
        val uri = "spotify:track:$trackId"
        return change(if (on) "like $trackId" else "unlike $trackId", if (on) "PUT" else "DELETE", "/me/library?uris=${enc(uri)}")
    }

    // ---- songs you know, according to Spotify (Liked Songs, the playing playlist, recent plays) ----

    /** "Song (Remastered) - Live" + "Artist, Feat" -> "song|artist" (same as SpoX on Windows). */
    fun key(title: String, artists: String): String {
        var n = title.lowercase()
        for (cut in listOf(" (", " [", " - ")) { val i = n.indexOf(cut); if (i >= 0) n = n.substring(0, i) }
        return n.trim() + "|" + artists.split(", ").firstOrNull().orEmpty().lowercase().trim()
    }

    private val known = java.util.Collections.newSetFromMap(java.util.concurrent.ConcurrentHashMap<String, Boolean>())
    @Volatile private var knownLoaded = false
    @Volatile private var knownAt = 0L
    private val knownContexts = java.util.Collections.newSetFromMap(java.util.concurrent.ConcurrentHashMap<String, Boolean>())

    /** Do you know this song? null until Spotify's lists have loaded. */
    fun knows(title: String, artists: String): Boolean? = if (!knownLoaded) null else key(title, artists) in known

    fun noteKnown(title: String, artists: String) { known += key(title, artists) }

    /** Loads (or refreshes, every 3 hours) Liked Songs + recent plays, and the playing playlist.
     *  (It was every 30 minutes: up to 21 requests each time, all day, out of the allowance the
     *  PC and the phone share. What you like or play on this phone is noted as you go.) */
    fun loadKnown(context: String?) {
        if (!signedIn) return
        val now = System.currentTimeMillis()
        if (now - knownAt > 3 * 3600_000L) {
            knownAt = now
            thread {
                tracks(Item("liked", "", "", "liked")).forEach { known += key(it.title, it.sub) }
                get("/me/player/recently-played?limit=50")?.optJSONArray("items")?.let { a ->
                    for (i in 0 until a.length()) track(a.optJSONObject(i)?.optJSONObject("track"))?.let { known += key(it.title, it.sub) }
                }
                knownLoaded = true
                changed()
            }
        }
        if (context != null && context.startsWith("spotify:playlist:") && knownContexts.add(context)) {
            thread { tracks(Item(context, "", "", "playlist", context.substringAfterLast(':'))).forEach { known += key(it.title, it.sub) }; changed() }
        }
    }

    // ---- the songs of the playing playlist (for + / -) -------------------------------------------

    private val playlistCache = java.util.concurrent.ConcurrentHashMap<String, MutableSet<String>>()

    private val playlistAt = java.util.concurrent.ConcurrentHashMap<String, Long>()

    /** Spotify's version stamp of each playlist read: it only changes when the playlist does. */
    private val playlistSnap = java.util.concurrent.ConcurrentHashMap<String, String>()

    /** Is the song in this playlist? null while loading / unknown. Checked every 10 minutes (like
     *  the heart), so songs added or removed on another device show the right button here too:
     *  one small request for the playlist's version, and the whole list again only if it changed
     *  (it was the whole list every time: 10 requests for a long playlist, all day long). */
    fun inPlaylist(context: String, uri: String): Boolean? {
        if (!context.startsWith("spotify:playlist:")) return null
        val now = System.currentTimeMillis()
        val set = playlistCache[context]
        if (set == null || now - (playlistAt[context] ?: 0) > 600_000) {
            if (set == null) playlistCache[context] = java.util.Collections.newSetFromMap(java.util.concurrent.ConcurrentHashMap())
            playlistAt[context] = now
            thread { runCatching {
                val began = SystemClock.elapsedRealtime()
                val id = context.substringAfterLast(':')
                val snap = get("/playlists/$id?fields=snapshot_id")?.optString("snapshot_id").orEmpty()
                if (context in playlistLoaded && snap.isNotEmpty() && snap == playlistSnap[context]) return@thread
                val uris = tracksOrNull(Item(context, "", "", "playlist", id))?.map { it.uri }
                if (uris == null) {
                    // Spotify didn't answer (its limit, no connection). Before, this counted as an
                    // empty playlist: every song showed "+", never "-". Now it stays unknown (or
                    // as last read) and is asked again in a minute. A plain "no" (a playlist
                    // Spotify doesn't let apps read) is asked again in ten minutes, as before.
                    if (lastWasLater()) playlistAt[context] = System.currentTimeMillis() - 600_000 + 60_000
                    return@thread
                }
                // a + / - pressed while this was being read: the read is already out of date
                if ((playlistTouched[context] ?: 0L) >= began) {
                    playlistAt[context] = System.currentTimeMillis() - 600_000 + 5_000
                    return@thread
                }
                playlistCache[context]?.let { s -> s.retainAll(uris.toSet()); s.addAll(uris) }
                if (snap.isNotEmpty()) playlistSnap[context] = snap else playlistSnap.remove(context)
                playlistLoaded += context
                changed()
            } }
        }
        return if (context in playlistLoaded) uri in (playlistCache[context] ?: return null) else null
    }
    /** Optimistic change (the button flips at once; [addTo]/[removeFrom] confirm it). */
    fun markInPlaylist(context: String, uri: String, inside: Boolean) {
        playlistTouched[context] = SystemClock.elapsedRealtime()
        playlistCache[context]?.let { if (inside) it.add(uri) else it.remove(uri) }
        changed()
    }
    private val playlistTouched = java.util.concurrent.ConcurrentHashMap<String, Long>()
    private val playlistLoaded = java.util.Collections.newSetFromMap(java.util.concurrent.ConcurrentHashMap<String, Boolean>())

    /** Spotify didn't know the address or the wording (its API changed names in 2026): the older
     *  one is worth a try. Its limit, no connection or "not your playlist" are not. */
    private fun otherWording(r: Reply) = r.code == 400 || r.code == 404 || r.code == 405

    /** After a change of ours the playlist has a new version. The next check reads the list
     *  once more: something added on another device just before would otherwise stay unseen. */
    private fun changedBySpox(context: String) { playlistTouched[context] = SystemClock.elapsedRealtime() }

    fun addTo(context: String, uri: String): Reply {
        val id = context.substringAfterLast(':')
        val body = JSONObject().put("uris", JSONArray().put(uri))
        var r = change("add to $id", "POST", "/playlists/$id/items", body)
        if (otherWording(r)) change("add to $id (old address)", "POST", "/playlists/$id/tracks", body).let { if (it.ok) r = it }
        if (r.ok) { playlistCache[context]?.add(uri); changedBySpox(context) }
        return r
    }

    fun removeFrom(context: String, uri: String): Reply {
        val id = context.substringAfterLast(':')
        val one = JSONArray().put(JSONObject().put("uri", uri))
        var r = change("remove from $id", "DELETE", "/playlists/$id/items", JSONObject().put("items", one))
        if (otherWording(r)) change("remove from $id (old wording)", "DELETE", "/playlists/$id/items", JSONObject().put("tracks", one)).let { if (it.ok) r = it }
        if (otherWording(r)) change("remove from $id (old address)", "DELETE", "/playlists/$id/tracks", JSONObject().put("tracks", one)).let { if (it.ok) r = it }
        if (r.ok) { playlistCache[context]?.remove(uri); changedBySpox(context) }
        return r
    }

    // ---- devices: move the music between this phone, your PC, a speaker... (Spotify Connect) ----

    class Device(val id: String, val name: String, val type: String, val active: Boolean)

    fun devices(): List<Device> = get("/me/player/devices")?.optJSONArray("devices")?.let { a ->
        (0 until a.length()).mapNotNull { a.optJSONObject(it) }.map { Device(it.optString("id"), it.optString("name"), it.optString("type"), it.optBoolean("is_active")) }
    } ?: emptyList()

    /** Moves what's playing to another device (any Spotify app, SpoX or speaker), keeps playing. */
    fun transfer(deviceId: String): Boolean = send("PUT", "/me/player", JSONObject().put("device_ids", JSONArray().put(deviceId)).put("play", true))

    @Volatile private var phoneId = ""
    private fun phoneDevice(): String? {
        phoneId.takeIf { it.isNotEmpty() }?.let { return it }
        return get("/me/player/devices")?.optJSONArray("devices")?.let { a ->
            (0 until a.length()).mapNotNull { a.optJSONObject(it) }.firstOrNull { it.optString("name") == "SpoX Phone" }?.optString("id")
        }?.also { phoneId = it }
    }

    /** Plays exactly these songs, in this order, on SpoX Phone (SpoX's own shuffle and sorting).
     *  [positionMs] starts the first one part-way (to carry on without a jump). */
    fun playUris(uris: List<String>, positionMs: Long = 0, offset: Int = 0): Boolean {
        if (uris.isEmpty()) return false
        val body = JSONObject().put("uris", JSONArray(uris.take(100)))
        if (offset > 0) body.put("offset", JSONObject().put("position", offset))
        if (positionMs > 0) body.put("position_ms", positionMs)
        return playOnPhone(body)
    }

    /**
     * Sends a "play" to SpoX Phone. Right after SpoX Engine starts, Spotify doesn't list the phone
     * yet: keep trying for a while instead of failing, so pressing play early still plays.
     */
    private fun playOnPhone(body: JSONObject): Boolean {
        val until = System.currentTimeMillis() + 25_000
        while (System.currentTimeMillis() < until) {
            // Spotify put play commands on hold for a long time: don't keep asking for the device list
            if (holdSeconds("/me/player/play", "PUT") > 60) return false
            val dev = phoneDevice()
            if (dev != null && send("PUT", "/me/player/play?device_id=${enc(dev)}", body)) return true
            phoneId = "" // not listed yet, or its id changed: look it up again
            if (!signedIn) return false
            Thread.sleep(1200)
        }
        return false
    }

    /** Carry on exactly where you were: a song inside its list, at a spot in it. */
    fun resumeAt(context: String, track: String, positionMs: Long): Boolean {
        val body = JSONObject()
        if (context.startsWith("spotify:playlist:") || context.startsWith("spotify:album:")) {
            body.put("context_uri", context).put("offset", JSONObject().put("uri", track))
        } else body.put("uris", JSONArray().put(track))
        if (positionMs > 0) body.put("position_ms", positionMs)
        return playOnPhone(body)
    }

    /** Play a song inside its playlist/album on SpoX Phone (so "next" continues in the list). */
    fun playIn(context: String?, track: String?, uris: List<String> = emptyList()): Boolean {
        val body = JSONObject()
        if (context != null && context != "liked") {
            body.put("context_uri", context)
            if (track != null) body.put("offset", JSONObject().put("uri", track))
        } else {
            // Liked Songs has no playable link: play the list itself from that song on
            val i = uris.indexOf(track).coerceAtLeast(0)
            body.put("uris", JSONArray(uris.drop(i).take(100)))
        }
        return playOnPhone(body)
    }

    /** Spotify Connect name of the device playing right now (for "Playing on ..."). */
    fun activeDevice(): Device? = devices().firstOrNull { it.active }
}
