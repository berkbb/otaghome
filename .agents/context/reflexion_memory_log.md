# Reflexion log

- **Holes in shapes**: circles drawn counter-clockwise inside a clockwise rect cancel out under the
  non-zero fill rule. `vec.circle()` and `vec.ellipse()` wind clockwise like `rect()`.
- **zsh does not split words**: `f $xy` passes "120 90" as one argument. Use Python or arrays for
  generated assets.
- **Quotes in generated strings**: an apostrophe in Turkish text ("Ayarlar'dan") broke inline
  Python. Write such strings from a file with double-quoted literals.
- **adb key presses**: presses closer than about a second apart are merged; focus lands elsewhere.
- **A moving card keeps focus**: `requestFocus` does nothing, so nothing scrolls. Call
  `BringIntoViewRequester.bringIntoView()` whenever the card lands somewhere new.
- **Two clocks**: the footer's countdown and a separate dismiss timer drifted apart; the
  countdown alone ends the message now.
- **Fades at rest**: edge fades must depend on `canScrollBackward` / `canScrollForward`, or the
  first row looks cut.
- **Timers are not animations**: the footer countdown ran as `Animatable.animateTo`; with the TV's
  animator duration scale at 0 (animations off) it ended at once and a 10-second message closed
  instantly. Anything that measures time uses the clock (`SystemClock.uptimeMillis` + `delay`);
  animations are only for looks.
- **One address is not enough**: the update downloaded only from `github.com/…/releases/download/…`;
  on 2026-11-08 one GitHub region answered 504 there for hours while `api.github.com` worked. The
  release JSON already names the asset on the API (`url` field); `download` now retries once from
  there after an I/O error or a 5xx (never after 404), accepts only addresses under
  `api.github.com/repos/berkbb/otaghome/releases/assets/`, and verifies the digest as before. The
  network is injected (`open`) so the fallback has a JVM test.
- **A lock is only as strong as its other doors**: the PIN guarded the app card and Settings, but
  Reset, Restore (`prefs.clear()` with the lock keys left out of the backup) and the Now Playing
  bar's "open app" all went around it. Anything that opens an app goes through
  `LockSettings.isAppLocked`; anything that replaces the preferences keeps `Backup.lockEntries` or
  asks for the PIN first. Wrong tries are counted in `pin_failures` (`PinThrottle`).
- **"Not in the list" is not "first in the list"**: the picture rotation took the first picture of
  OtagHome's folder when the current one was not in it, replacing (and deleting the copy of) a
  picture the user picked elsewhere. Rotation runs only when `DeviceImageCatalog.isFileUnder` says
  the current picture is in the folder.
- **Recreated is not launched**: `onCreate` and `LaunchedEffect(Unit)` run again after `recreate()`
  and configuration changes. What must happen once per launch asks the ViewModel
  (`takeLaunchRotation`), which lives through them.
- **A failed attempt is not a done one**: the update check stored its time even when it failed, so
  a TV that started before Wi-Fi was up waited a whole interval. Record the time only when
  `UpdateSchedule.countsAsChecked`.
- **A new copy every read**: `MediaController.getMetadata()` hands out a newly parcelled bitmap each
  time, so `System.identityHashCode` never matched and the art was rescaled on every playback
  update. The cache key is a fingerprint of a few pixels (`NowPlayingLogic.artFingerprint`).
- **What changes every second stays out of the shared state**: the track position was first put in
  `MediaSnapshot`, which made every playback report a new `NowPlaying` state and redrew the whole
  home screen. It lives in its own flow (`MediaPosition`), collected only by the progress line.
- **A fix has more than one caller**: taking the stop fallback out of `togglePlayPause` for the
  on-screen button also took it from the remote's Play/Pause key. Before changing a function for
  one caller, list the others.
- **Android 8 misreads `z` followed by `m`**: its vector renderer starts the relative move from the
  last point drawn, not from the start of the closed shape, so the next shape lands elsewhere
  (found on a 2018 TV: the skip-previous icon). Material icons use that form a lot. Start every
  shape with an absolute `M`; `VectorDrawableTest` fails on `z` + `m`.
- **Rows that swap take focus with them**: when a page shows different rows after a change (PIN
  set or removed), ask for focus on the first row again.
- **Focused but not drawn**: a row that gets focus the moment it appears was drawn unfocused,
  because `collectIsFocusedAsState` starts listening only after the focus event has gone by. It
  looked like lost focus; pressing OK on the TV showed the row had it. `SettingsRow` reads its
  focus with `onFocusChanged`. Check what a control does, not only how it looks.
- **Not recording a failure is not a retry policy**: leaving a failed update check unrecorded made
  every return to the home screen ask GitHub again. A failure waits `UpdateSchedule.RETRY_MILLIS`.
- **A restored value is read back by type**: `SharedPreferences` throws `ClassCastException` when a
  key holds another type than the one asked for, and the launcher reads its settings in `onCreate`.
  A backup is outside data: `Backup.decode` checks every entry against `Backup.TYPES`, and the
  preferences are wrapped in `TypeSafePrefs`. Add a new travelling setting to `TYPES`
  (`DisplayTest` lists them).
- **One way into Settings**: the weather question opened the panel by setting `showSettings`
  itself and skipped the PIN. Open Settings only through `openSettingsGuarded`.
