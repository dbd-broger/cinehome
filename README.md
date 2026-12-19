# CineHome

A cinematic Android TV home screen built around **watching films from your own
Jellyfin server**.

Open source (MIT), no analytics, no ads, no crash reporting. The only network
call it ever makes is to the Jellyfin server you configure.

## What you see

Material 3 Expressive layout (adapted from
[0xRampey/material-tv-launcher](https://github.com/0xRampey/material-tv-launcher),
Apache 2.0) built with pure Android Views for fluid 60 fps motion:

- **Dynamic colors & drifting shape** — the background gradient, morphing
  scalloped shape, top navigation pills, Now Playing card, and focus glow
  re-tint smoothly to the focused app or film using Google's
  `material-color-utilities`. Focusing the **player** takes the colour from the
  playing track's **cover** (its dominant colour), not from the Spotify app
  icon.
- **Film backdrop** — focusing a Jellyfin tile cross-fades in that item's
  backdrop art behind the UI (light theme-tinted scrim for readability, the
  scalloped shape hides while art is visible); the dark aurora also carries a
  subtle vignette and static film grain. The backdrops of all row items are
  preloaded in the background and cached on disk, so they appear instantly.
- **Top bar** — Google Sans Flex clock (weight follows the time of day),
  localized date, and a segmented pill strip for **Home**, **Apps**, and
  **Settings** (TV settings, Jellyfin server / Quick Connect, refresh).
- **Weiterschauen (Continue watching)** — middle-left Jellyfin resume row
  with artwork, progress bar and direct Wholphin handoff (OK resumes; hold OK
  or Menu opens details). The focused title and time left appear in the row
  header.
- **Zuletzt hinzugefügt (Recently added)** — a full-width row of ten Jellyfin
  posters below the middle zone, all visible at once. Minimal Material look: no
  captions, the focused title appears in the header. OK opens the item's page
  in Wholphin; hold OK or Menu plays it from the start.
- **Now Playing** — middle-right pill card showing active or recently played
  media with artwork, wavy progress bar and transport buttons. **OK on the card
  opens the app that is playing** (Spotify, YouTube, …); the buttons are
  ⏮ previous (restarts the track, press again for the previous one), ⏯ play/pause
  and ⏭ next, driven by media keys so every player responds. Requires
  notification listener permission: `cmd notification allow_listener
  com.dbd.cinehome/com.dbd.cinehome.MediaListener`.
- **Dock & Apps page** — floating rounded tonal dock at the bottom with
  spring focus scale, concentric focus ring, neighbor shifting, equalizer
  badge for the playing app, and an **All apps** grid on the Apps tab.

## What OK does

| Row | OK | Hold OK (or Menu) |
|---|---|---|
| Continue watching / Next up | resume in Wholphin at the saved position | open the item's page |
| Recently added | open the item's page in Wholphin | play from the start |
| Apps / dock | open the app | — |

Playback itself is Wholphin's job; CineHome only hands it Wholphin's documented
intents:

- resume: action `com.github.damontecres.wholphin.PLAYBACK` with extras `itemId`
  (string) and `position` (long, milliseconds) — this is the form that actually
  starts playback;
- details: `android.intent.action.VIEW` with extra `itemId`.

If the explicit action cannot be started, CineHome falls back to
`wholphin://play?itemId=…&position=…` and then to simply opening Wholphin.

## Privacy

- No INTERNET use except the Jellyfin host you type in.
- The access token is stored encrypted with an Android Keystore key.
- No third-party services, no identifiers, no background polling.
- The offline row cache is app-private metadata only; image URLs are stored without the
  access token and re-signed on load.
- Backdrop images of the current row items are kept in app-private storage (`files/backdrops`)
  so they show instantly at boot and while the server is unreachable. File names are the item
  id plus a hash of the image URL without the access token — the token is never stored there.
  The directory is capped at 30 MB and cleared on sign-out or server change.
- `config.json` (dock order, remote buttons) never leaves the device.

## Build

Needs JDK 17+ and Android SDK platform 34.

```bash
export ANDROID_HOME=$HOME/Android/Sdk
echo "sdk.dir=$ANDROID_HOME" > local.properties
./gradlew assembleRelease
```

The APK lands in `app/build/outputs/apk/release/app-release.apk` (about 22 MB).

## Install

```bash
adb install -r app/build/outputs/apk/release/app-release.apk
adb shell am start -n com.dbd.cinehome/.MainActivity
```

To make it Home:

```bash
adb shell cmd package set-home-activity com.dbd.cinehome/.MainActivity
adb shell dumpsys activity activities | grep mFocusedApp   # must show com.dbd.cinehome
```

Only then disable or remove the previous launcher.

## First run

CineHome opens a setup screen: server address, username, password, and a
**Quick Connect** button. Quick Connect shows a six-digit code; open the
server's web UI in a browser, sign in, enter the code under *Quick Connect*, and
the TV signs itself in without any password being typed on the remote. The
server must have Quick Connect enabled (Dashboard → General). The server address
can be prefilled from `config.json`; server discovery (UDP 7359) is attempted
when the field is empty.

## Configure

`config.json` in the app's external files directory
(`/sdcard/Android/data/com.dbd.cinehome/files/config.json`):

```json
{
  "jellyfin": { "url": "http://192.168.1.50:8096" },
  "backdrop_blur_dp": 3,
  "dock": [
    "com.github.damontecres.wholphin",
    "org.smarttube.stable",
    "com.spotify.tv.android",
    "com.android.vending"
  ],
  "hidden_apps": ["com.simplekeyboardtv.ime"]
}
```

Push it, or send it as a broadcast (base64 avoids shell quoting problems):

```bash
adb push config.json /sdcard/Android/data/com.dbd.cinehome/files/config.json
adb shell am broadcast -a com.dbd.cinehome.CONFIG --es b64 "$(base64 -w0 config.json)"
```

- `dock` — packages pinned to the bottom band, in order. Missing apps are skipped.
- `backdrop_blur_dp` — blur radius of the artwork behind Home, in dp. The default is 0
  (completely sharp, and the cheapest to draw); 34 was the original heavy blur. Anything
  above 0 re-enables the runtime blur and costs frame time.
- `hidden_apps` — packages that never appear as tiles.
- Apps not in `dock` appear in the Apps row.

## Remote buttons

CineHome takes over the buttons the box delivers to the focused app. The mapping lives in
`config.json` under `keys`, by Android keycode name:

```json
"keys": {
  "KEYCODE_CHANNEL_UP": "row_up",
  "KEYCODE_CHANNEL_DOWN": "row_down",
  "KEYCODE_BOOKMARK": "settings",
  "KEYCODE_TV_INPUT": "tv_settings"
}
```

Actions: `row_up`, `row_down`, `settings` (CineHome menu), `tv_settings`,
`wholphin`, `none`, or `app:<package>`.

On this box (Homatics Box R 4K Plus, B21 remote) the following buttons are **not** delivered
to any app, so they cannot be remapped from a launcher:

| Button | Key | Who takes it |
|---|---|---|
| YouTube | `NES_SHORTCUT_04` | the vendor system app `TvGlobalKeyHandler`, which starts the stock YouTube app |
| Prime Video | `NES_SHORTCUT_02` | same app, starts Prime Video |
| TV | `GUIDE` | same app, starts the vendor Live TV app |
| Netflix | `STEM_1` | intercepted by the box; the vendor starts Netflix with an explicit intent |
| Input/source | `TV_INPUT` | the framework routes it to `com.google.android.tv`, which is not installed |
| Mic | `ASSIST` | the framework's assist key; with no voice service set it does nothing |

Re-enabling the corresponding stock app is the only way to make the first three work again.
CineHome also declares `com.netflix.action.NETFLIX_KEY_START` so it would catch the Netflix
button if the box ever sent that action as an open intent; today it does not.

For the Input button a companion app providing
`com.google.android.tv/.receiver.GlobalKeyReceiver` would receive `KEYCODE_TV_INPUT`, but it
means squatting on a Google package name and would clash with the real app. It was considered
and deliberately not used on this box.

## Performance

Built directly on Android Views (no Jetpack Compose runtime) with a hardware-layered
drifting shape, debounced dynamic palette extraction, and AOT compilation
(`adb shell cmd package compile -m speed -f com.dbd.cinehome`).

Measured on the Homatics Box R 4K Plus with `dumpsys gfxinfo` while navigating with the D-pad:

| | original Compose | Material Views |
|---|---|---|
| Janky frames | 98.6 % | **0.33 %** (1 / 306 frames) |
| 90th percentile | 300 ms | **30 ms** |
| GPU per frame | 31 ms | **12 ms** |

## Known limits

- The rows are cached in app-private storage (`files/jellyfin_cache.json`) after every successful
  fetch, so *Weiterschauen* and *Zuletzt hinzugefügt* appear immediately at boot and stay on screen
  when the Jellyfin server is unreachable; the live fetch replaces them as soon as it answers. The
  cache holds metadata only (titles, progress, image URLs without the access token), so it does not
  work as an offline player — playback still goes through Wholphin and the server.
- Each refresh runs three requests (resume, Next up, recently added); there is no pagination. The
  merged *Weiterschauen* row shows at most 2 items (resume first, then Next up), *Zuletzt
  hinzugefügt* at most 10, and the requests ask for at most 24 / 24 / 10 items regardless of
  library size.
- Backdrops are preloaded one at a time in the background about 1.5 s after the rows render
  (about 50 MB of prepared RGB_565 full-screen bitmaps in RAM for all 12 items). Focused tiles
  never wait for the preload queue; disk files of items no longer in the rows are pruned only
  after a successful live refresh.

## Licences

MIT for the code; see `NOTICE` for the bundled Outfit font (SIL OFL 1.1) and
the Apache-2.0 dependencies.
