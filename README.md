# RoadEye Nexus — ADAS Mobile Telemetry & OBD-II Bridge

**RoadEye Nexus** is an Android Kotlin and Jetpack Compose telemetry cockpit for the **RoadEye V3 ADAS** platform (`minSdk 26`, `compileSdk 36`, `targetSdk 36`). It fuses smartphone inertial sensors, 5 Hz barometric pressure, `AudioRecord` ambient road-noise RMS, GNSS positioning, and Bluetooth ELM327 OBD-II powertrain data into checksummed UDP datagrams (`5005`), live animated visualizations, a real-time **RoadEye Live Island** (Android 16 Live Updates + ongoing notification fallback), optional on-device voice alerts, end-of-session trip analytics, and direct **Firebase Firestore** relational cloud sync.

---

## Screenshots

| Trips & Cloud Firestore Relations | Safety Events Reset & Auto-Reset | Expanded Live Island & Road Sensing | Active Pothole Impact Alert |
| :---: | :---: | :---: | :---: |
| <img src="public/assets/aistudio/WhatsApp_Image_2026-12-21_at_11.10.53_PM__1__e642c163.jpeg" alt="Trips tab with Trip History, Cloud Firestore Relations, Safety Events Reset, compact schema chips, and synced trips" width="220" /> | <img src="public/assets/aistudio/WhatsApp_Image_2026-12-21_at_11.10.53_PM_0820c9f9.jpeg" alt="Trips tab showing pothole status pill, trip summary, Firestore connection status, and 7d auto-reset selected" width="220" /> | <img src="public/assets/aistudio/WhatsApp_Image_2026-12-21_at_11.10.53_PM__2__dd55daab.jpeg" alt="Expanded Live Island with road condition intelligence, vibration RMS sparkline, and environment/acoustic sensors" width="220" /> | <img src="public/assets/aistudio/WhatsApp_Image_2026-12-21_at_11.10.54_PM_b96a797b.jpeg" alt="Expanded Live Island displaying an active pothole impact warning with Acknowledge action and UDP link monitor" width="220" /> |

---

## Key Capabilities

- **4-Tab OLED Cockpit (`COCKPIT`, `RACE`, `TRIPS`, `SETUP`)**:
  - Smooth `AnimatedContent` transitions across **Cockpit**, **Race HUD**, **Trips** (trip history, JSON exports, and Cloud Firestore Relations), and **Setup** (stream target, OBD-II pairing, Live Island settings, and voice alerts).
  - Branded `androidx.core.splashscreen` (`Theme.RoadEyeNexus.Starting` + `installSplashScreen()`), `enableEdgeToEdge()`, safe-area insets, custom dark OLED cockpit theme, and bundled `Chakra Petch` / `JetBrains Mono` / `Inter` typography.
- **RoadEye Live Island & Safety Alerts (`RoadEyeLiveIsland`, `LiveIslandNotificationManager`, `LiveIslandStateMapper`)**:
  - Minimal OLED-black in-app capsule displaying RoadEye identity, live speed (OBD-II prioritized with GNSS fallback), and connection/alert status, smoothly expanding into **Speed, RPM, GPS, OBD-II, Road Condition**, and quick **Record / Stop / Acknowledge / Battery** controls.
  - Native **Android 16 (API 36+) Live Updates** (`Notification.ProgressStyle`, `EXTRA_REQUEST_PROMOTED_ONGOING`, `<= 7`-char critical status chips) with automatic **API 26–35 `BigTextStyle` ongoing notification fallback** and a dedicated high-priority safety-alert channel.
  - Real-time safety detection for **pothole impacts**, **collision-risk deceleration** (`>= 0.65G` at `>= 15 km/h`), and **hardware disconnections** (OBD-II link drop, GNSS loss, UDP errors, stale telemetry `> 3.5s`), throttled to ~1.5 Hz (`650 ms`) for routine updates with immediate escalation (`200 ms` debounce) on hazards.
- **Safety Event Cooldown Deduplication (`SafetyEventDeduplicator`)**:
  - Prevents repeated sensor or hardware events from flooding the Firestore `safety_events` collection during a session using per-event cooldown windows (`COLLISION_RISK`: **8 s**, `POTHOLE_IMPACT`: **5 s**, `HARDWARE_DISCONNECTED`: **30 s** per component).
  - Cooldown state resets cleanly at the start of a new session, after a manual or automatic events reset, and on sign-out.
- **Optional On-Device Voice Callouts (`SafetyVoiceAlerter`)**:
  - Off by default and toggled under **Setup** (`Voice Alerts`). Uses Android's local `TextToSpeech` engine (lazy-initialized only when enabled, zero cloud calls) with `QUEUE_FLUSH` and a **10 s** per-alert cooldown for critical prompts such as hard braking, road impacts, and lost OBD-II / GPS / bridge links.
- **High-Frequency Sensor Suite (`SensorTelemetryManager`, `SensorTelemetryData`)**:
  - Captures Accelerometer (m/s², α = 0.8 LPF), Gyroscope (rad/s), Magnetometer (μT), Gravity, Linear Acceleration, and Rotation Vector at `SENSOR_DELAY_FASTEST` / `SENSOR_DELAY_GAME`.
  - Samples Barometer (`Sensor.TYPE_PRESSURE` at **5 Hz**, `200 ms`) for atmospheric pressure (`atmosphericPressureHpa`) and relative altitude gradient tracking, plus Ambient Light (`TYPE_LIGHT`) and Proximity (`TYPE_PROXIMITY`).
  - Integrates `AudioRecord` PCM16 capture (in-memory only, no raw audio stored) to compute real-time ambient road-noise RMS (`audioRmsDbfs`), peak amplitude, and zero-crossing rate (`AudioTelemetryManager`).
  - Captures GNSS coordinates (`lat`, `lon`, `alt`), speed, bearing, and horizontal accuracy via `FusedLocationProviderClient` (`500 ms` interval), with lifecycle-aware start/stop in `RoadEyeViewModel`.
- **Interactive Animated Telemetry Visualizations**:
  - `rememberInfiniteTransition` pulsing live beacons on UDP `5005`, GNSS fix, and OBD-II connection badges, alongside spring-animated (`animateFloatAsState`) numeric readouts.
  - Custom `Canvas` **2D IMU G-Force Radar Plot** with concentric G-rings, lateral/longitudinal crosshairs, peak-hold vector, and spring physics, paired with rolling **vibration RMS sparklines** and attitude horizon scopes.
  - **Stream Health & Responsive Status Bar**: Live channel tiles (`IMU`, `GNSS`, `OBD2`, `UDP TX`), throughput progress bar, width-aware **auto-collapsing overflow drawer** (`+N` / `LESS`), and **horizontal drag gesture** scrolling for extra telemetry pills (`TEMP`, `WIFI`, `BARO`, `MIC`, `ROAD`, `LOG`) on compact screens.
- **Road Condition Intelligence (`RoadConditionAnalyzer`)**:
  - Combines windowed linear acceleration RMS, gyroscope rate, GNSS speed gating, and ambient road noise floor into a `0..100` road `condition_score`, `surface_class` (`SMOOTH`, `MODERATE`, `ROUGH`, `IMPACT_ANOMALY`), and impact detection.
- **ELM327 OBD-II Bluetooth Engine (`Obd2BluetoothManager`)**:
  - Raw SPP RFCOMM (`00001101-0000-1000-8000-00805F9B34FB`) AT/PID engine with automatic exponential-backoff reconnect (`1s` to `15s`) and Mode 01 / Mode 03 (`DTC`) polling.
- **Async UDP Telemetry Bridge (`UdpTelemetryClient`, `UdpTelemetryStreamer`)**:
  - Coroutine-managed `DatagramSocket` sender (`UdpTelemetryClient`) plus monotonic `System.nanoTime()` `10 / 20 / 50 Hz` streamer (`UdpTelemetryStreamer`) backed by `TelemetryForegroundService` (`dataSync`), thermal throttling protection, and `SensorTelemetryJsonSerializer`.
- **End-of-Session Trip Statistics, DataStore Persistence & JSON Export**:
  - `TripStatisticsService` computes trip duration, average/max speed, estimated distance, max altitude change / elevation gain, road-noise exposure (`dB·s` & dosage index), and powertrain peaks at the end of every streaming session, displaying them in a scrollable **`TripSummaryOverlay`**.
  - `TripStatisticsExportRepository` persists completed session statistics and trip history in **Jetpack DataStore** and serializes shareable `.json` reports via `FileProvider` (`Intent.ACTION_SEND`), alongside `.jsonl` raw frame logs (`SessionRecorder`).

---

## Architecture Overview

| Layer | Components |
| --- | --- |
| **UI & Visualizations** | `MainActivity`, `RoadEyeLiveIsland`, `CockpitComponents`, `CockpitTelemetryVisuals`, `CockpitV2Cards`, `CockpitSecondaryScreens` (`TripsAndCloudPanel`, `SettingsAndCalibrationPanel`), `FirestoreRelationCard`, `TripSummaryOverlay` |
| **Live Island & Safety** | `LiveIslandSafetyEvent`, `LiveIslandStateMapper`, `LiveIslandNotificationManager`, `SafetyVoiceAlerter`, `SafetyEventDeduplicator` |
| **State & Lifecycle** | `RoadEyeViewModel` (`DefaultLifecycleObserver`), `TelemetryState`, `TelemetrySessionController` |
| **Sensors & Diagnostics** | `SensorTelemetryManager`, `SensorTelemetryData`, `AudioTelemetryManager`, `DeviceDiagnosticsManager`, `RoadConditionAnalyzer`, `Obd2BluetoothManager` |
| **Cloud Sync & Auth** | `FirestoreRelationRepository`, `RelationModels`, `FirestoreErrorHandler`, `GoogleAuthHelper` |
| **Network, Stats & Storage** | `UdpTelemetryClient`, `UdpTelemetryStreamer`, `TelemetryForegroundService`, `TripStatisticsService`, `TripStatisticsExportRepository`, `TelemetryPreferencesRepository`, `SessionRecorder` |

---

## RoadEye Live Island & Platform Compatibility

### Delivery Modes & Vivo OriginOS Fallback
- **Android 16+ (API 36+) & OriginOS 6+**: Declares `POST_PROMOTED_NOTIFICATIONS` and posts non-colorized, template-backed `Notification.ProgressStyle` ongoing notifications with `EXTRA_REQUEST_PROMOTED_ONGOING`, `setShortCriticalText` (`<= 7` chars such as `68kmh`, `!POTHL`, `!BRAKE`, `!OBD`, `!GPS`, `STALE`), and `setDeleteIntent` dismissal tracking. Users can manage promotion directly via **Setup → Live Island & Notifications → Enable Live Updates** (`Settings.ACTION_APP_NOTIFICATION_PROMOTION_SETTINGS`).
- **Android 8–15 (API 26–35) & Earlier Vivo OriginOS / FuntouchOS**: Vivo OriginOS Island / Atomic Island has no public third-party Android SDK without closed OEM partner onboarding; RoadEye Nexus intentionally avoids undocumented APIs, fabricated SDKs, package spoofing, and reflection, automatically falling back to a silent ongoing `NotificationCompat.BigTextStyle` foreground notification paired with the persistent in-app OLED Live Island capsule.
- **Permissions & Lifecycle Resilience**: Requests `POST_NOTIFICATIONS` on Android 13+, guards against `ForegroundServiceStartNotAllowedException`, respects user notification dismissal for the active session, and links safely to system battery optimization settings (`Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS`).

---

## Firebase Firestore Relational Sync (Direct)

RoadEye Nexus persists completed telemetry sessions directly to **Firebase Firestore** using a normalized 5-collection relational schema scoped strictly to the signed-in Google account under `/users/{userId}/...`. Users authenticate with **Google Sign-In via Jetpack Credential Manager**, and server-side security rules (`firestore.rules`) enforce owner-only access, immutable foreign keys, and atomic `WriteBatch` referential integrity via `existsAfter(...)`.

| Collection | Primary Key | Foreign Keys | Contents |
| --- | --- | --- | --- |
| `devices` | `deviceId` | — | Android node metadata and last-seen timestamps |
| `vehicles` | `vehicleId` | `deviceId → devices` | Paired ELM327 OBD-II adapters and protocols |
| `trips` | `tripId` | `deviceId → devices`, `vehicleId → vehicles?` | Session stats (speed, altitude, noise exposure, road score, powertrain peaks) |
| `safety_events` | `eventId` | `tripId → trips`, `deviceId → devices` | Deduplicated pothole impacts, collision risks, and hardware disconnects |
| `telemetry_frames` | `frameId` | `tripId → trips`, `deviceId → devices` | Immutable 1 Hz decimated sensor, GNSS, audio, and OBD-II frames |

### Features (Dedicated `TRIPS` Tab)
1. **Google Sign-In Gate (`GoogleAuthHelper`)**: Silent startup sign-in (`GetGoogleIdOption`) plus interactive sign-in (`GetSignInWithGoogleOption`), auto-registering the Android device node on sign-in and manual sync, with clean listener teardown inside `NonCancellable` on sign-out.
2. **Real-Time Listeners, Offline Queue & Batch Partitioning (`FirestoreRelationRepository`)**: Subscribes to all 5 collections with `Query.snapshots()` and `ServerTimestampBehavior.ESTIMATE`, buffers completed trips locally in Jetpack DataStore until synced, and splits large trip bundles safely via `partitionTripBatch` to stay within Firestore batch write limits.
3. **Interactive Relational Viewer (`FirestoreRelationTablePanel`)**: Open the **TRIPS** tab to view **Trip History & Exports** alongside **Cloud Firestore · Relations**:
   - **Compact Schema Chips**: Wrapping `FlowRow` PK/FK chips (`devices`, `vehicles`, `trips`, `safety_events`, `telemetry_frames`) with live document counts and no label truncation on narrow phones.
   - **Severity Filter Pills**: Filter `safety_events` instantly by `ALL`, `CRITICAL`, `WARNING`, or `CAUTION`.
   - **Safety Events Reset Controls**: Manual **Reset Events** action with confirmation dialog plus per-user **auto-reset duration** chips (`Off`, `1h`, `6h`, `24h`, `7d`, `30d`) persisted per account in DataStore.
   - **Expandable Joins & Cascade Delete**: Inspect linked `device`, `vehicle`, `safety_events`, and `telemetry_frames` per trip, trigger manual sync/refresh, and cascade-delete trips.

---

## UDP JSON Payload Schema (Default Port `5005`)

Each UDP datagram sent by `UdpTelemetryStreamer` is a single UTF-8 JSON object (`SensorTelemetryData` also supports compact single-packet serialization via `SensorTelemetryJsonSerializer`):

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
      "accel": true,
      "gyro": true,
      "mag": true,
      "gravity": true,
      "linear_accel": true,
      "rotation_vector": true,
      "barometer": true,
      "light": true,
      "proximity": true,
      "audio": true
    }
  },
  "device_health": {
    "battery_pct": 82,
    "battery_temp_c": 33.4,
    "charging": true,
    "wifi_rssi_dbm": -54,
    "wifi_link_mbps": 433
  },
  "road_intelligence": {
    "condition_score": 88,
    "surface_class": "SMOOTH",
    "vibration_rms": 0.885,
    "impact_detected": false
  },
  "obd2": {
    "connected": true,
    "protocol": "ISO 15765-4 (CAN 11/500)",
    "speed_kmh": 52,
    "rpm": 2400,
    "throttle_pos": 18.5,
    "coolant_temp_c": 88,
    "engine_load": 34.2,
    "intake_temp_c": 29,
    "maf_gps": 14.25,
    "timing_advance_deg": 12.5,
    "fuel_level_pct": 68.0,
    "dtc_count": 0,
    "dtcs": []
  },
  "crc32": "A1B2C3D4"
}
```

### Verifying `crc32` on the Python Receiver
`crc32` is computed as an uppercase 8-character hex CRC-32 (`zlib.crc32`) over the compact UTF-8 JSON string of the object **without** the `"crc32"` field.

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

---

## Build & Local Verification

```bash
# Build debug APK
gradle :app:assembleDebug

# Run JVM unit tests & Robolectric Compose/Service test suite (54 tests)
# Includes FirestoreRelationUnitTest, FirestoreRelationRobolectricTest,
# LiveIslandUnitTest, LiveIslandRobolectricTest, ExampleUnitTest, and ExampleRobolectricTest
gradle :app:testDebugUnitTest

# Run Firestore security rules tests against the local emulator
FIRESTORE_EMULATOR_HOST="127.0.0.1:8085" node --test firestore.test.js
```

### On-Device Verification Notes
- On Android 16+ (including OriginOS 6+), grant **Notifications** and enable **Live Updates** in **Setup → Live Island & Notifications**, then background an active stream to verify the status-bar chip, expandable metrics, notification actions (**Record / Stop Log**, **Acknowledge**, **Stop**), and swipe-dismiss suppression.
- On Android 8–15 devices, verify the ongoing `BigTextStyle` notification fallback alongside the in-app OLED Live Island capsule.
- Optionally enable **Voice Alerts** in **Setup** to verify on-device spoken callouts for critical driving alerts.
