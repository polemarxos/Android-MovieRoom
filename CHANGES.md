# Changes

## 1.0.2

- Fixed: on mobile data the movie arrived very slowly through both routers (a few KB/s) and the player gave up with "network connection timeout". Lost packets no longer slow the connection to a crawl: in a test like a mobile line the movie now arrives about 20 times faster, and chat stays quick. Needs MovieRoom 1.3.3 on PCs that host.
- When the stream stalls, the player now waits longer and tries again by itself instead of stopping.

## 1.0.1

- Fixed: on mobile data or another slow connection through both routers, chat, play/pause and syncing could lag by several seconds ("ping 7000 ms") while the movie was streaming: the movie data now waits its turn, so messages go first. Needs MovieRoom 1.3.2 on PCs that host.
- The debug log shows a status line every 10 seconds (ping, stream speed, what the player is doing) and when the movie is ready.

## 1.0.0

- First version: watch movies together with friends, in sync, on Android.
- Host a room on your phone, or join one with a code, an invite, or from the list of rooms nearby and in the public list.
- Works together with MovieRoom for Windows: phones and PCs can share the same room.
- Two ways to watch: Stream (the host's phone sends the movie, friends need no file) or Sync (everyone plays their own copy; only play, pause and seeking are shared).
- No router settings: the app asks the router to open a port, or connects the phones directly through both routers (also over UDP).
- Subtitles chosen by the host appear for everyone (a subtitle file, Greek files included, or a track inside the movie). Each viewer sets their own size, colour, height and timing.
- Text chat, push-to-talk voice chat, floating emoji reactions and messages such as "Maria paused at 1:02:14".
- Full screen in landscape with the chat over the movie, and picture-in-picture.
- Host-only controls, a ready check that starts the movie when everyone is ready, auto-pause while someone is loading, room password, encrypted connections, playlist.
- Signalling servers list, like MovieRoom for Windows 1.3: choose the server, add, edit, remove and test servers (for example your own ntfy server next to ntfy.sh, with plain `http://`), and export or import the list as a file — the same file the Windows app uses.
- Finds and installs new versions by itself.
