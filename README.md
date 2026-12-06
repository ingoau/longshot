<img src="assets/icon.svg" width="64" height="64" alt="">

# Longshot

A camera remote for Pebble watches that works with any Android camera app.

Longshot has two parts:

- **`android/`**: an Android app (Kotlin, Jetpack Compose). Its accessibility service presses the shutter in whichever camera app you use and streams preview screenshots to the watch. It needs only the accessibility permission: no root and no Shizuku.
- **`pebble/`**: a Pebble watch app (C, Pebble SDK). It shows the preview, takes photos, runs the self-timer, and lets you switch camera apps.

The two halves talk over AppMessages through the Core Devices Pebble app, using **PebbleKit Android 2** (`io.rebble.pebblekit2:client`). The watch app UUID is fixed:
`1192de13-2a74-4b32-b8de-08fe02557416`.

## How it works

**Shutter.** Each camera app gets a profile, and each press tries these methods in order:

1. Click an accessibility node whose resource ID or description looks like a shutter (`shutter`, `capture`, "take photo", ...).
2. Tap the position you calibrated for this camera app.
3. Send the headset-hook key (Android 12+).

Under Advanced you can force a single method. The watch is told whether the press worked, and it vibrates only on a confirmed press.

**Preview.** Longshot builds each frame like this:

1. Take a screenshot with `AccessibilityService.takeScreenshot()`.
2. Crop it to the preview region. Auto mode uses the largest SurfaceView/TextureView-like node; custom mode uses a rectangle you drew.
3. Rotate it upright for the watch, based on the phone's physical orientation.
4. Fit it to the watch's resolution.
5. Apply the contrast setting.
6. Encode it. B&W watches (aplite, diorite, flint) get 1-bit Atkinson dithering. Colour watches (basalt, chalk, emery, gabbro) get Pebble 64-colour, or 1-bit when **Fast preview** is on.
7. RLE-compress it and send it in AppMessage chunks.

The phone sends the next frame only after the watch acks the previous one, so there is no fixed frame rate.

**Safety.** This is always on. Longshot never captures or taps unless the active profile's camera app is in the foreground, the screen is on, and the camera is usable. If any of these is false, it pauses and tells the watch why.

**Linking.** When a camera app with **Link watch app** on comes to the front, the watch app opens. When the camera app leaves, the watch app closes, but only if Longshot opened it. Both directions are debounced by about 1.5 s, so a brief dialog or share sheet doesn't trigger them.

If you open the watch app yourself and **Watch can launch camera** is on, the phone opens the default (or last-used) camera app. On a locked phone it uses the secure lock-screen camera intent. A "who started this session" flag keeps the two directions from triggering each other in a loop.

### Watch app

- **Idle screen:** the camera app's name, a "press Up to preview" hint, and status or error messages.
- **Default buttons:**

  | Button | Short press | Long press |
  | --- | --- | --- |
  | Up | Preview (one frame) | Toggle live preview |
  | Select | Shutter | Self-timer picker |
  | Down | Menu | (none) |

  Back returns from the preview to the idle screen, then exits. You can change the mapping on the phone, and it is pushed to the watch when the app connects.
- **Menu:** the order comes from the phone, and you can hide items. Items are Self-timer (Off/3s/10s), Live preview, each custom tap action, Contrast, Review last shot, and Switch camera app.
- **Self-timer:** applies to every shutter press, whichever button it is mapped to. A badge shows while the timer is on. During the countdown the watch gives a short vibe each second and a long vibe on the final second. Select cancels the countdown.
- **Review:** after a capture, the watch shows one review frame for 2 or 5 s. You can also turn this off.
- **Round displays:** on chalk and gabbro, frames fill the whole screen and overlays are inset from the edge.

## Setup

1. **Install the Pebble app.** Install the Core Devices Pebble app and pair your watch.
2. **Install the watch app.** Get `longshot.pbw` from a GitHub Release (or the `longshot-pbw` CI artifact) and open it on your phone with the Pebble app, which installs it on the watch.
3. **Install the Android app.** Get `longshot-<version>.apk` from a Release (or a CI artifact) and install it.
4. **Turn on the accessibility service.** In Longshot, go to **Status → Open accessibility settings** and turn on **Longshot camera remote**.
   - **Android 13+ sideloading:** Android marks accessibility as a *restricted setting* for apps installed outside an app store, so the toggle is greyed out. To allow it:
     1. Open **Settings → Apps → Longshot**. You can also use the **Open App info** button on Longshot's Status screen.
     2. Tap the **⋮** menu and choose **Allow restricted settings**, then confirm.
     3. Turn the service on.

     On some phones the menu item only appears after you have tried to enable the service once.
5. **Allow the battery optimisation exemption** from the Status screen. This keeps the watch link responsive.
6. **Add your camera app** under **Cameras**. Detected camera apps are listed first.
   - Optionally, use **Calibrate shutter**. This opens the camera with an overlay; tap where the shutter is, then use **Test**.
   - Optionally, add custom tap actions (e.g. "switch lens") and set a custom preview region.

## Building

### Android

You need JDK 17+ and the Android SDK (`ANDROID_HOME`). Gradle 9.7 is fetched by the wrapper.

```sh
cd android
./gradlew assembleDebug testDebugUnitTest      # app/build/outputs/apk/debug/
```

A signed release build reads the keystore from environment variables. Without them, the release APK is unsigned.

```sh
export ANDROID_KEYSTORE_PATH=/path/to/longshot-release.p12
export ANDROID_KEYSTORE_PASSWORD=... ANDROID_KEY_ALIAS=longshot ANDROID_KEY_PASSWORD=...
./gradlew assembleRelease
```

### Pebble

You need the Core Devices `pebble-tool`, plus Node.js for the SDK's JS dependencies:

```sh
uv tool install pebble-tool
pebble sdk install latest
cd pebble
pebble build                                   # build/pebble.pbw
pebble install --emulator basalt               # or --phone <ip>
```

The app targets aplite, basalt, chalk, diorite, emery, flint and gabbro.

## CI

- **`.github/workflows/android.yml`** runs on every push and PR. It builds the debug APK, runs the unit tests, and uploads the APK as an artifact.
  - On pushes to `main` and on `v*` tags, it also builds a **signed release APK**. CI decodes the keystore from secrets, checks the signature with `apksigner`, and uploads the APK as an artifact. On tags, it attaches the APK to the GitHub Release.
- **`.github/workflows/pebble.yml`** runs on every push and PR. It installs `pebble-tool` and the latest SDK, runs `pebble build`, and uploads `longshot.pbw`. On tags, it attaches the `.pbw` to the Release.

The release build needs these repository secrets:

| Secret | Contents |
| --- | --- |
| `ANDROID_KEYSTORE_BASE64` | base64 of the PKCS12 release keystore |
| `ANDROID_KEYSTORE_PASSWORD` | keystore password |
| `ANDROID_KEY_ALIAS` | `longshot` |
| `ANDROID_KEY_PASSWORD` | key password (the same as the store password for PKCS12) |

To cut a release, push a tag: `git tag v1.0.0 && git push origin v1.0.0`.

## Protocol

The message keys are in `pebble/package.json`, and the constants are in `pebble/src/c/longshot.h` and `android/.../pebble/Protocol.kt`. Keep these in sync.

- **Watch → phone:** `HELLO` (screen size, colour, round, inbox size, platform), `REQ_FRAME`, `FRAME_ACK`, `SHUTTER`, `TAP`, `STOP`, `CONTRAST`, `SWITCH`, `REVIEW_LAST`.
- **Phone → watch:** `CONFIG` (button mapping, menu, tap action names, profiles, flags), `FRAME` chunks, `STATUS`, `RESULT`.

Frames use a PackBits-style RLE:

| Control byte `c` | Meaning |
| --- | --- |
| `c < 128` | `c + 1` literal bytes follow |
| `c >= 128` | the next byte repeats `c - 125` times |

1-bit rows are LSB-first with 1 = white. 8-bit pixels are `GColor8` (`0b11rrggbb`).
