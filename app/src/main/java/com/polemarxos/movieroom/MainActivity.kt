package com.polemarxos.movieroom

import android.Manifest
import android.app.PictureInPictureParams
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.net.Uri
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Bundle
import android.util.Rational
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.OptIn
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import com.polemarxos.movieroom.core.*
import com.polemarxos.movieroom.ui.*
import com.polemarxos.movieroom.update.Updater
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class Screen { HOME, JOIN, HOST, SETTINGS }

class MainActivity : ComponentActivity() {
    private var screen by mutableStateOf(Screen.HOME)
    private var settings by mutableStateOf(Settings())
    private var pip by mutableStateOf(false)
    private val join = JoinState()
    private val host = HostState()
    private var joinJob: Job? = null
    @Volatile private var joinCancelled = false
    private var lan: LanBrowser? = null
    private var multicast: WifiManager.MulticastLock? = null
    private val lanRooms = LinkedHashMap<String, RoomInfo>()
    private var reactions by mutableStateOf<List<Pair<Reaction, Float>>>(emptyList())
    private var pendingTalk = false

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        settings = Prefs.load()
        UpdateUi.onDownload = ::downloadUpdate
        handle(intent)
        lifecycleScope.launch {
            Session.reactions.collect { r ->
                val x = 0.15f + Math.random().toFloat() * 0.7f
                reactions = (reactions + (r to x)).takeLast(12)
                launch { delay(2800); reactions = reactions.filter { it.first.id != r.id } }
            }
        }
        lifecycleScope.launch { Session.ui.collect { onRoomUi(it) } }
        setContent { MovieRoomTheme { Root() } }
        if (savedInstanceState == null) autoCheckUpdate()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handle(intent)
    }

    /** A code or invite shared into the app from a chat. */
    private fun handle(intent: Intent?) {
        if (intent?.action != Intent.ACTION_SEND) return
        val text = intent.getStringExtra(Intent.EXTRA_TEXT) ?: return
        if (Session.inRoom) {
            Toast.makeText(this, "Leave this room first to join another one.", Toast.LENGTH_LONG).show()
            return
        }
        join.text = RoomCode.parseJoinText(text)?.let { if (text.contains(RoomCode.INVITE_PREFIX, true)) text.trim() else it.code } ?: text.trim()
        join.error = ""
        openJoin()
    }

    // ---------------------------------------------------------------- the screens

    @Composable
    private fun Root() {
        val ui by Session.ui.collectAsState()
        val ended by Session.ended.collectAsState()
        val inRoom = ui.code.isNotEmpty()
        val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
        if (inRoom) RoomRoute(ui, landscape)
        else when (screen) {
            Screen.HOME -> HomeScreen(settings.name, { n -> settings = Prefs.update { it.copy(name = n) } }, settings.recent,
                onHost = ::openHost, onJoin = ::openJoin,
                onRecent = { r -> join.text = r.code; join.error = ""; openJoin() },
                onSettings = { screen = Screen.SETTINGS })
            Screen.JOIN -> {
                BackHandler { closeJoin() }
                JoinScreen(join, ::closeJoin, ::startJoin, ::cancelJoin, ::paste, ::pickRoom, ::refreshPublic)
            }
            Screen.HOST -> {
                BackHandler { if (!host.busy) screen = Screen.HOME }
                HostScreen(host, settings.name, { if (!host.busy) screen = Screen.HOME }, ::openRoom)
            }
            Screen.SETTINGS -> {
                BackHandler { screen = Screen.HOME }
                var log by remember { mutableStateOf(Log.text()) }
                LaunchedEffect(Unit) { while (true) { delay(1000); log = Log.text() } }
                SettingsScreen(settings, BuildConfig.VERSION_NAME, log, settingsActions, { screen = Screen.HOME })
            }
        }
        if (ended != null) {
            AlertDialog(
                onDismissRequest = { Session.endedSeen() },
                title = { Text("The room ended") },
                text = { Text(ended ?: "") },
                confirmButton = { TextButton(onClick = { Session.endedSeen() }) { Text("OK") } },
            )
        }
        UpdateDialog()
    }

    @OptIn(UnstableApi::class)
    @Composable
    private fun RoomRoute(ui: RoomUi, landscape: Boolean) {
        val chat by Session.chat.collectAsState()
        val subtitle by Session.subtitle.collectAsState()
        val unread by Session.unread.collectAsState()
        if (landscape && !pip) BackHandler { roomActions.fullscreen() }
        RoomScreen(ui, chat, subtitle, settings.subs, reactions, unread, landscape, pip, roomActions, video = { m ->
            AndroidView(
                factory = { ctx ->
                    PlayerView(ctx).apply {
                        useController = false
                        setShutterBackgroundColor(android.graphics.Color.BLACK)
                        resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
                        subtitleView?.visibility = android.view.View.GONE
                        player = Session.player
                    }
                },
                update = { if (it.player !== Session.player) it.player = Session.player },
                modifier = m,
            )
        })
    }

    private fun onRoomUi(ui: RoomUi) {
        val inRoom = ui.code.isNotEmpty()
        if (inRoom) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        if (!inRoom && requestedOrientation != ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED) requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        updateBars()
        if (Build.VERSION.SDK_INT >= 26) {
            try { setPictureInPictureParams(pipParams(ui)) } catch (_: Exception) {}
        }
    }

    private fun pipParams(ui: RoomUi): PictureInPictureParams {
        val b = PictureInPictureParams.Builder()
        val ratio = (ui.videoAspect * 1000).toInt().coerceIn(420, 2390)
        b.setAspectRatio(Rational(ratio, 1000))
        if (Build.VERSION.SDK_INT >= 31) {
            b.setAutoEnterEnabled(ui.code.isNotEmpty() && ui.currentItemId >= 0)
            b.setSeamlessResizeEnabled(true)
        }
        return b.build()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        updateBars()
    }

    private fun updateBars() {
        val c = WindowCompat.getInsetsController(window, window.decorView)
        val full = Session.inRoom && (resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE || pip)
        if (full) {
            c.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            c.hide(WindowInsetsCompat.Type.systemBars())
        } else c.show(WindowInsetsCompat.Type.systemBars())
        c.isAppearanceLightStatusBars = false
        c.isAppearanceLightNavigationBars = false
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        // Android 12+ enters picture-in-picture by itself (auto-enter); before that, do it here
        if (Build.VERSION.SDK_INT in 26..30 && Session.inRoom && Session.ui.value.currentItemId >= 0) {
            try { enterPictureInPictureMode(pipParams(Session.ui.value)) } catch (_: Exception) {}
        }
    }

    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        pip = isInPictureInPictureMode
        updateBars()
    }

    // ---------------------------------------------------------------- join

    private fun openJoin() {
        screen = Screen.JOIN
        startLan()
        refreshPublic()
        checkRecent()
    }

    private fun closeJoin() {
        cancelJoin()
        stopLan()
        screen = Screen.HOME
    }

    private fun startLan() {
        if (lan != null) return
        try {
            val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
            multicast = wm.createMulticastLock("MovieRoom-rooms").apply { setReferenceCounted(false); acquire() }
        } catch (_: Exception) {}
        lanRooms.clear()
        join.lan = emptyList()
        lan = LanBrowser { info ->
            runOnUiThread {
                lanRooms[info.code] = info
                val now = System.currentTimeMillis()
                lanRooms.values.removeAll { now - it.seenMs > 12_000 }
                join.lan = lanRooms.values.sortedBy { it.name }
            }
        }.also { it.start() }
        lifecycleScope.launch {
            while (lan != null && screen == Screen.JOIN) {
                delay(4000)
                val now = System.currentTimeMillis()
                if (lanRooms.values.removeAll { now - it.seenMs > 12_000 }) join.lan = lanRooms.values.sortedBy { it.name }
            }
        }
    }

    private fun stopLan() {
        lan?.close()
        lan = null
        try { multicast?.release() } catch (_: Exception) {}
        multicast = null
    }

    private fun refreshPublic() {
        if (join.publicLoading) return
        join.publicLoading = true
        lifecycleScope.launch {
            try {
                join.public = withContext(Dispatchers.IO) { RoomDirectory.fetchPublic(settings.signalServer) }
                join.publicError = ""
            } catch (e: Exception) {
                join.publicError = "Couldn't load the public list."
            }
            join.publicLoading = false
        }
    }

    private fun checkRecent() {
        val codes = settings.recent.take(5)
        if (codes.isEmpty()) return
        lifecycleScope.launch {
            val open = withContext(Dispatchers.IO) {
                codes.mapNotNull { r -> try { RoomDirectory.checkRecent(settings.signalServer, r.code) } catch (e: Exception) { null } }
            }
            join.recent = open
        }
    }

    private fun pickRoom(r: RoomInfo) {
        Session.joiningRoomName = r.name
        join.text = r.joinText()
        join.error = ""
        if (!r.locked) startJoin()
        else join.error = "This room has a password. Enter it above, then press Join."
    }

    private fun paste() {
        val cm = getSystemService(ClipboardManager::class.java)
        val t = cm.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(this)?.toString() ?: return
        val p = RoomCode.parseJoinText(t)
        join.text = if (p == null) t.trim() else if (t.contains(RoomCode.INVITE_PREFIX, true)) t.trim() else p.code
        join.error = ""
    }

    private fun myName(): String = settings.name.ifBlank { Build.MODEL ?: "Guest" }

    private fun startJoin() {
        if (join.busy) return
        if (RoomCode.parseJoinText(join.text) == null) {
            join.error = "That doesn't look like a room code. It has 8 letters and numbers, like K7PQ-2XMD."
            return
        }
        join.busy = true
        join.error = ""
        join.progress = ""
        joinCancelled = false
        joinJob = lifecycleScope.launch {
            try {
                Session.join(myName(), JoinOptions(join.text, join.password, settings.signalServer), { join.progress = it }, { joinCancelled })
                stopLan()
                screen = Screen.HOME
                askNotifications()
            } catch (e: JoinException) {
                join.error = e.message ?: "Couldn't join."
            } catch (e: InterruptedException) {
            } catch (e: kotlinx.coroutines.CancellationException) {
            } catch (e: Exception) {
                Log.write("Join failed", e)
                join.error = "Couldn't join: ${e.message}"
            }
            join.busy = false
        }
    }

    private fun cancelJoin() {
        joinCancelled = true
        join.busy = false
    }

    // ---------------------------------------------------------------- host

    private fun openHost() {
        val s = settings
        host.roomName = s.hostRoomName; host.sync = s.hostSync; host.hostOnly = s.hostOnly; host.autoPause = s.hostAutoPause
        host.lan = s.hostLan; host.public = s.hostPublic; host.error = ""; host.password = ""
        screen = Screen.HOST
    }

    private fun openRoom() {
        if (host.busy) return
        settings = Prefs.update {
            it.copy(hostRoomName = host.roomName, hostSync = host.sync, hostOnly = host.hostOnly, hostAutoPause = host.autoPause,
                hostLan = host.lan, hostPublic = host.public)
        }
        host.busy = true
        host.error = ""
        host.progress = "Opening the room..."
        lifecycleScope.launch {
            try {
                val opt = HostOptions(
                    mode = if (host.sync) RoomMode.SYNC else RoomMode.STREAM, password = host.password, hostOnly = host.hostOnly,
                    autoPause = host.autoPause, signalServer = settings.signalServer, roomName = host.roomName, showOnLan = host.lan,
                    showPublic = host.public,
                )
                Session.host(myName(), opt)
                screen = Screen.HOME
                askNotifications()
            } catch (e: Exception) {
                Log.write("Opening the room failed", e)
                host.error = "Couldn't open the room: ${e.message}"
            }
            host.busy = false
        }
    }

    // ---------------------------------------------------------------- in the room

    private val pickMovies = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) Session.hostAddFiles(uris)
    }
    private val pickSubtitle = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) Session.hostSubtitleFile(uri)
    }
    private val pickSyncFile = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val id = Session.ui.value.currentItemId
        if (uri != null && id >= 0) Session.chooseSyncFile(id, uri)
    }
    private val micPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (!ok) Session.system("MovieRoom needs the microphone for voice chat. You can allow it in the app's settings.")
        else Session.system("Microphone allowed. Hold the microphone button to talk.")
    }
    private val notifPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    private fun askNotifications() {
        if (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            notifPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    private val roomActions = object : RoomActions {
        override fun toggle() = Session.command("toggle")
        override fun seek(seconds: Double) = Session.command("seek", seconds)
        override fun chat(text: String) { Session.sendChat(text) }
        override fun react(emoji: String) { Session.sendReaction(emoji) }
        override fun talk(on: Boolean): Boolean {
            if (on && ContextCompat.checkSelfPermission(this@MainActivity, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                micPermission.launch(Manifest.permission.RECORD_AUDIO)
                return false
            }
            val ok = Session.talk(on)
            if (on && !ok) Session.system("The microphone couldn't start.")
            return ok
        }
        override fun leave() = Session.leave()
        override fun share() = shareInvite()
        override fun fullscreen() {
            val landscape = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
            requestedOrientation = if (landscape) ActivityInfo.SCREEN_ORIENTATION_USER_PORTRAIT else ActivityInfo.SCREEN_ORIENTATION_USER_LANDSCAPE
            // let the sensor take over again once the phone is turned that way
            lifecycleScope.launch { delay(4000); if (Session.inRoom) requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED.let { if (landscape) ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED else ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE } }
        }
        override fun addMovies() = pickMovies.launch(arrayOf("video/*", "application/x-matroska", "application/octet-stream"))
        override fun subtitleFile() = pickSubtitle.launch(arrayOf("*/*"))
        override fun subtitleTrack(t: TextTrack) { (Session.room as? HostRoom)?.setSubtitleTrack(t.trackId, t.label) }
        override fun subtitlesOff() { (Session.room as? HostRoom)?.subtitlesOff() }
        override fun playItem(id: Int) { (Session.room as? HostRoom)?.playItem(id) }
        override fun removeItem(id: Int) { (Session.room as? HostRoom)?.removeItem(id) }
        override fun moveItem(id: Int, delta: Int) { (Session.room as? HostRoom)?.moveItem(id, delta) }
        override fun setHostOnly(v: Boolean) { (Session.room as? HostRoom)?.setHostOnly(v) }
        override fun setAutoPause(v: Boolean) { (Session.room as? HostRoom)?.setAutoPause(v) }
        override fun startReadyCheck() { (Session.room as? HostRoom)?.startReadyCheck() }
        override fun cancelReadyCheck() { (Session.room as? HostRoom)?.cancelReadyCheck() }
        override fun ready(v: Boolean) { Session.setReady(v) }
        override fun kick(id: Int) { (Session.room as? HostRoom)?.kick(id) }
        override fun chooseFile() = pickSyncFile.launch(arrayOf("video/*", "application/x-matroska", "application/octet-stream"))
        override fun chatVisible(v: Boolean) { Session.chatVisible = v }
    }

    private fun shareInvite() {
        val ui = Session.ui.value
        val r = Session.room ?: return
        val invite = (r as? HostRoom)?.inviteText()
        val text = buildString {
            append("Watch with me in MovieRoom!\n\nRoom code: ${ui.code}\n")
            if (invite != null) append("Invite: $invite\n")
            append("\nOpen MovieRoom → Join a room, and paste this message.")
        }
        startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text), "Invite friends"))
    }

    // ---------------------------------------------------------------- settings and updates

    private val settingsActions = object : SettingsActions {
        override fun change(s: Settings) {
            settings = s
            Prefs.save(s)
            Session.setVoiceVolume(s.voiceVolume)
            Session.subDelayMs = s.subs.delayMs
        }
        override fun checkUpdates() {
            UpdateUi.state = UpdateState.Checking
            lifecycleScope.launch {
                UpdateUi.state = try {
                    Updater.check()?.let { UpdateState.Available(it) } ?: UpdateState.UpToDate
                } catch (e: Exception) {
                    UpdateState.Failed(e.message ?: "no connection")
                }
            }
        }
        override fun copyLog() {
            getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("MovieRoom log", "MovieRoom ${BuildConfig.VERSION_NAME}\n" + Log.text()))
            Toast.makeText(this@MainActivity, "Copied", Toast.LENGTH_SHORT).show()
        }
        override fun testServer(url: String, result: (String?) -> Unit) {
            lifecycleScope.launch { result(withContext(Dispatchers.IO) { Servers.test(url) }) }
        }
        override fun exportServers() = exportFile.launch("movieroom-servers.json")
        override fun importServers() = importFile.launch(arrayOf("application/json", "text/plain", "application/octet-stream", "*/*"))
        override fun openGitHub() {
            try { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/${Updater.REPO}"))) } catch (_: Exception) {}
        }
    }

    // the servers list as a file, the same format as the Windows app's Export / Import
    private val exportFile = registerForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri == null) return@registerForActivityResult
        try {
            contentResolver.openOutputStream(uri, "wt")?.use { it.write(Servers.export(settings.servers).toByteArray()) }
            Toast.makeText(this, "Saved ${settings.servers.size} servers", Toast.LENGTH_SHORT).show()
        } catch (e: Exception) {
            Toast.makeText(this, "Couldn't save: ${e.message}", Toast.LENGTH_LONG).show()
        }
    }
    private val importFile = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@registerForActivityResult
        try {
            val text = contentResolver.openInputStream(uri)?.use { it.readBytes().toString(Charsets.UTF_8) } ?: ""
            val (list, added) = Servers.merge(settings.servers, Servers.parse(text))
            val (fixed, cur) = Servers.ensure(list, settings.signalServer)
            settings = Prefs.update { it.copy(servers = fixed, signalServer = cur) }
            Toast.makeText(this, if (added == 1) "Added 1 server" else "Added $added servers", Toast.LENGTH_SHORT).show()
        } catch (e: Exception) {
            Toast.makeText(this, e.message ?: "This is not a MovieRoom servers file.", Toast.LENGTH_LONG).show()
        }
    }

    private fun autoCheckUpdate() {
        if (!settings.autoUpdate) return
        val now = System.currentTimeMillis()
        if (!Updater.autoCheckDue(settings.lastUpdateCheck, now)) return
        lifecycleScope.launch {
            val release = try {
                Updater.check().also { settings = Prefs.update { s -> s.copy(lastUpdateCheck = now) } }
            } catch (e: Exception) { null }
            if (release != null && UpdateUi.state == null && !Session.inRoom) UpdateUi.state = UpdateState.Available(release)
        }
    }

    private fun downloadUpdate(release: Updater.Release) {
        if (!Updater.canInstall(this)) {
            startActivity(Updater.allowInstallIntent(this))
            return
        }
        UpdateUi.state = UpdateState.Downloading(0f)
        lifecycleScope.launch {
            try {
                val apk = Updater.download(this@MainActivity, release) { UpdateUi.state = UpdateState.Downloading(it) }
                UpdateUi.state = null
                Updater.install(this@MainActivity, apk)
            } catch (e: Exception) {
                UpdateUi.state = UpdateState.Failed(e.message ?: "download failed")
            }
        }
    }

    override fun onDestroy() {
        stopLan()
        super.onDestroy()
    }
}
