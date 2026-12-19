# CineHome

A fast, tracker-free **Material 3 Expressive home screen for Android TV**, built around
watching films from your own **Jellyfin** server.

Open source (MIT), no analytics, no ads, no crash reporting. The only network call it ever
makes is to the Jellyfin server you configure.

## Screenshots

![CineHome home screen](docs/screenshots/home.png)

![Film backdrop on focus](docs/screenshots/backdrop.png)

## Features

- **Jellyfin rows** — *Continue watching* (resume first, then Next up, at most two items) and
  *Recently added* (ten posters, all visible at once), loaded straight from your server.
- **Film backdrops** — focusing a Jellyfin tile cross-fades in that item's backdrop art
  behind the UI; the backdrops of all row items are preloaded and cached on disk, so they
  appear instantly and also at boot while the server is unreachable.
- **Dynamic colours & drifting shape** — background gradient, morphing scalloped shape, top
  navigation pills, Now Playing card and focus glow re-tint smoothly to the focused app or
  film using Google's `material-color-utilities`.
- **Now Playing card** — shows active or recently played media with cover art, a wavy
  progress bar and transport buttons; OK on the card opens the app that is playing.
- **Dock & Apps page** — floating rounded tonal dock with spring focus scale, concentric
  focus ring, HDMI input tiles for connected consoles, and an *All apps* grid on the Apps
  tab. Long-press an app (or Menu) for dock order, hiding and app info.
- **Fast by design** — pure Android Views (no Jetpack Compose runtime), event-driven redraws,
  programmatic UI. Measured on a low-end Amlogic TV box while navigating with the D-pad:
  0.33 % janky frames (`dumpsys gfxinfo`).
- **English and German** UI strings.

## What a click does

| Row | OK | Hold OK (or Menu) |
|---|---|---|
| Continue watching / Next up | resume the film in your player app at the saved position | open the item |
| Recently added | open the item in your player app | play it from the start |
| Apps / dock | open the app | app options (dock, info) |

Playback is not part of CineHome: it hands the item to a player app you already have
installed. CineHome supports two, in this order:

1. **Wholphin** (`com.github.damontecres.wholphin`) — recommended. CineHome uses its
   documented intents (`com.github.damontecres.wholphin.PLAYBACK` with `itemId`/`position`,
   and `wholphin://play|view?itemId=…`), so tapping a film starts exactly that film.
2. **Jellyfin for Android TV** (`org.jellyfin.androidtv`) — the official client. It has no
   per-item deep link, so CineHome just opens the app on its home screen.
3. Neither installed → CineHome shows a short hint that a Jellyfin player app is needed.

A different player package can be forced with `"player": "<package>"` in `config.json`
(only its launch intent is used).

## Requirements

- Android TV 12 or newer (API 31+); tested on Android 14.
- A Jellyfin server (10.9+ recommended) reachable from the TV.
- A player app: **Wholphin** (recommended) or **Jellyfin for Android TV**.

## Install

Download `CineHome-vX.Y.Z.apk` from the [Releases](../../releases) page, then sideload it:

- **Downloader app** (on the TV): enter the APK URL.
- **ADB over the network**:

  ```bash
  adb connect <tv-ip>:5555
  adb install -r CineHome-v1.0.0.apk
  ```

The release APK is signed with the project's release key. Updates built from the same key
install over it without losing settings.

### Make it the Home screen

```bash
adb shell cmd package set-home-activity com.dbd.cinehome/.MainActivity
adb shell dumpsys activity activities | grep mFocusedApp   # must show com.dbd.cinehome
```

Without ADB: press Home and choose **CineHome**, or pick it under *Settings → Apps → Default
apps* (the exact path depends on the firmware). Only disable or remove the previous launcher
after CineHome is set, otherwise you can end up without a home screen.

## First run

CineHome opens a setup screen: server address, username, password, and a **Quick Connect**
button. Quick Connect shows a six-digit code; open the server's web UI in a browser, sign in,
enter the code under *Quick Connect*, and the TV signs itself in without typing a password on
the remote. The server must have Quick Connect enabled (Dashboard → General). The server
address can be prefilled from `config.json`; LAN discovery (UDP 7359) is attempted when the
field is empty.

The Jellyfin access token is stored encrypted with an Android Keystore key.

## Optional permissions

CineHome works without these; both are granted in the TV's settings or via ADB.

- **Notification access** — required for the *Now Playing* card (CineHome only reads the
  active media session, not notification content).

  ```bash
  adb shell cmd notification allow_listener com.dbd.cinehome/com.dbd.cinehome.MediaListener
  ```

  On the TV: *Settings → Apps → Special app access → Notification access → CineHome*.

- **Usage access** — lets the dock order installed TV apps by recent use instead of
  alphabetically.

  ```bash
  adb shell appops set com.dbd.cinehome GET_USAGE_STATS allow
  ```

  On the TV: *Settings → Apps → Special app access → Usage access → CineHome*.

## Configure with `config.json`

All settings are optional. `config.json` lives in the app's external files directory
(`/sdcard/Android/data/com.dbd.cinehome/files/config.json`). Push it, or send it as a
broadcast (base64 avoids shell quoting problems; this also reloads the Home screen):

```bash
adb push config.json /sdcard/Android/data/com.dbd.cinehome/files/config.json
adb shell am broadcast -a com.dbd.cinehome.CONFIG --es b64 "$(base64 -w0 config.json)"
```

```json
{
  "jellyfin": { "url": "http://192.168.1.50:8096" },
  "dock": [
    "com.github.damontecres.wholphin",
    "org.smarttube.stable",
    "com.spotify.tv.android"
  ],
  "hidden_apps": ["com.example.unwanted"],
  "player": "com.github.damontecres.wholphin",
  "keys": {
    "KEYCODE_CHANNEL_UP": "row_up",
    "KEYCODE_CHANNEL_DOWN": "row_down",
    "KEYCODE_BOOKMARK": "settings",
    "KEYCODE_TV_INPUT": "tv_settings",
    "KEYCODE_STEM_1": "app:com.github.damontecres.wholphin"
  }
}
```

- `jellyfin.url` — prefills the server address on the setup screen.
- `dock` — packages pinned to the bottom dock, in order; missing apps are skipped. If
  omitted (or set to an empty list), the dock is built automatically from the installed
  launchable TV apps: ordered by recent use when usage access is granted, otherwise
  alphabetically by app name, capped at six tiles. Reordering the dock in the UI saves the
  new order (the app's own storage wins over `config.json` until the file is pushed again or
  sent via the broadcast).
- `hidden_apps` — packages that never appear as tiles. Empty by default.
- `player` — package name of the player app to use instead of the automatic choice
  (Wholphin, then Jellyfin for Android TV).
- `keys` — see below.

Unknown keys are ignored, so a config from an older or newer version does not break anything.

### Remote buttons

CineHome only sees keys the TV delivers to the focused app. Map them by Android keycode
name in `config.json` under `keys` (keycode name or numeric code). Defaults:

| Key | Default action |
|---|---|
| `KEYCODE_CHANNEL_UP` | `row_up` — move focus one row up |
| `KEYCODE_CHANNEL_DOWN` | `row_down` — move focus one row down |
| `KEYCODE_BOOKMARK` | `settings` — open the CineHome menu |
| `KEYCODE_TV_INPUT` | `tv_settings` — open the TV settings |

Actions: `row_up`, `row_down`, `settings` (CineHome menu), `tv_settings`, `player` (open the
Jellyfin player app; `wholphin` is accepted as an alias), `none`, or `app:<package>` to
launch any app.

Many vendor remotes handle dedicated app buttons (YouTube, Netflix, …) in a system service
before any app sees them, so those cannot be remapped from a launcher. `keys` only affects
buttons that actually reach CineHome.

## Privacy

- No network traffic except to the Jellyfin host you configure.
- No analytics, ads, crash reporting, identifiers or background polling.
- The Jellyfin token is encrypted at rest with an Android Keystore key.
- The offline row cache (`files/jellyfin_cache.json`) is app-private metadata (titles,
  progress, image URLs stored without the access token and re-signed on load).
- Backdrop images of the current row items are kept in app-private storage (`files/backdrops`,
  capped at 30 MB, cleared on sign-out or server change). File names are the item id plus a
  hash of the token-free image URL.
- `config.json` stays on the device.

## Building from source

Needs JDK 17 and the Android SDK with platform 34.

```bash
export JAVA_HOME=/path/to/jdk17
export ANDROID_HOME=$HOME/Android/Sdk
echo "sdk.dir=$ANDROID_HOME" > local.properties
./gradlew assembleRelease
```

The APK lands in `app/build/outputs/apk/release/app-release.apk` (about 1.3 MB with R8
shrinking).

### Signing

The release build signs with a release keystore if one is configured, in this order:

1. Environment variables (what CI uses):

   ```bash
   export CINEHOME_KEYSTORE=/path/to/cinehome-release.jks
   export CINEHOME_KEYSTORE_PASSWORD=…
   export CINEHOME_KEY_ALIAS=cinehome
   export CINEHOME_KEY_PASSWORD=…
   ```

2. A `keystore.properties` file with `storeFile`, `storePassword`, `keyAlias`, `keyPassword`,
   read from the path given by `-Pcinehome.keystoreProperties=/path/to/keystore.properties`,
   or from `~/.config/cinehome-release/keystore.properties` if it exists.

3. Otherwise the build **falls back to the debug signing key** and prints a warning. The APK
   installs fine for personal use, but you cannot publish it or update it with a
   release-signed build later.

No keystore or password is ever committed; `.gitignore` excludes `*.jks`, `*.keystore`,
`*.p12` and `keystore.properties`.

### Creating a release keystore

```bash
keytool -genkeypair -keystore cinehome-release.jks -storetype PKCS12 \
  -alias cinehome -keyalg RSA -keysize 4096 -validity 10000 -dname "CN=CineHome"
```

Keep the keystore and its passwords safe: Android only accepts updates signed with the same
key.

## Releasing

1. Bump `versionName` / `versionCode` in `app/build.gradle.kts`.
2. Commit, then push a tag:

   ```bash
   git tag -a v1.0.0 -m "CineHome 1.0.0"
   git push origin v1.0.0
   ```

3. The **Release** workflow (`.github/workflows/release.yml`) builds the signed APK on
   GitHub's runners, verifies its signature, renames it to `CineHome-<tag>.apk`, attaches it
   to a GitHub Release with auto-generated notes, and uploads it as a workflow artifact.

The workflow needs four repository secrets: `CINEHOME_KEYSTORE_BASE64` (base64 of the `.jks`),
`CINEHOME_KEYSTORE_PASSWORD`, `CINEHOME_KEY_ALIAS` and `CINEHOME_KEY_PASSWORD`.

Every push to `main` and every pull request runs the **Build** workflow
(`.github/workflows/build.yml`), which builds a debug-signed release APK to catch breakage
early.

## Known limits

- Playback, transcoding and media metadata are handled by your Jellyfin server and player
  app; CineHome is only the launcher and the library rows.
- Each refresh runs three requests (resume, Next up, recently added); there is no pagination.
  The *Continue watching* row shows at most 2 items, *Recently added* at most 10, and the
  requests ask for at most 24 / 24 / 10 items regardless of library size.
- The rows are cached, but the cache holds metadata only and is not an offline player.
- Backdrops are preloaded one at a time in the background about 1.5 s after the rows render
  (about 50 MB of prepared RGB_565 full-screen bitmaps in RAM for all 12 items). Disk files
  of items no longer in the rows are pruned after a successful live refresh.
- Jellyfin for Android TV has no per-item deep link, so with that app a click only opens the
  app; the item has to be picked there. Wholphin supports deep links and is recommended.

## Licences

MIT for CineHome's own code; see [`LICENSE`](LICENSE). [`NOTICE`](NOTICE) lists the bundled
third-party components: Material TV Launcher View components and material-color-utilities
(Apache-2.0), the subsetted Google Sans Flex typeface (SIL OFL 1.1), OkHttp, Kotlin
coroutines and AndroidX Security Crypto (Apache-2.0).

---

## Für Freunde / Kurzanleitung

CineHome ist ein schlanker, tracker-freier Startbildschirm für Android TV, der Filme von
deinem eigenen **Jellyfin**-Server direkt auf den Homescreen holt.

**Was du brauchst**

- Android TV 12 oder neuer (getestet auf Android 14).
- Einen Jellyfin-Server, den der TV im Netz erreichen kann.
- Eine Player-App: **Wholphin** (empfohlen, springt direkt zum Film) oder **Jellyfin für
  Android TV** (offizielle App, öffnet nur die App selbst).

**Installation**

1. Auf der Releases-Seite `CineHome-vX.Y.Z.apk` herunterladen.
2. Auf dem TV mit der **Downloader**-App die APK-URL eingeben und installieren – oder per ADB:

   ```bash
   adb connect <TV-IP>:5555
   adb install -r CineHome-v1.0.0.apk
   ```

3. Als Startbildschirm festlegen: *Home*-Taste drücken und **CineHome** wählen (oder unter
   *Einstellungen → Apps → Standard-Apps*). Per ADB:

   ```bash
   adb shell cmd package set-home-activity com.dbd.cinehome/.MainActivity
   ```

   Die alte Launcher-App erst deaktivieren, wenn CineHome als Home läuft.

**Erster Start**

Serveradresse (oder „Suchen"), Benutzername/Passwort oder **Quick Connect** (Code im
Browser auf dem Jellyfin-Server unter *Quick Connect* eingeben). Quick Connect muss auf dem
Server aktiviert sein.

**Optional**

- *Läuft gerade*-Karte: Benachrichtigungszugriff erlauben – per ADB:
  `adb shell cmd notification allow_listener com.dbd.cinehome/com.dbd.cinehome.MediaListener`
  oder in den TV-Einstellungen unter *Apps → Spezial-App-Zugriff → Benachrichtigungszugriff*.
- Dock-Reihenfolge nach zuletzt verwendeten Apps: Nutzungsdaten-Zugriff erlauben – per ADB:
  `adb shell appops set com.dbd.cinehome GET_USAGE_STATS allow`.

**Dock / Apps anpassen**

Im Dock oder Apps-Tab lange auf eine App drücken (oder Menü) → *In Dock verschieben* /
*Aus Dock entfernen* / *Zum Dock hinzufügen*. Alternativ `config.json` ins Verzeichnis
`/sdcard/Android/data/com.dbd.cinehome/files/` legen (Beispiel siehe oben) – dort lassen sich
auch Dock (`dock`), ausgeblendete Apps (`hidden_apps`), Sondertasten (`keys`) und die
Player-App (`player`) einstellen.

**Datenschutz**

Keine Werbung, kein Tracking, keine Absturzberichte. CineHome spricht ausschließlich mit
deinem Jellyfin-Server; das Anmelde-Token liegt verschlüsselt auf dem Gerät.
