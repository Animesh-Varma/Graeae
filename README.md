# Graeae

**Pre-PoC Android gaze-tracking prototype.** Graeae uses the front camera to estimate where you are
looking and draws a pointer on the screen. Everything is processed on the device; there is no
network permission and no cloud component.

> **Status: pre-PoC, unreleased.** The tracking pipeline, calibration, gating and error handling are
> implemented and unit-tested, and the UI runs on emulators. Face detection, calibration and pointer
> accuracy have **not** been verified on a physical front camera with a real face. Read
> [KNOWN-ISSUES.md](KNOWN-ISSUES.md) before relying on it for anything.

## How it works

1. **Camera** — CameraX `ImageAnalysis` on the front camera (640×480, RGBA, keep-only-latest). Each
   frame is rotated upright and **not** mirrored.
2. **Face landmarks** — MediaPipe Face Landmarker (local `face_landmarker.task` asset, MediaPipe
   Tasks 0.10.35) in `LIVE_STREAM` mode, one face, blendshapes on.
3. **Iris features** — the iris centres (landmarks 468/473) are measured against each eye's
   corner-to-corner line (corners 33/133 and 362/263) and averaged across both eyes: the horizontal
   projection along that line and the signed perpendicular offset from it (positive image-down),
   both in units of eye width. Eyelids are not used, so blinking or squinting does not move the
   feature. Eye-blink blendshapes gate validity.
4. **Five-point calibration** — the user looks at the four corners (10% inset) and the centre. For
   each point the session discards 15 settle frames, captures 45, averages them with 20% trimmed
   tails, and retakes the point (with a "Hold still" hint) if the trimmed spread exceeds 0.08. A
   ridge least-squares affine map (λ = 1e-3) turns iris features into screen pixels. The centre
   sample is stored; the solve is rejected only if the centre/corner residuals are too large. No
   slope sign is assumed: the map is fitted to the real screen targets, so a mirrored live front
   buffer simply fits with a positive x slope. Per-point and solve diagnostics (points, coefficients,
   residuals, limits) are logged under `GraeaeML`; failures stay on screen until **Retry
   calibration** is tapped.
5. **Filtering and gating** — a single One Euro filter smooths screen coordinates. With no face the
   pointer holds for 300 ms, then pauses with a hint; closed eyes hold for up to 500 ms; a missing
   face is never mapped to (0, 0).

## Project layout

```
app/src/main/java/dev/animeshvarma/graeae/
  gaze/   pure Kotlin: IrisFeatures, GazeCalibration, OneEuroFilter, GazeSession
  ml/     GazeTrackerEngine (CameraX + MediaPipe + iris features), ErrorReporter
  model/  UI state and enums
  ui/     Compose screens and the pointer
  GraeaeViewModel.kt
```

## Build and test

Requirements: JDK 17 or newer (JDK 21 used here), Android SDK 36 (`compileSdk`/`targetSdk` 36,
`minSdk` 26), and a device or emulator running Android 8.0 or newer.

Native libraries are stored uncompressed (`useLegacyPackaging = false`) and every `.so` has
16 KB-aligned `LOAD` segments (MediaPipe Tasks 0.10.35), so the app runs on 16 KB-page devices
(Android 15+ / Pixel 9 on Android 17) without the "isn't 16 KB compatible" warning.

```bash
./gradlew assembleDebug          # app/build/outputs/apk/debug/app-debug.apk
./gradlew testDebugUnitTest      # iris features, calibration, filter, session, error reporter
./gradlew connectedDebugAndroidTest   # Compose smoke test on a device/emulator
```

The instrumentation smoke test runs on an emulator with or without a front camera: on a camera
device it enters the calibration overlay, otherwise it checks the visible camera-error state.

## Using it

1. Open the app. The first screen explains why the front camera is needed and asks for permission.
   If access is denied, the card offers **Open settings** and **Try again**; the app re-checks when
   you return.
2. Tap **Initiate Neural Calibration**. The screen shows "Starting camera…" until the camera is
   bound, then the five calibration dots in order (top-left, top-right, bottom-right, bottom-left,
   centre). Hold your gaze on each dot until its ring fills.
3. If no face is found for about 1.5 s, the overlay says "No face detected — hold the phone at
   arm's length in even light." (or "Eyes closed — look at the dot."). If the calibration is
   rejected (not enough eye movement, centre/corner residuals too large) the reason is held on
   screen and a **Retry calibration** button restarts the five points.
4. Once calibrated, the pointer follows your gaze. **Terminate Tracking** or **Cancel** stops the
   camera.

## Privacy

- `AndroidManifest.xml` declares only `CAMERA`. The merged APK requests `CAMERA` only.
- The face/iris model is bundled in `app/src/main/assets/face_landmarker.task`; nothing is
  downloaded.
- MediaPipe's `tasks-core` depends on Google's `datatransport` library and declares
  `INTERNET`/`ACCESS_NETWORK_STATE`; both permissions are stripped in the manifest with
  `tools:node="remove"`, so the app cannot use the network. See [KNOWN-ISSUES.md](KNOWN-ISSUES.md).

## Known issues

See [KNOWN-ISSUES.md](KNOWN-ISSUES.md). In short: there is no hardware accuracy claim, no head-pose
gate yet, calibration is slow and restarts on failure, and the long-term privacy-mask feature is
not built.

## License

No license file has been chosen yet.
