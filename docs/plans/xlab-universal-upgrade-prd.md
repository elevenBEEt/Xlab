# Xlab Universal Camera — Product Requirements Document (PRD)

**Target:** Xlab (`com.xlab.camera`)  
**Current Baseline:** v0.58 (`versionCode 61`), single-device tuning (Redmi Note 13 Pro 4G), `minSdk 29`, `targetSdk 36`, Kotlin + Jetpack Compose + Camera2 + C++/NEON (`:core` + `:app`).  
**Goal:** Turn Xlab into a fast, reliable, universal Android camera app that gets the best possible photos out of midrange and budget phones using Xlab's own physics-driven RAW pipeline, while keeping the codebase flat, readable, and easy for humans and AI agents to maintain.

---

## 1. Product Principles & Non-Goals

### Principles
1. **Physics over phone names.** Never hardcode color, noise, black/white level, or lens-shading assumptions for one phone. Always read per-frame Camera2 metadata and validate it.
2. **12 MP binned RAW by default.** Pixel-binned ~12 MP gives cleaner shadows, lower heat, lower RAM, and faster merges on midrange SoCs. Higher resolutions (50/108/200 MP) are explicit bright-daylight opt-ins only when exposed cleanly.
3. **Graceful fallback, never broken.** Phones with `LIMITED`/`LEGACY` Camera2 support or unreliable `RAW_SENSOR` seamlessly use the phone's own YUV/JPEG pipeline (plus Xlab's editor and EXIF). Unsupported controls are hidden or clearly disabled.
4. **Speed and heat matter together.** Fast cold start, snappy shutter, bounded memory, and proactive thermal pacing. Heat never shrinks or degrades a photo.
5. **Boring, readable code.** Small files, explicit state machines, shallow nesting, zero unnecessary wrapper interfaces, and zero internet permission (privacy preserved).

### Non-Goals
- No cloud processing, telemetry, or internet permission.
- No blind full-app rewrite (use incremental strangler-fig refactoring).
- No chasing every flagship-only proprietary vendor feature when it compromises midrange stability.
- No per-model `if (Build.MODEL == ...)` hacks scattered outside `QuirkRegistry.kt`.

---

## 2. Success Criteria

| Area | Metric / Requirement | Verification |
|---|---|---|
| Compatibility | Opens cleanly on any Android 10+ device regardless of camera IDs, lens count, or `HARDWARE_LEVEL` (`LEGACY`, `LIMITED`, `FULL`, `LEVEL_3`). | Real-device test matrix + unit tests for `CapabilityProbe`. |
| Crashes & Leaks | Zero `!!` crashes on camera characteristics/surfaces; zero leaked `HandlerThread`, `Surface`, `SurfaceTexture`, `ImageReader`, or `CameraDevice` after 5x open/close + lens switch. | Heap dump + Android Studio Profiler / LeakCanary. |
| Image Quality | Per-frame Camera2 metadata used for color matrix, WB, black/white levels, shading, and noise; safe fallback noise estimator when OEM reports broken values. | `:core` DNG corpus tests across `RGGB`, `BGGR`, `GRBG`, `GBRG` + synthetic lighting extremes. |
| Performance | R8 enabled in release; Baseline & Startup Profiles shipped; cold start target `<500ms` TTID where hardware allows; zero blocking disk I/O in `Application.onCreate()`. | Macrobenchmark (`None()` vs `BaselineProfileMode.Require`) + stopwatch shutter-lag test. |
| Code Health | `CameraController.kt` split below 300 lines per file; `Shooter.kt` split cleanly; `ktlint` + `Detekt` + Android Lint pass in CI with zero new violations. | Gradle CI check + `NativePairsTest` + `mutation-check.sh`. |

---

## 3. Functional & Engineering Requirements

### Phase 1 — P0 Stability & Multi-Device Foundation
- [ ] **R1.1 Camera discovery (`CameraDeviceCatalog.kt`):** Replace hardcoded `CAMERA_ID = "0"` (`CameraController.kt:81, 209, 960`) by enumerating `CameraManager.cameraIdList`, grouping front/back/ultra-wide/telephoto and logical multi-camera IDs, and exposing lens switching.
- [ ] **R1.2 Null-safety on Camera2 HAL outputs:** Remove unsafe `!!` on `SCALER_STREAM_CONFIGURATION_MAP` and `preview` (`CameraController.kt:259, 678, 906, 920`). Surface errors cleanly via `CameraSessionState.Error`.
- [x] **R1.3 Deterministic resource teardown:** Call `thread.quitSafely()` on permanent camera teardown (`CameraController.kt:201`). Replace `LookPreview.release()` blind `1_500ms` `postDelayed` (`LookPreview.kt:171-174`) with callback-driven release after camera close completes.
- [ ] **R1.4 Dynamic RAW buffer sizing & session fallback:** Replace fixed `MAX_RAW = 17` (`CameraController.kt:82`) with RAM- and capability-aware sizing. Negotiate stream configs in order: `Preview + YUV + RAW` -> `Preview + YUV` -> `Preview + JPEG`. Catch `CameraAccessException`, `IllegalArgumentException`, and `IllegalStateException`.

### Phase 2 — Universal Sensor & Computational Pipeline
- [ ] **R2.1 `CapabilityProbe.kt`:** Probe each camera ID once on discovery and produce an immutable `CameraCapabilities` record (hardware level, `RAW`, `MANUAL_SENSOR`, `MANUAL_POST_PROCESSING`, `PRIVATE/YUV_REPROCESSING`, zoom ratio range, max resolutions, face detect modes, AE/AF regions). Gate UI controls strictly from this record.
- [ ] **R2.2 Per-frame sensor metadata (`RawFrames.kt`):** Always pull `COLOR_CORRECTION_TRANSFORM`, `COLOR_CORRECTION_GAINS`, `SENSOR_DYNAMIC_BLACK_LEVEL`, `SENSOR_DYNAMIC_WHITE_LEVEL`, `STATISTICS_LENS_SHADING_CORRECTION_MAP` (when unapplied), and `SENSOR_NOISE_PROFILE` per frame.
- [ ] **R2.3 Sane noise fallback (`Raw.kt`):** Validate OEM `SENSOR_NOISE_PROFILE` (reject zero/NaN/out-of-range values) and estimate variance from flat patches inside the image instead of relying on single-phone Redmi constants.
- [ ] **R2.4 Resolution policy:** Default computational modes to native binned ~12 MP. Expose higher resolutions only when `getHighResolutionOutputSizes(RAW_SENSOR)` supports them cleanly and the user opts in.
- [ ] **R2.5 `QuirkRegistry.kt`:** Centralize every OEM/SoC/API workaround in one file. Each entry must include: predicate, symptom, workaround, and a unit test.

### Phase 3 — Clean Architecture & Anti-Spaghetti Refactor
- [ ] **R3.1 Split `CameraController.kt` (1,039 lines):**
  - `FrameReaders.kt`: `SharedReader`, `Captured`, `Collector`.
  - `FocusController.kt`: tap focus, AE/AF lock, face focus, `lookFar` with a `sealed interface FocusMode`.
  - `CameraSessionController.kt` (<300 lines): serialized device/session lifecycle backed by `sealed interface CameraSessionState` (`Closed`, `Opening`, `Configuring`, `Ready`, `Capturing`, `Error`).
- [ ] **R3.2 Split `Shooter.kt` (426 lines):**
  - `CaptureCoordinator.kt`: orchestrates metering, stillness checks, and burst capture.
  - `DevelopPipeline.kt`: runs merge, develop, JPEG/DNG encoding, and MediaStore handoff.
- [ ] **R3.3 Readability & Formatting:** Break up dense 300–400 character lines (e.g., `Shooter.kt:325`, `CameraController.kt:311-318`). Keep functions flat with early returns.
- [x] **R3.4 Automated Guardrails:** Add `ktlint` (or `Spotless`) and `Detekt` with strict rules for max file lines, max function length, cyclomatic complexity, empty `catch` blocks, magic numbers, and banned `!!` outside tests.

### Phase 4 — Performance, Memory & Thermal Efficiency
- [ ] **R4.1 Release optimization (`app/build.gradle.kts`):** Enable `isMinifyEnabled = true` and `isShrinkResources = true` for `release` with minimal ProGuard/R8 keep rules preserving `NativeImage` JNI bindings.
- [ ] **R4.2 Baseline & Startup Profiles:** Add `<profileable android:shell="true" />` (`AndroidManifest.xml`), `androidx.profileinstaller`, and a `:baselineprofile` module recording cold start -> first preview frame -> shutter capture -> mode switch -> editor slider drag.
- [ ] **R4.3 Non-blocking startup (`App.kt`, `Stores.kt`):** Move `LookStore` asset scanning and `SettingsStore` disk reads off `Application.onCreate()` main thread so the camera preview starts immediately.
- [ ] **R4.4 Async `Diagnostics.log()` (`App.kt:40-46`):** Replace synchronized full-file read-and-rewrite (60 KB per log line) with a single background append-only executor and periodic trim.
- [ ] **R4.5 Bounded workers & buffer reuse:** Replace raw `Thread(...).start()` calls (`Shooter.kt:340, 396`) with a shared worker pool bounded by `Heat.threads`. Reuse cached direct `ByteBuffer`s in `LookPreview.kt:246, 292` and `RawFrames.kt:48`.
- [ ] **R4.6 Proactive thermal & memory hooks (`PhoneState.kt`):** Register `PowerManager.OnThermalStatusChangedListener` (API 29+) and `ComponentCallbacks2.onTrimMemory()` to reduce preview fps and trim caches immediately under pressure.

### Phase 5 — Automated Cross-Device Verification
- [ ] **R5.1 Preserve existing safety nets:** Keep `NativePairsTest` (Kotlin ↔ C++ parity) and `tools/mutation-check.sh` green on every PR.
- [ ] **R5.2 Public DNG & Synthetic Stress Suite (`:core`):** Run `develop()` and `merge()` against 10–20 free real-phone DNGs spanning all Bayer patterns (`RGGB`, `BGGR`, `GRBG`, `GBRG`) plus synthetic extremes (fog/low contrast, +4 EV clipped highlights, 2500K vs 9000K light, high read noise). Assert zero NaN/Inf, neutral grays stay neutral, and dark areas don't clip purple/green.
- [ ] **R5.3 Opt-in Device Report Export:** Keep the existing no-internet privacy model; make exporting `DeviceReport` + optional sample DNG effortless for users submitting bugs on GitHub Issues.

### Phase 6 — Universal Polish & Optional Extensions
- [ ] **R6.1 Smooth zoom & multi-lens handoff:** Use `CONTROL_ZOOM_RATIO_RANGE` (API 30+) with clean focal-length UI labels.
- [ ] **R6.2 Orientation & large screens:** Remove portrait-only lock (`MainActivity.kt:17`) once Compose layouts pass foldable/tablet/landscape checks.
- [ ] **R6.3 Optional Camera2/CameraX Extensions:** Expose `Night`, `HDR`, and `Bokeh` extensions only when reported available by the device, without replacing Xlab's own pipeline.
- [ ] **R6.4 `SaveService` timeout resilience (`SaveService.kt:34`):** Handle Android 14+ `shortService` 3-minute limits gracefully when multiple Night bursts are queued on slower SoCs.

---

## 4. Rollout Order & Definition of Done

Execute strictly one small PR per sub-task in order:
**Phase 1 -> Phase 2 -> Phase 3 -> Phase 4 -> Phase 5 -> Phase 6.**

Every PR must pass before merge:
```sh
./gradlew :core:test :app:testDebugUnitTest :app:lintDebug :app:assembleRelease
```
Plus `tools/mutation-check.sh` whenever `:core` math or `core/src/main/cpp` changes.
