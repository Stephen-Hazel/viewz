# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

# Workflow Rules
- **PLAN FIRST:** Before modifying any code, you must create a detailed implementation plan (`PLAN.md` or within the chat).
- **NO CODING:** Do not generate code, edit files, or run commands until I approve your plan.
- **STRUCTURE:** Plans must include: 1) Files to be edited, 2) Specific changes, 3) Potential risks, 4) Testing steps [1, 5, 11].
- **CLAUDE CODE:** If a task involves multiple files or ambiguity, initiate Plan Mode (Shift+Tab) [1, 14].

## What This App Is

viewz (app id `app.shaz.viewz`) is a personal Android slideshow of every
`.jpg`/`.jpeg`/`.mp4` in `Movies/viewz` (and its non-hidden subdirs).  It
opens on the list, with a `shuf` checkbox and the `sec` box on top.  Tap a
row to play full screen from there.  A jpg stays up `sec` seconds; an mp4
plays to its end with sound and no controls.  Full screen taps: middle
third (or back) = back to the list, right third = next jpg / video +1 sec
(past the end = next file), left third = prev jpg / video -1 sec (before
the start = prev file).  Wraps both ways.  It's built the same way as
tunez (`../tunez`).

## Build Commands

```bash
./gradlew assembleDebug          # Build debug APK
./gradlew installDebug           # Build and install on connected device
```

There's no system JDK: use the one gradle downloaded,
`JAVA_HOME=~/.gradle/jdks/jetbrains_s_r_o_-21-amd64-linux.2`.
adb is `~/Android/Sdk/platform-tools/adb`.  minSdk is 28 (`ImageDecoder`
handles the jpg EXIF rotation).

## Architecture

| file | role |
|---|---|
| `MainActivity.kt` | everything: top bar, list/order, `show ()` of `list [pos]`, the jpg timer, `MediaPlayer` on a `TextureView`, taps |
| `Store.kt` | the picked folder via the Storage Access Framework (cut down from tunez's `SongStore.kt`), plus `readText`/`writeText` for `done.txt` |

- **Folder access:** no storage permissions.  First run makes
  `Movies/viewz` (android 11+) and opens the folder picker there; the
  grant is persisted and its tree uri kept in prefs (`tree`).
- **State:** prefs `"prf"` - `shuf`, `sec` (default 5; empty or 0 = 5),
  `tree`.  The order is sorted by path, or shuffled once when shuf is on.
  Toggling shuf rebuilds the order and starts over at its first item.
- **done.txt** (in `Movies/viewz`, one path per line): a file goes in
  only when it *finishes* (jpg sat its full sec, video hit its end -
  `finished ()`); tap skips don't count.  Done files stay in the list
  (dimmed) till the app exits; `load ()` leaves them out on the next
  start.  When the whole list is done, done.txt is emptied n a new round
  starts (also at startup if everything's done).
- **Showing:** jpgs are decoded off the main thread at no bigger than the
  screen, and `fitCenter` grows the small ones to fill it.  Videos get
  their `TextureView` sized to fit (`fitVid`).  `gen` bumps on every
  `show ()` so stale decode/player callbacks are ignored; a file that
  won't open is skipped.
- **Lifecycle:** `onPause` stops the timer and pauses the video,
  `onResume` carries on.  No background service.
