<div align="center">

<img src="public/assets/readme/roadeye-logo.png" alt="RoadEye Nexus Logo" width="112" height="112" />

<br />
<br />

<img src="public/assets/readme/hero-banner.svg" alt="RoadEye Nexus Animated Telemetry Cockpit Banner" width="100%" />

<br />

[![Kotlin](https://img.shields.io/badge/Kotlin-2.2.10-7F52FF?style=for-the-badge&logo=kotlin&logoColor=white)](#architecture-overview)
[![Jetpack Compose](https://img.shields.io/badge/Jetpack_Compose-BOM_2025.08.00-4285F4?style=for-the-badge&logo=jetpackcompose&logoColor=white)](#screenshots)
[![Android API](https://img.shields.io/badge/Android-API_26--36-00E676?style=for-the-badge&logo=android&logoColor=002110)](#live-island-platform-compatibility)
[![LiteRT](https://img.shields.io/badge/LiteRT-2.3.0_Local_ML-00E5FF?style=for-the-badge&logo=tensorflow&logoColor=001F26)](#on-device-ml-engine)
[![Firebase Firestore](https://img.shields.io/badge/Firestore-6_Collections-FFCA28?style=for-the-badge&logo=firebase&logoColor=1F1F1F)](#firebase-firestore-sync)
[![Tests](https://img.shields.io/badge/Tests-89_JVM_%2B_8_Rules_Passing-00E676?style=for-the-badge)](#build-verification)

<br />

[**Explore Features**](#-whats-new) · [**Sprint 1**](PHASE2_SPRINT1_REPORT.md) · [**Sprint 2**](PHASE2_SPRINT2_REPORT.md) · [**Screenshots**](#-screenshots) · [**On-Device ML**](#on-device-ml-engine) · [**Voice Hazard Radar**](#community-hazard-voice-radar) · [**Firestore Schema**](#firebase-firestore-sync) · [**Build & Test**](#build-verification)

</div>

---

**RoadEye Nexus** is a dark OLED Android Kotlin + Jetpack Compose telemetry cockpit for the **RoadEye V3 ADAS** platform (`minSdk 26`, `compileSdk 36`, `targetSdk 36`). It fuses smartphone inertial sensors, 5 Hz barometric pressure, in-memory `AudioRecord` road-noise RMS, GNSS positioning, and Bluetooth **ELM327 OBD-II** powertrain data into:

- **Checksummed `10 / 20 / 50 Hz` UDP datagrams** (`5005`) with CRC-32 validation
- **100% on-device LiteRT 2.3.0 ML** surface classification and online anomaly baseline learning
- **Google Maps–style community hazard voice radar** with audio ducking, category filters, and adjustable speech speed
- **RoadEye Live Island** (Android 16+ Live Updates + API 26–35 ongoing notification fallback)
- **Direct Firebase Firestore relational cloud sync** with Google Sign-In, per-trip road roughness breakdowns, deduplication, and manual/auto reset controls

<br />

<div align="center">
  <img src="public/assets/readme/architecture-flow.svg" alt="Animated Real-Time Telemetry and On-Device ML Pipeline" width="100%" />
</div>

---

## ✨ What's New

| Upgrade | Highlights |
| :--- | :--- |
| **On-Device ML (LiteRT 2.3.0)** | Runs a bundled `.tflite` neural surface classifier (`SMOOTH`, `MODERATE`, `ROUGH`, `HAZARD_SPIKE`) plus a Welford online anomaly detector completely offline on a dedicated background thread (`RoadEye-LiteRT`). |
| **Auto-Report ML Hazards** | Automatically shares high-confidence LiteRT hazard detections (`HAZARD_SPIKE >= 0.72` or severe anomaly `>= 85`, `20s` cooldown) with nearby drivers when GPS fix is valid. |
| **Community Hazard Voice Radar** | Google Maps–style spoken callouts (*distance + driver count ahead*) backed by anonymized `3×3` coarse spatial cells (`~1.1 km`) in `/community_hazards`, with `AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK`. |
| **Custom Voice Controls** | Toggle spoken categories individually (**Potholes**, **Braking**, **Links**, **Radar**), adjust speech speed (**`0.85×`**, **`1.0×`**, **`1.15×`**, **`1.3×`**), and test routing with **Test Voice**. |
| **Cockpit Polish & Crisp Digits** | Replaced stacked sliding digit transitions on **Surface Quality Index** with single-pass tabular numerals (`tnum`) to eliminate ghost/overlap digits, and trimmed card headers so phone widths stay clean. |
| **Per-Trip Roughness Breakdown** | Expanding any trip in the **Trips** tab now reveals a color-coded road roughness progress bar, worst surface pill, peak vibration RMS, speed/distance/elevation stats, and event pills (**Potholes**, **Braking**, **Links**, **Impacts**). |
| **Clean Lint & Auth Hardening** | Resolved all Kotlin/Android code lint issues: explicit `NoCredentialException` handling in Google Sign-In, API 36.1 guard for `EXTRA_REQUEST_PROMOTED_ONGOING`, and Compose `modifier` ordering. |

---

## 🛠️ RoadEye Nexus 2.0 — Phase 2 Progress

| Area | Status | Highlights & Evidence |
| :--- | :---: | :--- |
| **Sprint 1 — Trip Recovery & Data Integrity** | **Verified** | Non-destructive Room `v1 → v2` migration (`MIGRATION_1_2`), periodic active trip checkpoints (`active_trip_checkpoints`), automatic crash/termination recovery, duplicate-upload guard (synced trips cannot be re-queued), interrupted `SYNCING` lease recovery, SHA-256 payload checksum verification, and JSON + RFC-4180 **CSV** exports on the **Trips** tab. Full breakdown in [`PHASE2_SPRINT1_REPORT.md`](PHASE2_SPRINT1_REPORT.md). |
| **Sprint 2 — ML Evaluation Dashboard & UDP Metrics** | **Verified** | Expandable dashboard inside **On-Device ML Engine** showing live P50/P95/AVG latency, uncertainty count, per-class Precision/Recall/F1, and a 4×4 confusion matrix on a deterministic 16-probe synthetic self-check, plus live UDP **DROPPED**, **LOSS %**, and **JITTER** readouts and LiteRT CPU (XNNPACK) default fixing background `libEGL` errors. Full breakdown in [`PHASE2_SPRINT2_REPORT.md`](PHASE2_SPRINT2_REPORT.md). |
| **Hazard Freshness & Clustering** | **Foundation Complete** | 48-hour half-life freshness decay, confidence scoring, `UNVERIFIED` / `CORROBORATED` / `VERIFIED` tiers, and 75 m duplicate clustering (`CommunityHazardSpatial`). |
| **OBD-II Diagnostics** | **Foundation Complete** | Mode `01` supported-PID bitmask discovery (`parseSupportedPids`), DTC system categorization, and structured `Obd2DiagnosticReport` generation. |
| **CI Pipeline** | **Foundation Complete** | GitHub Actions workflow ([`.github/workflows/android-ci.yml`](.github/workflows/android-ci.yml)) running build, tests, and lint. |
| **Pending Physical-Device Milestones** | **Planned** | Labeled real-road ML corpus, INT8 quantization Macrobenchmark, map-based hazard history, vehicle health history UI, Android Auto eligibility review, and crash reporting. |

---

## 📸 Screenshots

| Trips & Cloud Firestore Relations | Safety Events Reset & Auto-Reset | Expanded Live Island & Road Sensing | Active Pothole Impact Alert |
| :---: | :---: | :---: | :---: |
| <img src="public/assets/aistudio/WhatsApp_Image_2026-12-21_at_11.10.53_PM__1__e642c163.jpeg" alt="Trips tab with Trip History, Cloud Firestore Relations, Safety Events Reset, compact schema chips, and synced trips" width="220" /> | <img src="public/assets/aistudio/WhatsApp_Image_2026-12-21_at_11.10.53_PM_0820c9f9.jpeg" alt="Trips tab showing pothole status pill, trip summary, Firestore connection status, and 7d auto-reset selected" width="220" /> | <img src="public/assets/aistudio/WhatsApp_Image_2026-12-21_at_11.10.53_PM__2__dd55daab.jpeg" alt="Expanded Live Island with road condition intelligence, vibration RMS sparkline, and environment/acoustic sensors" width="220" /> | <img src="public/assets/aistudio/WhatsApp_Image_2026-12-21_at_11.10.54_PM_b96a797b.jpeg" alt="Expanded Live Island displaying an active pothole impact warning with Acknowledge action and UDP link monitor" width="220" /> |

---

<a id="on-device-ml-engine"></a>
<details open>
<summary><h2>🧠 On-Device ML Engine (LiteRT 2.3.0 — 100% Local)</h2></summary>

RoadEye Nexus executes all machine learning locally on the phone with **zero cloud AI or Gemini API calls** and no API keys required.

- **Background Inference Thread**: `OnDeviceMlManager` runs inference every `450 ms` on a single daemon executor (`RoadEye-LiteRT`) so UI frames never stutter.
- **Bundled FlatBuffer Model**: `app/src/main/assets/roadeye_surface_classifier.tflite` (`TFL3` v3) classifies 4 road regimes with normalized softmax probabilities:
  - `SMOOTH` · `MODERATE` · `ROUGH` · `HAZARD_SPIKE`
- **8-Feature Telemetry Vector (`RoadEyeFeatureExtractor`)**:
  1. Rolling vibration RMS
  2. Window peak vertical linear acceleration
  3. Acceleration jerk (`m/s³`)
  4. Gyroscope angular rate magnitude
  5. GNSS speed (normalized)
  6. Ambient road-noise RMS (`dBFS`)
  7. Audio zero-crossing rate (`ZCR Hz`)
  8. Vibration crest factor
- **Welford Online Anomaly Detector (`OnlineDrivingAnomalyDetector`)**: Learns each driver/vehicle baseline live during the trip (no pre-training upload), classifies driving style (`CALIBRATING`, `ECO_SMOOTH`, `ASSERTIVE`, `AGGRESSIVE`), and supports one-tap **Reset** from the **On-Device ML Engine** card.
- **Automatic Hazard Sharing**:
  - Eligibility gate (`OnDeviceMlManager.shouldAutoReportHazard`): triggers when `HAZARD_SPIKE` confidence `>= 0.72` **or** anomaly detected with score `>= 85`.
  - Cooldown: `20 s` local ML trigger cooldown + `30 s` per spatial bucket debounce.
  - Controlled via **Setup → Auto-Report ML Hazards** (requires valid GPS lock and Google Sign-In).

</details>

<a id="community-hazard-voice-radar"></a>
<details open>
<summary><h2>🔊 Community Hazard Voice Radar (Google Maps–Style TTS)</h2></summary>

<div align="center">
  <img src="public/assets/readme/hazard-radar.svg" alt="Animated Community Hazard Voice Radar" width="100%" />
</div>

<br />

- **Shared Anonymized Grid (`/community_hazards/{hazardId}`)**: Queries only the **3×3 grid** of coarse cells (`~1.1 km` each) surrounding the driver's live GPS fix.
- **Smart Proximity Announcements (`CommunityHazardAnnouncer`)**:
  - Evaluates heading-cone matches ahead of the vehicle within your selected radius (**`250m`**, **`500m`**, **`1 km`**).
  - Speaks once per proximity stage (`APPROACHING` → `IMMEDIATE`) with a `60 s` repeat cooldown and skips hazards already behind you.
  - Example callouts:
    - *`"Caution, Pothole 300 metres ahead, reported by 4 drivers."`*
    - *`"Caution, Hard braking zone just ahead, reported by 2 drivers."`*
- **Audio Focus & Ducking (`SafetyVoiceAlerter`)**:
  - Uses `USAGE_ASSISTANCE_NAVIGATION_GUIDANCE` + `AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK` so navigation alerts gently duck music/podcasts and release focus when done.
  - Urgent live alerts use `QUEUE_FLUSH` while community radar alerts use `QUEUE_ADD` so critical braking warnings are never interrupted.
- **Driver-Configurable Controls (in `SETUP`)**:
  - Master **Voice Safety Callouts (TTS)** toggle + **Test Voice** preview button (queues cleanly while TTS initializes).
  - Per-category spoken chips: **Potholes** · **Braking** · **Links** · **Radar**.
  - Speech speed selector: **`0.85×`** · **`1.0×`** · **`1.15×`** · **`1.3×`**.
  - Quick manual reporting buttons on the **Nearby Hazard Radar** card (**Report Pothole**, **Report Braking**).

</details>

<details>
<summary><h2>🕹️ 4-Tab OLED Cockpit & Sensor Suite</h2></summary>

- **Tabs (`AnimatedContent` transitions)**:
  - **`COCKPIT`**: Live Island capsule, stream health bar, network/OBD-II selector, IMU 9-DOF G-force radar, GNSS telemetry, UDP link diagnostics, crisp **Surface Quality Index** & sparkline, environment/acoustic health, **Nearby Hazard Radar**, and **On-Device ML Engine**.
  - **`RACE`**: High-contrast speed/RPM digital readout, tachometer & throttle bars, and animated 2D attitude/G-force horizon scope.
  - **`TRIPS`**: **Trip History & Exports** (view summary, export single or all trips as JSON) paired with **Cloud Relations**, per-trip road roughness & event breakdowns, and safety event reset controls.
  - **`SETUP`**: Device Node ID, `10 / 20 / 50 Hz` stream rate, OBD-II polling delay & auto-reconnect, Pure Black OLED theme, acoustic sensing, Voice TTS filters/speed, Community Hazard radius, On-Device ML + Auto-Report toggle, Live Island settings, IMU zero-offset calibration, and JSONL recorder.
- **High-Frequency Hardware Sensors**:
  - Accelerometer (`α = 0.8` LPF), Gyroscope, Magnetometer, Gravity, Linear Acceleration, Rotation Vector.
  - Barometer (`5 Hz`), Ambient Light (`lux`), Proximity (`cm`).
  - In-memory `AudioRecord` PCM16 acoustic road-noise sensing (RMS dBFS, peak amp, ZCR Hz — raw audio is **never** saved or uploaded).
  - `FusedLocationProviderClient` GNSS (`500 ms` interval) + ELM327 Bluetooth SPP RFCOMM (`Mode 01` / `Mode 03 DTC`) with exponential-backoff reconnect (`1s–15s`).
  - Crisp tabular numerals (`fontFeatureSettings = "tnum"`) across rapid telemetry readouts to eliminate digit overlap and jitter.

</details>

<a id="live-island-platform-compatibility"></a>
<details>
<summary><h2>🏝️ RoadEye Live Island & Platform Compatibility</h2></summary>

- **Android 16+ (API 36+) & OriginOS 6+**: Declares `POST_PROMOTED_NOTIFICATIONS` and posts template-backed `Notification.ProgressStyle` ongoing updates with `EXTRA_REQUEST_PROMOTED_ONGOING` (guarded for API 36.1+), `setShortCriticalText` (`<= 7` chars: `68kmh`, `!POTHL`, `!BRAKE`, `!OBD`, `!GPS`, `STALE`), and `setDeleteIntent` dismissal tracking.
- **Android 8–15 (API 26–35) & Earlier Vivo OriginOS / FuntouchOS**: Automatically falls back to a silent ongoing `NotificationCompat.BigTextStyle` foreground notification paired with the persistent in-app OLED Live Island capsule (zero undocumented OEM APIs or reflection).
- **Safety Event Cooldowns (`SafetyEventDeduplicator`)**: Prevents duplicate alert floods (`COLLISION_RISK`: **8 s**, `POTHOLE_IMPACT`: **5 s**, `HARDWARE_DISCONNECTED`: **30 s** per component).
- **Lifecycle Resilience**: Requests `POST_NOTIFICATIONS` on Android 13+, guards against `ForegroundServiceStartNotAllowedException`, respects swipe-dismiss suppression per session, and links cleanly to Live Updates and battery optimization settings.

</details>

<a id="firebase-firestore-sync"></a>
<details>
<summary><h2>☁️ Firebase Firestore Relational Schema & Security Rules</h2></summary>

Users authenticate via **Google Sign-In (Jetpack Credential Manager)** with explicit `GetCredentialCancellationException` and `NoCredentialException` handling. Five per-user collections live strictly under `/users/{uid}/...` with atomic `WriteBatch` referential integrity (`existsAfter(...)` in `firestore.rules`), plus one anonymized shared hazard collection:

| Collection Path | Primary Key | Foreign Keys | Purpose |
| :--- | :--- | :--- | :--- |
| `/users/{uid}/devices/{deviceId}` | `deviceId` | — | Android node metadata & last-seen timestamp |
| `/users/{uid}/vehicles/{vehicleId}` | `vehicleId` | `deviceId → devices` | Paired ELM327 OBD-II adapters & protocols |
| `/users/{uid}/trips/{tripId}` | `tripId` | `deviceId`, `vehicleId?` | Summary metrics, road roughness score, peak vibration, noise dosage |
| `/users/{uid}/safety_events/{eventId}` | `eventId` | `tripId`, `deviceId` | Deduplicated pothole impacts, braking risks, link drops |
| `/users/{uid}/telemetry_frames/{frameId}` | `frameId` | `tripId`, `deviceId` | Immutable 1 Hz decimated sensor, GNSS, audio & OBD-II frames |
| `/community_hazards/{hazardId}` | `hazardId` | Spatial `cellId` (`^cell_-?[0-9]+_-?[0-9]+$`) | Shared anonymized hazard clusters (unique-driver `reportCount`, max 50 `reporterUids`, creator-only delete) |

### Trips Tab Features
- **Compact Schema Chips**: Wrapping `FlowRow` PK/FK chips with live document counts and zero phone-width truncation.
- **Expanded Trip Breakdown (`TripBreakdownPanel`)**: Color-coded road roughness score bar (`0–100`), worst surface class pill, peak vibration RMS, max speed/distance/elevation change, and event counts split across **Potholes**, **Braking**, **Links**, and **Impacts**.
- **Severity Filter Pills**: Filter `safety_events` by `ALL`, `CRITICAL`, `WARNING`, or `CAUTION`.
- **Reset & Auto-Reset**: Manual **Reset Events** with confirmation dialog + per-user auto-reset duration (`Off`, `1h`, `6h`, `24h`, `7d`, `30d`).

</details>

<a id="architecture-overview"></a>
<details>
<summary><h2>🏗️ Architecture Overview</h2></summary>

| Layer | Key Files |
| :--- | :--- |
| **UI & Visualizations** | `MainActivity`, `RoadEyeLiveIsland`, `CockpitComponents`, `CockpitTelemetryVisuals`, `CockpitV2Cards`, `CockpitSecondaryScreens`, `FirestoreRelationCard`, `CommunityHazardCard`, `OnDeviceMlCard`, `TripSummaryOverlay` |
| **On-Device ML** | `OnDeviceMlManager`, `LiteRtSurfaceClassifier`, `OnlineDrivingAnomalyDetector`, `RoadEyeFeatureExtractor`, `RoadEyeSurfaceModelWeights` |
| **Community Radar & Voice** | `CommunityHazardModels`, `CommunityHazardRepository`, `SafetyVoiceAlerter`, `SafetyEventDeduplicator` |
| **Live Island & Safety** | `LiveIslandSafetyEvent`, `LiveIslandStateMapper`, `LiveIslandNotificationManager` |
| **State & Lifecycle** | `RoadEyeViewModel` (`DefaultLifecycleObserver`), `TelemetryState`, `TelemetrySessionController` |
| **Sensors & Diagnostics** | `SensorTelemetryManager`, `SensorTelemetryData`, `AudioTelemetryManager`, `DeviceDiagnosticsManager`, `RoadConditionAnalyzer`, `Obd2BluetoothManager` |
| **Cloud Sync & Auth** | `FirestoreRelationRepository`, `RelationModels`, `FirestoreErrorHandler`, `GoogleAuthHelper` |
| **UDP, Stats & Persistence** | `UdpTelemetryClient`, `UdpTelemetryStreamer`, `TelemetryForegroundService`, `TripStatisticsService`, `TripStatisticsExportRepository`, `TelemetryPreferencesRepository`, `SessionRecorder` |

</details>

---

## 📡 UDP JSON Payload Schema (Port `5005`)

<details>
<summary><b>Click to expand sample UDP datagram JSON & Python CRC-32 receiver</b></summary>

```json
{
  "device_id": "RoadEye_Nexus_Node01",
  "seq": 1024,
  "timestamp": 1731800000.123,
  "stream_hz": 20,
  "thermal_status": "NOMINAL",
  "sensors": {
    "accel": { "x": 0.12, "y": 9.81, "z": -0.45 },
    "gyro": { "x": 0.01, "y": -0.02, "z": 0.05 },
    "mag": { "x": 25.1, "y": -12.3, "z": 45.0 },
    "gravity": { "x": 0.05, "y": 9.80, "z": 0.11 },
    "linear_accel": { "x": 0.22, "y": -0.14, "z": 0.85 },
    "rotation_vector": { "x": 0.012, "y": -0.008, "z": 0.707, "w": 0.707 },
    "orientation": { "pitch_deg": 1.5, "roll_deg": -0.8, "yaw_deg": 182.4 },
    "barometer": { "pressure_hpa": 910.25, "rel_altitude_m": 895.4 },
    "ambient_light": { "lux": 1240.5, "condition": "DAYLIGHT" },
    "proximity": { "distance_cm": 5.0, "is_near": false },
    "audio": { "active": true, "rms_dbfs": -34.2, "peak_amp": 0.125, "zcr_hz": 420.5 },
    "gps": {
      "lat": 13.134,
      "lng": 77.962,
      "altitude_m": 920.0,
      "speed_mps": 14.5,
      "bearing": 182.4,
      "accuracy_m": 4.2,
      "has_fix": true
    },
    "availability": {
      "accel": true, "gyro": true, "mag": true, "gravity": true,
      "linear_accel": true, "rotation_vector": true, "barometer": true,
      "light": true, "proximity": true, "audio": true
    }
  },
  "device_health": {
    "battery_pct": 82, "battery_temp_c": 33.4, "charging": true,
    "wifi_rssi_dbm": -54, "wifi_link_mbps": 433
  },
  "road_intelligence": {
    "condition_score": 88, "surface_class": "SMOOTH",
    "vibration_rms": 0.885, "impact_detected": false
  },
  "obd2": {
    "connected": true, "protocol": "ISO 15765-4 (CAN 11/500)",
    "speed_kmh": 52, "rpm": 2400, "throttle_pos": 18.5,
    "coolant_temp_c": 88, "engine_load": 34.2, "intake_temp_c": 29,
    "maf_gps": 14.25, "timing_advance_deg": 12.5, "fuel_level_pct": 68.0,
    "dtc_count": 0, "dtcs": []
  },
  "crc32": "A1B2C3D4"
}
```

### Verify `crc32` in Python
`crc32` is the uppercase 8-character hex CRC-32 (`zlib.crc32`) over the compact UTF-8 JSON object **without** the `"crc32"` field.

```python
import json, socket, zlib

sock = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
sock.bind(("0.0.0.0", 5005))

while True:
    data, addr = sock.recvfrom(4096)
    pkt = json.loads(data.decode("utf-8"))
    received_crc = pkt.pop("crc32", None)
    calc_crc = f"{zlib.crc32(json.dumps(pkt, separators=(',', ':')).encode('utf-8')) & 0xFFFFFFFF:08X}"
    print(f"seq={pkt['seq']} rpm={pkt['obd2']['rpm']} speed={pkt['obd2']['speed_kmh']} crc_match={received_crc == calc_crc}")
```

</details>

---

<a id="build-verification"></a>
## 🧪 Build & Local Verification

```bash
# Build debug APK
gradle :app:assembleDebug

# Run all 89 JVM unit & Robolectric Compose/Room/Service tests
# (MlEvalDashboard, TripRecovery, Roadmap, OnDeviceMl, CommunityHazard, FirestoreRelation, LiveIsland, Core)
gradle :app:testDebugUnitTest

# Run Android Lint checks
gradle :app:lintDebug

# Run 8 Firestore security rules tests against the local emulator
FIRESTORE_EMULATOR_HOST="127.0.0.1:8085" node --test firestore.test.js
```

<details>
<summary><b>On-Device Verification Checklist</b></summary>

- [ ] **Android 16+ / OriginOS 6+**: Grant **Notifications**, enable **Live Updates** in **Setup → Live Island & Notifications**, and background an active stream to verify the status-bar chip, expandable metrics, action buttons (**Record / Stop Log**, **Acknowledge**, **Stop**), and swipe-dismiss suppression.
- [ ] **Android 8–15**: Confirm the ongoing `BigTextStyle` notification fallback works alongside the in-app OLED Live Island capsule.
- [ ] **Voice Radar & Filters**: Enable **Voice Safety Callouts (TTS)** in **Setup**, toggle alert categories (**Potholes**, **Braking**, **Links**, **Radar**), switch speech speed (`0.85×`–`1.3×`), and tap **Test Voice**.
- [ ] **On-Device ML**: Confirm **On-Device ML Engine** runs locally with zero network dependency and toggles **Auto-Report ML Hazards** cleanly.
- [ ] **Trips Breakdown**: Open **Trips**, expand a synced trip row, and inspect the road roughness progress bar, peak vibration RMS, and split event pills.

</details>

---

<div align="center">
  <img src="public/assets/readme/footer-wave.svg" alt="RoadEye Nexus Animated Footer Wave" width="100%" />
  <sub><b>RoadEye Nexus</b> · Built with Kotlin, Jetpack Compose, Material 3, LiteRT 2.3.0 &amp; Firebase Firestore</sub>
</div>
