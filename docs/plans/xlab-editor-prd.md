# Xlab Photo Editor — Product Requirements Document (PRD)

**Target Module:** Xlab Editor (`com.xlab.camera.ui.edit`, `com.xlab.camera.save.Redo`, `com.xlab.camera.save.EditStore`, `com.xlab.core.edit`)  
**Current Baseline:** v0.58 (`versionCode 61`), Jetpack Compose UI + incremental step cache (`Worked.kt`) + unified 3D LUT baking (`EditColor.kt`) + Kotlin/C++ parity (`LocalLight.kt`, `DetailWork.kt`, `Warp.kt`).  
**Goal:** Turn Xlab's built-in Lightroom-style editor into a fast, memory-safe, DNG-capable, non-destructive editor that feels instant on midrange phones, handles heavy masking without hitting EXIF limits, and has clean, human-readable code that AI agents can extend safely.

---

## 1. Existing Strengths (Do Not Break)

These design decisions are already strong and must stay intact:
1. **Single color table (`EditColor.kt`):** Preview, tiles, close-ups, and saved JPEG all consume the same baked 3D LUT so what you see equals what you save.
2. **Incremental step caching (`Worked.kt`):** Highlights/shadows -> detail -> masks are cached independently so dragging a color slider skips expensive spatial work.
3. **Full-resolution close-up rendering (`showCloseUp` in `Redo.kt`):** Zooming in renders only the visible rows from the full original with real sharpening.
4. **Auto-saved drafts (`EditStore.kt`):** Edits persist automatically after 500 ms idle, on `ON_STOP`, and on dispose.
5. **Untouched default invariant:** Opening a photo with no changes matches the saved file identically; foreign/imported photos are read-only and never overwritten.
6. **Layout invariant (`LayoutTest`, `PhotoRoomTest`):** The photo stays full-width and does not jump between tools; `PANEL` height cap and TalkBack steps (`PhotoTool.steps`) remain intact.

---

## 2. Success Criteria

| Area | Metric / Requirement | Verification |
|---|---|---|
| Preview Fluidity | Zero full-frame `IntArray` allocations per slider tick in `brightnessOf()`. Histogram updates throttled and computed on downsampled pixels. | `EditTimer` drag log + Android Studio Memory Profiler. |
| Memory Safety | `full` high-res buffer is only loaded when free heap passes an explicit budget check; `Worked` step caches release cleanly on `onTrimMemory()`. Zero silent `OOM` loss loops. | Low-RAM profile / heap dump on 4 GB tier device. |
| Masking Reliability | Heavy brush masks never fail at save time due to the 60 KB `EXIF TAG_USER_COMMENT` cap; strokes persist in `EditStore` sidecar storage with backward-compatible EXIF summary/fallback. | Unit tests for serialization + save/reopen test with dense brush strokes. |
| RAW / DNG Editing | Editor can open, develop, adjust, and export `.dng` files shot by Xlab (or imported) using `core/raw/Develop.kt` with dynamic Camera2/DNG metadata. | `:core` DNG round-trip tests + manual phone test. |
| Code Health | `Masking.kt` (759 lines) split into 3 focused files `<300` lines each; `EditPage.kt` (374 lines) state moved into `EditViewModel`; zero `!!` in editor UI code. | `ktlint` + `Detekt` + existing `:app:testDebugUnitTest` editor tests. |

---

## 3. Detailed Requirements

### Phase E1 — P0 Stability, Null-Safety & Memory Guardrails

- [x] **E1.1 Remove unsafe non-null assertion in `Masking.kt:230`:**
  - Replace `t.mask!!` in `MaskChoice.part()` with `val index = t.mask ?: return`.
  - Audit all editor files for any remaining `!!` outside test sources.
- [ ] **E1.2 Memory-budgeted `full` buffer loading (`EditPage.kt:242-251`):**
  - Replace blind `loadOriginal(original)` on zoom-in with an explicit heap check (`Runtime.getRuntime().maxMemory() - used >= estimatedBytes * safetyFactor`, factoring in `ActivityManager.MemoryInfo.lowMemory`).
  - If the budget fails, stay cleanly on `picture` (`1800px`) instead of provoking an `OutOfMemoryError` caught at line 181.
- [ ] **E1.3 Dynamic editor pixel ceiling (`Redo.kt:36`):**
  - Replace hardcoded `MOST_PIXELS = 4080 * 3060` with a RAM-tier helper:
    - `<= 4 GB` RAM (or `lowMemory`): 8–12 MP safe cap.
    - `6–8 GB` RAM: 12–16 MP cap.
    - `>= 12 GB` RAM: up to 24 MP (bounded by `maxMemory`).
  - Keep the user notice (`EditPage.kt:147`) accurate to the actual cap chosen.
- [ ] **E1.4 Explicit cache trimming (`Worked.kt`, `EditPage.kt`):**
  - Add `Worked.trim()` to drop cached intermediate `PackedImage` step buffers (keeping only the immutable source `picture` and `around` if cheap).
  - Hook `ComponentCallbacks2.onTrimMemory()` and backgrounding (`ON_STOP`) so idle editor sessions release tens of megabytes promptly when switching apps.

### Phase E2 — Performance Pass (Instant Sliders & Low GC)

- [ ] **E2.1 Eliminate per-frame histogram allocations (`EditPage.kt:364-368`):**
  - Problem: `brightnessOf()` currently allocates a brand-new `IntArray(picture.width * picture.height)` and calls `picture.getPixels(...)` on every drag update.
  - Fix: Compute histograms from a small downsampled copy (e.g., longest side `192–256px`) using **one reused `IntArray` buffer**. Visual histogram bars remain indistinguishable while cutting CPU time and GC churn drastically.
- [ ] **E2.2 Debounce non-critical histogram & thumbnail updates:**
  - During active dragging (`quick()`), keep preview rendering responsive first; compute RGB histograms on `Dispatchers.Default` only when the frame timestamp/version actually advances and drop stale intermediate work via `conflate()`.
  - Keep `EditTimer` active in Test Mode to verify before/after drag lag numbers on real hardware.
- [ ] **E2.3 Non-blocking `EditStore` initial load (`EditStore.kt:25`):**
  - Problem: `private val state = MutableStateFlow(load())` scans and parses every `.edit` file on disk synchronously when `App.edits` is first accessed.
  - Fix: Initialize empty and load asynchronously on the `files` executor with a `ready` signal, ensuring `EditPage` still never writes before reading (preserving the existing `written.value` guard in `EditPage.kt:122, 145-146`).
- [ ] **E2.4 Cache-friendly close-up rendering (`EditPage.kt:197-200`, `Redo.kt:68-71`):**
  - Ensure dragging zoom/pan only triggers `drawClose` after the gesture settles (`delay(250)` already exists) and cancels obsolete close-up jobs cleanly instead of queuing behind `oneAtATime.withLock`.

### Phase E3 — Remove the 60 KB Brush-Stroke / EXIF Ceiling

- [ ] **E3.1 Decouple edit persistence from EXIF length limit (`Redo.kt:142`, `Masking.kt:138`, `EditStore.kt`):**
  - Problem: Saving edits fails with `"There are too many brush strokes in this photo"` whenever serialized `PhotoEdit` text exceeds `MOST_NOTES = 60_000` bytes.
  - Fix:
    1. Always store the full lossless `PhotoEdit` (including arbitrarily detailed brush strokes) in `EditStore` under `filesDir/edits`.
    2. When writing the exported JPEG, still embed compact `PhotoEdit` text into `EXIF TAG_USER_COMMENT` whenever it fits inside `MOST_NOTES`.
    3. If a photo exceeds `MOST_NOTES`, write a compact version/marker + reference key into EXIF (without crashing the save) so Xlab reloads the full strokes from `EditStore` seamlessly.
- [ ] **E3.2 Backward compatibility:**
  - All existing `PhotoEdit.toText` lines embedded in older Xlab JPEGs must remain readable with zero regressions (`CLAUDE.md` invariant).

### Phase E4 — Clean Architecture & Anti-Spaghetti Refactor

- [ ] **E4.1 Split `Masking.kt` (759 lines) into three cohesive files:**
  1. `MaskChoice.kt`: `MaskChoice`, `maskSlidersOf`, `Mask.used()`, `Adjust.without()`, `EditTools.maskOf()`, `EditTools.pieceOf()`, `PhotoEdit.withMask()`.
  2. `MaskPanel.kt`: `MaskPanel`, `MaskStrips`, `MaskMenu`, `MaskPreview`, `KindSheet`, `Upright`, `Knob`, `Strip`, `StripButton`, `Words`.
  3. `MaskOverlay.kt`: `maskCover()`, `looksFor()`, `smallRed()`, `Asked`, `Touching.newPiece()`, `Touching.maskTouch()`, `tapped()`, `brush()`, `shaped()`, `turnArrow()`, `outline()`.
  - Target: each file `<300` lines, flat functions, zero duplicate helpers, zero single-use wrapper interfaces.
- [ ] **E4.2 Extract `EditViewModel` from `EditPage.kt` (374 lines):**
  - Problem: `EditPage` is a large `@Composable` holding ~25 `mutableStateOf` variables, a `Mutex`, multiple `LaunchedEffect` rendering loops, undo/redo `History`, save logic, and histogram helpers.
  - Fix: Move state, `History`, `Worked` lifecycle, `oneAtATime` serialization, `saveAgain` orchestration, and auto-save timer into `EditViewModel` exposing a clean immutable `StateFlow<EditUiState>`. Keep `EditPage` focused strictly on layout, gestures, and lifecycle hooks (`ON_STOP`).
- [ ] **E4.3 Keep shared math pure & testable:**
  - Ensure `brightnessOf()` downsampling logic, RAM-tier pixel cap calculation, and EXIF overflow marker logic live in pure Kotlin helpers with JVM unit tests.

### Phase E5 — Direct RAW / DNG Editing Pipeline

- [ ] **E5.1 Open DNG files in the editor (`Redo.kt`, `core/raw/Dng.kt`, `core/raw/Develop.kt`):**
  - Detect `.dng` (`image/x-adobe-dng`) in `loadOriginal()`.
  - Parse DNG tags (Bayer pattern/CFA, black/white levels, color matrix, white balance, opcode/shading if present, noise profile fallback).
  - Run `develop()` into a linear `PackedImage` (respecting the dynamic RAM-tier cap) and feed it directly into the existing `Worked` -> `EditColor` -> `renderPhoto` pipeline.
- [ ] **E5.2 Non-destructive DNG workflow:**
  - Never modify or overwrite the original `.dng` file.
  - Export edited output as a high-quality JPEG with embedded edit state (preserving the original DNG URI reference in `EditStore` so re-editing starts from the true RAW data again).
- [ ] **E5.3 Core exposure/WB headroom for RAW:**
  - When the source is RAW/DNG, allow wider highlight/shadow recovery and true Kelvin/tint white balance control without baking JPEG clipping beforehand.

### Phase E6 — Quality-of-Life Lightroom Parity (Small, Focused PRs)

- [ ] **E6.1 Non-destructive gallery polish:** Finish phasing out `_Original.jpg.bin` dependency for newly saved photos so any photo in `Pictures/Xlab` can be re-edited cleanly without cluttering `Download/Xlab/Originals` (keep reading old originals for backward compatibility).
- [ ] **E6.2 Clear save-failure recovery:** When `EditStore` or `saveAgain` fails, show a concise non-blocking banner with retry/export-copy options instead of silently resetting `working = false` with an easy-to-miss message.
- [ ] **E6.3 Before/after split & histogram parity:** Keep press-and-hold compare fast by caching `before` only while comparing and releasing it immediately after release (no wasted memory).

---

## 4. Rollout Order & PR Discipline

Execute one small requirement per fresh session (`/clear` between PRs):
**E1 -> E2 -> E3 -> E4 -> E5 -> E6.**

Every PR must pass:
```sh
./gradlew :core:test :app:testDebugUnitTest :app:lintDebug :app:assembleRelease
```
Plus:
- Existing editor tests (`EditPageTest`, `MaskToolTest`, `CropToolTest`, `ColorToolsTest`, `DetailToolsTest`, `LayoutTest`, `PhotoRoomTest`, `PresetToolTest`, `EditTimerTest`, `LocalLightTest`, `MasksTest`, `WorkedTest`, `PhotoEditTest`, `EditColorTest`).
- `tools/mutation-check.sh` whenever `:core` math or `core/src/main/cpp` is modified.

### Reviewer Reject Checklist (Anti-Slop Gate)
- Any PR touching files outside its single PRD item (`E1.1`, `E2.1`, etc.).
- Any new file/class over ~350–400 lines or line over 120–140 chars.
- Any new `!!`, silent empty `catch {}`, raw `Thread().start()`, or single-use wrapper interface.
- Any change that breaks the `LayoutTest` photo-position invariant, `PhotoEdit.toText` backward compatibility, or TalkBack `PhotoTool.steps`.
