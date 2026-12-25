# Xlab

A personal camera app for one phone (Redmi Note 13 Pro 4G). Film-inspired looks, and HDR, Night and
Manual modes that merge RAW bursts on the phone. It has no internet permission.

- `core`: all image math, tested without a phone. The heavy parts run in C++ (`core/src/main/cpp`); the Kotlin
  versions are the reference that `NativeTest` compares them with
- `app`: camera, preview, saving and screens
- Looks: `app/src/main/assets/looks/*.properties`. Adding a file adds a look.
  Sources and licenses: `LOOKS_LICENSES.md`

What was measured, with which script and how well: `docs/measurements.md`.

Build and check: `./gradlew :core:test :app:testDebugUnitTest :app:lintDebug :app:assembleRelease`

Install the release build. Android runs debug builds many times slower.

Sign it with `tools/sign.sh xlab.apk`. The key is not in this repository and never may be: the script reads it from `~/.xlab-key`
(`xlab.p12` and `password.txt`). Up to version 0.22 the key was in here for everyone to see. `app/key-history.bin` is the old key's
signature under the new one, so newer versions install over those, and a phone that has one of them refuses anything signed
with the old key. It holds no secret.

File names say when, how and with which look: `XLAB_20261225_064056_123_HDR_Fuji-Velvia.jpg`.

Photo, HDR and Manual are made from one short sensor frame, which keeps the highlights, and two or more long ones, which keep the
shadows clean (`BracketPlan.kt`, `Merge.kt`). "Fast 8 MP" is the exception, and low memory or the flash switch Photo mode to it by
itself. Manual takes a single frame when the shutter time is long. Night merges up to 15 frames that
are all exposed alike, so nothing protects bright lamps there yet (`BurstPlan.kt`).

In dim places Xlab looks right after the button is pressed whether the phone and the scene hold still (`Stillness.kt`,
`Steadiness.kt`), and then takes frames of 1/10 s, in Night 1/5 s when the phone is propped up. Otherwise they stay short.

HDR also takes one frame that is two stops darker than the short one. It takes the short one's place only when that is too bright for
the sensor in more than half a percent of the picture and the darker one is not (`leftOut` in `BracketPlan.kt`). Otherwise it is
dropped before any work is done.

A zoomed photo is cut out of the sensor frames before they are merged (`zoomCrop`), so it holds real pixels only, 3 MP at 2x, and is
finished sooner. Holding a finger on the picture locks focus and exposure (`Aim.kt`). In Manual mode a chosen shutter time or ISO
also decides how bright the photo is, and Xlab adds nothing of its own (`Manual.kt`).

Bright spots glow red as on real film, how much depends on the look. The glow and the light leak are one small map that is added to
the picture before the look (`Light.kt`). Date and border come with it (`Extras.kt`). The kept original has none of them, so Edit can
make a new photo from it with another film, brightness, cut or angle (`Turn.kt`, `EditScreen.kt`).

Heat never makes a photo smaller or takes frames away, in any mode. A phone that is really hot shows a warning, works on
photos with fewer threads on its economical cores, and draws the preview less often (`Heat.kt`, `PhoneState.kt`, `Crew` in
`xlab.cpp`).

Test mode (Settings, Testing) writes how each photo was taken into its EXIF comment. HDR and Night also save the
merged sensor data at a sixteenth of the size, as `..._TEST.dng.bin` in Download/Xlab.

Originals are kept in Download/Xlab/Originals as `..._Original.jpg.bin`. Galleries show picture files from every folder,
so these two kinds end in `.bin`. Remove that ending to open them.
