# Xlab

A personal camera app for one phone (Redmi Note 13 Pro 4G). Film-inspired looks, and HDR and Night
modes that merge RAW bursts on the phone. It has no internet permission.

- `core`: all image math, tested without a phone. The heavy parts run in C++ (`core/src/main/cpp`); the Kotlin
  versions are the reference that `NativeTest` compares them with
- `app`: camera, preview, saving and screens
- Looks: `app/src/main/assets/looks/*.properties`. Adding a file adds a look.
  Sources and licenses: `LOOKS_LICENSES.md`

Build and check: `./gradlew :core:test :app:testDebugUnitTest :app:lintDebug :app:assembleRelease`

Install the release build. Android runs debug builds many times slower.
