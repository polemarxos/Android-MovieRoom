package com.polemarxos.movieroom

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import com.polemarxos.movieroom.ui.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * Screenshots for the Agora store and the apps site (English, demo data):
 *   ./gradlew testDebugUnitTest -Pscreenshots --tests '*StoreScreenshots*'  → store/screenshots/1-4.png
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w360dp-h780dp-xxhdpi")
class StoreScreenshots {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val dir = File(System.getProperty("outDir") ?: ".", "store/screenshots")

    @Test fun a_portrait() {
        val shot = Shooter(rule)
        shot.show(1f) {
            RoomScreen(Demo.ui(), Demo.chat, "<i>Monsieur Gustave</i>, the concierge\nof the Grand Budapest.", SubtitleStyle(), Demo.reactions,
                unread = 0, landscape = false, pip = false, a = RoomActions.None, video = { FakeVideo(it) })
        }
        shot.save("1", dir)
        val j = JoinState().apply { lan = Demo.rooms; public = Demo.public }
        shot.show(1f) { JoinScreen(j, {}, {}, {}, {}, {}, {}) }
        shot.save("2", dir)
        shot.show(1f) {
            RoomScreen(Demo.ui(), Demo.chat, null, SubtitleStyle(), emptyList(), 0, false, false, RoomActions.None, { FakeVideo(it) },
                startTab = RoomTab.PLAYLIST, startControls = true)
        }
        shot.save("3", dir)
    }
}

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w780dp-h360dp-land-xxhdpi")
class StoreScreenshotsLandscape {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    @Test fun b_landscape() {
        val shot = Shooter(rule)
        shot.show(1f) {
            RoomScreen(Demo.ui(false), Demo.chat, "<i>Monsieur Gustave</i>, the concierge\nof the Grand Budapest.", SubtitleStyle(), Demo.reactions,
                0, landscape = true, pip = false, a = RoomActions.None, video = { FakeVideo(it) }, startChatOpen = true)
        }
        shot.save("4", File(System.getProperty("outDir") ?: ".", "store/screenshots"))
    }
}
