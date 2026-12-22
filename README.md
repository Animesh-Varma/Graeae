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
4. **17-point edge-rich calibration** — Loupe's 22 Dec layout: centre first, then a serpentine
   perimeter (4 corners, 4 edge midpoints, 4 quarter points on the two long edges in portrait or
   landscape), then 4 interior supports at 30%/70%. Targets sit inside the content area minus a
   safe inset (`max(16dp, 2.5% of side)`, top/bottom capped at 48dp, corners +6dp for the bezel),
   cutting the uncalibrated edge band from 10% to ~2.5–4%. For each point the session discards 8
   settle frames, captures 30, averages the full feature vector with 20% trimmed tails, and
   retakes the point if the per-eye/gaze spread exceeds 0.015. Two weighted ridge regressions
   (centre weight 1.5, inner 1.25, edge 1.0) are fitted per screen axis with weighted
   leave-one-out CV and the true unpenalised-intercept leverage. The base map uses the four per-eye
   iris ratios; pose/position terms (yaw, pitch, faceX, faceY, scale) are eligible at ≥15 points
   only when each feature's std exceeds its movement threshold (yaw ≥1°, pitch ≥0.8°, face/scale
   ≥0.005), quadratic iris terms only at ≥40 points, and a richer tier only if weighted LOO RMS
   improves by ≥10% (active features capped at ~n/2). Centre/inner/edge LOO slices are reported
   and gated (`0.04/0.05/0.07 × min(W,H)` px) when zones are tagged. Diagnostics are logged under
   `GraeaeML`. No slope sign is assumed.
5. **Online drift control, smoothing and short prediction** — tapping anywhere on the tracking
   screen where you are actually looking adds a **tap anchor**: the newest stable suffix of the
   ~0.5 s before the tap (blink open, spread <= 0.05, at least 3 samples) is added to a rolling
   buffer (up to 40) and the ridge map is refitted online; taps that exceed 15% of the screen
   diagonal, fail the spread check, or worsen edge LOO past its limit are rejected with visible
   feedback. Filtering: median-of-3 on features, map, One Euro (min cutoff 0.35 Hz, derivative
   cutoff 0.8 Hz, speed gain 6 per normalised u/s with a 0.10 u/s noise floor, 8 Hz saccade
   fast-path for raw steps >0.025 u held 130 ms, dt clamped 8–100 ms, gaps >250 ms reset), clamp
   after filtering. A 16 ms ticker glides the pointer up to one frame (33 ms) between samples
   using the filter velocity when above the noise floor. On loss/uncertainty the pointer coasts
   with a least-squares velocity over the last 4 accepted samples within 120 ms (displacement
   floor 0.02 u, cap 3 u/s), exponential damping (tau 100 ms, horizon 160 ms, max 5% of
   `min(W,H)`), dims to alpha 0.55 while confidence <0.75, then freezes until the hold expires
   (300 ms no face, 500 ms eyes closed). Blinks hold the pointer (never coast) and reset filter
   velocity; reopening near the held point resumes smoothly, a blink-saccade snaps. After face
   loss the pointer hides until 5 stable samples agree within 12% of the screen. A **Recalibrate
   (17 points)** button reruns calibration in place.

6. **System overlay modes** — a foreground `GazeOverlayService` (camera + specialUse FGS
   types; + mediaProjection while Blur capture is active) owns tracking and a full-screen
   `TYPE_APPLICATION_OVERLAY` window, hidden while Graeae's own UI is resumed and shown over
   other apps. **Show** (default): exact opaque scrim with a feathered transparent circular hole at
   the gaze point. **Dim**: translucent scrim with a `touchPassThrough` option (window alpha
   ≤ 0.8 so taps reach the app below; screen no longer hidden). **Blur (experimental, Android
   14+)**: MediaProjection single-app capture, app-side blurred backdrop and the same frame
   unblurred inside the feathered hole (`blurFallback` Show/Dim on cancellation, stop, error or
   protected content). The service adapts to display changes, pauses on screen off, and exposes
   overlay settings (hole size, softness, darkness, scrim/pointer colours, pointer ring,
   crosshair, blur radius/fallback, smoothing 0.20–1.20 Hz, brief prediction toggle, nudge
   offsets, touch pass-through, keep-screen-on). Because Android 12+ clamps
   `FLAG_NOT_TOUCHABLE` overlays with alpha > 0.8 down to 0.8, the default privacy shield omits
   `FLAG_NOT_TOUCHABLE` (fully opaque, consumes touches);

## Project layout

```
app/src/main/java/dev/animeshvarma/graeae/
  gaze/    pure Kotlin: IrisFeatures, BlendshapeFeatures, GazeCalibration, CalibrationLayout, OneEuroFilter, GazeSession
  ml/      GazeTrackerEngine (CameraX + MediaPipe + iris features), ErrorReporter, L2csGazeEstimator
  overlay/ GazeOverlayService (FGS), OverlayWindowController, GazeOverlayView, BlurCapture,
           OverlaySettings/Store
  model/   UI state and enums
  ui/      Compose screens (Home, Overlay settings) and the pointer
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
   bound, then 17 calibration dots: centre first, then perimeter edge/corner/quarter dots, then
   four inner dots. Each point takes about 1.3 s, so the full pass is roughly 20–25 s. Hold
   your gaze on each dot until its ring fills, keeping the phone steady.
3. If no face is found for about 1.5 s, the overlay says "No face detected — hold the phone at
   arm's length in even light." (or "Eyes closed — look at the dot."). If the calibration is
   rejected (not enough eye movement, degenerate/failed fit, or a centre/inner/edge LOO slice
   over its limit) the reason is held on screen and a **Retry calibration** button restarts the
   17 points.
4. Once calibrated, the pointer follows your gaze smoothly, glides at display rate, dims and
   coasts briefly if tracking is lost, and holds (never coasts) through blinks. If it drifts as
   posture or eye geometry changes, tap anywhere you are actually looking to add a drift anchor
   (the map refits online); **Recalibrate (17 points)** reruns the full calibration if needed.
   **Terminate Tracking** or **Cancel** stops the camera.
5. **Overlay modes**: open **Overlay settings** (from the idle or tracking screen) to pick
   Show/Dim/Blur, adjust hole size, edge softness, darkness, pointer/crosshair, blur radius and
   fallback, smoothing, prediction, offsets, touch pass-through and keep-screen-on. Grant
   "Display over other apps" via the settings card (or system Settings). Tap **Start overlay over
   other apps** from the tracking screen; for Blur (Android 14+) accept the system screen-capture
   dialog and pick a single app. Press Home/switch apps: the overlay appears over the other app
   and is hidden while Graeae's UI is in front. Stop it with **Stop overlay** (or the notification
   action). Requires `POST_NOTIFICATIONS` for the foreground notification (denial only hides the
   notification; Android shows the FGS in Task Manager).

## Privacy

- `AndroidManifest.xml` declares `CAMERA`, `SYSTEM_ALERT_WINDOW` (overlay special access),
  `FOREGROUND_SERVICE` + `FOREGROUND_SERVICE_CAMERA` / `FOREGROUND_SERVICE_MEDIA_PROJECTION` /
  `FOREGROUND_SERVICE_SPECIAL_USE`, and `POST_NOTIFICATIONS`. `INTERNET`,
  `ACCESS_NETWORK_STATE` (MediaPipe `datatransport`) and LiteRT's unused
  `FOREGROUND_SERVICE_DATA_SYNC`/`WAKE_LOCK`/`RECEIVE_BOOT_COMPLETED` are stripped in the manifest
  with `tools:node="remove"`; the app still has **no network permission and no cloud
  component**. MediaPipe statistics warnings are harmless; no upload is possible.
- The face/iris model (`app/src/main/assets/face_landmarker.task`) and the optional heavy gaze model
  (`app/src/main/assets/l2cs_gaze_fp16.tflite`, LiteRT build of L2CS-Net by Ahmednull, MIT) are
  bundled; nothing is downloaded.
- Overlay Blur capture uses MediaProjection only when the user grants screen capture; frames stay
  in memory (no files, recording, logs of pixels, or network upload).

## Known issues

See [KNOWN-ISSUES.md](KNOWN-ISSUES.md). In short: there is no hardware accuracy claim, no head-pose
gate yet, calibration is slow and restarts on failure, Show/Lighten cannot hide system UI,
selective blur is capture-based/experimental with latency and FLAG_SECURE black-out, and the
default overlay blocks touches to apps underneath (touch pass-through is dim-only).

## License

No license file has been chosen yet.

## Third-party model attribution

- L2CS-Net (ResNet-50, Gaze360) by Ahmednull, MIT License; LiteRT fp16 conversion from `litert-community/L2CS-Gaze360-LiteRT` (Hugging Face). Used only for the optional heavy tracking model. The Gaze360-trained weights are research/non-commercial only; this asset must not ship in a product until its provenance and licence are confirmed by the client. The default iris-landmark model is MediaPipe Face Landmarker (Apache-2.0).
