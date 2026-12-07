# TinCan (stage 1 spike)

TinCan captures the audio of **one** chosen app on an Android phone, encodes it to AAC, serves it
over HTTP on the local Wi-Fi, and casts that stream to a Google Cast device.

```
chosen app ──► AudioPlaybackCapture (48 kHz stereo PCM) ──► MediaCodec AAC-LC 160 kbps + ADTS
          ──► NanoHTTPD :8080  GET /live.aac (chunked, endless) ──► Chromecast / browser
```

Requires Android 10+ (minSdk 29); targets Android 17 (API 37).

## Prerequisites (already set up on this PC)

- JDK 17, with `JAVA_HOME` pointing to it
- Android SDK at `ANDROID_HOME` with `platforms;android-37.0`, `build-tools;37.0.0` and `platform-tools`

Gradle is not needed. The wrapper (`gradlew` / `gradlew.bat`) downloads the right version on first use.

## Build

From the project folder, in PowerShell:

```powershell
.\gradlew.bat assembleDebug        # build the APK
.\gradlew.bat testDebugUnitTest    # run the JVM unit tests
```

(On Linux/macOS: `./gradlew assembleDebug`.)

The APK ends up at **`app\build\outputs\apk\debug\app-debug.apk`**.

To use your own Cast receiver instead of the Default Media Receiver (`CC1AD845`), either edit
`castReceiverAppId` in `gradle.properties` or pass it per build:
`.\gradlew.bat assembleDebug -PcastReceiverAppId=ABCD1234`. See `receiver/README.md`.

## Install on your phone with adb

1. **Enable Developer options:** Settings → About phone → tap **Build number** 7 times.
2. **Enable USB debugging:** Settings → System → Developer options → **USB debugging** on.
3. Connect the phone by USB. When the phone asks **"Allow USB debugging?"**, tick *Always allow* and tap Allow.
4. Check that it is visible:
   ```powershell
   adb devices        # should list your phone as "device" (not "unauthorized")
   ```
5. Install, replacing any previous build:
   ```powershell
   adb install -r app\build\outputs\apk\debug\app-debug.apk
   ```
   or build and install in one step: `.\gradlew.bat installDebug`.
6. Watch the logs while testing:
   ```powershell
   adb logcat -s TinCan.Capture TinCan.Server TinCan.Cast TinCan.Main
   ```

(Wireless alternative on Android 11+: Developer options → **Wireless debugging** → *Pair device
with pairing code*, then `adb pair <ip>:<pair-port>` and `adb connect <ip>:<port>`.)

## Test checklist

- [x] Phone and laptop (and Chromecast) are on the **same Wi-Fi**.
- [x] Open TinCan and allow **microphone** (needed for any audio capture) and **notifications**.
- [ ] On Android 17+, also allow **local network access** (the "find and connect to devices on your
      local network" prompt). The status shows *Local network: granted*, and within a few seconds
      *Discovered devices* is 1 or more. `adb logcat -s TinCan.Cast` shows `route ADDED: "<device>"`.
      If you deny it, a "Local network access is needed to find Cast devices" note with an
      **Open settings** button appears; grant it there and come back, and discovery restarts.
- [x] Start **Musify** or **Jango** and start playing something.
- [x] In TinCan, pick that app in the dropdown.
- [x] Tap **Start capture**, then accept the "start recording/casting" dialog (choose the entire screen if asked).
      A "TinCan is capturing …" notification with a **Stop** action appears.
- [x] The status shows *State: CAPTURING*, the phone IP and the stream URL.
- [x] **Level meter:** with music playing, *Level* moves and shows **AUDIO**; pause the app and it shows
      *silent* while *Silence: N filler blocks* starts counting up.
- [x] On the laptop, open `http://<phone-ip>:8080/live.aac` in Chrome/Firefox (or VLC → *Open
      Network Stream*). You should hear the app, a second or two behind the phone.
      *Clients* goes to 1 and *Served* counts up.
- [x] Also try `http://<phone-ip>:8080/status` for the JSON debug view.
- [ ] Tap the **Cast** button and pick your Chromecast. The receiver should show
      "TinCan – <app name>" and play. Check `adb logcat -s TinCan.Cast` for `LOAD OK` / errors.
- [ ] Pause the app for a minute: the Chromecast should stay connected (it gets silence), and resume when the music does.
- [ ] Tap **Stop** (in the app or the notification): the notification disappears and the stream ends.

## Troubleshooting

### The Cast button finds no devices

Check the status panel first:

- **`Local network: denied`** (Android 17+). Apps that target API 37 can't reach the local network,
  including the mDNS discovery that finds Cast devices, without the `ACCESS_LOCAL_NETWORK` runtime
  permission. Tap **Open settings** in TinCan (or Settings → Apps → TinCan → Permissions) and allow
  local network / nearby devices access, then return to TinCan. It rescans by itself.
- **`Local network: granted` but `Discovered devices: 0`.** Watch discovery in logcat:
  ```powershell
  adb logcat -s TinCan.Cast
  ```
  You should see `discovery on …`, then a `route ADDED: "<device name>" …` line for each speaker or
  Chromecast. If nothing appears, the phone can't see the devices on the network. Check that the phone
  is on the same Wi-Fi as the Cast devices (not a guest network with client isolation), and check for
  a VPN (next section).

### Tailscale (or another VPN) is on

With Tailscale active, the phone's traffic can go through the tunnel, so neither TinCan nor any other
cast app can find speakers on the home Wi-Fi. Pick one:

- **Split-tunnel the cast apps:** in the Tailscale app → Settings → **App-based split tunneling**,
  exclude **TinCan** and the cast apps (e.g. Google Home, YouTube Music) so their traffic stays on
  the local network.
- **Using an exit node:** turn on **Allow LAN access** (in the exit node menu) so local devices stay
  reachable.
- Or turn off **Use Tailscale subnets** on the phone if an advertised subnet route covers your home LAN.

The Chromecast also has to reach the phone's stream URL (`http://<phone-ip>:8080/live.aac`), which
must be the phone's **Wi-Fi** address, not its Tailscale `100.x` address. TinCan always uses the
Wi-Fi IPv4 shown as *Phone IP*.

## Known limitations

- **Only apps that allow capture.** Android only captures apps that permit it: the app must not set
  `android:allowAudioPlaybackCapture="false"` or `setAllowedCapturePolicy(ALLOW_CAPTURE_BY_NONE/SYSTEM)`.
  Many DRM/streaming apps (e.g. Netflix, some Spotify paths) opt out, and then you only get silence.
  Only usages MEDIA, GAME and UNKNOWN are captured.
- **Audio still plays on the phone.** Playback capture copies the audio; it doesn't mute the phone.
- **Latency.** Expect a few seconds of delay on the Chromecast (encoder + HTTP + receiver buffering).
  A drop-oldest queue (~5 s per client) keeps slow clients from piling up delay without limit.
- **Screen-capture consent every time.** The MediaProjection token is single-use, so each Start shows
  the system dialog. Android also shows its screen-sharing indicator while capturing.
- **Wi-Fi only, plain HTTP, no auth.** Anyone on the same network can open the stream. The URL uses the
  phone's current Wi-Fi IPv4. If the IP changes mid-session, restart capture and re-cast.
  Some guest/public networks block device-to-device traffic (client isolation).
- **Cast loads only when both sides are ready.** The stream is sent when a Cast session starts while
  capturing, or when capture starts while a session is connected. Restarting capture re-sends it.
- **Default Media Receiver + raw ADTS** is the main thing this spike proves. Whether a given Cast device plays an
  endless `audio/aac` HTTP stream well (and whether it allows `http://` media from its `https://` receiver)
  needs testing on real hardware. The custom receiver in `receiver/` is the fallback.
- One capture at a time, a single fixed port (8080), and no reconnection logic.
