# Known issues — Graeae pre-PoC

Honest limits of the current build (pre-PoC, unreleased). Do not claim accuracy that is not listed
as verified here.

## Tracking accuracy is unverified on hardware

- No physical front camera was available while this build was written: the emulator front feeds had
  no face (synthetic scene; host webcam frames were not delivered to the emulator). Face detection,
  iris extraction, five-point calibration convergence, pointer accuracy, mirroring/sign on real
  hardware, blink gating, One Euro feel, latency and thermal behaviour are **unverified**.
- There is **no accuracy claim**. A 9-dot sweep on a physical device (Pixel 9 / Realme 7), reporting
  error in pixels and as a percentage of `min(W, H)` at two distances and with/without glasses, is
  still required.
- The emulator instrumentation test covers camera open, the calibration overlay and the camera-error
  state only; a successful calibration is proven by JVM tests with synthetic iris data, not on a
  device.

## Calibration

- Calibration needs about 40 valid frames per point (10 discarded + 30 captured, about 6.7 s per
  point at 30 fps) and restarts from the first point on a residual or direction failure.
- There is no head-pose/yaw gate yet: validity uses face presence and blink blendshapes only.
  Extreme head angles can degrade iris ratios.
- Calibration needs a detectable face in view. With none for ~1.5 s the overlay shows "No face
  detected — hold the phone at arm's length in even light."; blink gating shows "Eyes closed — look
  at the dot." Live-camera detection with a real face has not been re-verified on the Pixel 9 after
  the MediaPipe 0.10.35 upgrade.
- Calibration failures stay on screen until "Retry calibration"; per-point averages/spreads and the
  solve's reason, points, coefficients, residuals and limits are logged under logcat tag `GraeaeML`
  ("Calibration point ...", "Calibration ok:", "Calibration failed:"). Residual limits are centre
  <= 5% and max <= 15% of `min(W, H)`. Each point takes 15 settle + 45 captured valid frames
  (~10-15 s total at 20-30 fps) and is retaken if its trimmed spread exceeds 0.08 of eye width.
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
  and declares `INTERNET` and `ACCESS_NETWORK_STATE`. Both permissions are stripped from the merged
  manifest with `tools:node="remove"`; `aapt2 dump permissions` on the APK shows `CAMERA` only. The
  decision between keeping the dependency with stripped permissions and blocking it at the module
  level is still open.

## Not in this build

- No privacy mask / selective-unblur feature yet; the pointer is the whole PoC.
- L2CS-Net appearance-based gaze is deferred: its Gaze360 weights are non-commercial research, and
  the provenance of the local `.tflite` file was unverified. No TFLite/LiteRT dependency or model
  asset is included.
