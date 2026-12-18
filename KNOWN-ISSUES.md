# Known issues — Graeae pre-PoC

Honest limits of the current build (pre-PoC, unreleased). Do not claim accuracy that is not listed
as verified here.

## Tracking accuracy is unverified on hardware

- No physical front camera was available while this build was written: the emulator front feeds had
  no face (synthetic scene; host webcam frames were not delivered to the emulator). Face detection,
  iris extraction, nine-point calibration convergence, pose-conditioned ridge accuracy, tap-anchor
  refitting, pointer accuracy, mirroring/sign on real hardware, blink gating, One Euro feel, latency
  and thermal behaviour are **unverified** on the 18 Dec build.
- There is **no accuracy claim**. A 9-dot sweep on a physical device (Pixel 9 / Realme 7), reporting
  error in pixels and as a percentage of `min(W, H)` at two distances and with/without glasses, is
  still required.
- The emulator instrumentation test covers camera open, the calibration overlay and the camera-error
  state only; a successful calibration is proven by JVM tests with synthetic iris data, not on a
  device.
- The drift fixes (per-eye features, head pose/translation conditioning, smooth 9-point ridge map,
  tap anchors) are unit-tested on synthetic data; the magnitude of each effect on the Pixel 9's
  front camera has **not** been measured on a face. In particular, head-pose weights can only be
  learned if the pose actually varies during calibration or through tap anchors.

## Calibration

- Calibration uses a 3×3 grid (9 points, 10%/50%/90% of each axis). Each point takes about 1.3 s
  (8 discarded + 30 captured frames at ~30 fps, ~11-12 s total) and is retaken if the trimmed
  spread across gaze/per-eye features exceeds 0.015. Hold the phone steady during the capture.
- The tiered ridge map selects regularisation by leave-one-out cross-validation with the correct
  unpenalised-intercept leverage, and only enables pose/position terms (at >= 18 samples) or
  quadratic terms (at >= 30 samples) when LOO improves by at least 10%. Baseline 9-point
  calibration is therefore a stable linear per-eye iris map; LOO residual in pixels, tier, lambda
  and active features are logged under logcat tag `GraeaeML` ("Calibration point ..." now also
  logs per-eye, yaw/pitch and face metrics, "Calibration ok:", "Calibration failed:"). Failure
  thresholds are fewer than 9 points, range < 0.004 on gaze/per-eye features, fewer than 2
  varying features, or a failed fit; a high LOO residual is reported but does not reject the
  calibration (real front-camera vertical features are noisy and rejecting would loop retries).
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
  fixation are excluded instead of rejecting the whole window. Ignored/saved taps show feedback on
  the tracking screen for ~1.5 s. Up to 40 anchors are kept; each accepted tap refits the ridge
  map on the 9 base points plus anchors. A slow unlabelled centre bias and a single-dot re-anchor
  prompt were **not** implemented: without a label a slow bias cannot tell drift from an
  off-centre fixation, and tap anchors already provide labelled updates at any point on screen.
  The full 9-point recalibration remains as a manual fallback.
- MediaPipe's `datatransport` stats logger may print harmless `TransportRuntime ... ACCESS_NETWORK_STATE`
  warnings when connectivity changes; the permission is stripped and no upload is possible.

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
  needs per-user calibration and drift handling (the same 9-point ridge map and tap anchors apply).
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
