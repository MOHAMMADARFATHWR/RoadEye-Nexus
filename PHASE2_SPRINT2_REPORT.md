# RoadEye Nexus 2.0 — Phase 2 Sprint 2 Engineering Report

**Report Date:** 2026-12-28  
**Sprint Focus:** ML Evaluation Dashboard & Real UDP Link Reliability UI (+ EGL Runtime Fix)  
**Application ID:** `com.aistudio.roadeyenexus.r7m9kx`  
**Platform Target:** Android (`minSdk 26`, `compileSdk 36.1`, `targetSdk 36`)  
**Stack:** Kotlin `2.2.10` · Jetpack Compose BOM `2025.08.00` · LiteRT `2.3.0` (CPU/XNNPACK default) · Room `2.7.0` · Firebase BOM `34.17.0` · Robolectric `4.16.1`

---

## 1. Executive Summary

Phase 2 Sprint 2 delivered an expandable **Evaluation & Latency Dashboard** directly inside the **On-Device ML Engine** card, surfaced real **UDP packet loss, dropped packets, consecutive send errors, and EMA inter-packet jitter** metrics inside the **UDP Link** card, and verified the **LiteRT CPU (XNNPACK) default** fix eliminating the four background `libEGL: call to OpenGL ES API with no current context` errors.

- **Build Status:** Debug APK compilation verified (`compile_applet` succeeded)
- **Automated Test Results:** **89 / 89 tests passing** across **14 suites** (`0` failures, `0` errors, `0` skipped, `43.080s` total test time)
- **Honesty Scope:** The in-app benchmark runs a deterministic **16-probe synthetic feature set** (4 probes per surface class) against the active runtime (`LITERT CPU` or host JVM `LOCAL FP32`). It is clearly labeled `SYNTHETIC PROBE SET` in both UI and data model—never presented as real-road corpus accuracy.

---

## 2. Changes Implemented

### 2.1 Reproducible ML Self-Evaluation Suite (`OnDeviceMlModels.kt`, `OnDeviceMlManager.kt`)
- Extended `OnDeviceMlState` with `avgLatencyMs`, `totalLatencySamples`, `uncertainCount`, and `evaluationReport`.
- Extended `MlEvaluationReport` with `datasetLabel`, `avgProbeLatencyMs`, and `evaluatedAtMs`.
- Added `RoadEyeMlEvaluator.SYNTHETIC_BENCHMARK_PROBES` (16 deterministic 8-feature vectors, 4 per class: `SMOOTH`, `MODERATE`, `ROUGH`, `HAZARD_SPIKE`) and `RoadEyeMlEvaluator.runSelfEvaluation(inferFn, evaluatedAtMs)`.
- Added `OnDeviceMlManager.runSelfEvaluation()`, executing the probe suite through `classifier.infer(...)` on the single dedicated `RoadEye-LiteRT` daemon thread so UI rendering never blocks.
- Tracked cumulative `uncertainCount` (predictions where `confidence < 0.55` or `margin < 0.15`) and reset it cleanly inside `resetBaseline()` alongside latency percentiles.
- Wired `runMlEvaluation()` cleanly through `TelemetrySessionController` → `RoadEyeViewModel` → `MainActivity`.

### 2.2 Expandable ML Evaluation Dashboard (`OnDeviceMlEvaluationPanel.kt`, `OnDeviceMlCard.kt`)
- Kept `OnDeviceMlCard.kt` compact by extracting `MlEvaluationDashboardPanel` into `OnDeviceMlEvaluationPanel.kt`.
- Added an accessible toggle button (`testTag = "ml_eval_toggle_button"`, `minimumInteractiveComponentSize()`): **Evaluation & Latency Dashboard**.
- Inside the expanded panel (`testTag = "ml_eval_dashboard_panel"`):
  - **Live Latency & Uncertainty Strip**: `P50`, `P95`, `AVG` (in ms, tabular numerals `tnum`) + `UNCERT` count + latency sample count.
  - **Run Benchmark / Re-run Button** (`testTag = "ml_run_eval_button"`): executes the active runtime probe check on demand.
  - **Summary Pills**: `ACC`, `F1` (macro), and `N=16`.
  - **Per-Class Metrics Table** (`ml_eval_row_smooth`, `ml_eval_row_moderate`, `ml_eval_row_rough`, `ml_eval_row_hazard_spike`): `CLASS`, `PREC`, `REC`, `F1`.
  - **4×4 Confusion Matrix Grid** (`testTag = "ml_confusion_matrix"`): rows = actual (`SM`, `MD`, `RG`, `HZ`), columns = predicted, diagonal hits shaded emerald, off-diagonal misses shaded crimson.
  - **Transparency Footer**: explicitly notes `SYNTHETIC PROBE SET` and measured `ms/probe` — not a labeled real-road dataset.

### 2.3 Real UDP Link Reliability Metrics (`CockpitComponents.kt`)
- Upgraded `UdpDiagnosticsCard` to display the real backend telemetry already collected by `UdpTelemetryStreamer`:
  - **`DROPPED`** (`packetsDropped`), **`LOSS %`** (`lossRatePct`), and **`JITTER`** (`avgInterPacketJitterMs`) in a crisp 3-column strip (`testTag = "udp_reliability_metrics"`) with tabular numerals (`tnum`).
  - Dynamic link health badge color on the trailing status pill: emerald (`loss < 1%` and `0` consecutive errors), amber (`loss >= 1%` or `1–2` errors), crimson (`>= 3` consecutive errors).
  - Inline consecutive send-error notice when `consecutiveErrors > 0`.

### 2.4 LiteRT Background `libEGL` Error Fix (`LiteRtSurfaceClassifier.kt`)
- Defaulted `LiteRtSurfaceClassifier` to `Accelerator.CPU` (XNNPACK) for the compact 212-parameter `8 → 16 → 4` MLP, eliminating background-thread OpenGL ES probing across LiteRT's worker pool when no EGL context is bound.
- Guarded optional GPU opt-in (`preferGpu = true`) with `EGL14.eglGetCurrentContext() != EGL14.EGL_NO_CONTEXT`.

---

## 3. Verification & Test Suite Breakdown

Command executed:
```bash
gradle :app:testDebugUnitTest -Drobolectric.dependency.repo.url=https://maven-central.storage-download.googleapis.com/maven2 --console=plain
```

| Test Suite | Tests | Failures | Errors | Skipped | Time |
| :--- | :---: | :---: | :---: | :---: | :---: |
| `com.example.MlEvalDashboardRobolectricTest` | 4 | 0 | 0 | 0 | 0.897s |
| `com.example.TripRecoveryIntegrityRobolectricTest` | 6 | 0 | 0 | 0 | 0.308s |
| `com.example.RoadEyeRoadmapUnitTest` | 7 | 0 | 0 | 0 | 0.009s |
| `com.example.RoadEyeRoadmapRobolectricTest` | 1 | 0 | 0 | 0 | 0.110s |
| `com.example.OnDeviceMlRobolectricTest` | 3 | 0 | 0 | 0 | 0.359s |
| `com.example.OnDeviceMlUnitTest` | 5 | 0 | 0 | 0 | 0.007s |
| `com.example.CommunityHazardRobolectricTest` | 4 | 0 | 0 | 0 | 20.262s |
| `com.example.CommunityHazardUnitTest` | 5 | 0 | 0 | 0 | 0.030s |
| `com.example.FirestoreRelationRobolectricTest` | 5 | 0 | 0 | 0 | 2.001s |
| `com.example.FirestoreRelationUnitTest` | 10 | 0 | 0 | 0 | 0.485s |
| `com.example.LiveIslandRobolectricTest` | 7 | 0 | 0 | 0 | 1.413s |
| `com.example.LiveIslandUnitTest` | 6 | 0 | 0 | 0 | 0.022s |
| `com.example.ExampleRobolectricTest` | 13 | 0 | 0 | 0 | 17.098s |
| `com.example.ExampleUnitTest` | 13 | 0 | 0 | 0 | 0.079s |
| **TOTAL (14 Suites)** | **89** | **0** | **0** | **0** | **43.080s** |

### Sprint 2 Scenarios Verified (`MlEvalDashboardRobolectricTest`)
1. `runSelfEvaluation()` executes all 16 probes (`4×4` confusion matrix summing to `16`), records real non-negative probe latency, labels `SYNTHETIC PROBE SET`, and passes `>= 0.85` accuracy and macro-F1 thresholds on mirrored weights.
2. Expanding `OnDeviceMlCard` renders `P50`, `P95`, `AVG`, and `UNCERT` tiles and triggers `onRunEvaluation` when tapping **Run Benchmark**.
3. With a populated `MlEvaluationReport`, the expanded panel displays `N=16`, all 4 per-class metric rows, the 4×4 confusion matrix, and switches the action label to **Re-run**.
4. `UdpDiagnosticsCard` displays `DROPPED`, `LOSS %`, `JITTER`, and the consecutive send-error warning line with exact formatted values.

---

## 4. Next Recommended Sprints

- **Sprint 3 — Hazard Intelligence:** Surface freshness decay and `VERIFIED` / `CORROBORATED` / `REPORTED` badges in the Nearby Hazard Radar card plus map-based hazard history.
- **Sprint 4 — Vehicle Health Intelligence:** Render supported OBD-II PIDs, categorized DTCs, and `Obd2DiagnosticReport` health history in the app UI.
- **Sprint 5 — Automotive Connectivity:** Reconnect stress testing and Android Auto category eligibility review.
- **Sprint 6 — Release Engineering:** Detekt, dependency audit checks, crash reporting, Macrobenchmark baselines, and demo video.
