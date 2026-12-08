# Tin Can (stage 1 spike)

Tin Can captures the audio of **one** chosen app on an Android phone, encodes it to AAC, serves it
over HTTP on the local Wi-Fi, and casts that stream to a Google Cast device.

```
chosen app ──► AudioPlaybackCapture (48 kHz stereo PCM) ──► MediaCodec AAC-LC 160 kbps + ADTS
          ──► NanoHTTPD :8080  GET /live.aac (chunked, endless) ──► Chromecast / browser
```

Requires Android 10+ (minSdk 29); targets Android 17 (API 37).

"Tin Can" is the app's display name. The repo, package (`com.mattgeorge.tincan`) and log tags
(`TinCan.*`) keep the name TinCan.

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
- [x] Open Tin Can and allow **microphone** (needed for any audio capture) and **notifications**.
- [x] On Android 17+, also allow **local network access** (the "find and connect to devices on your
      local network" prompt). The status shows *Local network: granted*, and within a few seconds
      *Discovered devices* is 1 or more. `adb logcat -s TinCan.Cast` shows `route ADDED: "<device>"`.
      If you deny it, a "Local network access is needed to find Cast devices" note with an
      **Open settings** button appears; grant it there and come back, and discovery restarts.
- [x] Start **Musify** or **Jango** and start playing something.
- [x] In Tin Can, pick that app in the dropdown.
- [x] Tap **Start capture**, then accept the "start recording/casting" dialog (choose the entire screen if asked).
      A "Tin Can is capturing …" notification with a **Stop** action appears.
- [x] The status shows *State: CAPTURING*, the phone IP and the stream URL.
- [x] **Level meter:** with music playing, *Level* moves and shows **AUDIO**; pause the app and it shows
      *silent* while *Silence: N filler blocks* starts counting up.
- [x] On the laptop, open `http://<phone-ip>:8080/live.aac` in Chrome/Firefox (or VLC → *Open
      Network Stream*). You should hear the app, a second or two behind the phone.
      *Clients* goes to 1 and *Served* counts up.
- [x] Also try `http://<phone-ip>:8080/status` for the JSON debug view.
- [x] Tap the **Cast** button and pick your Chromecast. The receiver should show
      "Tin Can – <app name>" and play. Check `adb logcat -s TinCan.Cast` for `LOAD OK` / errors.
- [ ] Pause the app for a minute: the Chromecast should stay connected (it gets silence), and resume when the music does.
- [ ] Tap **Stop** (in the app or the notification): the notification disappears and the stream ends.

### Cast volume tests (stage 3b)

There are three ways to change the Cast volume. Test each one in each state below.

| # | What | Expected to work in |
|---|------|---------------------|
| A | **Volume buttons in the app** (approach 3): pressing the volume buttons shows Tin Can's own popup (device name, slider, NN%) instead of the system volume bar. Each press is 5%. The popup hides after about 2 s, and you can drag its slider too. | Tin Can open |
| B | **Volume − / Volume +** buttons on the "Tin Can is capturing …" notification (shown only while casting). The notification also shows *Cast volume NN%*. | Background, locked screen (expand the notification) |
| C | **Background volume keys (experimental)** switch (approach 2): a remote media session that asks Android to send the volume buttons to the Cast device. Off by default. | Background, locked screen (if the phone allows it) |

**Setup:** install the new build (`adb install -r app\build\outputs\apk\debug\app-debug.apk`), start
Jango playing, start capture in Tin Can and cast to a speaker. Keep the logs open:

```powershell
adb logcat -s TinCan.Cast
```

Each change logs `set volume -> NN% [<source>]`. The source is `volume key (in app)`, `popup slider`,
`notification` or `media session`. The receiver's confirmation logs `volume: NN% [receiver]`. With
switch C on, you'll also see `background volume keys: remote session ACTIVE` and `re-asserted (…)` lines.

**Volume buttons (A and C).** In each state, press up 3 times, then down 3 times. Write what happened:
*Cast* (the speaker changed and the phone's volume didn't), *phone* (the phone's media volume
changed), *both*, or *nothing*. Also note which volume bar or popup appeared.

| State | Switch C **off** | Switch C **on** |
|-------|------------------|-----------------|
| Tin Can open (expect the Tin Can popup) | | |
| Tin Can in the background (Jango open) | | |
| Screen locked | | |
| Screen locked, after skipping to the next track in Jango | | |
| Not casting (disconnected; expect the phone volume as usual) | | |

**Notification buttons (B).** Tap Volume − / Volume + on the notification:

| State | Result |
|-------|--------|
| Tin Can open (pull the shade down) | |
| Tin Can in the background | |
| Screen locked (lock-screen notification) | |

**Things to check with switch C on:**
- [ ] Turning C off while casting gives the buttons straight back to their earlier behaviour. The log shows `remote session released (switched off)`.
- [ ] Pausing Jango and resuming it: the buttons still control the Cast device a couple of seconds after the music resumes.
- [ ] Headset or Bluetooth play/pause still controls Jango. C's media session may grab these buttons, and it doesn't act on them.

**Does capture depend on phone volume?** Do this with switch C **off**. With Jango casting, open the
phone's volume panel (press a volume button, then tap the panel to expand it) and drag the phone's
**media** slider right down (not the Cast device's slider, if the panel shows one too). Don't use the
buttons, because while casting they may control the Cast device. Note whether the Cast audio stays
the same, gets quieter, or stops, and whether Tin Can's *Level* meter drops. Result: ______

## Troubleshooting

### The Cast button finds no devices

Check the status panel first:

- **`Local network: denied`** (Android 17+). Apps that target API 37 can't reach the local network,
  including the mDNS discovery that finds Cast devices, without the `ACCESS_LOCAL_NETWORK` runtime
  permission. Tap **Open settings** in Tin Can (or Settings → Apps → Tin Can → Permissions) and allow
  local network / nearby devices access, then return to Tin Can. It rescans by itself.
- **`Local network: granted` but `Discovered devices: 0`.** Watch discovery in logcat:
  ```powershell
  adb logcat -s TinCan.Cast
  ```
  You should see `discovery on …`, then a `route ADDED: "<device name>" …` line for each speaker or
  Chromecast. If nothing appears, the phone can't see the devices on the network. Check that the phone
  is on the same Wi-Fi as the Cast devices (not a guest network with client isolation), and check for
  a VPN (next section).

### Tailscale (or another VPN) is on

With Tailscale active, the phone's traffic can go through the tunnel, so neither Tin Can nor any other
cast app can find speakers on the home Wi-Fi. Pick one:

- **Split-tunnel the cast apps:** in the Tailscale app → Settings → **App-based split tunneling**,
  exclude **Tin Can** and the cast apps (e.g. Google Home, YouTube Music) so their traffic stays on
  the local network.
- **Using an exit node:** turn on **Allow LAN access** (in the exit node menu) so local devices stay
  reachable.
- Or turn off **Use Tailscale subnets** on the phone if an advertised subnet route covers your home LAN.

The Chromecast also has to reach the phone's stream URL (`http://<phone-ip>:8080/live.aac`), which
must be the phone's **Wi-Fi** address, not its Tailscale `100.x` address. Tin Can always uses the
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

## Licence

Copyright (C) 2026 there-ish.

Tin Can is free software, licensed under the **GNU General Public License, version 3** (GPL-3.0).
See [`LICENSE`](LICENSE). In short: you can use, study, change and share it, but if you distribute
it, or a modified version, you must do so under the same licence and make the source available.

Because Tin Can uses Google Play services and the Google Cast SDK, which are not free software, the
licence comes with an **additional permission under section 7 of the GPL**: you may link and
distribute the code together with those libraries without their source code having to be released.
See [`ADDITIONAL-PERMISSION.md`](ADDITIONAL-PERMISSION.md) for the exact wording.

The licence covers the code only. The **"Tin Can" name and icon are not covered by the licence**
(so modified versions you distribute should use a different name and icon).
