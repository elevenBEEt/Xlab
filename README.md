# Xlab

A personal camera app for one phone (Redmi Note 13 Pro 4G). Film-inspired looks, and HDR and Night
modes that merge RAW bursts on the phone. It has no internet permission.

- `core`: all image math in plain Kotlin, tested without a phone
- `app`: camera, preview, saving and screens
- Looks: `app/src/main/assets/looks/*.properties`. Adding a file adds a look.

Build and check: `./gradlew :core:test :app:testDebugUnitTest :app:lintDebug :app:assembleDebug`
