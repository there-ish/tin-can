# Tin Can

Tin Can captures the audio of **one** chosen app on an Android phone, encodes it to AAC, serves it
over HTTP on the local Wi-Fi, and casts that stream to a Google Cast device.

```
chosen app ──► AudioPlaybackCapture (48 kHz stereo PCM) ──► MediaCodec AAC-LC 160 kbps + ADTS
          ──► NanoHTTPD :8080  GET /live.aac (chunked, endless) ──► Chromecast / browser
                           GET /art.jpg  (current album art)

chosen app's media session ──► SourceSessionWatcher (notification access)
          ──► Tin Can's lock-screen session, the phone's now-playing card
          ──► custom receiver channel urn:x-cast:com.thereish.tincan ──► TV / Nest Hub / Google Home
          ◄── play / pause / next / previous from any of those, forwarded to the app
```

Requires Android 10+ (minSdk 29); targets Android 17 (API 37).

"Tin Can" is the app's display name. The repo, package (`com.thereish.tincan`) and log tags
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

To use Tin Can's own Cast receiver (needed for the stage 4 extras) instead of the Default Media
Receiver (`CC1AD845`), pass its Application ID per build:

```powershell
.\gradlew.bat assembleDebug -PcastReceiverAppId=<ID>
```

or set `castReceiverAppId=<ID>` in `gradle.properties`. The status panel's *Receiver:* line shows
which ID the build uses. See [Publishing the custom receiver](#publishing-the-custom-receiver-github-pages)
and `receiver/README.md`.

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
- [x] Open Tin Can and go through setup (stage 6): **notifications**, **notification access**, and on
      Android 17+ **local network access** (the "find and connect to devices on your local network"
      prompt). The status details show *Local network: granted*, and within a few seconds
      *Discovered devices* is 1 or more. `adb logcat -s TinCan.Cast` shows `route ADDED: "<device>"`.
      If you skip a step, a "Setup isn't finished" note on the main screen takes you back to it.
- [x] Start **Musify** or **Jango** and start playing something.
- [x] In Tin Can, tap the app row and pick that app; tap the *Cast to* row and pick your Cast device.
- [x] Tap **Start and Cast**, allow audio recording the first time (it records only the chosen app),
      then accept the "start recording/casting" dialog (choose the entire screen if asked).
      A "Casting to …" notification with a **Stop** action appears.
- [x] The status shows *State: CAPTURING*, the phone IP and the stream URL.
- [x] **Level meter:** with music playing, *Level* moves and shows **AUDIO**; pause the app and it shows
      *silent* while *Silence: N filler blocks* starts counting up.
- [x] On the laptop, open `http://<phone-ip>:8080/live.aac` in Chrome/Firefox (or VLC → *Open
      Network Stream*). You should hear the app, a second or two behind the phone.
      *Clients* goes to 1 and *Served* counts up.
- [x] Also try `http://<phone-ip>:8080/status` for the JSON debug view.
- [x] The receiver shows the track (or "Tin Can – <app name>") and plays. Check
      `adb logcat -s TinCan.Cast` for `LOAD OK` / errors.
- [x] Pause the app for a minute: the Chromecast should stay connected (it gets silence), and resume when the music does.
- [x] Tap **Stop** (in the app or the notification): the notification disappears and the stream ends.

### Cast volume tests (stage 3b)

There are three ways to change the Cast volume. Test each one in each state below.

| # | What | Expected to work in |
|---|------|---------------------|
| A | **Volume buttons in the app** (approach 3): pressing the volume buttons shows Tin Can's own popup (device name, slider, NN%) instead of the system volume bar. Each press is 5%. The popup hides after about 2 s, and you can drag its slider too. | Tin Can open |
| B | **Volume − / Volume +** buttons on Tin Can's "Casting to <device>" notification (shown only while casting). The notification also shows the current track and *Cast volume NN%*. Since stage 5 it's a plain notification, not a media player, and the Cast SDK's own media notification is off, so the lock screen shows only the source app's player. | Background, locked screen (expand the notification) |
| C | **Background volume keys** (approach 2, Settings ⚙ in Tin Can; on by default since stage 4): a remote media session that asks Android to send the volume buttons to the Cast device. | Background, locked screen |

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

### Stage 4 tests: track info, remote controls, instant pause

**Setup.** Publish the new `receiver/index.html` first (next section), then build with your
receiver ID and install:

```powershell
.\gradlew.bat assembleDebug -PcastReceiverAppId=<ID>
adb install -r app\build\outputs\apk\debug\app-debug.apk
adb logcat -s TinCan.Source TinCan.Cast TinCan.Main TinCan.Server
```

Useful log lines: `TinCan.Source` shows `source session FOUND`, `now playing: "<title>" …` and
`album art …`; `TinCan.Cast` shows `Tin Can receiver channel ready`, `-> receiver: state playing=…`,
`<- receiver: command pause` and `media session: pause -> source app`. On the receiver
(chrome://inspect, see `receiver/README.md`) look for `[TinCan] state playing=…` and `reload at live edge`.

**1. Notification access and restricted settings**

| Step | Expected | Result |
|------|----------|--------|
| Fresh install, open Tin Can | "Show what's playing" card with **Allow notification access** | |
| Tap **Allow notification access** | A note first explains Android's "can read all notifications" warning; **Continue** opens Tin Can's switch (or the list of apps) | |
| Switch greyed out / "Restricted setting" dialog | Expected for a sideloaded APK | |
| Card's **Open App info** → ⋮ → **Allow restricted settings** → back → allow access | Switch now works; back in Tin Can the card is replaced by the now-playing card | |
| Status panel *Source:* line | `PLAYING "<title>"` while Jango plays | |
| Settings ⚙: both switches **on** for a fresh install | | |

**2. Track info (metadata) shows on each screen**

Start Jango, start capture, cast to each device. Note title / artist / art: ✔ / wrong / missing.

| Where | Title + artist | Art | Updates on the next track |
|-------|----------------|-----|---------------------------|
| Tin Can now-playing card | | | |
| Phone lock screen (only the source app's player; no Tin Can or Cast player) | | | |
| Tin Can's "Casting to …" notification (track as text, no art) | | n/a | |
| TV / Chromecast screen (receiver) | | | |
| Nest Hub screen | | | |
| Google Home app (device → now playing) | | | |

**3. Controls from each place**

Check ✔ / ✗ for each. "Works" means Jango does it and the Cast device follows.

| From | Pause | Play | Next | Previous |
|------|-------|------|------|----------|
| Tin Can now-playing card | | | | |
| Lock-screen media controls (the source app's player) | | | | |
| Google Home app | | | | |
| Nest Hub touch screen | | | | |
| Google Assistant voice ("Hey Google, pause") | | | | |
| Bluetooth headset button (single press / double press = next) | | | | |

**4. Lag (rough seconds, phone stopwatch is fine)**

| Measure | Before (stage 3) | Now |
|---------|------------------|-----|
| Pause in Jango → Cast device silent | several s | |
| Play in Jango → Cast device plays (and it's the *current* audio, not the bit before the pause) | | |
| Pause on Google Home / Nest Hub → silent | | |
| Next track in Jango → receiver shows the new title/art | | |
| Next track in Jango → Google Home shows it | | |
| General delay while playing (clap or a distinctive beat: phone vs Cast) | | |
| *Receiver player:* line in the status panel: buffered seconds after a few minutes (and whether it says "catching up") | | |

**5. Phone muting**

Logs (`adb logcat -s TinCan.Main`): `phone media volume muted: before N/25, after 0/25, saved N;
remote volume session active=…`.

| Step | Expected | Result |
|------|----------|--------|
| Note the phone media volume, start capture, cast | Phone speaker goes silent (media volume 0), Cast plays | |
| While casting, raise the phone media volume (volume panel slider, or a key press that reaches the phone) | Snaps straight back to 0; log `re-muted (phone volume raised to N …)` | |
| Stop casting (disconnect) | Phone media volume back to where it was | |
| Cast, then force-stop Tin Can (App info → Force stop), open Tin Can again | Volume restored on the next launch (`restored to N (left muted by a previous run)`) | |
| Settings ⚙ → turn **Mute phone while casting** off while casting | Volume comes back at once | |

**5b. Volume keys with the plain notification (stage 5)**

The stage 5b Toast was removed in stage 6: Android's own volume bar shows for Tin Can's remote
session, so it gave the same feedback twice. (The bar was missing in the first 5b test, before a
phone restart; it has shown since.)

| Step | Expected | Result |
|------|----------|--------|
| Lock screen / notification shade while casting | One player only (the source app's); Tin Can's notification is a plain one with Volume −/+ and Stop | |
| Volume keys with Tin Can in the background | Cast volume changes (`set volume -> NN% [media session]`), phone stays at 0. The system volume bar shows the Cast volume (`onRemoteVolumeChanged … showui? true` from `vol.VolumeDialogControl` in `adb logcat`) | |
| Volume keys with Tin Can open | The in-app popup instead of the system bar | |
| Volume keys on the lock screen (screen on) | Cast volume changes, phone stays at 0; the system volume bar shows | |
| Volume keys with the screen off | Cast volume changes, phone stays at 0 | |
| If the system bar doesn't show | Restart the phone and try again; note it here | |

If the keys change the phone instead (`adjustSuggestedStreamVolume` in `adb shell dumpsys audio`),
Android wants a media-style notification for the remote session: see the stage 5 prompt.

**6. Default Media Receiver fallback (stage 4)**

Build without `-PcastReceiverAppId` (or with `CC1AD845`), cast. Expected: plays as in stage 3;
the TV shows the track at cast time but doesn't update; status shows
*Receiver: CC1AD845 (basic: no Tin Can channel)*. Result: ______

### Stage 6 tests: setup, main screen, Start and Cast, app picker

Logs: `adb logcat -s TinCan.Main TinCan.Cast TinCan.Source`. Start and Cast logs
`start and cast: …` lines; the pickers log `app picked:` and `Cast device chosen:`.

To see setup from scratch, clear Tin Can's data (this also forgets notification access and the
chosen app and device): `adb shell pm clear com.thereish.tincan`. A phone that already has
everything allowed skips setup.

**1. First-run setup**

| Step | Expected | Result |
|------|----------|--------|
| Open Tin Can after `pm clear` | *Set up Tin Can*: a checklist of 3 steps, step 1 (Notifications) outlined | |
| **Allow notifications** → Allow | Step 1 ticked, "Notifications are on.", **Next** | |
| Step 2 | The why text and the "Before you tap the button" note (Android's warning explained) show **before** Android's screen opens | |
| **Open notification access** | Tin Can's switch (or the app list) | |
| Switch greyed out / "Restricted setting", then back | The restricted-setting help box is open, with **Open App info** | |
| App info → ⋮ → Allow restricted settings → back → step 2 button → turn on | Step 2 ticked | |
| Step 3 → **Allow local network access** → Allow | Step 3 ticked, **Done** goes to the main screen | |
| Deny local network twice | "blocked" text; the button says **Open settings** | |
| **Skip for now** on a step, finish setup | Main screen shows *Setup isn't finished: …*; tapping it opens setup at that step | |

**2. Main screen**

| Step | Expected | Result |
|------|----------|--------|
| Layout | App row and *Cast to* row at the top, big **Start and Cast**, the now-playing card, small *Details* at the bottom, ⚙ top right | |
| Tap the app row | The app picker | |
| Tap the *Cast to* row | "Cast to" list of devices, filling in as they're found; tick on the chosen one | |
| *Cast to* row's second line | *Ready* (found), *Not found on this Wi-Fi yet*, *Connected*, or *Connected to X instead* | |
| App row's second line | *Playing now* / *Not playing* for the chosen app (with notification access) | |
| Tap the app row while casting | "Stop casting to change the app" | |

**3. Start and Cast**

| Step | Expected | Result |
|------|----------|--------|
| Chosen app is playing (has a media session) → **Start and Cast** | Capture dialog → button *Connecting to X…* → casting; button turns red **Stop**; log `sending play to …` | |
| Chosen app paused (session still there) → **Start and Cast** | Casts, then the app starts playing by itself | |
| Chosen app not running at all (force-stop it first) → **Start and Cast** | Casts, then the app opens ("… has nothing playing: opening it") | |
| Decline the capture dialog | "Screen capture wasn't allowed…", button back to **Start and Cast** | |
| Chosen device off / unplugged → **Start and Cast** | See table 6: two attempts, then **Try again** | |
| While casting, choose another device in *Cast to* | The cast moves to the new device | |
| **Stop** | Capture stops, the Cast device stops (receiver closes), notification gone | |
| Stop from the notification | Same, and the app's button is back to **Start and Cast** | |
| No app or no device chosen → **Start and Cast** | Opens the app picker / the device list first | |

**4. App picker**

| Step | Expected | Result |
|------|----------|--------|
| With an app playing | *Playing now* lists it at the top (*Playing now* / *paused* under the name), with its icon | |
| *Recent* | Apps picked before (up to 5), not repeated from *Playing now* | |
| Search box under them | Typing hides the two sections and filters *All apps* by name; icons on every row | |
| No notification access | *Playing now* says to turn it on; tapping opens setup at step 2 | |
| Pick an app | Back on the main screen with that app in the app row | |

**4b. Screen share protections (Android 15+)**

Logs: `adb logcat -s TinCan.Main TinCan.Capture` shows `capture consent: single app pre-selected …`.

| Step | Expected | Result |
|------|----------|--------|
| Main screen before starting | One line under the button: "Next, Android asks to share an app: tap <app>, first in the list." (Android 14–16: choose "A single app", then <app>) | |
| **Start and Cast** | A brief switch to the chosen app and straight back to Tin Can (`raised <app> in Recents` in the log), then the share dialog opens on *A single app* (Android 17) | |
| The app carousel in the share dialog | The chosen app (e.g. Jango) is the **first** card, no swiping; Tin Can itself is at the end | |
| Chosen app not running before Start (force-stop it) | Same: it starts in the background and is the first card | |
| Casting with a single app shared | Music plays on the Cast device; the *Level* meter shows AUDIO | |
| Get a message notification while casting (single app) | You can expand it and reply inline; no "Content hidden" | |
| Same with **entire screen** shared | Notifications show "Content hidden" and can't be expanded (the old behaviour) | |
| Single app shared, then swipe that app away in Recents | Note what happens: capture may stop (`projection stopped` in the log) | |
| Developer options → Disable screen share protections on, entire screen shared | Notifications expand again (the user-side workaround) | |

**6. Delay, connecting and the share step (stage 7)**

Logs: `adb logcat -s TinCan.Main TinCan.Cast TinCan.Server`. With the Default Media Receiver Tin
Can now sends live HLS (1 s segments, `/live.m3u8`) instead of the endless `/live.aac`; the status
details show *Stream: …/live.m3u8 (HLS, 1 s segments)* and, once playing, *Delay: N s behind the
phone*. The log prints `delay … s` every 10 s.

| Step | Expected | Result |
|------|----------|--------|
| **Start and Cast** to a speaker | Sound starts within a few seconds of *Connecting…* ending (was ~20 s). Note the *Delay* figure after a minute | |
| Pause in Jango's notification while casting | The speaker goes quiet after about the *Delay* figure (was ~20 s) | |
| Same on a TV / Chromecast | Same | |
| Log shows `HLS didn't work on this receiver … falling back` | Then it plays the plain stream as before (~20 s delay): tell me which device | |
| Chosen device unplugged → **Start and Cast** | Button *Connecting to X…* for ~10 s, then *Trying X again…* for ~10 s, then **Try again** with "Couldn't connect to X (tried twice)…" and a **Cancel** link | |
| Plug it back in, wait for it to boot, **Try again** | Connects with no share dialog (capture kept running); casting starts | |
| In the failed state, pick another device in *Cast to* | Tries that device straight away | |
| Leave the failed state alone for 2 min | Capture stops by itself (button back to **Start and Cast**) | |
| **Cancel** in the failed state | Capture stops, back to **Start and Cast** | |
| The hint line while *Starting…* | Stays visible until the share dialog covers it | |

**5. Unchanged from stage 5**

| Step | Expected | Result |
|------|----------|--------|
| Lock screen while casting | Only the source app's player, plus Tin Can's plain notification | |
| Volume keys with Tin Can open | The in-app volume popup | |
| Volume keys in the background / locked | Cast volume changes, the system volume bar shows | |

## Publishing the custom receiver (GitHub Pages)

The receiver is a single web page, `receiver/index.html` in this repo. Cast devices load it from
your public **TinCanReceiver** repo on GitHub Pages. Every time `receiver/index.html` changes, copy
it there. Below, replace `<you>` with your GitHub username.

### The first time: get a copy of the TinCanReceiver repo on this PC

1. Open PowerShell and go to the folder that holds your repos:
   ```powershell
   cd C:\repos
   ```
2. Download ("clone") the repo. This makes a new folder `C:\repos\TinCanReceiver`:
   ```powershell
   git clone https://github.com/<you>/TinCanReceiver.git
   ```
   If it asks you to sign in, a browser window opens; sign in to GitHub there.

### Every time: copy, commit, push

1. Go into the receiver repo and fetch anything that changed on GitHub since last time:
   ```powershell
   cd C:\repos\TinCanReceiver
   git pull
   ```
2. Copy the new page over the old one:
   ```powershell
   Copy-Item C:\repos\TinCan\receiver\index.html C:\repos\TinCanReceiver\index.html
   ```
3. Check what changed. `git status` should list `modified: index.html`; `git diff --stat` shows how
   many lines changed:
   ```powershell
   git status
   git diff --stat
   ```
4. "Commit" (save a snapshot with a message), then "push" (upload it to GitHub):
   ```powershell
   git add index.html
   git commit -m "Receiver: stage 4 (now playing, controls, instant pause)"
   git push
   ```
5. GitHub Pages republishes by itself. On GitHub, open the repo → **Actions** tab: a
   "pages build and deployment" run appears and turns green after a minute or so.
6. Check the live page: open `https://<you>.github.io/TinCanReceiver/` in a browser, right-click →
   **View page source**, and search (Ctrl+F) for `com.thereish.tincan`. If you still see the old
   page, wait a few minutes (GitHub caches it) and press Ctrl+F5.
7. Make the Cast device load the new version: stop casting, then cast again. If it still runs the
   old one, unplug the Chromecast / Nest Hub for 10 seconds.

The Application ID doesn't change when you update the page, so there's nothing to do in the Cast
Developer Console. If Pages isn't switched on yet: repo → **Settings → Pages** → *Deploy from a
branch*, branch `main`, folder `/ (root)`, **Save**. Registering the receiver and your devices is
covered in `receiver/README.md`.

**If `git push` is rejected** ("Updates were rejected because the remote contains work…"): someone
(or you, on the website) changed the repo on GitHub. Run `git pull`, then `git push` again.

**Alternative without the command line:** on GitHub open the repo → click `index.html` → the
pencil (Edit) button → select all and paste the contents of `C:\repos\TinCan\receiver\index.html` →
**Commit changes**.

## Troubleshooting

### No track info, or the controls do nothing

- *Source: no notification access*: tap *Setup isn't finished* on the main screen (setup step 2).
  For a sideloaded APK, first App info → ⋮ → **Allow restricted settings**.
- *Source: no media session from …*: the app hasn't started its player yet. Play something in it.
  Some apps only create a media session once they play. Apps without a media session can still be
  cast, but without track info or remote controls.
- *Receiver: … (basic: no Tin Can channel)*: the build uses the Default Media Receiver, or the
  receiver page on GitHub Pages is still the old one (see the previous section).

### The *Cast to* list finds no devices

Check the *Details* at the bottom of the main screen first:

- **`Local network: denied`** (Android 17+). Apps that target API 37 can't reach the local network,
  including the mDNS discovery that finds Cast devices, without the `ACCESS_LOCAL_NETWORK` runtime
  permission. Use setup step 3 (via *Setup isn't finished*), or Settings → Apps → Tin Can → Permissions, and allow
  local network / nearby devices access, then return to Tin Can. It rescans by itself.
- **`Local network: granted` but `Discovered devices: 0`.** Watch discovery in logcat:
  ```powershell
  adb logcat -s TinCan.Cast
  ```
  You should see `discovery on …`, then a `route ADDED: "<device name>" …` line for each speaker or
  Chromecast. If nothing appears, the phone can't see the devices on the network. Check that the phone
  is on the same Wi-Fi as the Cast devices (not a guest network with client isolation), and check for
  a VPN (next section).

### Notifications show "Content hidden" / can't expand or reply while casting

That's Android 15+'s **screen share protection**. Tin Can's audio capture needs a MediaProjection
(Android's screen-capture permission), and when it covers the **entire screen** Android treats it as
screen sharing and hides other apps' notifications: they can't be expanded or replied to inline, and
some apps show an "app content hidden" warning.

- **Fix in Tin Can:** in the "share" dialog after **Start and Cast**, choose **A single app** and pick
  the app you're casting (Android 17 pre-selects *A single app*). Then the protections don't apply.
  Tin Can briefly opens the chosen app just before the dialog so it's the first card in the
  carousel: Android has no way for an app to pre-select a task there.
  Tin Can only records that app's audio either way.
- **If single-app sharing doesn't work on your phone** (silence on the Cast device), share the entire
  screen and, if you want the notifications back, turn off the protections yourself: Settings →
  System → Developer options → **Disable screen share protections**. This affects every app's
  screen sharing, not just Tin Can.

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
- **Phone muting is a volume change.** Playback capture copies the audio; to keep the phone quiet,
  Tin Can sets its media volume to 0 while casting (Settings ⚙ → *Mute phone while casting*) and
  restores it afterwards.
- **Latency.** With the custom receiver, pause is immediate and play restarts at the live edge.
  While playing, the receiver's browser media pipeline decides how much it buffers; CAF has no
  setting for that on a progressive stream, so the receiver plays at 1.08x while more than 1.6 s is
  buffered to pull it back towards ~1 s. Given the plain `/live.aac` stream, the Default Media
  Receiver waits for a large buffer (~20 s) before it plays and stays that far behind, so with it
  Tin Can sends live HLS instead (1 s packed-AAC segments, `/live.m3u8`): live HLS players start
  about three segments from the newest. Measured on a Google Home Mini: **4.5 s**, steady (was
  ~20 s), and a pause takes about that long to reach the speaker (both confirmed by ear). In the
  first ~15 s the log may show the receiver flipping between buffering and playing while it
  settles; it isn't audible. If a receiver can't play the HLS, Tin Can falls back to `/live.aac` (~20 s).
  The status details show the measured delay.
  A drop-oldest queue (~5 s per client) keeps slow clients from piling up delay without limit.
- **Screen-capture consent every time.** The MediaProjection token is single-use, so each Start shows
  the system dialog. Android also shows its screen-sharing indicator while capturing.
- **Screen share protections (Android 15+).** Playback capture can only run on a MediaProjection,
  which Android treats as screen sharing. If you share the **entire screen**, Android hides other
  apps' notification content while Tin Can runs (no expanding, no inline replies, sometimes an "app
  content hidden" warning). Share **a single app** (the chosen app) instead: see Troubleshooting.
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
