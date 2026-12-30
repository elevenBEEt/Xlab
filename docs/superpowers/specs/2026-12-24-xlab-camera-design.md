> **Old.** Kept to show how Xlab began. Since 30 December 2026 it has another aim: a normal camera app with full control and a deep editor. See
> [README.md](../../../README.md) and [CLAUDE.md](../../../CLAUDE.md).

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

