# Known issues — Graeae pre-PoC

Honest limits of the current build (pre-PoC, unreleased). Do not claim accuracy that is not listed
as verified here.

## Tracking accuracy is unverified on hardware

- No physical front camera was available while this build was written: the emulator front feeds had
  no face (synthetic scene; host webcam frames were not delivered to the emulator). Face detection,
  iris extraction, 17-point edge calibration convergence, weighted ridge/slice LOO gates,
  pose-conditioned accuracy, tap-anchor refitting, pointer accuracy, mirroring/sign on real
  hardware, blink gating, One Euro feel, display-rate glide, latency, coasting behaviour and
  thermal behaviour are **unverified** on the 22 Dec build.
- There is **no accuracy claim**. A 9-dot sweep on a physical device (Pixel 9 / Realme 7), reporting
  error in pixels and as a percentage of `min(W, H)` at two distances and with/without glasses, is
  still required.
- The emulator instrumentation test covers camera open, the calibration overlay and the camera-error
  state only; a successful calibration is proven by JVM tests with synthetic iris data, not on a
  device.
- The drift fixes (per-eye features, head pose/translation conditioning, weighted 17-point ridge
  map, tap anchors) are unit-tested on synthetic data; the magnitude of each effect on the Pixel 9's
  front camera has **not** been measured on a face. In particular, head-pose weights can only be
  learned if the pose actually varies during calibration or through tap anchors.

## Calibration

- Calibration uses Loupe's 17-point edge-rich layout: centre first, then 4 corners, 4 edge
  midpoints, 4 quarter points on the two long edges (portrait left/right; landscape top/bottom),
  then 4 inner points at 30%/70%. Targets sit at `max(16dp, 2.5% of side)` inset (top/bottom
  capped at 48dp, corners +6dp for bezel), leaving ~2.5-4% edge band instead of 10%. Each point
  takes ~1.3 s (8 discarded + 30 captured frames at ~30 fps, ~20-25 s total) and is retaken if
  the trimmed gaze/per-eye spread exceeds 0.015. Hold the phone steady during capture. Tradeoff:
  longer than the previous 9-point flow, shorter than the alternative 25-point 5×5 grid.
- The tiered ridge map is weighted (centre 1.5, inner 1.25, edge 1.0), selects regularisation by
  weighted LOO with correct unpenalised-intercept leverage, enables pose/position terms at >=15
  points only for features exceeding movement-variance thresholds, enables quadratic iris terms
  only at >=40 points, caps active features near n/2, and accepts a richer tier only if weighted
  LOO RMS improves >=10%. Stratified centre/inner/edge LOO slices are logged and gated at
  0.04/0.05/0.07 of `min(W,H)` px (≈43/54/76 px on 1080); these thresholds are starting points
  from Loupe's memo and are **unverified/tunable** on the real front camera, so a clean-looking
  calibration could still be rejected or a noisy one accepted until measured on device. LOO,
  tier, lambda, active features and slice values are logged under `GraeaeML` ("Calibration point
  ..." also logs per-eye, yaw/pitch and face metrics, "Calibration ok:", "Calibration failed:").
  Failure thresholds also include fewer than 9 points, range < 0.004 on gaze/per-eye features,
  fewer than 2 varying features, or a failed fit.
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
  ~1.5 s. Up to 40 anchors are kept; each accepted tap refits the ridge map on the 17 base points
  plus anchors. A slow unlabelled centre bias and a single-dot re-anchor
  prompt were **not** implemented: without a label a slow bias cannot tell drift from an
  off-centre fixation, and tap anchors already provide labelled updates at any point on screen.
  The full 17-point recalibration remains as a manual fallback.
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

## Coordinates and orientation

- Pointer and calibration coordinates are pixels of the Scaffold content area (system-bar insets
  excluded). Pointer radii and the calibration target are raw pixels, not density-scaled.
- Mid-session rotation is not supported: a content-size change resets the session to idle and asks
  for calibration again ("Screen changed — calibrate again."). The analysis target rotation is not
  updated dynamically.

## Local-only dependency detail

- MediaPipe `tasks-core` depends on `datatransport` (its stats logger is created unconditionally)
  and declares `INTERNET` and `ACCESS_NETWORK_STATE`; LiteRT's NPU manager declares foreground
  service, wake lock and boot permissions. All are stripped from the merged manifest with
  `tools:node="remove"`; `aapt2 dump permissions` shows `CAMERA` only (plus AndroidX's
  dynamic-receiver permission). The app only uses GPU/CPU LiteRT compilation. The decision between
  keeping the dependency with stripped permissions and blocking it at the module level is still
  open. MediaPipe's stats logger may print harmless `TransportRuntime ... ACCESS_NETWORK_STATE`
  warnings when connectivity changes; the permission is stripped and no upload is possible.

## Heavy model (L2CS) liability

- The bundled `l2cs_gaze_fp16.tflite` (ResNet-50, L2CS-Net trained on Gaze360, ~48 MB) is
  experimental and selectable on the home screen. It does **not** solve calibration drift: it is a
  generic appearance gaze model with no notion of this screen or the user's posture, so it still
  needs per-user calibration and drift handling (the same 17-point ridge map and tap anchors apply).
- **Licence/provenance:** L2CS code is MIT, but the Gaze360-trained weights are
  research/non-commercial only under the Gaze360 dataset terms. The provenance of the local
  `.tflite` conversion from `litert-community/L2CS-Gaze360-LiteRT` is unverified. This asset must
  not ship in a product until the client confirms or replaces it; the default iris-landmark model
  uses Apache-2.0 MediaPipe Face Landmarker.
- Research review (18 Dec) found no evidence that higher camera resolution, GPU delegate, IMAGE mode
  or a heavier landmark model improves iris accuracy: Face Landmarker input is fixed 256×256 and
  `LIVE_STREAM` already gives temporal smoothing.

## Not in this build

- No privacy mask / selective-unblur feature yet; the pointer is the whole PoC.
