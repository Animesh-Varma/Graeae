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
   eyes into a 2-D vector. Both local models use the same calibration and gating pipeline, and
   eye-blink blendshapes gate validity in every model.
4. **Selectable calibration detail (Fast 5 / Quick 9 / Standard 17 / Detailed 25) + saved local
   profile** — stored in prefs and chosen on the home screen. All presets use safe edge-inset
   targets (`max(16dp, 2.5% of side)`, top/bottom capped at 48dp, corners +6dp) and fit weighted
   ridge regressions (centre 1.5, inner 1.25, edge 1.0) with weighted leave-one-out CV and true
   unpenalised-intercept leverage. **Fast (5 points, experimental, ~7 s)**: centre + 4 corners,
   iris4 linear/regularised only (the existing solver still requires ≥9 points for pose/square
   tiers). **Quick (9 points, ~12 s)**: centre + 4 corners + 4 edge midpoints, iris4 linear only.
   **Standard (17 points, default, ~22 s)**: Loupe's edge-rich layout adding long-edge quarters and
   inner 30/70 points, iris4 + gated pose tier. **Detailed (25 points, ~32 s)**: Standard plus
   remaining edge quarters and inner midpoints, iris4 + gated pose + gated quadratic square terms
   (`tL²,tR²,vL²,vR²`). Pose terms need ≥15 points and per-feature movement variance (yaw ≥1°,
   pitch ≥0.8°, face/scale ≥0.005); squares need ≥25 points; a richer tier is selected only if
   weighted LOO RMS improves ≥10% (active features capped near n/2).
   On a successful calibration (and after each accepted tap anchor) Graeae saves a compact local
   profile in `graeae_prefs`: fitted ridge parameters, base calibration points, tap anchors,
   tracking model, preset and screen geometry. On the next launch, if the screen geometry,
   model and preset still match and the JSON validates, it shows **Saved calibration restored —
   Start tracking** and resumes tracking on camera-ready without repeating the dots. The profile
   is cleared on screen size/orientation change, model/preset change, corrupt data, **Clear
   saved calibration**, or user **Recalibrate**.
   Each point discards 8 settle frames, captures 30 (retakes if spread > 0.02). Centre/inner/edge
   LOO slices are logged; Loupe's strict 0.04/0.05/0.07 soft thresholds are warnings, while hard
   gates reject only gross inconsistency (centre/global > 0.45×minDim, inner/edge > 0.35×minDim,
   any point > 1.10×minDim) because the real Pixel 9 17-point capture measured centre 288 px /
   inner 154 / edge 233. Diagnostics are logged under `GraeaeML`. No slope sign is assumed.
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
   (N points)** button reruns the selected preset's calibration in place.

6. **System overlay modes** — a foreground `GazeOverlayService` (camera + specialUse FGS
   types; + mediaProjection while Blur capture is active) owns tracking and a full-screen
   `TYPE_APPLICATION_OVERLAY` window, hidden while Graeae's own UI is resumed and shown over
   other apps. **Show** (default): exact opaque scrim with a feathered transparent circular hole at
   the gaze point. **Dim**: translucent scrim. **Blur (experimental, Android 14+)**: MediaProjection
   single-app capture, app-side blurred backdrop and the same frame unblurred inside the feathered
   hole (`blurFallback` Show/Dim on cancellation, stop, error or protected content).
   **Touch pass-through (pass-through click)**: when enabled, the overlay uses
   `FLAG_NOT_TOUCHABLE` and window alpha is capped at `InputManager.getMaximumObscuringOpacityForTouch()`
   (0.8), so taps reach the app below. Its backdrop can be a **Dark scrim** with an adjustable
   pass-through darkness/opacity (0–80%, with transparency controlled by window alpha; not a
   privacy shield) or **Blur** (capture-based, Android 14+, with the same single-app capture
   consent; the gaze hole stays transparent over the live app and Blur below API 34 is
   disabled/falls back to the dark scrim). Normal Show/Dim/Blur behavior is preserved when
   pass-through is off. The service adapts to display changes, pauses on screen off, and exposes
   overlay settings (hole size, softness, darkness, scrim/pointer colours, pointer ring,
   crosshair, blur radius/fallback, smoothing 0.20–1.20 Hz, brief prediction toggle, nudge
   offsets, touch pass-through backdrop/opacity, keep-screen-on). Because Android 12+ clamps
   `FLAG_NOT_TOUCHABLE` overlays with alpha > 0.8 down to 0.8, the default privacy shield omits
   `FLAG_NOT_TOUCHABLE` (fully opaque, consumes touches).

## Project layout

```
app/src/main/java/dev/animeshvarma/graeae/
  gaze/    pure Kotlin: IrisFeatures, BlendshapeFeatures, GazeCalibration, CalibrationLayout, OneEuroFilter, GazeSession
  ml/      GazeTrackerEngine (CameraX + MediaPipe + iris features), ErrorReporter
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
2. Choose a **Calibration detail** preset on the home screen: **Fast (5 points, experimental)**,
   **Quick (9 points)**, **Standard (17 points, default)** or **Detailed (25 points)**. Tap
   **Initiate Neural Calibration**. The screen shows "Starting camera…" until the camera is bound,
   then the dots for that preset (centre first; progress copy shows "Point X of N"). Each point
   takes ~1.3 s (Fast ~7 s, Quick ~12 s, Standard ~22 s, Detailed ~32 s). Hold your gaze on each
   dot until its ring fills, keeping the phone steady. If a valid saved profile matches the screen
   geometry, model and preset, the home screen instead shows **Saved calibration restored — Start
   tracking**; tap **Start tracking** to skip the dots (or **Clear saved calibration** to redo
   them).
3. If no face is found for about 1.5 s, the overlay says "No face detected — hold the phone at
   arm's length in even light." (or "Eyes closed — look at the dot."). If the calibration is
   rejected (not enough eye movement, degenerate/failed fit, or grossly inconsistent LOO) the
   reason is held on screen and a **Retry calibration** button restarts the preset's points.
4. Once calibrated, the pointer follows your gaze smoothly, glides at display rate, dims and
   coasts briefly if tracking is lost, and holds (never coasts) through blinks. If it drifts as
   posture or eye geometry changes, tap anywhere you are actually looking to add a drift anchor
   (the map refits online and accepted anchors are saved in the local profile); **Recalibrate
   (N points)** clears the saved profile and reruns the full calibration if needed.
   **Terminate Tracking** or **Cancel** stops the camera.
5. **Overlay modes**: open **Overlay settings** (from the idle or tracking screen) to pick
   Show/Dim/Blur, adjust hole size, edge softness, darkness, pointer/crosshair, blur radius and
   fallback, smoothing, prediction, offsets, keep-screen-on, and **Let touches through
   (pass-through click)** with its dark-scrim opacity slider (0–80%) or experimental Blur backdrop
   (Android 14+; disabled/falls back to dark scrim below Android 14). Grant "Display over other
   apps" via the settings card (or system Settings). Tap **Start overlay over other apps** from
   the tracking screen; for Blur (normal or pass-through, Android 14+) accept the system
   screen-capture dialog and pick a single app. Press Home/switch apps: the overlay appears over the other app
   and is hidden while Graeae's UI is in front. Stop it with **Stop overlay** (or the notification
   action). Requires `POST_NOTIFICATIONS` for the foreground notification (denial only hides the
   notification; Android shows the FGS in Task Manager).

## Privacy

- `AndroidManifest.xml` declares `CAMERA`, `SYSTEM_ALERT_WINDOW` (overlay special access),
  `FOREGROUND_SERVICE` + `FOREGROUND_SERVICE_CAMERA` / `FOREGROUND_SERVICE_MEDIA_PROJECTION` /
  `FOREGROUND_SERVICE_SPECIAL_USE`, and `POST_NOTIFICATIONS`. `INTERNET`,
  `ACCESS_NETWORK_STATE` (MediaPipe `datatransport`) are stripped in the manifest with
  `tools:node="remove"`; the app still has **no network permission and no cloud component**.
  MediaPipe statistics warnings are harmless; no upload is possible.
- Only the Apache-2.0 MediaPipe face/iris model (`app/src/main/assets/face_landmarker.task`) is
  bundled; nothing is downloaded.
- Overlay Blur capture uses MediaProjection only when the user grants screen capture; frames stay
  in memory (no files, recording, logs of pixels, or network upload).
- The saved calibration profile is a small JSON string in app-private `graeae_prefs`: fitted ridge
  weights, per-point eye/pose features (not images), tap anchors, selected model/preset and screen
  geometry. It contains no contacts, account, device identifiers or secrets, is never uploaded,
  and is cleared by **Clear saved calibration**, **Recalibrate**, or mismatch/corruption.

## Known issues

See [KNOWN-ISSUES.md](KNOWN-ISSUES.md). In short: there is no hardware accuracy claim, no head-pose
gate yet, first calibration still takes ~7–32 s (a valid saved profile skips repeats) and restarts
on failure, Show/Lighten cannot hide system UI,
selective blur is capture-based/experimental with latency and FLAG_SECURE black-out, and the
default overlay blocks touches to apps underneath; touch pass-through (0–80% dark scrim or
experimental API 34+ Blur backdrop) is not a privacy shield.

## License

No license file has been chosen yet.

## Third-party model attribution

- MediaPipe Face Landmarker (Apache-2.0) is the only bundled third-party model.
