package com.polemarxos.movieroom

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import com.polemarxos.movieroom.ui.*
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * GUI check: every screen at 320 dp wide with 130 % text (and normal size), portrait.
 *   ./gradlew testDebugUnitTest -Pscreenshots --tests '*LayoutCheck*'   → PNGs in app/build/layout
 * Without -Pscreenshots it still composes every screen (catches crashes).
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w320dp-h720dp-xhdpi")
class LayoutCheck {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    @Test fun allScreens() {
        val shot = Shooter(rule)
        for (scale in listOf(1f, 1.3f)) {
            val tag = if (scale == 1f) "a" else "big"
            shot.show(scale) { HomeScreen("Nikos", {}, Demo.settings.recent, {}, {}, {}, {}) }
            shot.save("$tag-home")
            shot.show(scale) { HomeScreen("", {}, emptyList(), {}, {}, {}, {}) }
            shot.save("$tag-home-first")

            val j = JoinState().apply { text = "K7PQ-2XMD"; lan = Demo.rooms; public = Demo.public }
            shot.show(scale) { JoinScreen(j, {}, {}, {}, {}, {}, {}) }
            shot.save("$tag-join")
            val j2 = JoinState().apply { text = "K7PQ-2XMD"; busy = true; progress = "Opening a direct path through both routers..." }
            shot.show(scale) { JoinScreen(j2, {}, {}, {}, {}, {}, {}) }
            shot.save("$tag-join-busy")
            val j3 = JoinState().apply { text = "K7PQ-2XMD"; error = "Couldn't connect to the host. The host's app didn't answer. Check that the host still has the room open, then try again."; publicError = "Couldn't load the public list." }
            shot.show(scale) { JoinScreen(j3, {}, {}, {}, {}, {}, {}) }
            shot.save("$tag-join-error")

            shot.show(scale) { HostScreen(HostState(), "Nikos", {}, {}) }
            shot.save("$tag-host")
            shot.show(scale) { HostScreen(HostState().apply { sync = true; busy = true; progress = "Asking your router to open a port..." }, "Nikos", {}, {}) }
            shot.save("$tag-host-busy")

            for (host in listOf(true, false)) {
                val who = if (host) "host" else "guest"
                for (t in RoomTab.entries) {
                    shot.show(scale) {
                        RoomScreen(Demo.ui(host), Demo.chat, "<i>Monsieur Gustave</i>, the concierge\nof the Grand Budapest.", SubtitleStyle(), Demo.reactions,
                            unread = 3, landscape = false, pip = false, a = RoomActions.None, video = { FakeVideo(it) }, startTab = t, startControls = t == RoomTab.PEOPLE)
                    }
                    shot.save("$tag-room-$who-${t.name.lowercase()}")
                }
            }
            val sync = Demo.ui(host = false, sync = true).copy(needFile = true, banner = "Choose your copy of The Grand Budapest Hotel (2014).mkv",
                fileMismatch = "This isn't the same file as the host's (different size).")
            shot.show(scale) { RoomScreen(sync, Demo.chat, null, SubtitleStyle(), emptyList(), 0, false, false, RoomActions.None, { FakeVideo(it) }, startTab = RoomTab.PLAYLIST) }
            shot.save("$tag-room-sync-guest")
            val ready = Demo.ui(host = true).copy(readyCheck = true, playing = false, banner = "Ready check: 2 of 4 ready",
                members = Demo.members.map { it.copy().also { m -> m.ready = m.id % 2 == 0 } })
            shot.show(scale) { RoomScreen(ready, Demo.chat, null, SubtitleStyle(), emptyList(), 0, false, false, RoomActions.None, { FakeVideo(it) }, startTab = RoomTab.PEOPLE) }
            shot.save("$tag-room-readycheck")
            val empty = com.polemarxos.movieroom.RoomUi(code = "K7PQ-2XMD", roomName = "Nikos's room", isHost = true,
                members = listOf(Demo.members[0]), banner = "Add a movie in the Playlist to start")
            shot.show(scale) { RoomScreen(empty, Demo.chat.take(1), null, SubtitleStyle(), emptyList(), 0, false, false, RoomActions.None, { FakeVideo(it) }, startTab = RoomTab.PLAYLIST) }
            shot.save("$tag-room-empty")

            shot.show(scale) { SettingsScreen(Demo.settings, "1.0.0", "", SettingsActions.None, {}) }
            shot.save("$tag-settings")
            rule.onNodeWithText("Add").performScrollTo()
            rule.waitForIdle()
            shot.save("$tag-settings-servers")
            shot.show(scale) { SettingsScreen(Demo.settings, "1.0.0", "", SettingsActions.None, {}, startServerEdit = Demo.settings.servers[1]) }
            shot.saveDialog("$tag-settings-server-edit")
            shot.show(scale) { SettingsScreen(Demo.settings, "1.0.0", "18:50:01.120  Connected to the host via 79.130.4.20:47800\n18:50:02.004  Loading item 1", SettingsActions.None, {}, startLog = true) }
            shot.saveDialog("$tag-settings-log")
        }
    }
}

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w780dp-h360dp-land-xhdpi")
class LayoutCheckLandscape {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    @Test fun landscape() {
        val shot = Shooter(rule)
        for (scale in listOf(1f, 1.3f)) {
            val tag = if (scale == 1f) "a" else "big"
            shot.show(scale) {
                RoomScreen(Demo.ui(), Demo.chat, "<i>Monsieur Gustave</i>, the concierge\nof the Grand Budapest.", SubtitleStyle(), Demo.reactions,
                    2, landscape = true, pip = false, a = RoomActions.None, video = { FakeVideo(it) })
            }
            shot.save("$tag-land-plain")
            shot.show(scale) {
                RoomScreen(Demo.ui(), Demo.chat, "<i>Monsieur Gustave</i>, the concierge\nof the Grand Budapest.", SubtitleStyle(), Demo.reactions,
                    2, landscape = true, pip = false, a = RoomActions.None, video = { FakeVideo(it) }, startControls = true)
            }
            shot.save("$tag-land-controls")
            shot.show(scale) {
                RoomScreen(Demo.ui(false), Demo.chat, "Two lines of\nsubtitles here.", SubtitleStyle(box = true), emptyList(),
                    0, landscape = true, pip = false, a = RoomActions.None, video = { FakeVideo(it) }, startChatOpen = true)
            }
            shot.save("$tag-land-chat")
        }
    }
}
