# Graeae

**Pre-PoC Android gaze-tracking prototype.** Graeae uses the front camera to estimate where you are
looking and draws a pointer on the screen. Everything is processed on the device; there is no
network permission and no cloud component.

> **Status: pre-PoC, unreleased.** The tracking pipeline, calibration, gating and error handling are
> implemented and unit-tested. Live tracking was reported working on a Pixel 9 on 2026-12-17;
> accuracy has not been measured and is not a claim. Read [KNOWN-ISSUES.md](KNOWN-ISSUES.md) before
> relying on it for anything.

## How it works

1. **Camera** — CameraX `ImageAnalysis` on the front camera (640×480, RGBA, keep-only-latest). Each
   frame is rotated upright and **not** mirrored.
2. **Face landmarks** — MediaPipe Face Landmarker (local `face_landmarker.task` asset, MediaPipe
   Tasks 0.10.35) in `LIVE_STREAM` mode, one face, blendshapes on.
3. **Tracking model** — selectable on the home screen and persisted. The default **Iris
   landmarks** model measures the iris centres (landmarks 468/473) against each eye's
   corner-to-corner line (corners 33/133 and 362/263), averaged across both eyes: horizontal
   projection along that line and signed perpendicular offset (positive image-down), both in units
   of eye width. Eyelids are not used, so blinking or squinting does not move the feature.
   **Eye blendshapes (experimental)** instead combines MediaPipe's `eyeLook*` scores across both eyes
   into a 2-D vector. **L2CS ResNet-50 (heavy, experimental)** crops the face from the upright camera
   frame and runs L2CS-Net (Gaze360-trained, MIT, 46 MB LiteRT fp16) locally on the GPU with CPU
   fallback via LiteRT, decoding its 90-bin yaw/pitch softmax into a 2-D feature vector. All models
   use the same calibration and gating pipeline. Eye-blink blendshapes gate validity in every model.
4. **Five-point calibration** — the user looks at the four corners (10% inset) and the centre. For
   each point the session discards 8 settle frames, captures 30, averages them with 20% trimmed
   tails, and retakes the point (with a "Hold still" hint) if the trimmed spread exceeds 0.03. A
   piecewise-affine map (four barycentric triangles around the centre sample) maps features to
   screen pixels exactly through the five points and extrapolates outside the quad from the nearest
   triangle. Validation rejects only missing or degenerate geometry (range < 0.004, centre outside
   the corner quad, collapsed triangle). No slope sign is assumed. Diagnostics are logged under
   `GraeaeML`.
5. **Filtering and gating** — a median-of-3 prefilter on raw features removes single-frame landmark
   spikes, then a tuned One Euro filter (min cutoff 0.35 Hz, beta 0.012, derivative cutoff 1.2 Hz)
   smooths screen coordinates. With no face the pointer holds for 300 ms, then pauses with a hint;
   closed eyes hold for up to 500 ms; a missing face is never mapped to (0, 0). After face loss,
   the pointer stays hidden until 5 consecutive mapped samples agree within a bounded range (12% of
   the screen); the filter then restarts from that point so stale/wild landmarks do not swing the
   pointer. A **Recalibrate (fix drift)** button on the tracking screen reruns the five-point
   calibration without restarting the camera.

## Project layout

```
app/src/main/java/dev/animeshvarma/graeae/
  gaze/   pure Kotlin: IrisFeatures, BlendshapeFeatures, GazeCalibration, OneEuroFilter, GazeSession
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
./gradlew testDebugUnitTest      # iris/blendshape features, calibration, filter, session, error reporter
./gradlew connectedDebugAndroidTest   # Compose smoke test on a device/emulator
```

The instrumentation smoke test runs on an emulator with or without a front camera: on a camera
device it enters the calibration overlay, otherwise it checks the visible camera-error state.

## Using it

1. Open the app. The first screen explains why the front camera is needed and asks for permission.
   If access is denied, the card offers **Open settings** and **Try again**; the app re-checks when
   you return. Choose a **Tracking model** if you want to compare the experimental blendshape model;
   **Iris landmarks (default)** is selected first.
2. Tap **Initiate Neural Calibration**. The screen shows "Starting camera…" until the camera is
   bound, then the five calibration dots in order (top-left, top-right, bottom-right, bottom-left,
   centre). Hold your gaze on each dot until its ring fills.
3. If no face is found for about 1.5 s, the overlay says "No face detected — hold the phone at
   arm's length in even light." (or "Eyes closed — look at the dot."). If the calibration is
   rejected (not enough eye movement, centre/corner residuals too large) the reason is held on
   screen and a **Retry calibration** button restarts the five points.
4. Once calibrated, the pointer follows your gaze. If the pointer drifts as posture or eye geometry
   changes over a long session, tap **Recalibrate (fix drift)** to redo the five points in place.
   **Terminate Tracking** or **Cancel** stops the camera.

## Privacy

- `AndroidManifest.xml` declares only `CAMERA`. The merged APK requests `CAMERA` only.
- The face/iris model (`app/src/main/assets/face_landmarker.task`) and the optional heavy gaze model
  (`app/src/main/assets/l2cs_gaze_fp16.tflite`, LiteRT build of L2CS-Net by Ahmednull, MIT) are
  bundled; nothing is downloaded.
- MediaPipe's `tasks-core` depends on Google's `datatransport` library and declares
  `INTERNET`/`ACCESS_NETWORK_STATE`; both permissions are stripped in the manifest with
  `tools:node="remove"`, so the app cannot use the network. See [KNOWN-ISSUES.md](KNOWN-ISSUES.md).

## Known issues

See [KNOWN-ISSUES.md](KNOWN-ISSUES.md). In short: there is no hardware accuracy claim, no head-pose
gate yet, calibration is slow and restarts on failure, and the long-term privacy-mask feature is
not built.

## License

No license file has been chosen yet.

## Third-party model attribution

- L2CS-Net (ResNet-50, Gaze360) by Ahmednull, MIT License; LiteRT fp16 conversion from `litert-community/L2CS-Gaze360-LiteRT` (Hugging Face). Used only for the optional heavy tracking model.
