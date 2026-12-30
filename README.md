<h1 align="center">Xlab</h1>

<p align="center">
  <b>A camera app made for one phone.</b><br>
  Take a natural photo, a RAW file or a merged burst, and give it a film look afterwards. All on the phone.
</p>

<p align="center">
  <img alt="Android 10 and up" src="https://img.shields.io/badge/Android-10_and_up-3a7d44">
  <img alt="Kotlin and C++" src="https://img.shields.io/badge/Kotlin-and_C++-6b4fbb">
  <img alt="No internet permission" src="https://img.shields.io/badge/internet-no_permission-b3541e">
</p>

<p align="center">
  <img src="docs/images/screens.png" width="100%" alt="Four screens of Xlab: the camera with its kinds of photo, a film in the editor, all photos, and the settings">
</p>

<p align="center">
  <a href="#what-it-does">What it does</a> ·
  <a href="#the-looks">Looks</a> ·
  <a href="#how-a-photo-is-made">How a photo is made</a> ·
  <a href="#privacy">Privacy</a> ·
  <a href="#build-it">Build it</a> ·
  <a href="#find-your-way-around">Code</a>
</p>

Xlab is a personal project for the **Redmi Note 13 Pro 4G**. Its colors, noise values and speed are tuned for that phone.
It may start on other 64-bit phones, but nobody has tuned it for them.

What it aims for:

- **Natural photos.** Black stays black, skin looks like skin, and fine detail is not smoothed into mush.
- **Quick to use.** The next photo can be taken while the last one is still being finished.
- **Kind to the phone.** When it gets hot the work slows down. Photos never get smaller or worse because of heat.

## What it does

| Mode | Best for | Sensor frames |
|---|---|---|
| **Normal** | Everyday: the camera chip's own 8 MP picture | 1 |
| **RAW** | A 12 MP DNG for a RAW editor, with a normal photo beside it. Xlab cannot open the DNG itself yet | 1 |
| **HDR** | Bright sky and dark shadows in one picture | 3 to 8, you choose |
| **Night** | Dark places, when you can hold still for a moment | 4 to 15, you choose |
| **Manual** | Your own shutter time, ISO, light and focus | Several, or one when the shutter time is long |

- **A deep editor.** The camera saves a natural picture and keeps a clean original. Edit starts from exactly that: light, color, curves,
  eight colors one by one, color wheels, films and your own presets, sharpness, noise, texture and haze, masks by brush, shape, brightness or color, healing
  and removing, blur like a lens, cut and perspective, and extras. Every step can be undone, holding the photo shows it as it was, and two fingers bring you closer to it. Each result is a new photo, which can be opened again later with all its sliders where they were.
- **Film extras.** Red glow around lamps, light leaks, a border and a printed date. You can turn each of them off.
- **Lock.** Hold a finger on the picture to lock focus and exposure.
- **Faces lit well.** In HDR, Night and Manual, faces are kept from turning out black or white. Skin beside a lamp keeps its color
  even when a face was not found.
- **Warm light stays warm.** In the same three, some of the golden color of lamps is left in the photo, but the skin of a face the app
  found gets only a little of it. This can be turned off. In HDR a lamp's beam still goes over into white. At night a lamp can keep its shape: Night then takes every frame a stop darker.

## The looks

There are 18 films, and each can be tuned: strength, grain and more. Beside them are 12 presets: four warm, four cool and four in black and
white. Your own go under "Mine".

<p align="center">
  <img src="docs/images/looks.jpg" width="720" alt="The same photo of two parrots in all 18 looks: Neutral, eleven after Fuji, three after Kodak, and one each after Leica, Hasselblad and Canon">
</p>

The names say what each look follows. None of these companies made or endorsed this app. Where the looks and the picture come from, and
under which licenses, is in [LOOKS_LICENSES.md](LOOKS_LICENSES.md).

## How a photo is made

```mermaid
flowchart TD
    A[Press the shutter] --> B{Which kind?}
    B -->|Normal, RAW| P[The camera chip's own picture]
    B -->|RAW| R([Sensor file, DNG])
    B -->|HDR, Night, Manual| C[Line up and merge a burst<br>less noise, safer highlights]
    C --> E[Develop<br>color, light, noise, faces]
    P --> G[Sharpen and save]
    E --> G
    G --> H([Finished photo])
    G --> I([Clean original])
    I -. Edit .-> F[Light, color, curves, mixer,<br>film, cut and extras]
    F -.-> N([New photo])
```

The camera keeps the photo and RAW outputs open, so the shutter does not wait for a restart. Each burst takes every frame the reader
already has, then copies those frames and gives the camera buffers back before the merge. The JPEG is written from that picture in one
pass. A kept original is a second JPEG of the same picture, cut to 4:3, written while the finished file is saved.

<details>
<summary><b>Which frames are taken</b></summary>

<br>

- **HDR and Manual** use one short frame, which keeps the highlights, and two or more long ones, which keep the shadows clean
  (`BracketPlan.kt`, `Merge.kt`). Manual takes a single frame when the shutter time is long.
- **HDR** also takes one frame that is two stops darker than the short one. It takes the short one's place only when that is too bright
  for the sensor in more than half a percent of the picture and the darker one saves a good part of it, or a third of a percent of the
  picture (`needsDarker` in `BracketPlan.kt`). Otherwise it is dropped before any work is done.
- **Night** merges up to 15 frames that are all exposed alike (`BurstPlan.kt`). With a lamp in view, and "Keep lamps at night" on, every frame is taken a stop darker so the lamp keeps its shape. Develop brightens the picture back. Deep shade gets a little more grain. The setting can turn this off.
  In nearly no light, with no face in view and the lens close by, two test frames first tell whether the place is far away (`FarFocus.kt`).
- **People** get a shutter of 1/50 s in HDR where there is light enough, as by day in a room, and 1/30 s where it is a bit
  darker (`shutterForPeople` in `BracketPlan.kt`). By lamplight, where the picture needs the light more, nothing changes.
- **In dim places** Xlab looks right after the button is pressed whether the phone and the scene hold still (`Stillness.kt`,
  `Steadiness.kt`). If so it takes frames of 1/10 s, in Night 1/5 s when the phone is propped up. Otherwise they stay short.
- **The sensor's own pattern:** each pixel reads a little too high or too low, the same in every frame, so merging cannot remove it. After
  "Measure sensor noise" in the settings, done with the lens covered, it is taken out of every frame from ISO 800 on. Each photo shows by
  itself how much of it there is (`SensorPattern.kt`).

</details>

<details>
<summary><b>Zoom, lock and Manual</b></summary>

<br>

- **Zoom** in Normal is the camera's own. In HDR, Night and Manual it is cut out of the
  sensor frames before they are merged (`zoomCrop`), so the photo holds real pixels only, 3 MP at 2x, and is finished sooner.
- **Lock** holds focus and exposure where your finger was (`Aim.kt`).
- **Manual:** a chosen shutter time or ISO also decides how bright the photo is, and Xlab adds nothing of its own (`Manual.kt`).

</details>

<details>
<summary><b>Edit, film glow and extras</b></summary>

<br>

- **One table for all colors.** Light, color, film, mixer and curves become one table of 65 steps for each color (`EditColor.kt`). The preview and the
  saved photo use the same one, so what you see is what is saved.
- **What looks around each place comes before the table,** in this order: healed and removed places, Highlights and Shadows, noise, haze, clarity, texture and
  sharpness, masks, lens blur. Then the photo is turned, straightened and gets its vignette (`Worked.kt`). Each step is kept, so moving a slider only
  works out what comes after it.
- **The table goes in this order:** warmth and tint, light, contrast, vibrance and saturation, film, mixer, curves, color wheels. In black and white the mixer comes before the
  film, and decides how bright each color gets.
- **Close up you see the pixels that will be saved.** Only the part on the screen is drawn from the whole original, with the same code and the same
  sharpening as the saved photo (`showCloseUp` in `Redo.kt`). While a slider moves, a smaller copy stands in for it.
- **Nothing is final.** What was changed is written into the copy as one line of numbers (`PhotoEdit.kt`), so it can be opened again. It
  says nothing about the picture.
- **Highlights and Shadows** come first, before the table. They look at how bright it is around each place, so a dark corner gets lighter as a
  whole and the folds in it stay (`LocalLight.kt`, `xlab.cpp`).

- In Edit, bright spots glow red as on real film. How much depends on the look.
- The glow and the light leak are one small map that is added to the picture before the look (`Light.kt`, `xlab.cpp`). Date and border come with it
  (`Extras.kt`).
- The camera adds none of them. Edit makes a new photo from the kept original (`Turn.kt`, `EditScreen.kt`,
  `EditPanels.kt`).
- **Masks** are lists of parts that are added, taken away or crossed (`Masks.kt`). A small copy and the full photo get the same mask.
- **Healing** takes the texture of another place and the light of this one. **Remove** fills a gap with what is around it (`Retouch.kt`). It is worked out
  on a small copy once, so the saved photo gets what was on the screen.
- **Lens blur** has no depth from the camera. What is sharp is drawn by hand (`LensBlur.kt`).

</details>

<details>
<summary><b>Heat</b></summary>

<br>

Heat never makes a photo smaller or takes frames away, in any mode. A phone that is really hot shows a warning, works on photos with
fewer threads on its economical cores, and draws the preview less often (`Heat.kt`, `PhoneState.kt`, `Crew` in `xlab.cpp`). If the
phone itself holds the work to fewer cores, Xlab starts only as many threads as those cores. That hold is a kernel cpuset:
asking for every core again does not get the missing cores back.

</details>

## Privacy

- **No internet permission.** The app cannot send anything anywhere. It asks for the camera, vibration, and finishing photos in the
  background.
- **Faces** are found on the phone, only to light them well. Xlab looks for where they are, never who they are.

## Where your files go

- **Photos:** `Pictures/Xlab`
- **Clean originals:** `Download/Xlab/Originals`, ending in `_Original.jpg.bin`
- **Test files:** `Download/Xlab`, ending in `_TEST.dng.bin`

```
XLAB_20261225_064056_123_Photo_Normal.jpg
```

A name says when, how and with which look the photo was taken. Galleries show picture files from every folder, so originals and test
files end in `.bin`. Remove that ending to open them.

**Test mode** (Settings, Testing) writes how each photo was taken into its EXIF comment. HDR, Night and Manual photos made from sensor
frames also get a test file: the merged sensor data at a sixteenth of the size. The live picture then also shows face boxes, whether
HDR replaced the short frame, and the noise numbers. Think of the files before you share them.

## Build it

You need the Android SDK with the NDK version named in [`app/build.gradle.kts`](app/build.gradle.kts).

```sh
# test, check and build
./gradlew :core:test :app:testDebugUnitTest :app:lintDebug :app:assembleRelease

# sign
tools/sign.sh xlab.apk
```

Install the release build. Android runs debug builds many times slower.

<details>
<summary><b>About the signing key</b></summary>

<br>

- The key is not in this repository and never may be. `tools/sign.sh` reads it from `~/.xlab-key` (`xlab.p12` and `password.txt`), and
  accepts only this app's own key. For a build of your own, sign with your own key.
- Up to version 0.22 the key was in here for everyone to see. `app/key-history.bin` is the old key's signature under the new one, so
  newer versions install over those, and a phone that has one of them refuses anything signed with the old key. It holds no secret.

</details>

## Find your way around

- [`core`](core/src/main/kotlin/com/xlab/core): all image math, tested without a phone
- [`core/src/main/cpp`](core/src/main/cpp): the heavy parts again in C++, for speed. `NativeTest` compares them with the Kotlin versions
- [`app`](app/src/main/java/com/xlab/camera): camera, preview, saving and screens
- [`app/src/main/assets/looks`](app/src/main/assets/looks): the looks. Adding a `.properties` file adds a look
- [`tools`](tools): signing, measuring noise, making the look tables and the screens above, checking that planted bugs still fail the tests
- [`docs/INVARIANTS.md`](docs/INVARIANTS.md): the rules that must not move
- [`docs/measurements.md`](docs/measurements.md): what was measured, with which script and how well

## Licenses

The Fuji tables are [CC BY-NC-SA 4.0](https://creativecommons.org/licenses/by-nc-sa/4.0/): name the source, share alike, and do not sell
them. Everything borrowed is listed in [LOOKS_LICENSES.md](LOOKS_LICENSES.md).
