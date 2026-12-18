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
2. **Face landmarks and head pose** — MediaPipe Face Landmarker (local `face_landmarker.task`
   asset, MediaPipe Tasks 0.10.35) in `LIVE_STREAM` mode, one face, blendshapes and the 4×4
   facial transformation matrix on.
3. **Tracking model** — selectable on the home screen and persisted. The default **Iris
   landmarks** model measures each iris centre (landmarks 468/473) against its own eye's
   corner-to-corner line (corners 33/133 and 362/263) without averaging the two eyes, so
   convergence at screen centre is preserved: horizontal projection along that line and signed
   perpendicular offset (positive image-down), both in units of eye width. Eyelids are not used,
   so blinking or squinting does not move the feature. Alongside the per-eye ratios the sample
   carries head yaw/pitch/roll and translation, face-in-frame position/scale, and the eight
   `eyeLook*` blendshape scores, so the calibration can condition on posture.
   **Eye blendshapes (experimental)** instead combines MediaPipe's `eyeLook*` scores across both
   eyes into a 2-D vector. **L2CS ResNet-50 (heavy, experimental)** crops the face from the
   upright camera frame and runs L2CS-Net (Gaze360-trained, 48 MB LiteRT fp16) locally on the
   GPU with CPU fallback via LiteRT, decoding its 90-bin yaw/pitch softmax into a 2-D feature
   vector. All models use the same calibration and gating pipeline. Eye-blink blendshapes gate
   validity in every model. L2CS does not fix drift and its Gaze360 weights are
   research/non-commercial — see [KNOWN-ISSUES.md](KNOWN-ISSUES.md).
4. **Nine-point calibration** — the user looks at a 3×3 grid of dots (10%, 50%, 90% of each
   axis), moving the head and eyes naturally. For each point the session discards 8 settle
   frames, captures 30, averages the full feature vector with 20% trimmed tails, and retakes the
   point (with a "Hold still" hint) if the per-eye/gaze spread exceeds 0.03. Two ridge
   regressions (one per screen axis) are fitted on the 21 base features plus 10 quadratic terms
   in the four per-eye iris ratios, with the ridge strength chosen by leave-one-out
   cross-validation; features that did not vary during calibration get zero weight. The
   reported LOO residual in pixels is logged under `GraeaeML` with the fit diagnostics. The map
   is smooth everywhere (no exact-fit centre node or triangle edges). Validation rejects too
   little eye movement, degenerate feature geometry or an inconsistent fit (max LOO residual >
   35% of `min(W, H)`). No slope sign is assumed.
5. **Online drift control and filtering** — tapping anywhere on the tracking screen where you
   are actually looking adds a **tap anchor**: features from the ~0.5 s before the tap (blink
   open, steady features) are added to a rolling buffer (up to 40) and the ridge map is refitted
   online, so posture drift is corrected without recalibrating. A tap whose residual from the
   current estimate is implausible (> 15% of `min(W, H)`) or whose preceding gaze was unstable is
   ignored. A median-of-3 prefilter on the full feature vector removes single-frame landmark
   spikes, then a tuned One Euro filter (min cutoff 0.35 Hz, beta 0.012, derivative cutoff 1.2 Hz)
   smooths screen coordinates. With no face the pointer holds for 300 ms, then pauses with a
   hint; closed eyes hold for up to 500 ms; a missing face is never mapped to (0, 0). After face
   loss, the pointer stays hidden until 5 consecutive mapped samples agree within a bounded range
   (12% of the screen); the filter then restarts from that point. A **Recalibrate (9 points)**
   button reruns the full calibration without restarting the camera.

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
   bound, then the nine calibration dots (3×3 grid, row by row from top-left to bottom-right).
   Hold your gaze on each dot until its ring fills; move naturally as you would in use.
3. If no face is found for about 1.5 s, the overlay says "No face detected — hold the phone at
   arm's length in even light." (or "Eyes closed — look at the dot."). If the calibration is
   rejected (not enough eye movement, degenerate or inconsistent fit) the reason is held on
   screen and a **Retry calibration** button restarts the nine points.
4. Once calibrated, the pointer follows your gaze. If it drifts as posture or eye geometry
   changes, tap anywhere you are actually looking to add a drift anchor (the map refits online);
   **Recalibrate (9 points)** reruns the full calibration if needed. **Terminate Tracking** or
   **Cancel** stops the camera.

## Privacy

- `AndroidManifest.xml` declares only `CAMERA`. `INTERNET`, `ACCESS_NETWORK_STATE` (MediaPipe
  `datatransport`), and `FOREGROUND_SERVICE`/`FOREGROUND_SERVICE_DATA_SYNC`/`WAKE_LOCK`/
  `RECEIVE_BOOT_COMPLETED` (LiteRT's unused NPU manager) are stripped in the manifest with
  `tools:node="remove"`; `aapt2 dump permissions` on the APK shows `CAMERA` only (plus AndroidX's
  dynamic-receiver non-exported signature permission).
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

- L2CS-Net (ResNet-50, Gaze360) by Ahmednull, MIT License; LiteRT fp16 conversion from `litert-community/L2CS-Gaze360-LiteRT` (Hugging Face). Used only for the optional heavy tracking model. The Gaze360-trained weights are research/non-commercial only; this asset must not ship in a product until its provenance and licence are confirmed by the client. The default iris-landmark model is MediaPipe Face Landmarker (Apache-2.0).
