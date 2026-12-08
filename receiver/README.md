# Tin Can custom Web Receiver

`index.html` is Tin Can's Cast Application Framework (CAF) Web Receiver. It plays the live stream
the phone LOADs (`http://<phone-ip>:8080/live.aac`, `audio/aac`, LIVE) and adds:

- **Now-playing screen**: large album art, title, artist and album, a "Tin Can" footer and a
  paused state. Dark, for a TV or Nest Hub. On touch screens (Nest Hub) it also shows
  previous / play-pause / next buttons.
- **Custom channel** `urn:x-cast:com.thereish.tincan` (JSON):
  - phone → receiver `{type:"metadata", title, artist, album, artDataUrl, artUrl}`
  - phone → receiver `{type:"state", playing}`
  - receiver → phone `{type:"command", action:"play"|"pause"|"next"|"previous"}`
  - receiver → phone `{type:"stats", bufferSec, playerState, rate}` (debug, shown in the app's status panel)
- **Cast media info**: the track is also written into the CAF media information
  (`setMediaInformation(..., true)`), with `artUrl` as the image, so the Google Home app, the
  Nest Hub and the phone's Cast notification show it. The receiver's own screen uses
  `artDataUrl` because this https page can't load the phone's http image.
- **Two-way controls**: PLAY / PAUSE and next / previous (QUEUE_UPDATE jump, QUEUE_NEXT/PREV)
  from any sender are intercepted and sent to the phone as `command`s; the phone forwards them to
  the source app. The phone's `state` message then drives the player.
- **Instant pause / play**: `state playing:false` pauses at once (no playing out buffered audio);
  `playing:true` re-LOADs the stream, and the phone's server starts every new connection at the
  live edge, so playback resumes with the current audio.
- **Latency**: while more than 1.6 s of audio is buffered it plays at 1.08x until it's under 1 s
  (constants `CATCH_UP_*` at the top of the script). It gives up if the buffer figures don't move.

Without the Tin Can app on the other end (no channel messages) it behaves like a plain receiver:
the controls act on the local player. With the Default Media Receiver (`CC1AD845`) instead of this
one, the app still casts, just without these extras.

**Publishing it:** see "Publishing the custom receiver" in the main [README](../README.md) for
step-by-step GitHub Pages instructions, then the registration steps below.

## Registering it with Google Cast

1. Go to the Google Cast SDK Developer Console (https://cast.google.com/publish) and pay the
   one-time US$5 registration fee.
2. **Add new application → Custom Receiver**, name it Tin Can, and paste the GitHub Pages URL.
   You get an **Application ID** (8 hex characters).
3. **Add new Device**: enter your Chromecast's serial number (Google Home app → device settings →
   Device information, or on the back of the device). Unpublished receivers only run on
   registered devices. Reboot the Chromecast afterwards; registration can take ~15 minutes.
4. Point the app at your receiver, then rebuild:
   - edit `castReceiverAppId=` in the root `gradle.properties`, **or**
   - build with `.\gradlew.bat assembleDebug -PcastReceiverAppId=ABCD1234`.

## Debugging

With a registered device, open `chrome://inspect` in desktop Chrome on the same network while the
receiver is running. The Chromecast shows up there, and you can open its console and see the
`[TinCan]` log lines. If it doesn't appear, add `<chromecast-ip>:9222` under *Discover network targets*.
