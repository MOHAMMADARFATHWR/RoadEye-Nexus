package com.example

import com.google.firebase.firestore.FieldValue
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class FirestoreRelationUnitTest {

    private val idPattern = Regex("^[A-Za-z0-9_-]{1,160}$")

    private fun sampleSummary(
        sessionId: String = "RoadEye Node:01/Alpha!",
        obd2Connected: Boolean = true,
    ) = TripStatisticsSummary(
        sessionId = sessionId,
        sessionLabel = "UDP 20Hz → 192.168.43.100:5005",
        startedAtMs = 1_735_000_000_000L,
        endedAtMs = 1_735_000_120_000L,
        durationSec = 120.0,
        sampleCount = 2400L,
        averageSpeedKmh = 48.5f,
        maxSpeedKmh = 82.0f,
        estimatedDistanceKm = 1.62,
        minAltitudeM = 880.0f,
        maxAltitudeM = 915.5f,
        maxAltitudeChangeM = 35.5f,
        totalElevationGainM = 40.0f,
        netAltitudeChangeM = 18.0f,
        altitudeSource = "Barometer",
        pressureMinHpa = 909.2f,
        pressureMaxHpa = 912.6f,
        totalRoadNoiseExposureDbSec = 6500.0,
        totalNoiseEnergyDosage = 0.042,
        noiseExposureIndexPct = 18.5f,
        equivalentNoiseDbfs = -31.2f,
        peakNoiseDbfs = -14.8f,
        elevatedNoiseDurationSec = 12.0,
        hasAudioSamples = true,
        averageRoadScore = 84,
        worstSurfaceClass = "ROUGH",
        peakVibrationRms = 2.4f,
        impactCount = 3,
        peakLateralG = 0.42f,
        peakLongitudinalG = 0.68f,
        obd2ConnectedDuringTrip = obd2Connected,
        averageRpm = 2250,
        peakRpm = 4850,
        maxCoolantTempC = 92,
        averageStreamHz = 19.8f,
    )

    private fun sampleSnapshot(obdConnected: Boolean = true) = TelemetrySnapshot(
        deviceId = "RoadEye_Node01",
        seq = 42L,
        sensors = SensorsState(
            accel = Vector3State(0.5f, 9.8f, -0.3f),
            linearAccel = Vector3State(0.2f, -6.8f, 11.2f),
            barometer = BarometerState(pressureHpa = 910.5f, relAltitudeM = 895.0f),
            audio = AudioTelemetryState(active = true, rmsDbfs = -30.5f),
            gps = GpsState(lat = 13.134, lng = 77.962, altitude = 920.0, speedMps = 14.0f, hasFix = true),
        ),
        roadIntelligence = RoadIntelligenceState(
            conditionScore = 52,
            surfaceClass = "IMPACT_ANOMALY",
            vibrationRms = 3.1f,
            impactDetected = true,
        ),
        obd2 = Obd2State(
            connected = obdConnected,
            deviceName = "OBDII ELM327",
            deviceAddress = "AA:BB:CC:DD:EE:FF",
            protocol = "ISO 15765-4",
            speedKmh = 64,
            rpm = 2650,
            throttlePos = 27.5f,
            coolantTempC = 89,
        ),
    )

    @Test
    fun sanitizeKeySegment_producesFirestoreSafeIds() {
        val raw = "  My Node:01/test.alpha@beta  "
        val sanitized = RelationMapper.sanitizeKeySegment(raw)
        assertTrue("Expected safe ID but got '$sanitized'", idPattern.matches(sanitized))
        assertEquals("fallback", RelationMapper.sanitizeKeySegment("///:::", fallback = "fallback"))
    }

    @Test
    fun buildTripBundle_linksPrimaryAndForeignKeysAcrossAllFiveTables() {
        val snap = sampleSnapshot(obdConnected = true)
        val ev = RelationMapper.toSafetyEventRecord(
            tripId = "temp",
            deviceId = "RoadEye Node:01/Alpha!",
            event = SafetyEvent.CollisionRisk(decelerationG = 0.72f, speedKmh = 64, detectedAtMs = 1_735_000_050_000L),
            snapshot = snap,
        )
        assertNotNull(ev)
        val fr = RelationMapper.toTelemetryFrameRecord(
            tripId = "temp",
            deviceId = "RoadEye Node:01/Alpha!",
            snapshot = snap,
            timestampMs = 1_735_000_051_000L,
        )

        val bundle = RelationMapper.buildTripBundle(
            summary = sampleSummary(obd2Connected = true),
            obd2State = snap.obd2,
            safetyEvents = listOf(ev!!),
            telemetryFrames = listOf(fr),
        )

        assertTrue(idPattern.matches(bundle.device.deviceId))
        assertNotNull(bundle.vehicle)
        assertTrue(idPattern.matches(bundle.vehicle!!.vehicleId))
        assertTrue(idPattern.matches(bundle.trip.tripId))

        // FK integrity checks
        assertEquals(bundle.device.deviceId, bundle.vehicle!!.deviceId)
        assertEquals(bundle.device.deviceId, bundle.trip.deviceId)
        assertEquals(bundle.vehicle!!.vehicleId, bundle.trip.vehicleId)
        assertEquals(bundle.trip.tripId, bundle.safetyEvents.single().tripId)
        assertEquals(bundle.device.deviceId, bundle.safetyEvents.single().deviceId)
        assertEquals(bundle.trip.tripId, bundle.telemetryFrames.single().tripId)
        assertEquals(bundle.device.deviceId, bundle.telemetryFrames.single().deviceId)
        assertEquals("COLLISION_RISK", bundle.safetyEvents.single().eventType)
        assertEquals("CRITICAL", bundle.safetyEvents.single().severity)
        assertEquals(CloudSyncStatus.QUEUED, bundle.syncStatus)
    }

    @Test
    fun buildTripBundle_omitsVehicleWhenObdDisconnected() {
        val bundle = RelationMapper.buildTripBundle(
            summary = sampleSummary(obd2Connected = false),
            obd2State = Obd2State(connected = false),
        )
        assertNull(bundle.vehicle)
        assertNull(bundle.trip.vehicleId)
        val createMap = RelationMapper.tripToCreateMap(bundle.trip, "uid_test_1")
        assertFalse("vehicleId must be omitted when null", createMap.containsKey("vehicleId"))
        assertFalse("@DocumentId tripId must not appear in write map", createMap.containsKey("tripId"))
    }

    @Test
    fun writeMaps_matchFirestoreRulesConstraintsAndExcludeDocumentIds() {
        val uid = "user_abc123"
        val snap = sampleSnapshot(obdConnected = true)
        val ev = RelationMapper.toSafetyEventRecord(
            tripId = "temp",
            deviceId = "node_01",
            event = SafetyEvent.PotholeImpact(
                verticalAccelMps2 = 12.4f,
                vibrationRms = 3.2f,
                conditionScore = 44,
                detectedAtMs = 1_735_000_020_000L,
            ),
            snapshot = snap,
        )!!
        val fr = RelationMapper.toTelemetryFrameRecord("temp", "node_01", snap, 1_735_000_021_000L)
        val bundle = RelationMapper.buildTripBundle(
            summary = sampleSummary(sessionId = "node_01", obd2Connected = true),
            obd2State = snap.obd2,
            safetyEvents = listOf(ev),
            telemetryFrames = listOf(fr),
        )

        val deviceCreate = RelationMapper.deviceToCreateMap(bundle.device, uid)
        assertEquals(uid, deviceCreate["userId"])
        assertFalse(deviceCreate.containsKey("deviceId"))
        assertEquals(FieldValue.serverTimestamp(), deviceCreate["createdAt"])
        assertEquals(FieldValue.serverTimestamp(), deviceCreate["updatedAt"])

        val deviceUpdate = RelationMapper.deviceToUpdateMap(bundle.device)
        assertFalse("Update map must not mutate createdAt", deviceUpdate.containsKey("createdAt"))
        assertFalse("Update map must not mutate userId", deviceUpdate.containsKey("userId"))
        assertEquals(setOf("nodeLabel", "platform", "appVersion", "lastSeenAtMs", "updatedAt"), deviceUpdate.keys)

        val vehicleCreate = RelationMapper.vehicleToCreateMap(bundle.vehicle!!, uid)
        assertEquals(bundle.device.deviceId, vehicleCreate["deviceId"])
        assertFalse(vehicleCreate.containsKey("vehicleId"))

        val vehicleUpdate = RelationMapper.vehicleToUpdateMap(bundle.vehicle!!)
        assertFalse(vehicleUpdate.containsKey("createdAt"))
        assertFalse(vehicleUpdate.containsKey("deviceId"))
        assertEquals(
            setOf("obdDeviceName", "obdDeviceAddress", "protocol", "lastConnectedAtMs", "updatedAt"),
            vehicleUpdate.keys,
        )

        val eventCreate = RelationMapper.safetyEventToCreateMap(bundle.safetyEvents.single(), uid)
        assertEquals("POTHOLE_IMPACT", eventCreate["eventType"])
        assertEquals("WARNING", eventCreate["severity"])
        assertFalse(eventCreate.containsKey("eventId"))

        val frameCreate = RelationMapper.frameToCreateMap(bundle.telemetryFrames.single(), uid)
        assertEquals(uid, frameCreate["userId"])
        assertFalse(frameCreate.containsKey("frameId"))
        assertFalse("telemetry_frames are immutable and have no updatedAt", frameCreate.containsKey("updatedAt"))
    }

    @Test
    fun relationJson_roundTripsCompleteTripBundle() {
        val snap = sampleSnapshot(obdConnected = true)
        val ev = RelationMapper.toSafetyEventRecord(
            tripId = "temp",
            deviceId = "node_99",
            event = SafetyEvent.HardwareDisconnected(
                component = DisconnectedHardware.OBD2,
                detail = "ELM327 RFCOMM timeout",
                detectedAtMs = 1_735_000_030_000L,
            ),
            snapshot = snap,
        )!!
        val fr = RelationMapper.toTelemetryFrameRecord("temp", "node_99", snap, 1_735_000_031_000L)
        val original = RelationMapper.buildTripBundle(
            summary = sampleSummary(sessionId = "node_99", obd2Connected = true),
            obd2State = snap.obd2,
            safetyEvents = listOf(ev),
            telemetryFrames = listOf(fr),
        )

        val json = RelationJson.bundleToJson(original)
        val decoded = RelationJson.bundleFromJson(JSONObject(json.toString()))

        assertEquals(original.device.deviceId, decoded.device.deviceId)
        assertEquals(original.vehicle?.vehicleId, decoded.vehicle?.vehicleId)
        assertEquals(original.trip.tripId, decoded.trip.tripId)
        assertEquals(original.trip.averageRoadScore, decoded.trip.averageRoadScore)
        assertEquals(1, decoded.safetyEvents.size)
        assertEquals("HARDWARE_DISCONNECTED", decoded.safetyEvents.single().eventType)
        assertEquals("CAUTION", decoded.safetyEvents.single().severity)
        assertEquals(1, decoded.telemetryFrames.size)
        assertEquals(original.telemetryFrames.single().seq, decoded.telemetryFrames.single().seq)
        assertEquals(CloudSyncStatus.QUEUED, decoded.syncStatus)
    }

    @Test
    fun handleFirestoreError_returnsStructuredJsonPayload() {
        val payload = handleFirestoreError(
            exception = IllegalStateException("PERMISSION_DENIED: missing auth"),
            operationType = OperationType.WRITE,
            path = "users/u1/trips/trip_1",
        )
        val json = JSONObject(payload)
        assertEquals("PERMISSION_DENIED: missing auth", json.getString("error"))
        assertEquals("write", json.getString("operationType"))
        assertEquals("users/u1/trips/trip_1", json.getString("path"))
        assertTrue(json.has("authInfo"))
        assertTrue(json.getJSONObject("authInfo").has("providerInfo"))
    }

    @Test
    fun partitionTripBatch_handlesSingleBatchAndOverflowWithoutNegativeTake() {
        val events99 = List(99) { idx ->
            SafetyEventRecord(eventId = "ev_$idx", tripId = "t1", deviceId = "d1")
        }
        val frames64 = List(64) { idx ->
            TelemetryFrameRecord(frameId = "fr_$idx", tripId = "t1", deviceId = "d1", seq = idx.toLong())
        }
        val single = FirestoreRelationRepository.partitionTripBatch(events99, frames64)
        assertEquals(99, single.eventsInPrimary.size)
        assertEquals(64, single.framesInPrimary.size)
        assertEquals(0, single.framesOverflow.size)

        val events200 = List(200) { idx ->
            SafetyEventRecord(eventId = "ev_$idx", tripId = "t1", deviceId = "d1")
        }
        val frames350 = List(350) { idx ->
            TelemetryFrameRecord(frameId = "fr_$idx", tripId = "t1", deviceId = "d1", seq = idx.toLong())
        }
        val overflow = FirestoreRelationRepository.partitionTripBatch(events200, frames350)
        assertEquals(150, overflow.eventsInPrimary.size)
        assertEquals(297, overflow.framesInPrimary.size)
        assertEquals(3, overflow.framesOverflow.size)
    }

    @Test
    fun shouldAutoResetEvents_respectsOffZeroBaselineAndExactBoundary() {
        val oneHour = EventAutoResetInterval.ONE_HOUR
        val base = 1_735_000_000_000L

        assertEquals(EventAutoResetInterval.OFF, EventAutoResetInterval.fromDurationMs(0L))
        assertEquals(EventAutoResetInterval.ONE_DAY, EventAutoResetInterval.fromDurationMs(86_400_000L))
        assertEquals(EventAutoResetInterval.OFF, EventAutoResetInterval.fromDurationMs(12345L))

        assertFalse(FirestoreRelationRepository.shouldAutoResetEvents(EventAutoResetInterval.OFF, base, base + 999_999_999L))
        assertFalse(FirestoreRelationRepository.shouldAutoResetEvents(oneHour, 0L, base + 999_999_999L))
        assertFalse(FirestoreRelationRepository.shouldAutoResetEvents(oneHour, base, base + oneHour.durationMs - 1L))
        assertTrue(FirestoreRelationRepository.shouldAutoResetEvents(oneHour, base, base + oneHour.durationMs))
        assertTrue(FirestoreRelationRepository.shouldAutoResetEvents(oneHour, base, base + oneHour.durationMs + 5_000L))
    }

    @Test
    fun safetyEventDeduplicator_suppressesRepeatsWithinCooldownAndResetsCleanly() {
        val dedup = SafetyEventDeduplicator(
            collisionCooldownMs = 8_000L,
            potholeCooldownMs = 5_000L,
            hardwareCooldownMs = 30_000L,
        )
        val t0 = 1_735_000_000_000L
        assertFalse(dedup.shouldRecord(SafetyEvent.None, t0))

        // Pothole repeat within 5s suppressed; allowed at +5s
        assertTrue(dedup.shouldRecord(SafetyEvent.PotholeImpact(55, 2.8f, 11f, t0)))
        assertFalse(dedup.shouldRecord(SafetyEvent.PotholeImpact(50, 3.0f, 12f, t0 + 2_000L)))
        assertTrue(dedup.shouldRecord(SafetyEvent.PotholeImpact(48, 3.2f, 13f, t0 + 5_000L)))

        // Distinct disconnected hardware components track independent cooldowns
        assertTrue(dedup.shouldRecord(SafetyEvent.HardwareDisconnected(DisconnectedHardware.OBD2, "drop", t0)))
        assertFalse(dedup.shouldRecord(SafetyEvent.HardwareDisconnected(DisconnectedHardware.OBD2, "drop", t0 + 10_000L)))
        assertTrue(dedup.shouldRecord(SafetyEvent.HardwareDisconnected(DisconnectedHardware.GNSS, "no fix", t0 + 1_000L)))
        assertEquals(2, dedup.suppressedCount())

        dedup.reset()
        assertEquals(0, dedup.suppressedCount())
        assertTrue(dedup.shouldRecord(SafetyEvent.HardwareDisconnected(DisconnectedHardware.OBD2, "drop", t0 + 11_000L)))
    }

    @Test
    fun safetyVoiceAlerter_buildsConcisePromptsForCriticalEvents() {
        assertNull(SafetyVoiceAlerter.buildSpokenPrompt(SafetyEvent.None))
        assertEquals(
            "Warning, hard braking detected",
            SafetyVoiceAlerter.buildSpokenPrompt(SafetyEvent.CollisionRisk(0.75f, 60, 1000L)),
        )
        assertEquals(
            "Road impact detected",
            SafetyVoiceAlerter.buildSpokenPrompt(SafetyEvent.PotholeImpact(45, 3.1f, 12.2f, 1000L)),
        )
        assertEquals(
            "OBD link lost",
            SafetyVoiceAlerter.buildSpokenPrompt(SafetyEvent.HardwareDisconnected(DisconnectedHardware.OBD2, "lost", 1000L)),
        )
        assertEquals(
            "GPS signal lost",
            SafetyVoiceAlerter.buildSpokenPrompt(SafetyEvent.HardwareDisconnected(DisconnectedHardware.GNSS, "lost", 1000L)),
        )
    }
}
