package com.example

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveIslandUnitTest {

    private val defaultHardware = HardwarePermissionsState(
        hasLocationPermission = true,
        hasBluetoothPermission = true,
        hasAudioPermission = true,
        hasNotificationPermission = true,
        isBluetoothSupported = true,
        isBluetoothEnabled = true,
    )

    private val activeStreamer = StreamerStatus(
        isStreaming = true,
        configuredHz = 20,
        effectiveHz = 20,
        measuredHz = 20.0f,
        targetEndpoint = "192.168.43.100:5005",
    )

    @Test
    fun `obd2 speed takes precedence over gnss speed and exposes live rpm`() {
        val mapper = LiveIslandStateMapper()
        val snapshot = TelemetrySnapshot(
            sensors = SensorsState(
                gps = GpsState(speedMps = 10.0f, accuracyM = 4.5f, hasFix = true),
            ),
            obd2 = Obd2State(
                connected = true,
                status = Obd2ConnectionStatus.POLLING,
                speedKmh = 68,
                rpm = 2450,
            ),
            roadIntelligence = RoadIntelligenceState(
                conditionScore = 91,
                surfaceClass = "SMOOTH",
                vibrationRms = 0.65f,
            ),
        )

        val state = mapper.map(
            snapshot = snapshot,
            streamerStatus = activeStreamer,
            recordingStatus = RecordingStatus(),
            hardware = defaultHardware,
            lastTelemetryUpdateMs = 10_000L,
            nowMs = 10_200L,
        )

        assertTrue(state.isActive)
        assertEquals(68, state.speedKmh)
        assertEquals("OBD2", state.speedSource)
        assertEquals(2450, state.rpm)
        assertEquals("±5m", state.gpsStatus)
        assertEquals("ECU LIVE", state.obd2Status)
        assertEquals("SMOOTH · 91", state.roadConditionLabel)
        assertEquals(LiveIslandConnectionState.LIVE, state.connectionState)
        assertEquals(LiveIslandSeverity.NOMINAL, state.severity)
        assertEquals(SafetyEvent.None, state.safetyEvent)
        assertEquals("68kmh", state.shortCriticalChipText)
        assertTrue(state.expandedDetails.contains("Speed: 68 km/h (OBD2)"))
        assertTrue(state.expandedDetails.contains("2,450 RPM"))
    }

    @Test
    fun `gnss speed fallback computes kmh when obd2 is offline`() {
        val mapper = LiveIslandStateMapper()
        val snapshot = TelemetrySnapshot(
            sensors = SensorsState(
                gps = GpsState(speedMps = 15.0f, accuracyM = 3.2f, hasFix = true),
            ),
            obd2 = Obd2State(connected = false, status = Obd2ConnectionStatus.DISCONNECTED),
        )

        val state = mapper.map(
            snapshot = snapshot,
            streamerStatus = activeStreamer,
            recordingStatus = RecordingStatus(),
            hardware = defaultHardware,
            lastTelemetryUpdateMs = 10_000L,
            nowMs = 10_100L,
        )

        assertEquals(54, state.speedKmh)
        assertEquals("GNSS", state.speedSource)
        assertNull(state.rpm)
        assertEquals("OFFLINE", state.obd2Status)
        assertEquals("54kmh", state.shortCriticalChipText)
    }

    @Test
    fun `pothole impact latches warning alert for hold duration and clears on acknowledge`() {
        val mapper = LiveIslandStateMapper(alertHoldDurationMs = 5_000L)
        val impactSnapshot = TelemetrySnapshot(
            sensors = SensorsState(
                gps = GpsState(speedMps = 12.0f, hasFix = true),
                linearAccel = Vector3State(x = 0.2f, y = 0.1f, z = 14.8f),
            ),
            roadIntelligence = RoadIntelligenceState(
                conditionScore = 34,
                surfaceClass = "IMPACT_ANOMALY",
                vibrationRms = 4.6f,
                impactDetected = true,
            ),
        )

        val alertState = mapper.map(
            snapshot = impactSnapshot,
            streamerStatus = activeStreamer,
            recordingStatus = RecordingStatus(),
            hardware = defaultHardware,
            lastTelemetryUpdateMs = 20_000L,
            nowMs = 20_050L,
        )

        assertTrue(alertState.safetyEvent is SafetyEvent.PotholeImpact)
        assertEquals(LiveIslandSeverity.WARNING, alertState.severity)
        assertEquals("POTHOLE IMPACT", alertState.connectionBadge)
        assertEquals("!POTHL", alertState.shortCriticalChipText)
        assertTrue(alertState.shortCriticalChipText.length <= 7)

        // Remains latched 2 seconds later even after road normalizes
        val calmSnapshot = TelemetrySnapshot(
            sensors = SensorsState(gps = GpsState(speedMps = 12.0f, hasFix = true)),
            roadIntelligence = RoadIntelligenceState(conditionScore = 88, surfaceClass = "SMOOTH"),
        )
        val latchedState = mapper.map(
            snapshot = calmSnapshot,
            streamerStatus = activeStreamer,
            recordingStatus = RecordingStatus(),
            hardware = defaultHardware,
            lastTelemetryUpdateMs = 22_000L,
            nowMs = 22_100L,
        )
        assertTrue(latchedState.safetyEvent is SafetyEvent.PotholeImpact)

        // User acknowledgement immediately clears the alert
        mapper.acknowledgeActiveAlert(nowMs = 22_200L)
        val clearedState = mapper.map(
            snapshot = calmSnapshot,
            streamerStatus = activeStreamer,
            recordingStatus = RecordingStatus(),
            hardware = defaultHardware,
            lastTelemetryUpdateMs = 22_200L,
            nowMs = 22_250L,
        )
        assertEquals(SafetyEvent.None, clearedState.safetyEvent)
        assertEquals(LiveIslandSeverity.NOMINAL, clearedState.severity)
    }

    @Test
    fun `collision risk escalates over pothole impact with critical severity`() {
        val mapper = LiveIslandStateMapper()
        val collisionSnapshot = TelemetrySnapshot(
            sensors = SensorsState(
                gps = GpsState(speedMps = 22.0f, hasFix = true),
                linearAccel = Vector3State(x = 0.0f, y = -8.5f, z = 11.0f),
            ),
            obd2 = Obd2State(connected = true, status = Obd2ConnectionStatus.POLLING, speedKmh = 80, rpm = 2800),
            roadIntelligence = RoadIntelligenceState(
                conditionScore = 40,
                surfaceClass = "IMPACT_ANOMALY",
                impactDetected = true,
            ),
        )

        val state = mapper.map(
            snapshot = collisionSnapshot,
            streamerStatus = activeStreamer,
            recordingStatus = RecordingStatus(),
            hardware = defaultHardware,
            lastTelemetryUpdateMs = 30_000L,
            nowMs = 30_100L,
        )

        assertTrue(state.safetyEvent is SafetyEvent.CollisionRisk)
        val risk = state.safetyEvent as SafetyEvent.CollisionRisk
        assertEquals(80, risk.speedKmh)
        assertTrue(risk.decelerationG >= 0.8f)
        assertEquals(LiveIslandSeverity.CRITICAL, state.severity)
        assertEquals("!BRAKE", state.shortCriticalChipText)
        assertEquals("COLLISION RISK", state.connectionBadge)
        assertTrue(state.expandedDetails.contains("ALERT: Rapid deceleration"))
    }

    @Test
    fun `hardware disconnections detect obd2 drop gnss loss udp error and stale telemetry`() {
        val mapper = LiveIslandStateMapper(staleTelemetryThresholdMs = 3_500L)

        // Establish active session with OBD2 + GPS locked
        val healthySnapshot = TelemetrySnapshot(
            sensors = SensorsState(gps = GpsState(speedMps = 10.0f, hasFix = true)),
            obd2 = Obd2State(connected = true, status = Obd2ConnectionStatus.POLLING, speedKmh = 36, rpm = 1800),
        )
        mapper.map(healthySnapshot, activeStreamer, RecordingStatus(), defaultHardware, 10_000L, 10_100L)

        // 1. OBD2 link drops
        val obdDropState = mapper.map(
            snapshot = healthySnapshot.copy(
                obd2 = Obd2State(connected = false, status = Obd2ConnectionStatus.DISCONNECTED),
            ),
            streamerStatus = activeStreamer,
            recordingStatus = RecordingStatus(),
            hardware = defaultHardware,
            lastTelemetryUpdateMs = 11_000L,
            nowMs = 11_100L,
        )
        assertTrue(obdDropState.safetyEvent is SafetyEvent.HardwareDisconnected)
        assertEquals(
            DisconnectedHardware.OBD2,
            (obdDropState.safetyEvent as SafetyEvent.HardwareDisconnected).component,
        )
        assertEquals("!OBD", obdDropState.shortCriticalChipText)
        assertEquals(LiveIslandConnectionState.DEGRADED, obdDropState.connectionState)

        // 2. GPS lost while OBD2 restored
        val gpsDropState = mapper.map(
            snapshot = healthySnapshot.copy(
                sensors = SensorsState(gps = GpsState(hasFix = false)),
            ),
            streamerStatus = activeStreamer,
            recordingStatus = RecordingStatus(),
            hardware = defaultHardware,
            lastTelemetryUpdateMs = 12_000L,
            nowMs = 12_100L,
        )
        assertTrue(gpsDropState.safetyEvent is SafetyEvent.HardwareDisconnected)
        assertEquals(
            DisconnectedHardware.GNSS,
            (gpsDropState.safetyEvent as SafetyEvent.HardwareDisconnected).component,
        )
        assertEquals("!GPS", gpsDropState.shortCriticalChipText)

        // 3. Stale telemetry (> 3.5s since last sensor update)
        val staleState = mapper.map(
            snapshot = healthySnapshot,
            streamerStatus = activeStreamer,
            recordingStatus = RecordingStatus(),
            hardware = defaultHardware,
            lastTelemetryUpdateMs = 12_000L,
            nowMs = 16_000L,
        )
        assertTrue(staleState.isTelemetryStale)
        assertTrue(staleState.safetyEvent is SafetyEvent.HardwareDisconnected)
        assertEquals(
            DisconnectedHardware.STALE_TELEMETRY,
            (staleState.safetyEvent as SafetyEvent.HardwareDisconnected).component,
        )
        assertEquals("STALE", staleState.shortCriticalChipText)
        assertEquals(LiveIslandConnectionState.DISCONNECTED, staleState.connectionState)

        // 4. UDP error takes priority over stale/sub-sensors
        val udpErrState = mapper.map(
            snapshot = healthySnapshot,
            streamerStatus = activeStreamer.copy(lastError = "Network unreachable"),
            recordingStatus = RecordingStatus(),
            hardware = defaultHardware,
            lastTelemetryUpdateMs = 16_000L,
            nowMs = 16_100L,
        )
        assertEquals(
            DisconnectedHardware.UDP_BRIDGE,
            (udpErrState.safetyEvent as SafetyEvent.HardwareDisconnected).component,
        )
        assertEquals("!UDP", udpErrState.shortCriticalChipText)
    }

    @Test
    fun `short critical chip text stays within 7 characters across all safety and speed states`() {
        val mapper = LiveIslandStateMapper()
        val states = listOf(
            mapper.map(
                TelemetrySnapshot(),
                StreamerStatus(isStreaming = false),
                RecordingStatus(),
                defaultHardware,
                0L,
                1_000L,
            ),
            mapper.map(
                TelemetrySnapshot(
                    obd2 = Obd2State(connected = true, status = Obd2ConnectionStatus.POLLING, speedKmh = 240, rpm = 5200),
                ),
                activeStreamer,
                RecordingStatus(),
                defaultHardware,
                2_000L,
                2_100L,
            ),
            mapper.map(
                TelemetrySnapshot(
                    sensors = SensorsState(linearAccel = Vector3State(0f, -9.0f, 0f)),
                    obd2 = Obd2State(connected = true, status = Obd2ConnectionStatus.POLLING, speedKmh = 120),
                ),
                activeStreamer,
                RecordingStatus(),
                defaultHardware,
                3_000L,
                3_100L,
            ),
        )

        states.forEach { state ->
            assertTrue(
                "Chip text '${state.shortCriticalChipText}' exceeded 7 chars",
                state.shortCriticalChipText.length <= 7,
            )
            assertFalse(state.shortCriticalChipText.isBlank())
        }
    }
}
