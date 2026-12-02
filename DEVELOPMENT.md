# Development

OtagHome is kept **simple and light**: one activity, Jetpack Compose, no third-party libraries
beyond AndroidX, vector artwork only, and network use limited to the weather. Read
[`.agents/AGENTS.md`](.agents/AGENTS.md) before changing anything.

## Requirements

- JDK 17–21 (`JAVA_HOME`; `package.sh` finds one on macOS)
- Android SDK (`ANDROID_HOME`), compile SDK 37, AGP 9, Kotlin 2.2 with the Compose compiler plugin
- Python 3 with Pillow, only for `tools/landscapes/`

## Build and test

```sh
./gradlew test                 # unit tests (must pass before any change is done)
./gradlew assembleRelease      # app/build/outputs/apk/release/otaghome-v<version>-universal-release.apk
./package.sh                   # clean + test + release APK and SHA256SUMS in dist/ (Finder: package.command)
```

The update check reads `https://api.github.com/repos/berkbb/otaghome/releases/latest` and installs
the first `*-release.apk` asset; publish `dist/otaghome-v<version>-universal-release.apk` there with a `v<version>`
tag. Only the release variant exists. The release is signed with the first of: a git-ignored
`keystore.properties` (`storeFile`, `storePassword`, `keyAlias`, `keyPassword`), the
`OTAGHOME_KEYSTORE_FILE` / `_PASSWORD` / `OTAGHOME_KEY_ALIAS` / `_PASSWORD` environment variables,
or the keystore shared by the TV apps, `~/.signing/babadogan-tv-release.p12` (alias
`babadogan-tv`), whose password Gradle reads from the macOS Keychain item
`babadogan-tv-release-keystore`; without any of them, a plain `./gradlew assembleRelease` uses the
machine's debug key with a warning, and `package.sh` stops. On
another Mac, copy the keystore to the same place and add the password with
`security add-generic-password -a "$USER" -s babadogan-tv-release-keystore -T /usr/bin/security -w`.
`release-cert.sha256` records the expected certificate. `package.sh` checks the built APK against
it before anything is copied: a mismatch, a missing `apksigner` (it is looked up under
`ANDROID_HOME`) or a missing fingerprint ends the script with an error and an empty `dist/`. A
different key means installed TVs cannot update without uninstalling first. For a local test
build that will never be published, `OTAGHOME_ALLOW_TEST_SIGNING=1 ./package.sh` packages it
anyway, with a warning.

## Try it on a TV

```sh
adb connect <tv-ip>:5555
adb install -r app/build/outputs/apk/release/otaghome-v1.3.0-universal-release.apk
adb shell am start -n com.berkbb.otaghome/.MainActivity
adb exec-out screencap -p > screen.png
```

After checking a TV, add it to *Tested TVs* in the README with its Android version and what was
checked.

Keep key presses at least a second apart when driving the UI over adb; faster presses are
merged and focus ends up somewhere unexpected.

## Layout of the code

| File | Role |
|---|---|
| `MainActivity.kt` | Activity, preferences of the screen (theme, background, colours, veil, message time), `LauncherScreen`, background drawing |
| `LauncherViewModel.kt` | Installed apps and their art, favorites, orders, sort modes, system-app mode, weather |
| `Components.kt` | Top bar, clock, tabs, buttons, app cards, remote keys, placement animation |
| `SettingsPanel.kt` | Settings side sheet and its pages (main, background, ready-made pictures, colours, weather) |
| `ColorPicker.kt` | Colour picker dialog (hex, spectrum, RGB) and colour rows |
| `AppMenu.kt`, `About.kt`, `Footer.kt`, `WeatherUi.kt` | Long-press menu, `RenameAppDialog`, About and licence, footer messages, weather consent and settings |
| `AppCatalog.kt` | Pure rules: user-facing apps, merging, ordering, moving, sort and system-app modes |
| `BackgroundSpec.kt` | Backgrounds, ready-made pictures, gradient direction, picture overlay |
| `ThemeMode.kt` | Theme modes, palettes, colour roles, Material 3 corner scale |
| `BackdropColors.kt`, `ArtColor.kt`, `ColorMath.kt` | Contrast, colours read from pictures, HSV ↔ RGB |
| `Weather.kt`, `UpTargets.kt`, `RoomyBringIntoView.kt`, `NetworkStatus.kt` | Weather model and client, Up navigation, scroll margins, network icon |
| `Display.kt` | Tabs (`HomeTab`), card opacity, clock format, card size, start tab, remote navigation, settings backup format with its type table, type-safe preference reads (`TypeSafePrefs`) |
| `DeviceImages.kt` | Pure device-image catalog, folder/MediaStore scanning, scaled bitmap decoding and cover import |
| `PinLock.kt` | Optional salted SHA-256 PIN lock (`LockSettings`, `PinLock`, `PinDialog`) and `ConfirmDialog` |
| `SelfUpdate.kt` | Update check & schedule against GitHub releases, download with digest check, install, restart |
| `HomeOverride.kt` | Optional Home override: the TV's own home screens and the accessibility service that opens OtagHome over them |
| `NowPlaying.kt`, `NowPlayingUi.kt` | Background media session / playback monitor (`MediaListenerService`, fallback media keys), docked `NowPlayingBar`, and Display page setup dialog |
| `Busy.kt` | Full-screen progress ring while the screen is rebuilt or redrawn |

Pure logic stays out of Compose so it can be unit-tested; every such file has a test in
`app/src/test`.

## Strings

Every key exists in `values`, `values-tr` and `values-ro` with the same placeholders;
`LocalizationParityTest` enforces it. Text from the TV (dates, app names, language names, city
names) needs no translation.

## Landscapes

The 30 landscapes are generated, not drawn by hand:

```sh
cd tools/landscapes
python3 build.py ../../app/src/main/res/drawable ./preview scenes1 scenes2 scenes3
```

`vec.py` holds the drawing helpers, `scenes*.py` the scenes and `build.py` writes
`bg_tr_<name>.xml` and a 16:9 contact sheet in the preview folder (Quick Look renders it on
macOS). After adding a scene, add its `PresetImage` entry with three sample colours (top,
middle, bottom of the picture) and its name in all three languages. Keep each file under about
20 KB.
