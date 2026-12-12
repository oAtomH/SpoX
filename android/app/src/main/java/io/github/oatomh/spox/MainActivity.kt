package io.github.oatomh.spox

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.content.ComponentName

class MainActivity : Activity() {
    private companion object { const val PICK_FONT = 41 }
    private lateinit var view: PlayerView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        CrashLog.install(this)
        Player.init(this)
        Web.init(this)
        view = PlayerView(this)
        Web.listeners += { runOnUiThread { view.invalidate() } }
        view.onSearch = { askSearch() }
        view.onSignIn = { signIn() }
        view.onDevices = { pickDevice() }
        // full screen: SpoX draws under the status and navigation bars and keeps clear of them itself
        if (Build.VERSION.SDK_INT >= 30) window.setDecorFitsSystemWindows(false)
        @Suppress("DEPRECATION")
        run {
            window.statusBarColor = android.graphics.Color.TRANSPARENT
            window.navigationBarColor = android.graphics.Color.TRANSPARENT
        }
        setContentView(view)
        if (Build.VERSION.SDK_INT >= 33) {
            onBackInvokedDispatcher.registerOnBackInvokedCallback(android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT) {
                if (!view.back()) moveTaskToBack(true)
            }
        }
        view.fps = getSharedPreferences("spox", 0).getInt("fps", 30)
        handle(intent)

        view.settingsRows = {
            val prefs = getSharedPreferences("spox", 0)
            val eng = io.github.oatomh.spox.engine.Engine.get(this)
            val hasKey = eng.prefs.getString("key", "").orEmpty().length >= 6
            listOf(
                "#SpoX Engine (Spotify without the Spotify app)" to "",
                "Engine" to when { !hasKey -> "add your key"; Player.fromEngine -> "on, playing"; eng.isLive -> "on"; else -> "off" },
                "Soloist key" to if (hasKey) "set (change...)" else "add...",
                "Engine report" to "copy",
                "Song cache" to cacheText(),
                "#Spotify account (library, search, likes)" to "",
                "Account" to if (Web.signedIn) Web.userName().ifEmpty { "signed in" } else Web.status.ifEmpty { "sign in..." },
                "Client ID" to if (Web.clientId().isEmpty()) "add..." else "set (change...)",
                "Spotify requests" to spotifyRow(),
                "Last.fm scrobbling" to if (Stats.lastfmOn()) Stats.lastfmUser() else "connect...",
                "#Look" to "",
                "Colour pack" to Skin.packName(this),
                "Font" to when (Skin.fontMode(this)) { "monocraft" -> "Monocraft"; "custom" -> if (Skin.customFontFile(this).exists()) "your font" else "SpoX pixel"; else -> "SpoX pixel" },
                "Your own font (.ttf / .otf)" to if (Skin.customFontFile(this).exists()) "change..." else "pick...",
                "Player in notifications" to when (SpoxNotification.style(this)) { "pixel" -> "pixel card"; "media" -> "phone's player"; else -> "off" },
                "Lock screen player" to SpoxNotification.lockStatus(this),
                "Lock screen check" to "copy report",
                "Lock screen buttons" to if (SpoxNotification.lockButtons(this) == "like") "heart and + / -" else "shuffle and repeat",
                "Lock screen art" to when (SpoxNotification.lockArt(this)) { "cover" -> "cover"; "pixel" -> "pixel cover"; else -> "framed pixel cover" },
                "Live lyrics on the phone's player" to if (SpoxNotification.lockLyrics(this)) "on (line under the title)" else "off",
                "Mini player: heart and + / -" to if (prefs.getBoolean("mini_extras", false)) "on" else "off",
                "Big widget" to if (prefs.getBoolean("widget_always", false)) "always there" else "only while music plays",
                "App icon follows colour pack" to if (AppIcon.follows(this)) "on (switches while paused)" else "off",
                "Keep screen on" to when (prefs.getString("keep_on", "off")) { "player" -> "while playing"; "always" -> "while SpoX is open"; else -> "off" },
                "Visualizer" to if (prefs.getString("vis_style", "mirror") == "mirror") "mirror" else "bars",
                "Smoothness" to when (prefs.getInt("fps", 30)) { 15 -> "battery (15 fps)"; 60 -> "smooth (60 fps)"; else -> "normal (30 fps)" },
                "#Listening" to "",
                "Sleep timer" to Player.sleepLabel(),
                "Shuffle" to when (Smart.mode(this)) { "spox" -> "SpoX shuffle"; "shuffle" -> "shuffle"; else -> "in order" },
                "SpoX shuffle: new songs" to "${Smart.ratio(this)}%",
                "NEW tags in Up next" to if (prefs.getBoolean("show_new", true)) "on" else "off",
                "Forget found new songs" to "reset",
                "Pause when headphones disconnect" to if (prefs.getBoolean("pause_noisy", true)) "on" else "off",
                "Carry on after calls" to if (prefs.getBoolean("resume_after_call", true)) "on" else "off",
                "Volume buttons" to if (prefs.getBoolean("own_volume", true)) "SpoX volume" else "phone's slider",
                "When you close SpoX" to when (io.github.oatomh.spox.engine.EngineService.onClose(this)) { "now" -> "quit at once"; "keep" -> "keep running"; else -> "quit when paused" },
                "#Spotify app" to "",
                "Notification access" to if (Player.hasAccess(this)) "allowed" else "allow...",
                "Hide Spotify's own player" to "open...",
                "Open Spotify" to "",
                "#SpoX" to "",
                "Updates" to Updater.status.ifEmpty { "check now" },
                "Auto-update" to if (prefs.getBoolean("auto_update", true)) "on" else "off",
                "Memory (RAM)" to memText(),
                "Get SpoX for Windows" to "github",
                "Version" to (packageManager.getPackageInfo(packageName, 0).versionName ?: "?"),
            )
        }
        view.onSettingsAction = { what ->
            val prefs = getSharedPreferences("spox", 0)
            when (what) {
                "access", "Notification access" -> startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
                "Player in notifications" -> SpoxNotification.cycleStyle(this)
                "Lock screen player" -> {
                    val st = SpoxNotification.lockStatus(this)
                    when {
                        st.startsWith("blocked") -> startActivity(Intent(android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(android.provider.Settings.EXTRA_APP_PACKAGE, packageName))
                        st.startsWith("pixel") || st.startsWith("off") -> { getSharedPreferences("spox", 0).edit().putString("notif_style", "pixel").apply(); SpoxNotification.cycleStyle(this) }
                        else -> { SpoxNotification.refresh(this); view.say("Player posted again: check the lock screen") }
                    }
                }
                "Engine" -> {
                    val eng = io.github.oatomh.spox.engine.Engine.get(this)
                    when {
                        eng.prefs.getString("key", "").orEmpty().length < 6 -> askKey()
                        eng.isLive -> { prefs.edit().putBoolean("engine_on", false).apply(); io.github.oatomh.spox.engine.EngineService.stop(this) }
                        else -> { prefs.edit().putBoolean("engine_on", true).apply(); io.github.oatomh.spox.engine.EngineService.start(this) }
                    }
                    view.postDelayed({ view.invalidate() }, 600)
                }
                "Soloist key" -> askKey()
                "Last.fm scrobbling" -> lastfm()
                "Song cache" -> {
                    val sizes = listOf(500, 1024, 2048, 4096, 8192)
                    val cur = prefs.getInt("cache_mb", 1024)
                    view.show(PlayerView.Sheet("Song cache", listOf("Songs you play are kept on the phone, so", "playing them again uses less mobile data.", "Changes apply when SpoX Engine restarts."),
                        sizes.map { mb -> PlayerView.SheetItem(if (mb >= 1024) "${mb / 1024} GB" else "$mb MB", "", mb == cur) { prefs.edit().putInt("cache_mb", mb).apply(); cacheAt = 0 } }))
                }
                "Visualizer" -> prefs.edit().putString("vis_style", if (prefs.getString("vis_style", "mirror") == "mirror") "bars" else "mirror").apply()
                "Live lyrics on the phone's player" -> {
                    prefs.edit().putBoolean("lock_lyrics", !SpoxNotification.lockLyrics(this)).apply()
                    SpoxNotification.refresh(this)
                }
                "Lock screen buttons" -> {
                    prefs.edit().putString("lock_buttons", if (SpoxNotification.lockButtons(this) == "like") "modes" else "like").apply()
                    SpoxNotification.refresh(this)
                }
                "Lock screen check" -> {
                    SpoxNotification.refresh(this)
                    getSystemService(android.content.ClipboardManager::class.java)
                        .setPrimaryClip(android.content.ClipData.newPlainText("SpoX lock screen", SpoxNotification.lockReport(this)))
                    view.say("Lock screen report copied: paste it to Claude")
                }
                "Engine report" -> {
                    val eng = io.github.oatomh.spox.engine.Engine.get(this)
                    getSystemService(android.content.ClipboardManager::class.java)
                        .setPrimaryClip(android.content.ClipData.newPlainText("SpoX Engine report", eng.reportText() + "\n\n" + spotifyReport()))
                    view.say("Engine report copied")
                }
                // what Spotify answered to your likes and + / -, and its "slow down" waits
                "Spotify requests" -> {
                    getSystemService(android.content.ClipboardManager::class.java)
                        .setPrimaryClip(android.content.ClipData.newPlainText("SpoX Spotify report", spotifyReport()))
                    view.say("Spotify report copied")
                }
                "Font" -> {
                    val has = Skin.customFontFile(this).exists()
                    val opts = if (has) listOf("pixel", "monocraft", "custom") else listOf("pixel", "monocraft")
                    val names = mapOf("pixel" to "SpoX pixel", "monocraft" to "Monocraft (Minecraft style)", "custom" to "Your font")
                    val cur = Skin.fontMode(this)
                    view.show(PlayerView.Sheet("Font", listOf("Letters SpoX's pixel font doesn't have (Greek,", "Cyrillic, Japanese, Korean...) always come", "from Monocraft or the phone's own fonts."),
                        opts.map { o -> PlayerView.SheetItem(names[o] ?: o, "", o == cur) { setFont(o) } } +
                            PlayerView.SheetItem("Pick your own font...", "", false) { pickFont() }))
                }
                "Your own font (.ttf / .otf)" -> pickFont()
                "Colour pack" -> view.packSheet { name ->
                    prefs.edit().putString("pack", name).apply()
                    Skin.reload()
                    PlayerWidget.updateAll(this)
                    SpoxNotification.refresh(this)
                    view.invalidate()
                }
                "Lock screen art" -> SpoxNotification.cycleLockArt(this)
                "Account" -> if (Web.signedIn) {
                    view.confirm("Spotify account", "Signed in as ${Web.userName()}.", "Sign out", "Keep") { Web.signOut() }
                } else signIn()
                "Client ID" -> askClientId { }
                "Sleep timer" -> Player.cycleSleep()
                "SpoX shuffle: new songs" -> view.mixSheet()
                "Shuffle" -> Player.toggleShuffle()
                "NEW tags in Up next" -> prefs.edit().putBoolean("show_new", !prefs.getBoolean("show_new", true)).apply()
                "Forget found new songs" -> view.confirm("Forget found new songs", "SpoX shuffle finds new songs again for every list (the first play of each list warms up for a few seconds).", "Forget", "Keep") {
                    java.io.File(filesDir, "found").deleteRecursively()
                    view.say("Found songs forgotten")
                }
                "Pause when headphones disconnect" -> prefs.edit().putBoolean("pause_noisy", !prefs.getBoolean("pause_noisy", true)).apply()
                "Carry on after calls" -> prefs.edit().putBoolean("resume_after_call", !prefs.getBoolean("resume_after_call", true)).apply()
                "Big widget" -> {
                    prefs.edit().putBoolean("widget_always", !prefs.getBoolean("widget_always", false)).apply()
                    PlayerWidget.redrawBig(this)
                }
                "Mini player: heart and + / -" -> prefs.edit().putBoolean("mini_extras", !prefs.getBoolean("mini_extras", false)).apply()
                "App icon follows colour pack" -> {
                    val on = !AppIcon.follows(this)
                    AppIcon.setFollows(this, on)
                    view.say(if (on) "The icon changes when you leave SpoX (the home screen may redraw)" else "Back to the normal icon when you leave SpoX")
                }
                "Keep screen on" -> {
                    prefs.edit().putString("keep_on", when (prefs.getString("keep_on", "off")) { "off" -> "player"; "player" -> "always"; else -> "off" }).apply()
                    keepScreen()
                }
                "When you close SpoX" -> io.github.oatomh.spox.engine.EngineService.cycleOnClose(this)
                "Volume buttons" -> prefs.edit().putBoolean("own_volume", !prefs.getBoolean("own_volume", true)).apply()
                "Updates" -> Updater.check(this, true) { runOnUiThread { view.invalidate() } }
                "Smoothness" -> {
                    val next = when (prefs.getInt("fps", 30)) { 30 -> 60; 60 -> 15; else -> 30 }
                    prefs.edit().putInt("fps", next).apply()
                    view.fps = next
                }
                "Auto-update" -> prefs.edit().putBoolean("auto_update", !prefs.getBoolean("auto_update", true)).apply()
                "Open Spotify" -> Player.openApp(this)
                // Android won't let another app restyle or remove Spotify's player, but you can switch
                // its notification off: Spotify keeps playing, and SpoX's pixel card is the only player
                "Hide Spotify's own player" -> runCatching {
                    startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, "com.spotify.music"))
                }
                "Get SpoX for Windows" -> startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse("https://github.com/oAtomH/SpoX/releases/latest")))
            }
            view.invalidate()
        }

        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        }
        // SpoX Engine starts with the app once it's been switched on
        val engPrefs = io.github.oatomh.spox.engine.Engine.get(this).prefs
        if (getSharedPreferences("spox", 0).getBoolean("engine_on", false) && engPrefs.getString("key", "").orEmpty().length >= 6 &&
            !io.github.oatomh.spox.engine.Engine.get(this).isLive) io.github.oatomh.spox.engine.EngineService.start(this)
        if (getSharedPreferences("spox", 0).getBoolean("auto_update", true)) {
            Updater.check(this, false) { runOnUiThread { view.invalidate() } }
        }
    }

    @Deprecated("still the simplest way for a plain Activity")
    override fun onBackPressed() {
        if (!view.back()) moveTaskToBack(true)
    }

    /** Last.fm: your own API key + secret (last.fm/api/account/create), then approve SpoX once. */
    private fun lastfm() {
        if (Stats.lastfmOn()) {
            view.confirm("Last.fm", "Scrobbling as ${Stats.lastfmUser()}.", "Disconnect", "Keep") { Stats.disconnect() }
            return
        }
        view.ask("Last.fm API key", "API key", Stats.lastfmKey(),
            message = "Make a free API account at last.fm/api/account/create (any name, no callback needed), then paste its API key here.", ok = "Next") { key ->
            view.ask("Last.fm shared secret", "Shared secret", password = true, message = "The \"Shared secret\" from the same page.", ok = "Connect") { secret ->
                Stats.setKeys(key, secret)
                view.say("Approve SpoX on Last.fm, then come back")
                Stats.connect(this) { msg -> runOnUiThread { view.say(msg); view.invalidate() } }
            }
        }
    }

    private var cacheTxt = ""
    private var cacheAt = 0L
    /** Short enough to fit beside the row's name (a long one pushed the name off the screen):
     *  "1 like waiting · 16m", or the longest wait Spotify asked for, in everyday words. */
    private fun spotifyRow(): String {
        val n = Quick.waiting(this)
        if (n > 0) {
            val w = Web.holdSeconds("/me/library", "PUT")
            return (if (n == 1) "1 like waiting" else "$n likes waiting") + if (w > 0) " · ${Web.waitWords(w)}" else ""
        }
        val (l, what) = Web.limitLeft()
        return if (l == 0L) "ok" else "${Web.plainKind(what)}: wait ${Web.waitWords(l)}"
    }

    /** For a report you can copy and paste: the newest Spotify answers to likes and + / -, and its waits. */
    private fun spotifyReport(): String = "== Spotify requests (likes, + / -, waits), SpoX ${packageManager.getPackageInfo(packageName, 0).versionName} ==\n" +
        "signed in: ${Web.signedIn}, likes waiting: ${Quick.waiting(this)}, on hold: ${Web.limitLeft().let { (l, w) -> if (l == 0L) "nothing" else "$w for ${Web.waitWords(l)}" }}\n" +
        Web.notesText().ifEmpty { "(nothing yet since SpoX started)" }

    private fun cacheText(): String {
        val eng = io.github.oatomh.spox.engine.Engine.get(this)
        val max = eng.cacheMb()
        val now = android.os.SystemClock.elapsedRealtime()
        if (now - cacheAt > 10_000) {
            cacheAt = now
            kotlin.concurrent.thread { val used = eng.cacheUsedMb(); cacheTxt = "$used MB of ${if (max >= 1024) "${max / 1024} GB" else "$max MB"}" }
        }
        return cacheTxt.ifEmpty { if (max >= 1024) "${max / 1024} GB" else "$max MB" }
    }

    /** RAM: SpoX itself, and SpoX Engine (Soloist) running next to it. */
    private var memCache = ""
    private var memAt = 0L
    private fun memText(): String {
        val now = android.os.SystemClock.elapsedRealtime()
        if (now - memAt < 2000 && memCache.isNotEmpty()) return memCache
        memAt = now
        val app = android.os.Debug.getPss() / 1024
        var engine = 0L
        val me = android.os.Process.myPid()
        val uid = android.os.Process.myUid()
        java.io.File("/proc").listFiles()?.forEach { d ->
            val pid = d.name.toIntOrNull() ?: return@forEach
            if (pid == me) return@forEach
            val st = runCatching { java.io.File(d, "status").readLines() }.getOrNull() ?: return@forEach
            if (st.firstOrNull { it.startsWith("Uid:") }?.split(Regex("\\s+"))?.getOrNull(1)?.toIntOrNull() != uid) return@forEach
            st.firstOrNull { it.startsWith("VmRSS:") }?.split(Regex("\\s+"))?.getOrNull(1)?.toLongOrNull()?.let { engine += it }
        }
        memCache = if (engine > 0) "SpoX $app MB · engine ${engine / 1024} MB" else "SpoX $app MB"
        return memCache
    }

    /** Move the music to another device: your PC (Spotify or SpoX), a speaker, this phone... */
    private fun pickDevice() {
        view.say("Looking for devices...")
        kotlin.concurrent.thread {
            val list = Web.devices()
            runOnUiThread {
                if (list.isEmpty()) {
                    view.say("No devices: open Spotify (or SpoX) on the other device")
                    return@runOnUiThread
                }
                val out = Player.output(this)
                val here = if (out.kind != "phone" && out.name.isNotEmpty()) "Sound: ${out.name}" else ""
                view.show(PlayerView.Sheet("Play on", if (here.isEmpty()) emptyList() else listOf(here), list.map { d ->
                    val kind = if (d.name == "SpoX Phone") "this phone" else when (d.type.lowercase()) { "computer" -> "PC"; "smartphone" -> "phone"; "speaker" -> "speaker"; "tv" -> "TV"; "automobile" -> "car"; else -> d.type.lowercase() }
                    PlayerView.SheetItem(d.name, if (d.active) "playing" else kind, d.active) {
                        kotlin.concurrent.thread {
                            val ok = Web.transfer(d.id)
                            runOnUiThread { view.say(if (ok) "Playing on ${d.name}" else "Couldn't move it to ${d.name}") }
                        }
                    }
                }))
            }
        }
    }

    private fun signIn() {
        if (Web.clientId().isEmpty()) askClientId { Web.signIn(this) } else Web.signIn(this)
    }

    /** Your Spotify developer app's Client ID: the same one as SpoX on Windows. */
    private fun askClientId(then: () -> Unit) {
        view.ask("Spotify Client ID", "Client ID", Web.clientId(),
            message = "The Client ID of your Spotify developer app (the same one SpoX on Windows uses). Its Redirect URIs must include ${Web.REDIRECT}.",
            ok = "Save") { v -> Web.setClientId(v); view.invalidate(); if (Web.clientId().isNotEmpty()) then() }
    }

    private fun askSearch() {
        view.ask("Search", "Song, artist, album, playlist", ok = "Search") { q -> q.trim().takeIf { it.isNotEmpty() }?.let { view.search(it) } }
    }

    // ---- links from other apps: songs people send you, "Share > SpoX" -----------------------

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handle(intent)
    }

    private fun handle(intent: Intent?) {
        intent ?: return
        val text = when (intent.action) {
            Intent.ACTION_VIEW -> intent.dataString
            Intent.ACTION_SEND -> intent.getStringExtra(Intent.EXTRA_TEXT)
            else -> null
        } ?: return
        if (text.startsWith("spox://")) return  // back from signing in
        val m = Regex("(?:open\\.spotify\\.com/(?:intl-[a-z]+/)?|spotify:)(track|album|playlist|artist|episode|show)[/:]([A-Za-z0-9]+)").find(text)
            ?: run { view.say("That isn't a Spotify link"); return }
        val uri = "spotify:${m.groupValues[1]}:${m.groupValues[2]}"
        intent.action = null
        val eng = io.github.oatomh.spox.engine.Engine.get(this)
        if (!eng.isLive) {
            view.say("Turn on SpoX Engine (Settings) to play links")
            return
        }
        if (m.groupValues[1] == "track") {
            view.show(PlayerView.Sheet("Song from a link", emptyList(), listOf(
                PlayerView.SheetItem("Play now") { if (Smart.on) Smart.stop(); Player.playUri(uri); view.tab = PlayerView.Tab.PLAYER },
                PlayerView.SheetItem("Add to queue") { Player.addToQueue(uri); view.say("Added to queue") },
            )))
        } else {
            Player.playUri(uri)
            view.tab = PlayerView.Tab.PLAYER
        }
    }

    /** The Soloist key: same one as SpoX on Windows; it stays on this phone. */
    private fun setFont(mode: String) {
        getSharedPreferences("spox", 0).edit().putString("font", mode).apply()
        Skin.reload()
        PlayerWidget.updateAll(this)
        SpoxNotification.refresh(this)
        view.invalidate()
    }

    /** Your own font: the phone's file picker (fonts can't be chosen any other way), copied into SpoX. */
    private fun pickFont() {
        runCatching {
            startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*")
                .putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("font/ttf", "font/otf", "font/sfnt", "application/x-font-ttf", "application/x-font-otf", "application/vnd.ms-opentype", "application/octet-stream")), PICK_FONT)
        }.onFailure { view.say("No file picker on this phone") }
    }

    @Deprecated("plain Activity API")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != PICK_FONT || resultCode != RESULT_OK) return
        val uri = data?.data ?: return
        val f = Skin.customFontFile(this)
        val tmp = java.io.File(filesDir, "font.tmp")
        val ok = runCatching {
            contentResolver.openInputStream(uri)?.use { inp -> tmp.outputStream().use { inp.copyTo(it) } }
            // a real font? (Android throws on anything else)
            android.graphics.Typeface.createFromFile(tmp).also { if (it == android.graphics.Typeface.DEFAULT) error("not a font") }
            tmp.length() in 1024..(40L shl 20)
        }.getOrDefault(false)
        if (!ok) { tmp.delete(); view.say("That file isn't a font SpoX can use"); return }
        tmp.renameTo(f)
        setFont("custom")
        view.say("Font changed")
    }

    private fun askKey() {
        val eng = io.github.oatomh.spox.engine.Engine.get(this)
        view.ask("Your Soloist key", "Soloist API key", eng.prefs.getString("key", "").orEmpty(), password = true,
            message = "The same key as SpoX on Windows (from Spotify's Soloist page). It stays on this phone. After starting, pick \"SpoX Phone\" once in Spotify Connect on another device to sign in.",
            ok = "Save and start") { v ->
            val k = v.trim()
            if (k.length >= 6) {
                eng.prefs.edit().putString("key", k).apply()
                getSharedPreferences("spox", 0).edit().putBoolean("engine_on", true).apply()
                io.github.oatomh.spox.engine.EngineService.start(this)
            }
            view.postDelayed({ view.invalidate() }, 600)
        }
    }

    /** Volume buttons while SpoX is open: SpoX's own pixel volume instead of Android's slider. */
    override fun dispatchKeyEvent(e: android.view.KeyEvent): Boolean {
        val up = e.keyCode == android.view.KeyEvent.KEYCODE_VOLUME_UP
        if ((up || e.keyCode == android.view.KeyEvent.KEYCODE_VOLUME_DOWN) && getSharedPreferences("spox", 0).getBoolean("own_volume", true)) {
            if (e.action == android.view.KeyEvent.ACTION_DOWN) view.showVolume(Player.stepVolume(this, up))
            return true
        }
        return super.dispatchKeyEvent(e)
    }

    // the icon switches only when you really leave SpoX (home / recents), never when the
    // notification shade or control panel just covers it; switching can restart the app
    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        AppIcon.visible = false
        AppIcon.watch(this)
        AppIcon.apply(this)
    }

    override fun onPause() {
        super.onPause()
        AppIcon.visible = false
    }

    /** Keep screen on: off / while music plays / while SpoX is open. Checked every few seconds. */
    private fun keepScreen() {
        val mode = getSharedPreferences("spox", 0).getString("keep_on", "off")
        val on = mode == "always" || (mode == "player" && Player.state.playing)
        if (on) window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    private val keepTick = object : Runnable {
        override fun run() { keepScreen(); view.postDelayed(this, 5000) }
    }

    override fun onResume() {
        super.onResume()
        AppIcon.visible = true
        view.removeCallbacks(keepTick)
        view.post(keepTick)
        // opened again after being swiped away: don't quit when the music pauses
        io.github.oatomh.spox.engine.EngineService.closed = false
        // coming back from the "Notification access" screen: start following the music app
        if (Player.hasAccess(this)) {
            runCatching { NotificationListenerService.requestRebind(ComponentName(this, MediaListener::class.java)) }
            Player.pick()
        }
        view.refresh()
    }
}
