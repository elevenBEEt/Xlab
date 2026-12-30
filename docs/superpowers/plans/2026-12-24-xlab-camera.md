# Xlab Camera Implementation Plan

> **Old.** Kept to show how Xlab began. Since 30 December 2026 it has another aim: a normal camera app with full control and a deep editor. See
> [README.md](../../../README.md) and [CLAUDE.md](../../../CLAUDE.md).

> **For agentic workers:** REQUIRED SUB-SKILL: superpowers:executing-plans (recommended: tasks depend tightly on each other and two gates need your photos) or superpowers:subagent-driven-development. Steps use checkbox (`- [ ]`) syntax.

**Goal:** a personal camera app for your Redmi Note 13 Pro 4G that puts photo quality first, with film looks and a night mode.

**Architecture:** Camera2 drives the main back camera. A pure-Kotlin `core` module holds all image math and is tested in this cloud session; the `app` module handles camera, GPU and screen. Night mode merges a RAW burst.

**Tech Stack:** Kotlin, Jetpack Compose (BOM 2026.12.00), activity-compose 1.13.1, lifecycle 2.11.1, exifinterface 1.4.2, Camera2, OpenGL ES 3.1, Android Gradle Plugin 9.5.3 (built-in Kotlin), JDK 21, JUnit 4.

---

## Part 1: Design

### Context
Your stock camera is mostly fine in bright light. It over-sharpens greenery, crushes shadows, and fails in near darkness: your dawn photo is badly shaken and ghosted. You want better images from your own phone, with Fujifilm, Kodak and other film-style color. The repository has only a README.

### What we know about the phone
23117RA68G, Helio G99 (MT6789), Mali-G57, 8 GB RAM, Android 16. Back camera: Level 3, RAW, manual sensor, manual post-processing, burst, optical stabilization. Camera2 API Probe lists photo sizes up to 3264×2448 (8 MP), but CameraX Info reports the back camera as 12.5 MP. Task 2 settles which formats give 12.5 MP.

### Scope
- **In:** main back camera, live film looks, high-quality photo, night mode, keeping originals, tuning to your phone.
- **Out:** front camera, ultrawide, macro, video, app store, iPhone, AI denoiser (see Later).

### Priorities and assumption
Quality over speed. **I am assuming** the shutter stays responsive and processing happens in the background: a day photo saved within 3 s, a night photo within 10 s. Say if you would rather wait longer for more quality.

### Approaches considered
| Approach | Trade-off | Verdict |
|---|---|---|
| CameraX, looks on the phone's JPEG (earlier plan) | Least work; little control over sharpening, RAW bursts awkward | Replaced |
| **Camera2: processed frames by day, RAW burst at night** | More code, full control where it matters | **Chosen** |
| Develop RAW for every photo | Most control, but must beat the phone's processing everywhere | Decided at Gate 1 |

The switch from CameraX is my call, made because quality and night mode are now the priorities.

### Honest risks
- The phone offers no HDR or Night extensions to outside apps (CameraX Info 1.3.0, both cameras). HDR is therefore our own: merge a short-exposure RAW burst with the Task 13 merge and lift the shadows, built in Task 14b. It may not match the stock camera. Task 2 still checks for an HDR scene mode.
- Beating stock night mode is not guaranteed. Gate 2 decides whether our night mode ships.
- Night processing in Kotlin may be too slow on this chip. Task 14 measures it.
- A film look is an approximation, not the maker's own color science.
- Wipe the lens before comparison shots; the lamp streaks in your gas station photos look like a smear.

## Global Constraints
- minSdk 29, targetSdk 36, compileSdk 37. Package `com.xlab.camera`.
- Main back camera only (camera ID `"0"`).
- No network permission in the app.
- Look files: `app/src/main/assets/looks/<id>.properties` plus optional `.cube`. Adding a look needs no code.
- Color tables only with a license that allows this use, recorded in `LOOKS_LICENSES.md`; otherwise we make our own.
- Your photos are never committed to the repository; tests use generated images.
- One final JPEG encode per photo, quality 97.
- Work on branch `claude/nice-allen-cc9u9p`; commit and push after each task; no pull request.

## Review Focus
1. Phone held sideways or upside down → saved photo is upright (Task 8).
2. Shutter pressed many times quickly → at most 3 photos in processing, button disables, no crash (Task 9).
3. App closed or storage full while saving → no half-written photo in the gallery, a message on failure (Task 9).
4. Phone does not report a shading map or dynamic black level → night photo still develops (Task 12).
5. Camera permission denied or camera taken by another app → explanation and retry, no black screen (Task 4).

## File structure
```
core/src/main/kotlin/com/xlab/core/
  look/   CubeLut.kt, Look.kt, ColorPipeline.kt
  raw/    RawFrame.kt, Develop.kt, Demosaic.kt
  night/  BurstPlan.kt, Align.kt, Merge.kt, Denoise.kt
app/src/main/java/com/xlab/camera/
  camera/ CameraController.kt, DeviceReport.kt, StillCapture.kt, BurstCapture.kt
  render/ LookRenderer.kt, shaders.kt
  save/   PhotoSaver.kt, ProcessingQueue.kt
  ui/     MainScreen.kt, DeviceScreen.kt, EditScreen.kt
app/src/main/assets/looks/
```

---

## Part 2: Tasks

Test command for `core`: `./gradlew :core:test`. Build command: `./gradlew :core:test :app:lintDebug :app:assembleDebug`, expected `BUILD SUCCESSFUL`. Every task ends with a commit and push.

### Phase 0: Foundation

#### Task 1: Project that builds an installable app
**Files:** `settings.gradle.kts`, `build.gradle.kts`, `gradle/libs.versions.toml`, wrapper, `core/`, `app/`, `app/debug.keystore`, `.gitignore`, `docs/superpowers/specs/2026-12-24-xlab-camera-design.md` (Part 1), `docs/superpowers/plans/2026-12-24-xlab-camera.md` (this file).

- [ ] Save the design and plan documents, commit.
- [ ] Install Android command-line tools, platform 37 and build tools in the container.
- [ ] Create both modules; wrapper uses the Gradle version required by the AGP 9.5 release notes.
- [ ] Sign debug builds with the committed key, so updates install over old ones.
- [ ] Add a crash and diagnostics log kept on the phone, with a "Share log" button (this session cannot see your phone).
- [ ] Run the build command. Send you `app-debug.apk`; you confirm it opens.

### Phase 1: Prove what the camera gives us

#### Task 2: Device report
**Produces:** `fun buildDeviceReport(c: CameraCharacteristics): String`; `DeviceScreen` with a "Share" button.
The report lists: normal and high-resolution output sizes for JPEG, YUV_420_888 and RAW_SENSOR; edge, noise reduction and tonemap modes; exposure and ISO ranges; black and white levels; CFA pattern; `lensShadingApplied`; supported camera extensions (HDR, Night) and scene modes. If the phone offers HDR or Night extensions, Task 4's "Compare" also saves a shot with each.

- [ ] Implement, build, send APK. You share the report back.

#### Task 3: Burst planning (pure math)
**Produces:** `data class BurstPlan(val exposureNs: Long, val iso: Int, val frames: Int)`; `fun planBurst(meteredExposureNs: Long, meteredIso: Int, minIso: Int, maxIso: Int, maxExposureNs: Long = 33_333_333L, baseFrames: Int = 10, maxFrames: Int = 15): BurstPlan`

- [ ] Write failing tests:
```kotlin
@Test fun dimSceneShortensExposureAndRaisesIso() =
    assertEquals(BurstPlan(33_333_333, 2400, 10), planBurst(100_000_000, 800, 50, 6400))
@Test fun brightSceneKeepsMetering() =
    assertEquals(BurstPlan(5_000_000, 100, 10), planBurst(5_000_000, 100, 50, 6400))
@Test fun veryDarkClampsIsoAndTakesMoreFrames() =
    assertEquals(BurstPlan(33_333_333, 6400, 15), planBurst(500_000_000, 3200, 50, 6400))
```
- [ ] Run (fail), implement, run (pass), commit.

#### Task 4: Preview and capture experiments
**Produces:** `class CameraController(context)` with `open(preview: Surface)`, `close()`, `val state: StateFlow<CameraState>` (`Opening`, `Ready`, `Denied`, `Error(message)`); `StillCapture.captureYuv(): Image`; `BurstCapture.capture(plan: BurstPlan): List<Pair<Image, TotalCaptureResult>>`.

- [ ] Full-screen preview at 4:3; handle permission denial and camera errors with a retry button.
- [ ] "Compare" button saves one scene as: (a) JPEG with phone defaults, (b) full-size YUV with edge enhancement off and high-quality noise reduction, (c) RAW as DNG. Unsupported modes fall back to FAST and are named in the file.
- [ ] "Record burst" button saves a planned RAW burst: a 1536×1536 center crop of each frame plus a `meta.properties` (black level, white level, WB gains, color matrix, noise profile, shading map, exposure, ISO), zipped to Downloads.
- [ ] Manual check on your phone: preview, both buttons, deny and re-allow permission.

#### Gate 1: your photos decide
Before recording bursts, test that a file of burst size (about 25-50 MB) can be fetched from Google Drive into this session. The connector returns file contents directly, so large files may fail; if so, shrink the crop or split the zip.
You shoot with "Compare" and your stock camera: greenery, a person, a backlit scene, indoor, night. You record 3 night bursts (one with a moving person) and share them through Google Drive.
Decide together:
- **Day source:** processed frames (default) or developing RAW. RAW wins only if you prefer it on most scenes.
- **Sharpening:** off or fast.
- **Resolution:** whether RAW or a high-resolution mode gives more than 8 MP.
If RAW wins for day, I write an extra task reusing Task 12 on single frames before Phase 2.

### Phase 2: Film looks

#### Task 5: Color tables and look files
**Produces:** `class CubeLut(val size: Int, val data: FloatArray)` with `fun sample(r: Float, g: Float, b: Float, out: FloatArray)`, `CubeLut.parse(text: String)`, `CubeLut.identity(size: Int)`; `data class Look(id, name, lutFile: String?, strength, contrast, saturation, warmth, grain, grainSize, vignette, sharpen)`; `fun parseLook(id: String, text: String): Look` (properties format).

- [ ] Write failing tests:
```kotlin
@Test fun identityLeavesColorUnchanged() {
    val o = FloatArray(3); CubeLut.identity(17).sample(0.2f, 0.55f, 0.9f, o)
    assertArrayEquals(floatArrayOf(0.2f, 0.55f, 0.9f), o, 1e-4f)
}
@Test fun truncatedCubeFileIsRejected() {
    assertThrows(IllegalArgumentException::class.java) { CubeLut.parse("LUT_3D_SIZE 2\n0 0 0\n") }
}
@Test fun missingSettingsAreNeutral() {
    val l = parseLook("x", "name=X")
    assertEquals(1f, l.strength); assertEquals(0f, l.grain); assertEquals(1f, l.contrast)
}
```
- [ ] Run (fail), implement trilinear sampling, run (pass), commit.

#### Task 6: Reference color pipeline
**Produces:** `fun applyLook(rgb: FloatArray, look: Look, lut: CubeLut?, u: Float, v: Float)` (order: warmth, contrast, saturation, table by strength, vignette; grain and sharpen are image-space).

- [ ] Tests: a neutral look changes nothing (±1e-4); strength 0 ignores the table; saturation 0 gives r=g=b; vignette leaves the center unchanged and darkens a corner; output stays within 0..1.
- [ ] Run (fail), implement, run (pass), commit.

#### Task 7: GPU renderer and live preview
**Consumes:** `Look`, `CubeLut`. **Produces:** `class LookRenderer` with `setLook(look: Look, lut: CubeLut?)`, `drawPreview(texture: SurfaceTexture)`, `renderStill(y: ByteBuffer, u: ByteBuffer, v: ByteBuffer, width: Int, height: Int, rotation: Int): Bitmap`, `selfTest(): Float`.

- [ ] One shader for preview and stills, 3D texture for the table, high precision, dithering to avoid banding, grain scaled to image size so preview and photo match.
- [ ] `selfTest()` renders a test pattern and returns the largest difference from `applyLook`; the "My phone" screen shows it. Pass: ≤ 2/255.
- [ ] Manual check: preview stays at 30 fps with grain on.

#### Task 8: Save photos
**Produces:** `fun uprightRotation(sensorOrientation: Int, deviceDegrees: Int): Int`; `PhotoSaver.save(bitmap: Bitmap, meta: ShotMeta): Uri`; `data class ShotMeta(timeMillis: Long, lookId: String, exposureNs: Long, iso: Int)`.

- [ ] Test (pure function, in `core`): `uprightRotation(90, 0) == 90`, `(90, 90) == 180`, `(90, 270) == 0`.
- [ ] Save through MediaStore as pending, publish only when complete; write EXIF; delete on failure.
- [ ] Manual check: all four orientations.

### Phase 3: Shooting experience

#### Task 9: Background queue
**Produces:** `class ProcessingQueue(maxPending: Int = 3)` with `fun offer(job: suspend () -> Unit): Boolean`, `val pending: StateFlow<Int>`. Runs as a foreground service while jobs exist.

- [ ] Tests (queue logic in `core`): fourth `offer` returns false; a failing job does not stop the next; jobs finish in order.
- [ ] Manual check: press the shutter 10 times quickly; close the app during saving.

#### Task 10: Controls, originals and interface
- [ ] Look strip with swipe, shutter, tap to focus and meter, exposure slider, flash, level line, volume-button shutter, last-photo thumbnail. Design with the frontend-design skill: dark, few controls, viewfinder first.
- [ ] Keep the untouched original (on by default); `EditScreen` re-applies any look to it.
- [ ] Manual check on your phone.

#### Task 10b: Settings page
Clean modern style, no classic-camera imitation. The viewfinder stays uncluttered; everything adjustable lives in one searchable Settings page.
**Files:** `app/src/main/java/com/xlab/camera/ui/SettingsScreen.kt`, `core/src/main/kotlin/com/xlab/core/settings/Settings.kt`.
**Produces:** `data class Settings(...)` with a default for every field, `fun Settings.toProperties(): String`, `fun parseSettings(text: String): Settings`.

- **Photo:** aspect ratio, resolution (only what the phone offers), JPEG quality (default 97), keep original, save RAW.
- **Processing:** sharpening, noise reduction, HDR strength, night frame count, maximum exposure per frame.
- **Looks:** default look, order, hide, and per-look strength, contrast, saturation, warmth, grain, vignette; duplicate a look to make your own; reset.
- **Shooting:** grid, level, volume button action, shutter sound, timer, remember last look and flash.
- **Screen:** which buttons appear on the viewfinder, left or right handed layout.
- **App:** export and import settings, share log, reset all.

- [ ] Tests: defaults survive a save and load; an unknown key is ignored; an out-of-range or unreadable value falls back to its default.
- [ ] Manual check: every setting visibly takes effect.

#### Task 11: Starting looks
Besides film stocks, includes looks inspired by digital camera makers' color (Fuji: Classic Chrome, Velvia and Astia inspired; Leica; Hasselblad; Canon; tuned by eye unless matching pairs become available; named after the brands since the app is for you only). They are approximations, applied after the phone correction of Task 16 so each starts from the same neutral base. Where you can provide same-scene photos from a real camera and this phone, the look is fitted to those pairs; otherwise it is tuned by eye from published sample images.
- [ ] Starting set: the six camera looks above (three Fuji, Leica, Hasselblad, Canon), two Kodak film-inspired looks, black and white, and neutral.
- [ ] Record table sources and licenses. Test: every file in `assets/looks` parses.
- [ ] You pick which to keep, change or add.

### Phase 4: Night mode

#### Task 12: Develop a RAW frame
**Produces:** `class RawFrame(val width: Int, val height: Int, val data: ShortArray, val cfa: Cfa)`; `data class RawMeta(blackLevel: FloatArray, whiteLevel: Int, wbGains: FloatArray, colorMatrix: FloatArray, shading: ShadingMap?, noiseS: Float, noiseO: Float)`; `class BayerImage(width, height, data: FloatArray, cfa)`; `class RgbImage(width, height, data: FloatArray)`; `fun linearize(f: RawFrame, m: RawMeta): BayerImage`; `fun demosaic(b: BayerImage): RgbImage` (Malvar-He-Cutler); `fun develop(b: BayerImage, m: RawMeta, toneStrength: Float = 1f): RgbImage`.

- [ ] Write failing tests: a flat RGGB mosaic with R=0.5, G=0.25, B=0.125 demosaics to that color in the interior (±0.002); all four CFA orders give the same result; `shading = null` develops without error; the tone curve maps 0→0, 1→1, never decreases, and lifts 0.05.
- [ ] Run (fail), implement, run (pass), commit.

#### Task 13: Align and merge
**Produces:** `fun grayHalf(f: RawFrame): GrayImage`; `fun pickReference(frames: List<GrayImage>): Int` (sharpest of the first 3); `fun align(ref: GrayImage, alt: GrayImage, tile: Int = 16, levels: Int = 4, search: Int = 4): MotionField` where `alt(x+dx, y+dy) ≈ ref(x, y)`; `fun merge(frames: List<BayerImage>, ref: Int, motion: List<MotionField>, noiseS: Float, noiseO: Float): BayerImage`.

- [ ] Write failing tests on generated images with a fixed random seed:
```kotlin
@Test fun alignFindsKnownShift() {   // alt is ref moved by (+3, -2)
    val m = align(texture(256, 256), shifted(texture(256, 256), 3, -2))
    assertEquals(3, m.dx(4, 4)); assertEquals(-2, m.dy(4, 4))
}
@Test fun eightFramesCutNoise() {    // theory 2.83x
    val out = mergeAligned(noisyFlat(frames = 8, level = 0.2f))
    assertTrue(std(out) < std(noisyFlat(1, 0.2f)[0]) / 2.3f)
}
@Test fun movingSquareLeavesNoGhost() {
    val burst = movingSquare(frames = 8, step = 12)
    val out = mergeAligned(burst)
    assertTrue(maxBlockError(out, burst[0], block = 8) < 0.03f)
}
```
- [ ] Run (fail). Implement: coarse-to-fine tile search; overlapping tiles blended with a raised-cosine window; each tile's weight falls when its difference exceeds what the noise model predicts. Shifts are whole Bayer quads.
- [ ] Run (pass). Then run on your recorded bursts and send you side-by-side crops. Commit.

#### Task 14: Denoise and speed
**Produces:** `fun denoise(img: RgbImage, noiseS: Float, noiseO: Float, mergedFrames: Float): RgbImage`; `fun processNight(frames: List<RawFrame>, meta: RawMeta): RgbImage`.

- [ ] Stronger color-noise than detail-noise smoothing, scaled by the noise left after merging.
- [ ] Tests: flat noisy patch gets less noisy by at least 2×; a sharp black/white edge keeps at least 90% of its contrast.
- [ ] Spread work across cores; process in tiles to limit memory. Measure on your phone.
- [ ] If over 10 s, port `merge` and `denoise` to GPU compute shaders, checked against the Kotlin output (≤ 2/255).

#### Task 14b: HDR (done before night mode in the app)
**Consumes:** Task 13 merge, Task 14 denoise. **Produces:** `fun planHdrBurst(meteredExposureNs: Long, meteredIso: Int, clippedFraction: Float): BurstPlan`; `fun toneMapLocal(img: RgbImage, strength: Float): RgbImage`.

- [ ] Underexpose by up to 2 stops according to how much of the scene is clipped; merge; brighten shadows locally.
- [ ] Tests: more clipping never gives a longer exposure; a flat image stays flat; a dark-to-bright step keeps its order with no halo (no overshoot above 1% of the step).
- [ ] Quality bar, judged on your phone against the stock camera: sky keeps cloud detail, faces and shade are readable, no halos around trees or roofs, no grey "HDR look", no visible ghosts on walking people. It ships only when you are happy with it.

#### Task 15: Night mode in the app
- [ ] Moon button; "hold still" progress; capture → queue → `processNight` → look → save, with the sharpest single frame as the original.
- [ ] Manual check: dawn or night street, moving person, lamps in frame.

#### Gate 2: does night mode earn its place?
Same scenes, our night mode against your stock night mode, handheld. It stays if you prefer ours, or find it equal and like its look more. Otherwise we tune once and compare again, or drop it.

### Phase 5: Tune to your phone

#### Task 16: Phone correction and look tuning
- [ ] You shoot: white or grey sheet in daylight and under lamps, skin in shade, greenery, sky.
- [ ] Add a `phone.properties` correction (white balance bias, tone, saturation) applied before every look.
- [ ] Adjust looks over two or three rounds of your feedback.

## Later, only if you ask
AI denoiser (no AI accelerator is exposed to apps; likely slow and can invent detail), front camera.

## Verification
- **Here:** `core` unit tests, lint and a full debug build. This session has no camera or Android device.
- **On your phone:** every manual check above, plus both gates. Nothing that needs the camera counts as done until you have confirmed it.
