# MovieRoom for Android

<img src="docs/icon.png" width="96" align="right" alt="MovieRoom icon">

Watch movies together with friends, in sync, from your phone. The Android sibling of
[MovieRoom for Windows](https://github.com/polemarxos/MovieRoom) — phones and PCs can share the same room.

## What it does

- **Host or join a room.** Share an 8-letter code (like `K7PQ-2XMD`) or an invite, or pick a room from the list:
  rooms on the same Wi-Fi appear by themselves, and hosts can also list their room publicly.
- **Two ways to watch**
  - **Stream** – the host's phone sends the movie; friends need no file. Seeking works like with a local file.
  - **Sync** – everyone has the same file; only play, pause and seeking are shared. The app checks that everyone
    picked the same file.
- **Subtitles for everyone.** The host picks a subtitle file (`.srt`, `.ass`, `.vtt`, `.sub`; Greek windows-1253
  files are read correctly) or a subtitle track inside the movie. Each viewer chooses their own size, colour,
  outline, height and timing.
- **Together:** text chat, push-to-talk voice, floating emoji reactions, and messages like "Maria paused at 1:02:14".
- **Phone-friendly:** full screen in landscape with the chat floating over the movie, and picture-in-picture when you
  leave the app. The room keeps running in the background (a notification shows it, with *Leave*).
- **Room controls:** host-only playback, a ready check (3-2-1 and the movie starts), auto-pause while someone is
  loading, room password, playlist.
- **No router settings.** The host's app asks the router to open a port (UPnP). When that isn't possible, the two
  apps connect directly through both routers (UDP and TCP hole punching), or the host connects back to the guest.
  Addresses are swapped once through [ntfy.sh](https://ntfy.sh), end-to-end encrypted with a key from the room code.
- **Encrypted:** every connection uses ECDH P-256 + AES-256-GCM, keyed with the room code and password.
- Updates itself from this repository's releases.

## Install

Download `MovieRoom.apk` from the [latest release](https://github.com/polemarxos/Android-MovieRoom/releases/latest).
Android 8 or newer. It is also in the Agora store.

## How it is built

Kotlin + Jetpack Compose, Media3 ExoPlayer for playback.

- `core/` – the room protocol, a line-by-line port of the Windows app's `Core` folder (no Android code, so it runs in
  plain JVM tests): `RoomCode`, `SecureChannel`, `HostRoom`, `GuestRoom`, `StreamProxy` (127.0.0.1 web server the
  player reads the streamed movie from), `NetUtil` (STUN, TCP punching), `Kcp` + `UdpLink` (reliable stream over the
  punched UDP socket, a port of ikcp, compatible with KcpSharp), `Upnp`, `Signaling`, `RoomDirectory`,
  `SubtitleParser`.
- `Session.kt` – the room the app is in, the player and the sync loop (seek when > 1.5 s off, ±6 % speed when
  > 0.12 s off), kept alive by `RoomService` (foreground service, Wi-Fi lock).
- `voice/VoiceChat.kt` – push-to-talk, 16 kHz μ-law, 40 ms packets, like Windows.
- `ui/` – Compose screens.

### Tests

```
./gradlew testDebugUnitTest lintDebug assembleRelease
```

- `CoreTests` – codes, crypto test vectors, STUN, KCP over a lossy channel, the UDP link, handshake, wrong password,
  subtitles, fingerprint.
- `InteropTests` – the Android code against the Windows app's own Core code (built for Linux from
  `polemarxos/MovieRoom` with `tools/interop`): Windows host ↔ Android guest and Android host ↔ Windows guest, by
  invite and through the routers over UDP: chat, playback, streaming with byte ranges, voice, wrong password.
  Runs when `MR_INTEROP` points at the built `Interop.dll` (CI does this).
- `LayoutCheck` – every screen at 320 dp with normal and 130 % text, portrait and landscape:
  `./gradlew testDebugUnitTest -Pscreenshots --tests '*LayoutCheck*'` → `app/build/layout`.

Every push to `main` builds and tests; when the version in `app/build.gradle.kts` has no release yet, the same run
publishes it with `MovieRoom.apk`.
