# Known issues — Graeae pre-PoC

Honest limits of the current build (pre-PoC, unreleased). Do not claim accuracy that is not listed
as verified here.

## Tracking accuracy is unverified on hardware

- No physical front camera was available while this build was written: the emulator front feeds had
  no face (synthetic scene; host webcam frames were not delivered to the emulator). Face detection,
  iris extraction, Fast/Quick/Standard/Detailed calibration convergence, weighted ridge/slice LOO
  gates, saved-profile restore and anchor persistence,
  pose-conditioned accuracy, tap-anchor refitting, pointer accuracy, mirroring/sign on real
  hardware, blink gating, One Euro feel, display-rate glide, latency, coasting behaviour and
  thermal behaviour are **unverified** on the current build.
- There is **no accuracy claim**. A 9-dot sweep on a physical device (Pixel 9 / Realme 7), reporting
  error in pixels and as a percentage of `min(W, H)` at two distances and with/without glasses, is
  still required.
- Overlay Show/Dim drawing, overlay permission gating and window recipe are tested in JVM tests +
  Android 13/17 emulator instrumented tests; real-app touch behaviour, rotation, system-UI
  overlays, Battery/thermal and Blur capture with a real MediaProjection consent are unverified
  on hardware (see "System overlay modes" below).
- The emulator instrumentation test covers camera open, the calibration overlay, overlay controls
  and the camera-error state only; a successful calibration, saved-profile restore and Fast preset
  accuracy are proven by JVM tests with synthetic iris data, not on a face/device.
- The drift fixes (per-eye features, head pose/translation conditioning, weighted preset ridge
  map, tap anchors) are unit-tested on synthetic data; the magnitude of each effect on the Pixel 9's
  front camera has **not** been measured on a face. In particular, head-pose weights can only be
  learned if the pose actually varies during calibration or through tap anchors.

## Calibration

- Calibration detail is user-selectable (persisted `calibration_preset`): **Fast (5,
  experimental)** = centre + 4 corners, iris4 linear/regularised only (~7 s; pose/square tiers
  still require 9+ points); **Quick (9)** = centre + 4 corners + 4 edge midpoints, iris4 only
  (~12 s); **Standard (17, default, unchanged)** = Loupe's edge-rich layout with long-edge
  quarters + inner 30/70 points, iris4 + gated pose (~22 s); **Detailed (25)** = Standard +
  remaining edge quarters + 4 inner midpoints, iris4 + gated pose + gated quadratic squares
  (tL²,tR²,vL²,vR²) (~32 s). Targets sit at `max(16dp, 2.5% of side)` inset (top/bottom capped
  48dp, corners +6dp). Each point takes ~1.3 s (8 discarded + 30 captured frames) and retakes if
  trimmed spread exceeds 0.02. Fast is a convenience/experiment: 5 points cannot identify
  posture/quadratic terms, so its accuracy is expected to be lower than Standard and has **not**
  been measured on hardware; the default remains Standard until a Pixel 9/Realme 7 comparison
  passes.
- **Saved local calibration profile:** after a successful calibration and each accepted tap
  anchor, Graeae stores a versioned JSON profile in `graeae_prefs` (fitted ridge weights, base
  eye/pose feature points, tap anchors, model, preset and screen geometry; no images, contacts,
  account or device IDs). If geometry/model/preset match and the JSON validates, the home screen
  offers **Saved calibration restored — Start tracking** and the session resumes TRACKING as soon
  as the camera is ready, without repeating dots. It is invalidated/cleared on width/height or
  inset change (orientation swaps dimensions), model/preset change, corrupt JSON, **Clear saved
  calibration**, or **Recalibrate**. Live restore on the Pixel 9 and anchor persistence across
  process death are unit-tested with synthetic data / codec round-trips, but not yet verified on a
  real face. The pref is app-private plain JSON, not hardware-backed encrypted storage.
- **23 Dec calibration failure fix:** the 17-point capture on Pixel 9 succeeded at every dot but
  was rejected by Loupe's strict slice gates (real weighted LOO: rms 219.6 px, centre 287.6,
  inner 153.8, edge 232.6, train 161.8; strict limits were 43/54/76 px). Those strict limits
  are now logged as `softWarnings`; hard gates reject only gross inconsistency (centre/global
  >0.45×minDim, inner/edge >0.35×minDim, any point >1.10×minDim) plus geometry/range/fit checks.
  Pose/quadratic/squares tiers remain LOO-gated (>=10% improvement) with movement-variance gates;
  Detailed's 25 points enable the squares tier (iris4+squares4 improved real 17pt LOO 220→167 px,
  centre 287→108 px in offline analysis). The relaxed hard limits and Detailed tier are
  unit-tested with the real Pixel 9 capture fixture and synthetic data, but long-run behaviour on
  more faces/lighting still needs measurement.
- There is no explicit head-pose gate on sample validity: validity uses face presence and blink
  blendshapes only. Extreme head angles can degrade iris ratios; they are now also features in the
  fit, but no hard rejection is applied.
- Calibration needs a detectable face in view. With none for ~1.5 s the overlay shows "No face
  detected — hold the phone at arm's length in even light."; blink gating shows "Eyes closed — look
  at the dot." Live-camera detection with a real face has not been re-verified on the Pixel 9 after
  this change.
- **Tap anchors** are accepted only during tracking, using the newest stable suffix of the 0.5 s
  before the tap (at least 3 valid samples, spread <= 0.05), with a residual <= 15% of the screen
  diagonal from the current estimate. Tapping follows a saccade, so older frames from the previous
  fixation are excluded instead of rejecting the whole window. A refit is rejected if it worsens
  edge LOO beyond its limit by >10% (the absolute-limit guard avoids rejecting useful anchors on
  a near-zero synthetic baseline). Ignored/saved taps show feedback on the tracking screen for
  ~1.5 s. Up to 40 anchors are kept; each accepted tap refits the ridge map on the preset's base points
  plus anchors. A slow unlabelled centre bias and a single-dot re-anchor
  prompt were **not** implemented: without a label a slow bias cannot tell drift from an
  off-centre fixation, and tap anchors already provide labelled updates at any point on screen.
  The preset's full recalibration remains as a manual fallback.
- MediaPipe's `datatransport` stats logger may print harmless `TransportRuntime ... ACCESS_NETWORK_STATE`
  warnings when connectivity changes; the permission is stripped and no upload is possible.

## Smoothing and coasting tradeoffs

- Filtering follows Loupe's 22 Dec memo: median-of-3 on features; One Euro min cutoff 0.35 Hz,
  dCutoff 0.80 Hz, beta 6 per normalised u/s with a 0.10 u/s noise floor (≈108 px/s at 1080),
  8 Hz saccade fast-path for raw steps >0.025 u (≈27 px) held 130 ms, dt clamped 8–100 ms, gaps
  >250 ms reset; clamp after filtering. A 16 ms ticker glides up to one frame (33 ms) between
  samples when filter speed exceeds the noise floor; the pointer dims to alpha 0.55 when
  confidence <0.75. This adds slight saccade latency versus an unsmoothed filter; parameters are
  starting points to sweep on a recorded raw trace, not measured on the device.
- Coasting uses a least-squares slope over the last 4 accepted samples within 120 ms (zero below
  0.02 u displacement, capped at 3.0 u/s), exponential damping tau 100 ms over a 160 ms horizon,
  capped at 5% of `min(W,H)` (≈54 px at 1080), then freezes at brightness 0.55 until the existing
  hold expiry (300 ms no face / 500 ms closed eyes). Blinks hold the pointer (never coast), reset
  filter velocity, resume smoothly if the eye reopens within 0.12 u and snap for a blink-saccade.
  Prediction is heuristic and unverified on a real face; it can overshoot a reversal, hence the
  short horizon/distance cap. A separate explicit outlier-gate counter is not implemented beyond
  median-of-3 plus resume/snap thresholds.

## System overlay modes

- **Blur mode is capture-based and approximate.** It is the only way to blur other apps while
  keeping the area you look at sharp. It needs a MediaProjection consent every session, a
  `mediaProjection` foreground service, and Android 14+ single-app capture. Expect ~2-5 frames of
  extra motion lag; normal Blur shows a captured frame in the hole, while pass-through Blur keeps
  the gaze hole transparent over the live app and shows the blurred capture at the chosen window
  opacity (≤80%). Both are experimental/unverified on hardware.
- **Protected content is black.** Windows marked `FLAG_SECURE` (banking, password, DRM video) are
  excluded from screen capture. Blur falls back to Show/Dim with a message.
- **Whole-screen capture includes this overlay** (Android <14, or if user picks "Entire screen"):
  the blurred layer feeds back into the next frame (over-darkening/ghosting). Use single-app
  capture in the system dialog. Not available below Android 14 with a hole.
- **Blur needs Android 14+ capture; below API 34 Blur (normal mode and pass-through backdrop) is
  disabled in the UI and falls back to Show/Dim or the dark pass-through scrim with a message.**
- **Show/Lighten cannot hide system-drawn UI**: status bar icons, navigation bar, keyboard (IME),
  notification shade, lock screen and system dialogs are drawn above the overlay. An app can
  also hide our overlay (`setHideOverlayWindows`) on password/banking screens.
- **Pass-through click / touch behavior.** Input is per-window, not per-region. Android 12+
  `DisplayPolicy` automatically clamps `TYPE_APPLICATION_OVERLAY` windows carrying
  `FLAG_NOT_TOUCHABLE` and alpha > 0.8 down to 0.8 (official compat behaviour). The default
  privacy shield (`touchPassThrough = false`) therefore omits `FLAG_NOT_TOUCHABLE`: it consumes
  touches and stays fully opaque (outside the hole), so Show/Dim/Blur behavior is unchanged when
  pass-through is off. Enabling **Let touches through (pass-through click)** re-adds
  `FLAG_NOT_TOUCHABLE` and sets window alpha to `passThroughDim` (0–80%, capped by
  `InputManager.getMaximumObscuringOpacityForTouch()`), controlling darkness/transparency; the
  backdrop is either a dark scrim (drawn opaque in-view, transparency via window alpha; a dim,
  **not** a privacy shield) or experimental capture Blur on Android 14+ with dark-scrim fallback.
  A small always-touchable handle window is not implemented; notification/app toggle stops the
  shield. Pass-through Blur and real-device touch behavior are unverified on hardware.
- **Screen lock stops capture** (system auto-stop). Each session needs fresh consent; no
  background auto-restart (Android 15 SYSTEM_ALERT_WINDOW/visible-overlay rule, Android 12+
  background FGS restrictions). `ACTION_SCREEN_OFF` stops tracking/overlay; restart from the app.
- **Battery**: camera + MediaPipe + overlay (+ capture) is heavy; analysis is throttled by the
  16 ms ticker/overlay invalidation only while moving; Blur capture is throttled to ~30 fps.
  Long sessions may warm the phone; numbers not yet measured on device.
- **Screenshots/recordings include the overlay** by default (FLAG_SECURE would blank them and
  break capture).
- **OEM permission screens** (Realme/ColorOS etc.) may need an extra "display over other apps"
  / background switch; the app shows instructions when `canDrawOverlays` stays false.
- **Accuracy**: pointer/hole position quality is that of the gaze tracker (edge calibration,
  drift, coasting); the overlay does not improve it. Eye-track limitation: it is the area you
  look at, not a verified secret zone.
- **Overlay rotation/capture resize**: the service listens for display changes and capture
  resize callbacks, but gaze calibration coordinates are content-area/portrait-based; rotation
  behaviour and selected-app capture alignment are unverified on hardware.
- **MediaProjection Blur path is unverified in this build**: consent dialog, single-app capture,
  capture frames, fallback on cancel/stop/protected content, pass-through Blur backdrop, and FGS
  mediaProjection type have not been exercised on a real device; Show/Dim rendering, pass-through
  window-alpha/flags and the window recipe were verified on Android 13/17 emulators.

## Coordinates and orientation

- Pointer and calibration coordinates are pixels of the Scaffold content area (system-bar insets
  excluded). Pointer radii and the calibration target are raw pixels, not density-scaled.
- Mid-session rotation is not supported: a content-size change resets the session to idle and asks
  for calibration again ("Screen changed — calibrate again."). The analysis target rotation is not
  updated dynamically.

## Local-only dependency detail

- MediaPipe `tasks-core` depends on `datatransport` (its stats logger is created unconditionally)
  and declares `INTERNET` and `ACCESS_NETWORK_STATE`; both are stripped from the merged manifest
  with `tools:node="remove"`. The app's own service declares only camera / mediaProjection /
  specialUse FGS types plus `SYSTEM_ALERT_WINDOW` and `POST_NOTIFICATIONS`; the bundled
  `face_landmarker.task` is the only third-party model. MediaPipe's stats logger may print
  harmless `TransportRuntime ... ACCESS_NETWORK_STATE` warnings when connectivity changes; the
  permission is stripped and no upload is possible.

## Not in this build

- No draggable always-touchable handle window (`showHandle` is stored but not implemented); use
  the notification action or the app to stop an opaque overlay.
- No `FLAG_BLUR_BEHIND` whole-screen blur cosmetic (selective blur uses the capture path).
- No persistent/background auto-restart of overlay or projection after screen lock/process death.
