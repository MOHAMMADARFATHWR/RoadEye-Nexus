package com.example

import androidx.annotation.Keep
import com.google.firebase.Timestamp
import com.google.firebase.firestore.DocumentId
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.IgnoreExtraProperties
import com.google.firebase.firestore.ServerTimestamp
import java.util.Locale
import kotlin.math.roundToInt
import kotlin.math.roundToLong
import org.json.JSONArray
import org.json.JSONObject

/**
 * Sync lifecycle state for the direct Firebase Firestore relational collections.
 */
enum class CloudConnectionState(val label: String) {
    SIGNED_OUT("SIGN IN REQUIRED"),
    SYNCING("SYNCING"),
    CONNECTED("CONNECTED"),
    OFFLINE_QUEUED("QUEUED OFFLINE"),
    ERROR("SYNC ERROR"),
}

enum class CloudSyncStatus {
    QUEUED,
    SYNCED,
}

enum class RelationTableTab(val label: String, val collectionName: String) {
    TRIPS("TRIPS", "trips"),
    DEVICES("DEVICES", "devices"),
    VEHICLES("VEHICLES", "vehicles"),
    EVENTS("EVENTS", "safety_events"),
    FRAMES("FRAMES", "telemetry_frames"),
}

enum class EventAutoResetInterval(val label: String, val durationMs: Long) {
    OFF("Off", 0L),
    ONE_HOUR("1h", 3_600_000L),
    SIX_HOURS("6h", 21_600_000L),
    ONE_DAY("24h", 86_400_000L),
    SEVEN_DAYS("7d", 604_800_000L),
    THIRTY_DAYS("30d", 2_592_000_000L);

    companion object {
        fun fromDurationMs(durationMs: Long): EventAutoResetInterval =
            entries.firstOrNull { it.durationMs == durationMs } ?: OFF
    }
}

enum class EventSeverityFilter(val label: String, val rawSeverity: String?) {
    ALL("ALL", null),
    CRITICAL("CRITICAL", "CRITICAL"),
    WARNING("WARNING", "WARNING"),
    CAUTION("CAUTION", "CAUTION"),
}

/**
 * Cooldown-based deduplicator preventing repeated sensor/hardware safety events from flooding
 * the Firestore `safety_events` collection during a single driving session.
 */
class SafetyEventDeduplicator(
    private val collisionCooldownMs: Long = DEFAULT_COLLISION_COOLDOWN_MS,
    private val potholeCooldownMs: Long = DEFAULT_POTHOLE_COOLDOWN_MS,
    private val hardwareCooldownMs: Long = DEFAULT_HARDWARE_COOLDOWN_MS,
) {
    private val lastRecordedAtMs = mutableMapOf<String, Long>()
    private var suppressed: Int = 0

    @Synchronized
    fun shouldRecord(event: SafetyEvent, nowMs: Long = event.detectedAtMs): Boolean {
        val (key, cooldownMs) = keyAndCooldown(event) ?: return false
        val previousMs = lastRecordedAtMs[key]
        if (previousMs != null && (nowMs - previousMs) < cooldownMs) {
            suppressed++
            return false
        }
        lastRecordedAtMs[key] = nowMs
        return true
    }

    @Synchronized
    fun suppressedCount(): Int = suppressed

    @Synchronized
    fun reset() {
        lastRecordedAtMs.clear()
        suppressed = 0
    }

    private fun keyAndCooldown(event: SafetyEvent): Pair<String, Long>? = when (event) {
        SafetyEvent.None -> null
        is SafetyEvent.CollisionRisk -> "COLLISION_RISK" to collisionCooldownMs
        is SafetyEvent.PotholeImpact -> "POTHOLE_IMPACT" to potholeCooldownMs
        is SafetyEvent.HardwareDisconnected -> "HW_${event.component.name}" to hardwareCooldownMs
    }

    companion object {
        const val DEFAULT_COLLISION_COOLDOWN_MS = 8_000L
        const val DEFAULT_POTHOLE_COOLDOWN_MS = 5_000L
        const val DEFAULT_HARDWARE_COOLDOWN_MS = 30_000L
    }
}

data class ForeignKeyEdge(
    val sourceTable: String,
    val sourceColumn: String,
    val targetTable: String,
    val targetColumn: String,
)

/**
 * Table 1: `/users/{userId}/devices/{deviceId}` (PK: docId / deviceId)
 */
@Keep
@IgnoreExtraProperties
data class DeviceRecord(
    @DocumentId val deviceId: String = "",
    val userId: String = "",
    val nodeLabel: String = "",
    val platform: String = "android",
    val appVersion: String = BuildConfig.VERSION_NAME,
    val lastSeenAtMs: Long = 0L,
    val createdAtMs: Long = 0L,
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null,
)

/**
 * Table 2: `/users/{userId}/vehicles/{vehicleId}` (PK: docId / vehicleId, FK: deviceId -> devices)
 */
@Keep
@IgnoreExtraProperties
data class VehicleRecord(
    @DocumentId val vehicleId: String = "",
    val userId: String = "",
    val deviceId: String = "",
    val obdDeviceName: String = "",
    val obdDeviceAddress: String = "",
    val protocol: String = "AUTO",
    val lastConnectedAtMs: Long = 0L,
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null,
)

/**
 * Table 3: `/users/{userId}/trips/{tripId}` (PK: docId / tripId, FK: deviceId -> devices, FK: vehicleId -> vehicles?)
 */
@Keep
@IgnoreExtraProperties
data class TripRecord(
    @DocumentId val tripId: String = "",
    val userId: String = "",
    val deviceId: String = "",
    val vehicleId: String? = null,
    val sessionLabel: String = "UDP Telemetry Session",
    val startedAtMs: Long = 0L,
    val endedAtMs: Long = 0L,
    val durationSec: Double = 0.0,
    val sampleCount: Long = 0L,
    val averageSpeedKmh: Float = 0f,
    val maxSpeedKmh: Float = 0f,
    val estimatedDistanceKm: Double = 0.0,
    val minAltitudeM: Float = 0f,
    val maxAltitudeM: Float = 0f,
    val maxAltitudeChangeM: Float = 0f,
    val totalElevationGainM: Float = 0f,
    val netAltitudeChangeM: Float = 0f,
    val altitudeSource: String = "Unavailable",
    val pressureMinHpa: Float = 0f,
    val pressureMaxHpa: Float = 0f,
    val totalRoadNoiseExposureDbSec: Double = 0.0,
    val totalNoiseEnergyDosage: Double = 0.0,
    val noiseExposureIndexPct: Float = 0f,
    val equivalentNoiseDbfs: Float = -90f,
    val peakNoiseDbfs: Float = -90f,
    val elevatedNoiseDurationSec: Double = 0.0,
    val hasAudioSamples: Boolean = false,
    val averageRoadScore: Int = 100,
    val worstSurfaceClass: String = "SMOOTH",
    val peakVibrationRms: Float = 0f,
    val impactCount: Int = 0,
    val peakLateralG: Float = 0f,
    val peakLongitudinalG: Float = 0f,
    val obd2Connected: Boolean = false,
    val averageRpm: Int = 0,
    val peakRpm: Int = 0,
    val maxCoolantTempC: Int = 0,
    val averageStreamHz: Float = 0f,
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null,
)

/**
 * Table 4: `/users/{userId}/safety_events/{eventId}` (PK: docId / eventId, FK: tripId -> trips, FK: deviceId -> devices)
 */
@Keep
@IgnoreExtraProperties
data class SafetyEventRecord(
    @DocumentId val eventId: String = "",
    val userId: String = "",
    val tripId: String = "",
    val deviceId: String = "",
    val eventType: String = "POTHOLE_IMPACT",
    val severity: String = "WARNING",
    val component: String = "",
    val detail: String = "",
    val speedKmh: Int = 0,
    val decelerationG: Float = 0f,
    val verticalAccelMps2: Float = 0f,
    val vibrationRms: Float = 0f,
    val roadScore: Int = 100,
    val lat: Double = 0.0,
    val lng: Double = 0.0,
    val detectedAtMs: Long = 0L,
    val acknowledged: Boolean = false,
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null,
)

/**
 * Table 5: `/users/{userId}/telemetry_frames/{frameId}` (PK: docId / frameId, FK: tripId -> trips, FK: deviceId -> devices)
 */
@Keep
@IgnoreExtraProperties
data class TelemetryFrameRecord(
    @DocumentId val frameId: String = "",
    val userId: String = "",
    val tripId: String = "",
    val deviceId: String = "",
    val seq: Long = 0L,
    val timestampMs: Long = 0L,
    val speedKmh: Int = 0,
    val rpm: Int = 0,
    val throttlePos: Float = 0f,
    val coolantTempC: Int = 0,
    val lat: Double = 0.0,
    val lng: Double = 0.0,
    val altitudeM: Double = 0.0,
    val pressureHpa: Float = 0f,
    val audioRmsDbfs: Float = -90f,
    val roadScore: Int = 100,
    val surfaceClass: String = "SMOOTH",
    val vibrationRms: Float = 0f,
    val accelX: Float = 0f,
    val accelY: Float = 0f,
    val accelZ: Float = 0f,
    @ServerTimestamp val createdAt: Timestamp? = null,
)

/**
 * Normalized relational bundle representing one completed telemetry trip and all linked rows.
 */
data class TripRelationBundle(
    val device: DeviceRecord,
    val vehicle: VehicleRecord?,
    val trip: TripRecord,
    val safetyEvents: List<SafetyEventRecord> = emptyList(),
    val telemetryFrames: List<TelemetryFrameRecord> = emptyList(),
    val syncStatus: CloudSyncStatus = CloudSyncStatus.QUEUED,
    val syncedAtMs: Long = 0L,
)

/**
 * Joined client-side relational view across the 5 Firestore collections.
 */
data class TripWithRelations(
    val trip: TripRecord,
    val device: DeviceRecord?,
    val vehicle: VehicleRecord?,
    val safetyEvents: List<SafetyEventRecord>,
    val telemetryFrameCount: Int,
    val syncStatus: CloudSyncStatus = CloudSyncStatus.SYNCED,
)

data class CloudCollectionCounts(
    val devices: Long = 0L,
    val vehicles: Long = 0L,
    val trips: Long = 0L,
    val safetyEvents: Long = 0L,
    val telemetryFrames: Long = 0L,
)

data class CloudRelationState(
    val connectionState: CloudConnectionState = CloudConnectionState.SIGNED_OUT,
    val userId: String? = null,
    val userEmail: String? = null,
    val databaseId: String = "",
    val isSyncing: Boolean = false,
    val isResettingEvents: Boolean = false,
    val pendingQueueCount: Int = 0,
    val lastSyncedAtMs: Long = 0L,
    val eventsAutoResetInterval: EventAutoResetInterval = EventAutoResetInterval.OFF,
    val eventsLastResetAtMs: Long = 0L,
    val lastError: String? = null,
    val counts: CloudCollectionCounts = CloudCollectionCounts(),
    val trips: List<TripWithRelations> = emptyList(),
    val devices: List<DeviceRecord> = emptyList(),
    val vehicles: List<VehicleRecord> = emptyList(),
    val safetyEvents: List<SafetyEventRecord> = emptyList(),
    val recentFrames: List<TelemetryFrameRecord> = emptyList(),
    val schemaEdges: List<ForeignKeyEdge> = RelationSchema.FOREIGN_KEYS,
)

object RelationSchema {
    const val USERS_COLLECTION = "users"
    const val DEVICES_COLLECTION = "devices"
    const val VEHICLES_COLLECTION = "vehicles"
    const val TRIPS_COLLECTION = "trips"
    const val SAFETY_EVENTS_COLLECTION = "safety_events"
    const val TELEMETRY_FRAMES_COLLECTION = "telemetry_frames"

    val FOREIGN_KEYS: List<ForeignKeyEdge> = listOf(
        ForeignKeyEdge("vehicles", "deviceId", "devices", "deviceId"),
        ForeignKeyEdge("trips", "deviceId", "devices", "deviceId"),
        ForeignKeyEdge("trips", "vehicleId", "vehicles", "vehicleId"),
        ForeignKeyEdge("safety_events", "tripId", "trips", "tripId"),
        ForeignKeyEdge("safety_events", "deviceId", "devices", "deviceId"),
        ForeignKeyEdge("telemetry_frames", "tripId", "trips", "tripId"),
        ForeignKeyEdge("telemetry_frames", "deviceId", "devices", "deviceId"),
    )
}

/**
 * Pure mapper converting real RoadEye Nexus telemetry snapshots, safety events, and trip summaries
 * into normalized Firestore relational documents linked via deterministic primary and foreign keys.
 *
 * Document IDs strictly satisfy `^[a-zA-Z0-9_\-]+$` (length 1..160) to match `firestore.rules`.
 */
object RelationMapper {

    fun sanitizeKeySegment(raw: String, fallback: String = "node"): String {
        val cleaned = raw.trim().replace(Regex("[^A-Za-z0-9_-]+"), "_").trim('_', '-')
        return cleaned.ifBlank { fallback }.take(64)
    }

    fun buildTripId(deviceId: String, startedAtMs: Long, endedAtMs: Long): String {
        val safeDevice = sanitizeKeySegment(deviceId, "device")
        return "trip_${safeDevice}_${startedAtMs}_${endedAtMs}".take(128)
    }

    fun buildVehicleId(obdAddress: String, obdName: String): String {
        val source = obdAddress.ifBlank { obdName }
        return "veh_${sanitizeKeySegment(source, "elm327")}".take(96)
    }

    fun toSafetyEventRecord(
        tripId: String,
        deviceId: String,
        event: SafetyEvent,
        snapshot: TelemetrySnapshot,
    ): SafetyEventRecord? {
        val safeDevice = sanitizeKeySegment(deviceId)
        val speedKmh = if (snapshot.obd2.connected) {
            snapshot.obd2.speedKmh.coerceAtLeast(0)
        } else {
            (snapshot.sensors.gps.speedMps.coerceAtLeast(0f) * 3.6f).roundToInt()
        }
        return when (event) {
            SafetyEvent.None -> null
            is SafetyEvent.CollisionRisk -> SafetyEventRecord(
                eventId = "ev_${tripId}_col_${event.detectedAtMs}".take(160),
                tripId = tripId,
                deviceId = safeDevice,
                eventType = "COLLISION_RISK",
                severity = LiveIslandSeverity.CRITICAL.name,
                component = "BRAKE_DECEL",
                detail = String.format(Locale.US, "%.2fG deceleration at %d km/h", event.decelerationG, event.speedKmh).take(240),
                speedKmh = event.speedKmh.coerceAtLeast(0),
                decelerationG = event.decelerationG,
                verticalAccelMps2 = snapshot.sensors.linearAccel.z,
                vibrationRms = snapshot.roadIntelligence.vibrationRms,
                roadScore = snapshot.roadIntelligence.conditionScore.coerceIn(0, 100),
                lat = snapshot.sensors.gps.lat,
                lng = snapshot.sensors.gps.lng,
                detectedAtMs = event.detectedAtMs,
            )
            is SafetyEvent.PotholeImpact -> SafetyEventRecord(
                eventId = "ev_${tripId}_pot_${event.detectedAtMs}".take(160),
                tripId = tripId,
                deviceId = safeDevice,
                eventType = "POTHOLE_IMPACT",
                severity = LiveIslandSeverity.WARNING.name,
                component = "SUSPENSION_Z",
                detail = String.format(Locale.US, "%.1f m/s² vertical · %.1f RMS", event.verticalAccelMps2, event.vibrationRms).take(240),
                speedKmh = speedKmh,
                decelerationG = 0f,
                verticalAccelMps2 = event.verticalAccelMps2,
                vibrationRms = event.vibrationRms,
                roadScore = event.conditionScore.coerceIn(0, 100),
                lat = snapshot.sensors.gps.lat,
                lng = snapshot.sensors.gps.lng,
                detectedAtMs = event.detectedAtMs,
            )
            is SafetyEvent.HardwareDisconnected -> SafetyEventRecord(
                eventId = "ev_${tripId}_${event.component.name.lowercase(Locale.US)}_${event.detectedAtMs}".take(160),
                tripId = tripId,
                deviceId = safeDevice,
                eventType = "HARDWARE_DISCONNECTED",
                severity = if (event.component == DisconnectedHardware.UDP_BRIDGE ||
                    event.component == DisconnectedHardware.STALE_TELEMETRY
                ) {
                    LiveIslandSeverity.WARNING.name
                } else {
                    LiveIslandSeverity.CAUTION.name
                },
                component = event.component.name.take(48),
                detail = event.detail.take(240),
                speedKmh = speedKmh,
                decelerationG = 0f,
                verticalAccelMps2 = 0f,
                vibrationRms = snapshot.roadIntelligence.vibrationRms,
                roadScore = snapshot.roadIntelligence.conditionScore.coerceIn(0, 100),
                lat = snapshot.sensors.gps.lat,
                lng = snapshot.sensors.gps.lng,
                detectedAtMs = event.detectedAtMs,
            )
        }
    }

    fun toTelemetryFrameRecord(
        tripId: String,
        deviceId: String,
        snapshot: TelemetrySnapshot,
        timestampMs: Long,
    ): TelemetryFrameRecord {
        val safeDevice = sanitizeKeySegment(deviceId)
        val speedKmh = if (snapshot.obd2.connected) {
            snapshot.obd2.speedKmh.coerceAtLeast(0)
        } else {
            (snapshot.sensors.gps.speedMps.coerceAtLeast(0f) * 3.6f).roundToInt()
        }
        return TelemetryFrameRecord(
            frameId = "fr_${tripId}_${snapshot.seq}_${timestampMs}".take(160),
            tripId = tripId,
            deviceId = safeDevice,
            seq = snapshot.seq.coerceAtLeast(0L),
            timestampMs = timestampMs,
            speedKmh = speedKmh,
            rpm = if (snapshot.obd2.connected) snapshot.obd2.rpm.coerceAtLeast(0) else 0,
            throttlePos = snapshot.obd2.throttlePos,
            coolantTempC = snapshot.obd2.coolantTempC,
            lat = snapshot.sensors.gps.lat,
            lng = snapshot.sensors.gps.lng,
            altitudeM = if (snapshot.sensors.barometer.pressureHpa > 0f) {
                snapshot.sensors.barometer.relAltitudeM.toDouble()
            } else {
                snapshot.sensors.gps.altitude
            },
            pressureHpa = snapshot.sensors.barometer.pressureHpa,
            audioRmsDbfs = snapshot.sensors.audio.rmsDbfs,
            roadScore = snapshot.roadIntelligence.conditionScore.coerceIn(0, 100),
            surfaceClass = snapshot.roadIntelligence.surfaceClass.take(32),
            vibrationRms = snapshot.roadIntelligence.vibrationRms,
            accelX = snapshot.sensors.accel.x,
            accelY = snapshot.sensors.accel.y,
            accelZ = snapshot.sensors.accel.z,
        )
    }

    fun buildTripBundle(
        summary: TripStatisticsSummary,
        obd2State: Obd2State,
        lastKnownObdName: String = "",
        lastKnownObdAddress: String = "",
        safetyEvents: List<SafetyEventRecord> = emptyList(),
        telemetryFrames: List<TelemetryFrameRecord> = emptyList(),
        nodeLabel: String = summary.sessionId,
    ): TripRelationBundle {
        val deviceId = sanitizeKeySegment(summary.sessionId)
        val tripId = buildTripId(deviceId, summary.startedAtMs, summary.endedAtMs)

        val device = DeviceRecord(
            deviceId = deviceId,
            nodeLabel = nodeLabel.ifBlank { deviceId }.take(120),
            lastSeenAtMs = summary.endedAtMs,
            createdAtMs = summary.startedAtMs,
        )

        val effectiveObdAddress = obd2State.deviceAddress.ifBlank { lastKnownObdAddress }
        val effectiveObdName = obd2State.deviceName.ifBlank { lastKnownObdName }
        val vehicle = if (summary.obd2ConnectedDuringTrip && (effectiveObdAddress.isNotBlank() || effectiveObdName.isNotBlank())) {
            VehicleRecord(
                vehicleId = buildVehicleId(effectiveObdAddress, effectiveObdName),
                deviceId = deviceId,
                obdDeviceName = effectiveObdName.ifBlank { "ELM327 Adapter" }.take(120),
                obdDeviceAddress = effectiveObdAddress.take(64),
                protocol = obd2State.protocol.ifBlank { "AUTO" }.take(64),
                lastConnectedAtMs = summary.endedAtMs,
            )
        } else {
            null
        }

        val trip = TripRecord(
            tripId = tripId,
            deviceId = deviceId,
            vehicleId = vehicle?.vehicleId,
            sessionLabel = summary.sessionLabel.ifBlank { "UDP Telemetry Session" }.take(160),
            startedAtMs = summary.startedAtMs,
            endedAtMs = maxOf(summary.startedAtMs, summary.endedAtMs),
            durationSec = summary.durationSec.coerceAtLeast(0.0),
            sampleCount = summary.sampleCount.coerceAtLeast(0L),
            averageSpeedKmh = summary.averageSpeedKmh.coerceAtLeast(0f),
            maxSpeedKmh = summary.maxSpeedKmh.coerceAtLeast(0f),
            estimatedDistanceKm = summary.estimatedDistanceKm.coerceAtLeast(0.0),
            minAltitudeM = summary.minAltitudeM,
            maxAltitudeM = summary.maxAltitudeM,
            maxAltitudeChangeM = summary.maxAltitudeChangeM,
            totalElevationGainM = summary.totalElevationGainM,
            netAltitudeChangeM = summary.netAltitudeChangeM,
            altitudeSource = summary.altitudeSource.take(48),
            pressureMinHpa = summary.pressureMinHpa,
            pressureMaxHpa = summary.pressureMaxHpa,
            totalRoadNoiseExposureDbSec = summary.totalRoadNoiseExposureDbSec,
            totalNoiseEnergyDosage = summary.totalNoiseEnergyDosage,
            noiseExposureIndexPct = summary.noiseExposureIndexPct,
            equivalentNoiseDbfs = summary.equivalentNoiseDbfs,
            peakNoiseDbfs = summary.peakNoiseDbfs,
            elevatedNoiseDurationSec = summary.elevatedNoiseDurationSec,
            hasAudioSamples = summary.hasAudioSamples,
            averageRoadScore = summary.averageRoadScore.coerceIn(0, 100),
            worstSurfaceClass = summary.worstSurfaceClass.take(32),
            peakVibrationRms = summary.peakVibrationRms,
            impactCount = summary.impactCount.coerceAtLeast(0),
            peakLateralG = summary.peakLateralG,
            peakLongitudinalG = summary.peakLongitudinalG,
            obd2Connected = summary.obd2ConnectedDuringTrip,
            averageRpm = summary.averageRpm.coerceAtLeast(0),
            peakRpm = summary.peakRpm.coerceAtLeast(0),
            maxCoolantTempC = summary.maxCoolantTempC,
            averageStreamHz = summary.averageStreamHz,
        )

        val linkedEvents = safetyEvents.map { it.copy(tripId = tripId, deviceId = deviceId) }
        val linkedFrames = telemetryFrames.map { it.copy(tripId = tripId, deviceId = deviceId) }

        return TripRelationBundle(
            device = device,
            vehicle = vehicle,
            trip = trip,
            safetyEvents = linkedEvents,
            telemetryFrames = linkedFrames,
            syncStatus = CloudSyncStatus.QUEUED,
        )
    }

    // --- Firestore Write Payload Maps (1:1 parity with firestore.rules, NO @DocumentId keys, NO nulls) ---

    fun deviceToCreateMap(d: DeviceRecord, uid: String): Map<String, Any> = mapOf(
        "userId" to uid,
        "nodeLabel" to d.nodeLabel.ifBlank { d.deviceId }.take(120),
        "platform" to d.platform.ifBlank { "android" }.take(40),
        "appVersion" to d.appVersion.take(32),
        "lastSeenAtMs" to d.lastSeenAtMs,
        "createdAtMs" to d.createdAtMs,
        "createdAt" to FieldValue.serverTimestamp(),
        "updatedAt" to FieldValue.serverTimestamp(),
    )

    fun deviceToUpdateMap(d: DeviceRecord): Map<String, Any> = mapOf(
        "nodeLabel" to d.nodeLabel.ifBlank { d.deviceId }.take(120),
        "platform" to d.platform.ifBlank { "android" }.take(40),
        "appVersion" to d.appVersion.take(32),
        "lastSeenAtMs" to d.lastSeenAtMs,
        "updatedAt" to FieldValue.serverTimestamp(),
    )

    fun vehicleToCreateMap(v: VehicleRecord, uid: String): Map<String, Any> = mapOf(
        "userId" to uid,
        "deviceId" to sanitizeKeySegment(v.deviceId),
        "obdDeviceName" to v.obdDeviceName.ifBlank { "ELM327 Adapter" }.take(120),
        "obdDeviceAddress" to v.obdDeviceAddress.take(64),
        "protocol" to v.protocol.ifBlank { "AUTO" }.take(64),
        "lastConnectedAtMs" to v.lastConnectedAtMs,
        "createdAt" to FieldValue.serverTimestamp(),
        "updatedAt" to FieldValue.serverTimestamp(),
    )

    fun vehicleToUpdateMap(v: VehicleRecord): Map<String, Any> = mapOf(
        "obdDeviceName" to v.obdDeviceName.ifBlank { "ELM327 Adapter" }.take(120),
        "obdDeviceAddress" to v.obdDeviceAddress.take(64),
        "protocol" to v.protocol.ifBlank { "AUTO" }.take(64),
        "lastConnectedAtMs" to v.lastConnectedAtMs,
        "updatedAt" to FieldValue.serverTimestamp(),
    )

    @Suppress("UNCHECKED_CAST")
    fun tripToCreateMap(t: TripRecord, uid: String): Map<String, Any> = mapOf(
        "userId" to uid,
        "deviceId" to sanitizeKeySegment(t.deviceId),
        "vehicleId" to t.vehicleId?.let { sanitizeKeySegment(it) },
        "sessionLabel" to t.sessionLabel.ifBlank { "UDP Telemetry Session" }.take(160),
        "startedAtMs" to t.startedAtMs,
        "endedAtMs" to maxOf(t.startedAtMs, t.endedAtMs),
        "durationSec" to finite(t.durationSec).coerceAtLeast(0.0),
        "sampleCount" to t.sampleCount.coerceAtLeast(0L),
        "averageSpeedKmh" to finite(t.averageSpeedKmh.toDouble()).coerceAtLeast(0.0),
        "maxSpeedKmh" to finite(t.maxSpeedKmh.toDouble()).coerceAtLeast(0.0),
        "estimatedDistanceKm" to finite(t.estimatedDistanceKm).coerceAtLeast(0.0),
        "minAltitudeM" to finite(t.minAltitudeM.toDouble()),
        "maxAltitudeM" to finite(t.maxAltitudeM.toDouble()),
        "maxAltitudeChangeM" to finite(t.maxAltitudeChangeM.toDouble()),
        "totalElevationGainM" to finite(t.totalElevationGainM.toDouble()),
        "netAltitudeChangeM" to finite(t.netAltitudeChangeM.toDouble()),
        "altitudeSource" to t.altitudeSource.take(48),
        "pressureMinHpa" to finite(t.pressureMinHpa.toDouble()),
        "pressureMaxHpa" to finite(t.pressureMaxHpa.toDouble()),
        "totalRoadNoiseExposureDbSec" to finite(t.totalRoadNoiseExposureDbSec),
        "totalNoiseEnergyDosage" to finite(t.totalNoiseEnergyDosage),
        "noiseExposureIndexPct" to finite(t.noiseExposureIndexPct.toDouble()),
        "equivalentNoiseDbfs" to finite(t.equivalentNoiseDbfs.toDouble()),
        "peakNoiseDbfs" to finite(t.peakNoiseDbfs.toDouble()),
        "elevatedNoiseDurationSec" to finite(t.elevatedNoiseDurationSec),
        "hasAudioSamples" to t.hasAudioSamples,
        "averageRoadScore" to t.averageRoadScore.coerceIn(0, 100),
        "worstSurfaceClass" to t.worstSurfaceClass.take(32),
        "peakVibrationRms" to finite(t.peakVibrationRms.toDouble()),
        "impactCount" to t.impactCount.coerceAtLeast(0),
        "peakLateralG" to finite(t.peakLateralG.toDouble()),
        "peakLongitudinalG" to finite(t.peakLongitudinalG.toDouble()),
        "obd2Connected" to t.obd2Connected,
        "averageRpm" to t.averageRpm.coerceAtLeast(0),
        "peakRpm" to t.peakRpm.coerceAtLeast(0),
        "maxCoolantTempC" to t.maxCoolantTempC,
        "averageStreamHz" to finite(t.averageStreamHz.toDouble()),
        "createdAt" to FieldValue.serverTimestamp(),
        "updatedAt" to FieldValue.serverTimestamp(),
    ).filterValues { it != null } as Map<String, Any>

    fun safetyEventToCreateMap(e: SafetyEventRecord, uid: String): Map<String, Any> = mapOf(
        "userId" to uid,
        "tripId" to sanitizeKeySegment(e.tripId),
        "deviceId" to sanitizeKeySegment(e.deviceId),
        "eventType" to e.eventType.takeIf { it in VALID_EVENT_TYPES }.orEmpty().ifEmpty { "POTHOLE_IMPACT" },
        "severity" to e.severity.takeIf { it in VALID_SEVERITIES }.orEmpty().ifEmpty { "WARNING" },
        "component" to e.component.take(48),
        "detail" to e.detail.take(240),
        "speedKmh" to e.speedKmh.coerceAtLeast(0),
        "decelerationG" to finite(e.decelerationG.toDouble()),
        "verticalAccelMps2" to finite(e.verticalAccelMps2.toDouble()),
        "vibrationRms" to finite(e.vibrationRms.toDouble()),
        "roadScore" to e.roadScore.coerceIn(0, 100),
        "lat" to finite(e.lat),
        "lng" to finite(e.lng),
        "detectedAtMs" to e.detectedAtMs,
        "acknowledged" to e.acknowledged,
        "createdAt" to FieldValue.serverTimestamp(),
        "updatedAt" to FieldValue.serverTimestamp(),
    )

    fun frameToCreateMap(f: TelemetryFrameRecord, uid: String): Map<String, Any> = mapOf(
        "userId" to uid,
        "tripId" to sanitizeKeySegment(f.tripId),
        "deviceId" to sanitizeKeySegment(f.deviceId),
        "seq" to f.seq.coerceAtLeast(0L),
        "timestampMs" to f.timestampMs,
        "speedKmh" to f.speedKmh.coerceAtLeast(0),
        "rpm" to f.rpm.coerceAtLeast(0),
        "throttlePos" to finite(f.throttlePos.toDouble()),
        "coolantTempC" to f.coolantTempC,
        "lat" to finite(f.lat),
        "lng" to finite(f.lng),
        "altitudeM" to finite(f.altitudeM),
        "pressureHpa" to finite(f.pressureHpa.toDouble()),
        "audioRmsDbfs" to finite(f.audioRmsDbfs.toDouble()),
        "roadScore" to f.roadScore.coerceIn(0, 100),
        "surfaceClass" to f.surfaceClass.take(32),
        "vibrationRms" to finite(f.vibrationRms.toDouble()),
        "accelX" to finite(f.accelX.toDouble()),
        "accelY" to finite(f.accelY.toDouble()),
        "accelZ" to finite(f.accelZ.toDouble()),
        "createdAt" to FieldValue.serverTimestamp(),
    )

    private val VALID_EVENT_TYPES = setOf("COLLISION_RISK", "POTHOLE_IMPACT", "HARDWARE_DISCONNECTED")
    private val VALID_SEVERITIES = setOf("NOMINAL", "CAUTION", "WARNING", "CRITICAL")

    private fun finite(value: Double): Double = if (value.isFinite()) value else 0.0
}

/**
 * Local DataStore JSON serialization for the offline-first sync queue.
 */
object RelationJson {

    fun deviceToJson(d: DeviceRecord): JSONObject = JSONObject()
        .put("device_id", d.deviceId)
        .put("user_id", d.userId)
        .put("node_label", d.nodeLabel)
        .put("platform", d.platform)
        .put("app_version", d.appVersion)
        .put("last_seen_at_ms", d.lastSeenAtMs)
        .put("created_at_ms", d.createdAtMs)

    fun deviceFromJson(obj: JSONObject): DeviceRecord = DeviceRecord(
        deviceId = obj.optString("device_id"),
        userId = obj.optString("user_id"),
        nodeLabel = obj.optString("node_label", obj.optString("device_id")),
        platform = obj.optString("platform", "android"),
        appVersion = obj.optString("app_version", "1.0"),
        lastSeenAtMs = obj.optLong("last_seen_at_ms", 0L),
        createdAtMs = obj.optLong("created_at_ms", 0L),
    )

    fun vehicleToJson(v: VehicleRecord): JSONObject = JSONObject()
        .put("vehicle_id", v.vehicleId)
        .put("user_id", v.userId)
        .put("device_id", v.deviceId)
        .put("obd_device_name", v.obdDeviceName)
        .put("obd_device_address", v.obdDeviceAddress)
        .put("protocol", v.protocol)
        .put("last_connected_at_ms", v.lastConnectedAtMs)

    fun vehicleFromJson(obj: JSONObject): VehicleRecord = VehicleRecord(
        vehicleId = obj.optString("vehicle_id"),
        userId = obj.optString("user_id"),
        deviceId = obj.optString("device_id"),
        obdDeviceName = obj.optString("obd_device_name", "ELM327 Adapter"),
        obdDeviceAddress = obj.optString("obd_device_address", ""),
        protocol = obj.optString("protocol", "AUTO"),
        lastConnectedAtMs = obj.optLong("last_connected_at_ms", 0L),
    )

    fun tripToJson(t: TripRecord): JSONObject = JSONObject()
        .put("trip_id", t.tripId)
        .put("user_id", t.userId)
        .put("device_id", t.deviceId)
        .put("vehicle_id", t.vehicleId ?: JSONObject.NULL)
        .put("session_label", t.sessionLabel)
        .put("started_at_ms", t.startedAtMs)
        .put("ended_at_ms", t.endedAtMs)
        .put("duration_sec", r(t.durationSec, 2))
        .put("sample_count", t.sampleCount)
        .put("average_speed_kmh", r(t.averageSpeedKmh.toDouble(), 2))
        .put("max_speed_kmh", r(t.maxSpeedKmh.toDouble(), 2))
        .put("estimated_distance_km", r(t.estimatedDistanceKm, 4))
        .put("min_altitude_m", r(t.minAltitudeM.toDouble(), 2))
        .put("max_altitude_m", r(t.maxAltitudeM.toDouble(), 2))
        .put("max_altitude_change_m", r(t.maxAltitudeChangeM.toDouble(), 2))
        .put("total_elevation_gain_m", r(t.totalElevationGainM.toDouble(), 2))
        .put("net_altitude_change_m", r(t.netAltitudeChangeM.toDouble(), 2))
        .put("altitude_source", t.altitudeSource)
        .put("pressure_min_hpa", r(t.pressureMinHpa.toDouble(), 2))
        .put("pressure_max_hpa", r(t.pressureMaxHpa.toDouble(), 2))
        .put("total_road_noise_exposure_db_sec", r(t.totalRoadNoiseExposureDbSec, 2))
        .put("total_noise_energy_dosage", r(t.totalNoiseEnergyDosage, 6))
        .put("noise_exposure_index_pct", r(t.noiseExposureIndexPct.toDouble(), 2))
        .put("equivalent_noise_dbfs", r(t.equivalentNoiseDbfs.toDouble(), 2))
        .put("peak_noise_dbfs", r(t.peakNoiseDbfs.toDouble(), 2))
        .put("elevated_noise_duration_sec", r(t.elevatedNoiseDurationSec, 2))
        .put("has_audio_samples", t.hasAudioSamples)
        .put("average_road_score", t.averageRoadScore)
        .put("worst_surface_class", t.worstSurfaceClass)
        .put("peak_vibration_rms", r(t.peakVibrationRms.toDouble(), 3))
        .put("impact_count", t.impactCount)
        .put("peak_lateral_g", r(t.peakLateralG.toDouble(), 3))
        .put("peak_longitudinal_g", r(t.peakLongitudinalG.toDouble(), 3))
        .put("obd2_connected", t.obd2Connected)
        .put("average_rpm", t.averageRpm)
        .put("peak_rpm", t.peakRpm)
        .put("max_coolant_temp_c", t.maxCoolantTempC)
        .put("average_stream_hz", r(t.averageStreamHz.toDouble(), 2))

    fun tripFromJson(obj: JSONObject): TripRecord {
        val vehicleRaw = if (obj.isNull("vehicle_id")) "" else obj.optString("vehicle_id", "")
        return TripRecord(
            tripId = obj.optString("trip_id"),
            userId = obj.optString("user_id"),
            deviceId = obj.optString("device_id"),
            vehicleId = vehicleRaw.ifBlank { null },
            sessionLabel = obj.optString("session_label", "UDP Telemetry Session"),
            startedAtMs = obj.optLong("started_at_ms", 0L),
            endedAtMs = obj.optLong("ended_at_ms", 0L),
            durationSec = obj.optDouble("duration_sec", 0.0),
            sampleCount = obj.optLong("sample_count", 0L),
            averageSpeedKmh = obj.optDouble("average_speed_kmh", 0.0).toFloat(),
            maxSpeedKmh = obj.optDouble("max_speed_kmh", 0.0).toFloat(),
            estimatedDistanceKm = obj.optDouble("estimated_distance_km", 0.0),
            minAltitudeM = obj.optDouble("min_altitude_m", 0.0).toFloat(),
            maxAltitudeM = obj.optDouble("max_altitude_m", 0.0).toFloat(),
            maxAltitudeChangeM = obj.optDouble("max_altitude_change_m", 0.0).toFloat(),
            totalElevationGainM = obj.optDouble("total_elevation_gain_m", 0.0).toFloat(),
            netAltitudeChangeM = obj.optDouble("net_altitude_change_m", 0.0).toFloat(),
            altitudeSource = obj.optString("altitude_source", "Unavailable"),
            pressureMinHpa = obj.optDouble("pressure_min_hpa", 0.0).toFloat(),
            pressureMaxHpa = obj.optDouble("pressure_max_hpa", 0.0).toFloat(),
            totalRoadNoiseExposureDbSec = obj.optDouble("total_road_noise_exposure_db_sec", 0.0),
            totalNoiseEnergyDosage = obj.optDouble("total_noise_energy_dosage", 0.0),
            noiseExposureIndexPct = obj.optDouble("noise_exposure_index_pct", 0.0).toFloat(),
            equivalentNoiseDbfs = obj.optDouble("equivalent_noise_dbfs", -90.0).toFloat(),
            peakNoiseDbfs = obj.optDouble("peak_noise_dbfs", -90.0).toFloat(),
            elevatedNoiseDurationSec = obj.optDouble("elevated_noise_duration_sec", 0.0),
            hasAudioSamples = obj.optBoolean("has_audio_samples", false),
            averageRoadScore = obj.optInt("average_road_score", 100),
            worstSurfaceClass = obj.optString("worst_surface_class", "SMOOTH"),
            peakVibrationRms = obj.optDouble("peak_vibration_rms", 0.0).toFloat(),
            impactCount = obj.optInt("impact_count", 0),
            peakLateralG = obj.optDouble("peak_lateral_g", 0.0).toFloat(),
            peakLongitudinalG = obj.optDouble("peak_longitudinal_g", 0.0).toFloat(),
            obd2Connected = obj.optBoolean("obd2_connected", false),
            averageRpm = obj.optInt("average_rpm", 0),
            peakRpm = obj.optInt("peak_rpm", 0),
            maxCoolantTempC = obj.optInt("max_coolant_temp_c", 0),
            averageStreamHz = obj.optDouble("average_stream_hz", 0.0).toFloat(),
        )
    }

    fun safetyEventToJson(e: SafetyEventRecord): JSONObject = JSONObject()
        .put("event_id", e.eventId)
        .put("user_id", e.userId)
        .put("trip_id", e.tripId)
        .put("device_id", e.deviceId)
        .put("event_type", e.eventType)
        .put("severity", e.severity)
        .put("component", e.component)
        .put("detail", e.detail)
        .put("speed_kmh", e.speedKmh)
        .put("deceleration_g", r(e.decelerationG.toDouble(), 3))
        .put("vertical_accel_mps2", r(e.verticalAccelMps2.toDouble(), 3))
        .put("vibration_rms", r(e.vibrationRms.toDouble(), 3))
        .put("road_score", e.roadScore)
        .put("lat", e.lat)
        .put("lng", e.lng)
        .put("detected_at_ms", e.detectedAtMs)
        .put("acknowledged", e.acknowledged)

    fun safetyEventFromJson(obj: JSONObject): SafetyEventRecord = SafetyEventRecord(
        eventId = obj.optString("event_id"),
        userId = obj.optString("user_id"),
        tripId = obj.optString("trip_id"),
        deviceId = obj.optString("device_id"),
        eventType = obj.optString("event_type", "POTHOLE_IMPACT"),
        severity = obj.optString("severity", "WARNING"),
        component = obj.optString("component", ""),
        detail = obj.optString("detail", ""),
        speedKmh = obj.optInt("speed_kmh", 0),
        decelerationG = obj.optDouble("deceleration_g", 0.0).toFloat(),
        verticalAccelMps2 = obj.optDouble("vertical_accel_mps2", 0.0).toFloat(),
        vibrationRms = obj.optDouble("vibration_rms", 0.0).toFloat(),
        roadScore = obj.optInt("road_score", 100),
        lat = obj.optDouble("lat", 0.0),
        lng = obj.optDouble("lng", 0.0),
        detectedAtMs = obj.optLong("detected_at_ms", 0L),
        acknowledged = obj.optBoolean("acknowledged", false),
    )

    fun frameToJson(f: TelemetryFrameRecord): JSONObject = JSONObject()
        .put("frame_id", f.frameId)
        .put("user_id", f.userId)
        .put("trip_id", f.tripId)
        .put("device_id", f.deviceId)
        .put("seq", f.seq)
        .put("timestamp_ms", f.timestampMs)
        .put("speed_kmh", f.speedKmh)
        .put("rpm", f.rpm)
        .put("throttle_pos", r(f.throttlePos.toDouble(), 2))
        .put("coolant_temp_c", f.coolantTempC)
        .put("lat", f.lat)
        .put("lng", f.lng)
        .put("altitude_m", r(f.altitudeM, 2))
        .put("pressure_hpa", r(f.pressureHpa.toDouble(), 2))
        .put("audio_rms_dbfs", r(f.audioRmsDbfs.toDouble(), 1))
        .put("road_score", f.roadScore)
        .put("surface_class", f.surfaceClass)
        .put("vibration_rms", r(f.vibrationRms.toDouble(), 3))
        .put("accel_x", r(f.accelX.toDouble(), 3))
        .put("accel_y", r(f.accelY.toDouble(), 3))
        .put("accel_z", r(f.accelZ.toDouble(), 3))

    fun frameFromJson(obj: JSONObject): TelemetryFrameRecord = TelemetryFrameRecord(
        frameId = obj.optString("frame_id"),
        userId = obj.optString("user_id"),
        tripId = obj.optString("trip_id"),
        deviceId = obj.optString("device_id"),
        seq = obj.optLong("seq", 0L),
        timestampMs = obj.optLong("timestamp_ms", 0L),
        speedKmh = obj.optInt("speed_kmh", 0),
        rpm = obj.optInt("rpm", 0),
        throttlePos = obj.optDouble("throttle_pos", 0.0).toFloat(),
        coolantTempC = obj.optInt("coolant_temp_c", 0),
        lat = obj.optDouble("lat", 0.0),
        lng = obj.optDouble("lng", 0.0),
        altitudeM = obj.optDouble("altitude_m", 0.0),
        pressureHpa = obj.optDouble("pressure_hpa", 0.0).toFloat(),
        audioRmsDbfs = obj.optDouble("audio_rms_dbfs", -90.0).toFloat(),
        roadScore = obj.optInt("road_score", 100),
        surfaceClass = obj.optString("surface_class", "SMOOTH"),
        vibrationRms = obj.optDouble("vibration_rms", 0.0).toFloat(),
        accelX = obj.optDouble("accel_x", 0.0).toFloat(),
        accelY = obj.optDouble("accel_y", 0.0).toFloat(),
        accelZ = obj.optDouble("accel_z", 0.0).toFloat(),
    )

    fun bundleToJson(bundle: TripRelationBundle): JSONObject {
        val eventsArray = JSONArray()
        bundle.safetyEvents.forEach { eventsArray.put(safetyEventToJson(it)) }
        val framesArray = JSONArray()
        bundle.telemetryFrames.forEach { framesArray.put(frameToJson(it)) }
        return JSONObject()
            .put("device", deviceToJson(bundle.device))
            .put("vehicle", bundle.vehicle?.let { vehicleToJson(it) } ?: JSONObject.NULL)
            .put("trip", tripToJson(bundle.trip))
            .put("safety_events", eventsArray)
            .put("telemetry_frames", framesArray)
            .put("sync_status", bundle.syncStatus.name)
            .put("synced_at_ms", bundle.syncedAtMs)
    }

    fun bundleFromJson(obj: JSONObject): TripRelationBundle {
        val device = deviceFromJson(obj.getJSONObject("device"))
        val vehicle = if (obj.isNull("vehicle")) null else obj.optJSONObject("vehicle")?.let { vehicleFromJson(it) }
        val trip = tripFromJson(obj.getJSONObject("trip"))
        val events = mutableListOf<SafetyEventRecord>()
        obj.optJSONArray("safety_events")?.let { arr ->
            for (i in 0 until arr.length()) {
                arr.optJSONObject(i)?.let { events.add(safetyEventFromJson(it)) }
            }
        }
        val frames = mutableListOf<TelemetryFrameRecord>()
        obj.optJSONArray("telemetry_frames")?.let { arr ->
            for (i in 0 until arr.length()) {
                arr.optJSONObject(i)?.let { frames.add(frameFromJson(it)) }
            }
        }
        val rawStatus = obj.optString("sync_status", CloudSyncStatus.QUEUED.name)
        val syncStatus = CloudSyncStatus.entries.firstOrNull { it.name == rawStatus } ?: CloudSyncStatus.QUEUED
        return TripRelationBundle(
            device = device,
            vehicle = vehicle,
            trip = trip,
            safetyEvents = events,
            telemetryFrames = frames,
            syncStatus = syncStatus,
            syncedAtMs = obj.optLong("synced_at_ms", 0L),
        )
    }

    private fun r(value: Double, decimals: Int): Double {
        if (!value.isFinite()) return 0.0
        val factor = when (decimals) {
            1 -> 10.0
            2 -> 100.0
            3 -> 1000.0
            4 -> 10000.0
            6 -> 1000000.0
            else -> 100.0
        }
        return (value * factor).roundToLong() / factor
    }
}
