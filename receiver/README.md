# Tin Can custom Web Receiver

`index.html` is a minimal Cast Application Framework (CAF) Web Receiver: it starts a
`CastReceiverContext`, uses the stock `<cast-media-player>` UI to play whatever the sender LOADs
(TinCan sends `http://<phone-ip>:8080/live.aac`, `audio/aac`, LIVE), and shows the title
("Tin Can – <app name>"). Until it is hosted and registered, the app uses Google's
Default Media Receiver (`CC1AD845`).

## Hosting it on GitHub Pages

1. Create a public GitHub repo (e.g. `tincan-receiver`), or use a `docs/` folder in this one.
2. Commit `index.html` to the root of that repo (or to `docs/`).
3. On GitHub, open the repo's **Settings → Pages**. Under *Build and deployment* pick
   **Deploy from a branch**, branch `main`, folder `/ (root)` (or `/docs`). Save.
4. After a minute the page is live at `https://<your-user>.github.io/<repo>/`. Open it in a
   desktop browser to check it loads; a blank page is fine because it only does something on a Cast device.
   Cast requires **HTTPS**, which GitHub Pages provides.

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
