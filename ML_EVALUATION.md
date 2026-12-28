# RoadEye Nexus — On-Device ML Evaluation & Methodology

This document records the architecture, preprocessing, uncertainty gating, latency tracking, and reproducible evaluation methodology for RoadEye Nexus's local road-surface classifier (`roadeye_surface_classifier.tflite`).

> **Measurement honesty notice:** All automated tests in this repository run on a host JVM using `RoadEyeSurfaceModelWeights.inferFallback` (exact FP32 weights mirrored from the bundled `.tflite` asset). Physical-device **LiteRT 2.3.0** GPU/CPU latency benchmarks and real-world road dataset validation (collected across paved, cobbled, gravel, speed-bump, and pothole routes) are tracked as on-device follow-ups and are **not** fabricated here.

---

## 1. Model Architecture

- **Asset**: `app/src/main/assets/roadeye_surface_classifier.tflite` (TFLite FlatBuffer `TFL3` v3)
- **Topology**: Fully connected MLP (`8 → 16 ReLU → 4 Softmax`, 212 trainable parameters)
- **Output Classes (`SurfaceMlLabel`)**:
  - `0`: `SMOOTH`
  - `1`: `MODERATE`
  - `2`: `ROUGH`
  - `3`: `HAZARD_SPIKE`
- **Runtime Selection (`MlRuntimeKind`)**:
  - Physical Android devices run **LiteRT 2.3.0** on `LITERT_CPU` (XNNPACK) by default for this compact 212-parameter MLP to avoid OpenGL ES delegate initialization with no EGL context on background worker threads (`LITERT_GPU` is only probed when explicitly opted in with a bound EGL context).
  - Host JVM tests / environments without native `libLiteRt.so` run `KOTLIN_FALLBACK` (`LOCAL FP32`) using mirrored weights.
- **Companion Online Anomaly Detector (`OnlineDrivingAnomalyDetector`)**:
  - Uses Welford's online algorithm to learn per-driver/vehicle mean & variance live during a trip without uploading raw data.
  - Outputs `DrivingStyleClass` (`CALIBRATING`, `ECO_SMOOTH`, `BALANCED`, `SPIRITED`, `AGGRESSIVE`) and an anomaly z-score / score (`0–100`).

---

## 2. Input Feature Vector (`RoadEyeFeatureExtractor`)

Each inference consumes an 8-element normalized `FloatArray`:

| Index | Feature | Normalization | Clamp Range |
| :---: | :--- | :--- | :---: |
| 0 | `vibrationRms` | `rms / 4.0f` | `[0.0, 3.0]` |
| 1 | `verticalPeak` | `max(|linearAccel.z|, peakLinearAccel) / 10.0f` | `[0.0, 3.0]` |
| 2 | `accelJerk` | `max(0, accelJerkMps3) / 25.0f` | `[0.0, 3.0]` |
| 3 | `gyroMag` | `‖gyro‖₂ / 2.5f` | `[0.0, 3.0]` |
| 4 | `speed` | `speedMps / 35.0f` (prefers OBD-II speed when connected, else GNSS) | `[0.0, 2.0]` |
| 5 | `audioRms` | `(rmsDbfs + 90.0f) / 70.0f` (`0.0f` when mic inactive) | `[0.0, 1.5]` |
| 6 | `audioZcr` | `zcrHz / 3000.0f` (`0.0f` when mic inactive) | `[0.0, 1.5]` |
| 7 | `crestFactor` | `(peak / max(vibrationRms, 0.15f)) / 6.0f` | `[0.0, 2.0]` |

---

## 3. Uncertainty Gating & Safe Auto-Reporting

To suppress noisy predictions and prevent false community hazard alerts (`RoadEyeMlEvaluator`):

- **Confidence Margin**: `top1Probability - top2Probability` (`[0.0, 1.0]`).
- **Uncertainty Rule**: A prediction is flagged `isUncertain = true` whenever:
  - `confidence < 0.55f` (`UNCERTAIN_CONFIDENCE_THRESHOLD`), **or**
  - `confidenceMargin < 0.15f` (`UNCERTAIN_MARGIN_THRESHOLD`).
- **Auto-Report Guard**: `OnDeviceMlManager` suppresses automatic community hazard reporting (`onHazardDetected`) while `isUncertain == true`, even if `HAZARD_SPIKE` is the top class.
- **UI Transparency**: `OnDeviceMlCard` explicitly displays `UNCERTAIN` and the measured confidence + margin (`conf · Δmargin`).

---

## 4. Latency Telemetry (`MlLatencyTracker`)

- **Sampling**: Every inference call measures wall execution time in `SystemClock.elapsedRealtimeNanos()` on the dedicated `RoadEye-LiteRT` daemon thread.
- **Aggregation**: Fixed-capacity **64-sample ring buffer** computes sorted **P50**, **P95**, and **mean** latency in milliseconds without unbounded allocation.
- **Reset Behavior**: Resetting the ML baseline clears the ring buffer so stale latencies do not mask regressions.
- **Display**: `OnDeviceMlCard` reports live `P50` and `P95` values directly under the driving-style indicator.

---

## 5. Reproducible Evaluation Pipeline

`RoadEyeMlEvaluator.evaluate(samples, inferFn)` produces an `MlEvaluationReport` containing:
- Overall accuracy
- Macro-averaged F1 score
- Per-class True Positives, False Positives, False Negatives, Precision, Recall, and F1
- Full 4×4 confusion matrix (`matrix[actual][predicted]`)

Run the automated JVM evaluation and latency tracker tests locally:

```bash
gradle :app:testDebugUnitTest --tests "com.example.RoadEyeRoadmapUnitTest"
```

---

## 6. Known Limitations & Next Physical-Device Steps

1. **Synthetic vs. real-road validation**: Current unit tests verify evaluator math, margin gating, and mirrored-weight sanity on synthetic boundary probes—not a labeled multi-vehicle, multi-device road corpus.
2. **Phone mount variance**: Pocket, dashboard, and windshield mounts shift vertical acceleration and gyro coupling; per-device axis alignment remains a future improvement.
3. **INT8 quantization & Macrobenchmark**: Comparing FP32 vs. INT8 quantized `.tflite` models requires physical low-end, mid-range, and flagship Android hardware to measure real LiteRT CPU/GPU P50/P95 latency and battery impact.
