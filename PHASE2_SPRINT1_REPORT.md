# RoadEye Nexus 2.0 — Phase 2 Sprint 1 Engineering Report

**Report Date:** 2026-12-28  
**Sprint Focus:** Trip Recovery & Data Integrity (+ Earlier Roadmap Foundations)  
**Application ID:** `com.aistudio.roadeyenexus.r7m9kx`  
**Platform Target:** Android (`minSdk 26`, `compileSdk 36.1`, `targetSdk 36`)  
**Stack:** Kotlin `2.2.10` · Jetpack Compose BOM `2025.08.00` · Room `2.7.0` (KSP `2.3.5`) · LiteRT `2.3.0` · Firebase BOM `34.17.0` · Robolectric `4.16.1`

---

## 1. Executive Summary

Phase 2 Sprint 1 hardened RoadEye Nexus against trip data loss, duplicate cloud uploads, interrupted sync workers, and silent SQLite schema wipes, while adding RFC-4180 CSV exports alongside JSON in the **Trips** tab. Every Sprint 1 integrity guarantee is backed by automated JVM and Robolectric failure tests against the real Room SQLite engine, alongside earlier roadmap foundations for on-device ML latency/evaluation, community hazard freshness/clustering, OBD-II PID discovery, UDP loss/jitter telemetry, and GitHub Actions CI.

- **Build Status:** Debug APK compilation verified (`compile_applet` succeeded)
- **Automated Test Results:** **85 / 85 tests passing** across **13 suites** (`0` failures, `0` errors, `0` skipped, `32.209s` total test time)
- **Honesty Scope:** All test metrics below were executed on the host JVM / Robolectric SDK `36`. Physical-device LiteRT latency benchmarks, labeled real-road ML dataset validation, and Android Auto eligibility remain open follow-ups and are not fabricated here.

---

## 2. Sprint 1 Architecture & Changes Implemented

### 2.1 Non-Destructive Room Migration (`v1 → v2`)
- **File:** `app/src/main/java/com/example/RoadEyeLocalDatabase.kt`
- Upgraded `RoadEyeLocalDatabase` from schema version `1` to `2` with an explicit `MIGRATION_1_2` (`Migration(1, 2)`).
- Removed `fallbackToDestructiveMigration(...)` so future upgrades never silently wipe queued or synced trips.
- Extended `pending_trips` with integrity and lease columns:
  - `payloadChecksum` (`TEXT NOT NULL DEFAULT ''`): SHA-256 hex digest of `payloadJson`.
  - `syncAttemptToken` (`TEXT`): Unique UUID lease token assigned while a sync worker holds the row.
  - `syncStartedAtMs` (`INTEGER NOT NULL DEFAULT 0`): Lease start timestamp for interrupted-sync recovery.
- Added `active_trip_checkpoints` (`ActiveTripCheckpointEntity`) keyed by `tripId` to persist mid-session trip state.

### 2.2 Active Trip Checkpointing & Crash/Termination Recovery
- **Files:** `app/src/main/java/com/example/TripStatisticsService.kt`, `app/src/main/java/com/example/RoadEyeRepositories.kt`, `app/src/main/java/com/example/TelemetrySessionController.kt`
- Added non-destructive `TripStatisticsService.snapshotCurrentSummary(nowMs)` by extracting a pure `buildSummary(endTimeMs)` helper (does not mutate `_isSessionActive` or `_lastCompletedSummary`).
- Added `TripRecoveryRepository` interface and `RoomTripRecoveryRepository` implementation exposed via `RoadEyeAppContainer.tripRecoveryRepository`.
- `TelemetrySessionController` writes an `ACTIVE` checkpoint to Room every `5_000 ms` (`CHECKPOINT_INTERVAL_MS`) during UDP streaming and local JSONL recording sessions, storing serialized summary stats, captured `SafetyEventRecord` items, and `TelemetryFrameRecord` samples.
- On cold restart (`TelemetrySessionController.init`), the controller:
  1. Calls `offlineSyncRepository.recoverStaleSyncing()` to rescue any uploads stuck in `SYNCING`.
  2. Calls `recoverInterruptedTripIfAny()` to reconstruct any surviving `ACTIVE` checkpoint with its original `tripId`, save the summary locally, enqueue it idempotently, trigger cloud sync, and clear the checkpoint.
- On clean stop (`stopStreamingInternal` / recording stop), the controller stops the checkpoint loop, persists the finalized bundle to Room, syncs via `FirestoreRelationRepository`, and deletes the checkpoint.

### 2.3 Duplicate Upload Prevention, Sync Leases & Integrity Checksums
- **Files:** `app/src/main/java/com/example/RoadEyeLocalDatabase.kt`, `app/src/main/java/com/example/RoadEyeRepositories.kt`
- `RoomOfflineSyncRepository.enqueueTrip(...)` returns `Boolean`: if `tripId` is already `SYNCED`, it returns `false` and refuses to downgrade or re-queue the row.
- `claimForSync(tripId, nowMs)` atomically transitions only `QUEUED`/`FAILED` rows to `SYNCING` with a UUID lease token; concurrent claims are rejected.
- `recoverStaleSyncing(staleAfterMs, nowMs)` (default lease `2 minutes`) resets expired `SYNCING` rows back to `QUEUED` with `syncAttemptToken = NULL` while leaving fresh active leases untouched.
- `RoadEyePayloadIntegrity.sha256Hex(...)` and `verifyIntegrity(entity)` detect truncated or tampered `payloadJson` payloads before upload.

### 2.4 Trip Export to JSON & RFC-4180 CSV
- **Files:** `app/src/main/java/com/example/TripStatisticsExportRepository.kt`, `app/src/main/java/com/example/RoadEyeViewModel.kt`, `app/src/main/java/com/example/MainActivity.kt`, `app/src/main/java/com/example/CockpitSecondaryScreens.kt`
- Added `TripStatisticsCsvSerializer` with proper RFC-4180 escaping for commas, double quotes, and newlines across 34 telemetry columns (session metadata, speed/distance, G-forces, altitude/pressure, road noise exposure, road score/surface/impacts, and OBD-II metrics).
- Generalized `writeExportFile(...)` to write both `.json` and `.csv` files under `filesDir/exports/` via `FileProvider`.
- Added `mimeType` (`application/json` vs. `text/csv`) to `TripJsonSharePayload` so Android's share sheet uses the exact MIME type and chooser title.
- Added a **CSV** action button (`testTag = "trips_export_csv_button"`) on the **Trips** tab beside **Export JSON**.

---

## 3. Earlier Roadmap Foundations Included in This Baseline

| Component | Key File(s) | Summary |
| :--- | :--- | :--- |
| **Manual DI Container** | `RoadEyeRepositories.kt` | `RoadEyeAppContainer` organizes `RoadEyeLocalDatabase`, `OfflineSyncRepository`, `TripRecoveryRepository`, and `TelemetryPreferencesRepository` (preserving `namespace = "com.example"` per platform constraint). |
| **ML Latency & Uncertainty** | `OnDeviceMlModels.kt`, `OnDeviceMlManager.kt`, `OnDeviceMlCard.kt` | Fixed 64-sample `MlLatencyTracker` ring buffer (real `SystemClock` P50/P95/avg ms), `RoadEyeMlEvaluator` confidence margin & uncertainty gating (`conf < 0.55` or `margin < 0.15`), and per-class Precision/Recall/F1 + 4×4 confusion matrix engine. See [`ML_EVALUATION.md`](ML_EVALUATION.md). |
| **Hazard Intelligence** | `CommunityHazardModels.kt` | 48-hour half-life freshness decay, `0–100` confidence score, `UNVERIFIED` / `CORROBORATED` / `VERIFIED` tiers, and `75 m` same-type duplicate clustering preserving unioned unique reporter counts and newest timestamps. |
| **OBD-II Diagnostics** | `Obd2BluetoothManager.kt` | Mode `01` supported-PID bitmask parser (`parseSupportedPids`), DTC system categorization (`Powertrain`, `Chassis`, `Body`, `Network`), and `Obd2DiagnosticReport` builder. |
| **UDP Reliability Metrics** | `UdpTelemetryStreamer.kt` | Tracks real `packetsDropped`, `consecutiveErrors`, `lossRatePct`, and EMA `avgInterPacketJitterMs` inside the UDP send loop. |
| **CI Pipeline** | `.github/workflows/android-ci.yml` | GitHub Actions workflow running `:app:assembleDebug`, `:app:testDebugUnitTest`, and `:app:lintDebug` on JDK 17 with Gradle caching and report artifact uploads. |

---

## 4. Verification & Test Suite Breakdown

Command executed:
```bash
gradle :app:testDebugUnitTest -Drobolectric.dependency.repo.url=https://maven-central.storage-download.googleapis.com/maven2 --console=plain
```

| Test Suite | Tests | Failures | Errors | Skipped | Time |
| :--- | :---: | :---: | :---: | :---: | :---: |
| `com.example.TripRecoveryIntegrityRobolectricTest` | 6 | 0 | 0 | 0 | 0.319s |
| `com.example.RoadEyeRoadmapUnitTest` | 7 | 0 | 0 | 0 | 0.097s |
| `com.example.RoadEyeRoadmapRobolectricTest` | 1 | 0 | 0 | 0 | 0.120s |
| `com.example.OnDeviceMlRobolectricTest` | 3 | 0 | 0 | 0 | 0.366s |
| `com.example.OnDeviceMlUnitTest` | 5 | 0 | 0 | 0 | 0.009s |
| `com.example.CommunityHazardRobolectricTest` | 4 | 0 | 0 | 0 | 11.113s |
| `com.example.CommunityHazardUnitTest` | 5 | 0 | 0 | 0 | 0.034s |
| `com.example.FirestoreRelationRobolectricTest` | 5 | 0 | 0 | 0 | 1.791s |
| `com.example.FirestoreRelationUnitTest` | 10 | 0 | 0 | 0 | 0.414s |
| `com.example.LiveIslandRobolectricTest` | 7 | 0 | 0 | 0 | 1.258s |
| `com.example.LiveIslandUnitTest` | 6 | 0 | 0 | 0 | 0.012s |
| `com.example.ExampleRobolectricTest` | 13 | 0 | 0 | 0 | 16.591s |
| `com.example.ExampleUnitTest` | 13 | 0 | 0 | 0 | 0.085s |
| **TOTAL (13 Suites)** | **85** | **0** | **0** | **0** | **32.209s** |

### Sprint 1 Failure Scenarios Verified
1. **Room `MIGRATION_1_2` preservation:** Legacy v1 rows survive intact with default v2 columns, and `active_trip_checkpoints` is created and queryable.
2. **Crash/termination recovery:** An `ACTIVE` checkpoint round-trips summary stats, safety events, and telemetry frames after simulated restart, then clears cleanly.
3. **Duplicate upload guard:** Re-enqueuing an already `SYNCED` `tripId` returns `false`, preserves the original payload, and keeps pending count at `0`.
4. **Interrupted sync lease recovery:** Expired `SYNCING` leases return to `QUEUED` with cleared tokens, duplicate concurrent claims are rejected, and fresh active leases remain protected.
5. **SHA-256 payload integrity:** Valid payloads pass verification; mutated payloads fail checksum validation.
6. **CSV & JSON serialization:** JSON round-trips identically and CSV quotes/escapes commas and double quotes per RFC-4180.

### Bug Found & Resolved During Verification
- `RoadEyeRoadmapUnitTest.hazard freshness decay confidence score and verification tiers` originally used a synthetic `now = 1_000_000_000L` ms (~11.5 days), making `now - MAX_HAZARD_AGE_MS` (14 days) negative and triggering the `lastReportedAtMs <= 0L` guard. Updating `now` to a realistic epoch (`1_700_000_000_000L`) resolved the test failure cleanly.

---

## 5. Known Limitations & Remaining Phase 2 Roadmap

| Sprint | Next Focus | Open Deliverables |
| :---: | :--- | :--- |
| **2** | **ML Model Evaluation Dashboard** | In-app diagnostics panel showing per-class Precision/Recall/F1, P50/P95 latency charts, calibration/uncertainty history, and model-version comparison on a labeled real-road dataset. |
| **3** | **Hazard Intelligence** | Map-based hazard history view, visual verified vs. unverified badges, and real-world clustering validation. |
| **4** | **Vehicle Health Intelligence** | Vehicle health history screen, persistent DTC timeline, and adapter compatibility / unsupported-PID UI feedback. |
| **5** | **Automotive Connectivity** | Live UDP loss/jitter health indicator in Cockpit, reconnect stress testing, and Android Auto app-category eligibility review. |
| **6** | **Release Engineering** | Detekt static analysis, dependency audit checks, crash reporting, Macrobenchmark baselines, and recorded demo video. |
