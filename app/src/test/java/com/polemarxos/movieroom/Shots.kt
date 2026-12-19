package com.polemarxos.movieroom

import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.junit4.AndroidComposeTestRule
import androidx.compose.ui.unit.Density
import androidx.test.ext.junit.rules.ActivityScenarioRule
import com.polemarxos.movieroom.core.*
import com.polemarxos.movieroom.ui.MovieRoomTheme
import org.robolectric.shadows.ShadowDialog
import java.io.File

/** Demo data for the screenshots. */
object Demo {
    val members = listOf(
        Member(0, "Nikos", isHost = true),
        Member(1, "Maria", ready = false),
        Member(2, "Giorgos", buffering = true),
        Member(3, "Eleni"),
    )
    val playlist = listOf(
        PlaylistItem(1, "The Grand Budapest Hotel (2014).mkv", 2_410_000_000, duration = 5960.0),
        PlaylistItem(2, "Paddington 2 (2017).mp4", 1_830_000_000, duration = 6240.0),
    )
    fun ui(host: Boolean = true, sync: Boolean = false) = RoomUi(
        code = "K7PQ-2XMD", roomName = "Friday movie night", isHost = host, myId = if (host) 0 else 1,
        mode = if (sync) RoomMode.SYNC else RoomMode.STREAM, members = members, speaking = setOf(3), playlist = playlist,
        currentItemId = 1, playing = true, position = 2534.0, duration = 5960.0, buffered = 2600.0,
        subs = SubtitleState("file", "The Grand Budapest Hotel.el.srt"), pingMs = if (host) 0 else 38,
        status = if (host) "Router port open" else "", textTracks = if (host) listOf(TextTrack(1, "English"), TextTrack(2, "Greek")) else emptyList(),
        connectedVia = if (host) "" else "79.130.4.20:47800",
    )
    val chat = listOf(
        ChatLine(1, "", "Room K7PQ-2XMD is open. Share the code or the invite with your friends.", ChatLine.Kind.SYSTEM),
        ChatLine(2, "", "Maria joined", ChatLine.Kind.ACTIVITY),
        ChatLine(3, "", "Now showing: The Grand Budapest Hotel (2014).mkv", ChatLine.Kind.ACTIVITY),
        ChatLine(4, "Maria", "Popcorn ready 🍿", ChatLine.Kind.CHAT),
        ChatLine(5, "Nikos", "Starting in a minute", ChatLine.Kind.CHAT, isMe = true),
        ChatLine(6, "", "Nikos pressed play at 0:00", ChatLine.Kind.ACTIVITY),
        ChatLine(7, "Eleni", "The music in this one is so good", ChatLine.Kind.CHAT),
        ChatLine(8, "Giorgos", "Wait, my Wi-Fi is slow 😅", ChatLine.Kind.CHAT),
    )
    val reactions = listOf(Reaction(1, "Maria", "😂") to 0.3f, Reaction(2, "Eleni", "\u2764") to 0.62f)
    val rooms = listOf(
        RoomInfo("K7PQ-2XMD", "Friday movie night", "Nikos", "The Grand Budapest Hotel (2014)", people = 4, source = RoomInfo.Source.LAN),
        RoomInfo("H3RT-9CVA", "Kids' cartoons", "Eleni", "", RoomMode.SYNC, locked = true, people = 2, source = RoomInfo.Source.LAN),
    )
    val public = listOf(RoomInfo("QW4E-7RTY", "Horror marathon", "Kostas", "The Thing (1982)", locked = true, people = 7, source = RoomInfo.Source.PUBLIC))
    val settings = Settings(name = "Nikos", signalServer = "http://203.0.113.10:8085",
        servers = listOf(Servers.DEFAULT, SignalServer("My Oracle server", "http://203.0.113.10:8085")), recent = listOf(RecentRoom("K7PQ-2XMD", "Friday movie night", 0), RecentRoom("H3RT-9CVA", "Kids' cartoons", 0)))
}

/** A movie frame stand-in (the screenshots have no real video). */
@Composable
fun FakeVideo(m: Modifier) {
    Box(m.background(Brush.linearGradient(listOf(Color(0xFF7C2D12), Color(0xFFDB2777), Color(0xFF312E81), Color(0xFF0F172A)))))
}

class Shooter(private val rule: AndroidComposeTestRule<ActivityScenarioRule<ComponentActivity>, ComponentActivity>) {
    private val content = mutableStateOf<(@Composable () -> Unit)?>(null)
    private var started = false
    var outDir: File = File(System.getProperty("outDir") ?: ".", "app/build/layout").apply { mkdirs() }
    var enabled = System.getProperty("screenshots") == "true"

    private var counter = 0

    fun show(fontScale: Float, body: @Composable () -> Unit) {
        val k = counter++
        content.value = { androidx.compose.runtime.key(k) {
            val d = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(d.density, fontScale)) { MovieRoomTheme { body() } }
        } }
        if (!started) {
            started = true
            rule.setContent { content.value?.invoke() }
        }
        rule.mainClock.advanceTimeBy(1_500)
        rule.waitForIdle()
    }

    fun save(name: String, dir: File = outDir) {
        if (!enabled) return
        draw(name, rule.activity.window.decorView, dir)
    }

    fun saveDialog(name: String) {
        val dialog = ShadowDialog.getLatestDialog() ?: error("no dialog for $name")
        if (enabled) draw(name, dialog.window!!.decorView, outDir)
        dialog.dismiss()
        rule.waitForIdle()
    }

    private fun draw(name: String, view: View, dir: File) {
        dir.mkdirs()
        val bmp = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        bmp.eraseColor(android.graphics.Color.GRAY)
        view.draw(Canvas(bmp))
        File(dir, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
}
