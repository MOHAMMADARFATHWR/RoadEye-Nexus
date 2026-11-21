package com.example

import java.util.Locale
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt

/**
 * Pure, deterministic mapper transforming live RoadEye telemetry into [LiveIslandState]
 * with latched safety-event detection and zero fabricated metrics.
 */
class LiveIslandStateMapper(
    private val alertHoldDurationMs: Long = DEFAULT_ALERT_HOLD_MS,
    private val staleTelemetryThresholdMs: Long = DEFAULT_STALE_THRESHOLD_MS,
) {
    private var sessionStartedAtMs: Long = 0L
    private var wasActive: Boolean = false
    private var hadObd2ConnectionInSession: Boolean = false
    private var hadGpsFixInSession: Boolean = false

    private var latchedEvent: SafetyEvent = SafetyEvent.None
    private var acknowledgedUntilMs: Long = 0L

    @Synchronized
    fun resetSession(nowMs: Long = System.currentTimeMillis()) {
        sessionStartedAtMs = nowMs
        wasActive = false
        hadObd2ConnectionInSession = false
        hadGpsFixInSession = false
        latchedEvent = SafetyEvent.None
        acknowledgedUntilMs = 0L
    }

    @Synchronized
    fun acknowledgeActiveAlert(nowMs: Long = System.currentTimeMillis()) {
        latchedEvent = SafetyEvent.None
        acknowledgedUntilMs = nowMs + ACKNOWLEDGE_SUPPRESSION_MS
    }

    @Synchronized
    fun map(
        snapshot: TelemetrySnapshot,
        streamerStatus: StreamerStatus,
        recordingStatus: RecordingStatus,
        hardware: HardwarePermissionsState,
        lastTelemetryUpdateMs: Long,
        nowMs: Long = System.currentTimeMillis(),
    ): LiveIslandState {
        val isActive = streamerStatus.isStreaming || recordingStatus.isRecording
        if (isActive && !wasActive) {
            sessionStartedAtMs = nowMs
            hadObd2ConnectionInSession = snapshot.obd2.connected
            hadGpsFixInSession = snapshot.sensors.gps.hasFix
            latchedEvent = SafetyEvent.None
        } else if (!isActive && wasActive) {
            hadObd2ConnectionInSession = false
            hadGpsFixInSession = false
            latchedEvent = SafetyEvent.None
        }
        wasActive = isActive

        val obd2 = snapshot.obd2
        val gps = snapshot.sensors.gps
        val road = snapshot.roadIntelligence
        val linAcc = snapshot.sensors.linearAccel

        if (isActive && obd2.connected) hadObd2ConnectionInSession = true
        if (isActive && gps.hasFix) hadGpsFixInSession = true

        val isTelemetryStale = isActive &&
            lastTelemetryUpdateMs > 0L &&
            (nowMs - lastTelemetryUpdateMs) > staleTelemetryThresholdMs

        val (speedKmh, speedSource) = resolveSpeed(obd2, gps)
        val rpm = if (obd2.connected) obd2.rpm.coerceAtLeast(0) else null

        val gpsStatus = when {
            !hardware.hasLocationPermission -> "NO PERM"
            isTelemetryStale -> "STALE"
            gps.hasFix -> String.format(Locale.US, "±%.0fm", gps.accuracyM)
            else -> "SEARCH"
        }

        val obd2Status = when (obd2.status) {
            Obd2ConnectionStatus.POLLING, Obd2ConnectionStatus.CONNECTED -> "ECU LIVE"
            Obd2ConnectionStatus.CONNECTING -> "SYNC"
            Obd2ConnectionStatus.RECONNECTING -> "RETRY"
            Obd2ConnectionStatus.ERROR -> "FAULT"
            Obd2ConnectionStatus.DISCONNECTED -> if (hadObd2ConnectionInSession) "LOST" else "OFFLINE"
        }

        val instantaneousEvent = detectInstantaneousSafetyEvent(
            isActive = isActive,
            speedKmh = speedKmh,
            linAcc = linAcc,
            road = road,
            gps = gps,
            obd2 = obd2,
            streamerStatus = streamerStatus,
            hardware = hardware,
            isTelemetryStale = isTelemetryStale,
            nowMs = nowMs,
        )

        val effectiveEvent = resolveEffectiveSafetyEvent(
            instantaneous = instantaneousEvent,
            nowMs = nowMs,
        )

        val severity = resolveSeverity(
            event = effectiveEvent,
            road = road,
            isActive = isActive,
            isTelemetryStale = isTelemetryStale,
        )

        val connectionState = resolveConnectionState(
            isActive = isActive,
            streamerStatus = streamerStatus,
            isTelemetryStale = isTelemetryStale,
            effectiveEvent = effectiveEvent,
        )

        val connectionBadge = buildConnectionBadge(
            isActive = isActive,
            streamerStatus = streamerStatus,
            recordingStatus = recordingStatus,
            connectionState = connectionState,
            event = effectiveEvent,
        )

        val endpointSummary = when {
            streamerStatus.isStreaming -> {
                val target = streamerStatus.targetEndpoint.ifBlank { "UDP 5005" }
                "${streamerStatus.effectiveHz}Hz · $target"
            }
            recordingStatus.isRecording -> "LOCAL LOG · ${recordingStatus.framesRecorded} frames"
            else -> "Standby"
        }

        val roadConditionLabel = "${road.surfaceClass.replace("_", " ")} · ${road.conditionScore}"

        val shortCriticalChipText = buildShortCriticalChipText(
            isActive = isActive,
            speedKmh = speedKmh,
            event = effectiveEvent,
        )

        val compactTitle = buildCompactTitle(
            isActive = isActive,
            speedKmh = speedKmh,
            rpm = rpm,
            event = effectiveEvent,
        )

        val compactSubtitle = buildCompactSubtitle(
            gpsStatus = gpsStatus,
            obd2Status = obd2Status,
            road = road,
            event = effectiveEvent,
            endpointSummary = endpointSummary,
        )

        val expandedDetails = buildExpandedDetails(
            speedKmh = speedKmh,
            speedSource = speedSource,
            rpm = rpm,
            gpsStatus = gpsStatus,
            obd2Status = obd2Status,
            road = road,
            endpointSummary = endpointSummary,
            event = effectiveEvent,
        )

        return LiveIslandState(
            isActive = isActive,
            speedKmh = speedKmh,
            speedSource = speedSource,
            rpm = rpm,
            gpsStatus = gpsStatus,
            hasGpsFix = gps.hasFix,
            obd2Status = obd2Status,
            isObd2Connected = obd2.connected,
            roadConditionLabel = roadConditionLabel,
            roadScore = road.conditionScore.coerceIn(0, 100),
            vibrationRms = road.vibrationRms,
            connectionState = connectionState,
            connectionBadge = connectionBadge,
            endpointSummary = endpointSummary,
            safetyEvent = effectiveEvent,
            severity = severity,
            isTelemetryStale = isTelemetryStale,
            isRecording = recordingStatus.isRecording,
            shortCriticalChipText = shortCriticalChipText,
            compactTitle = compactTitle,
            compactSubtitle = compactSubtitle,
            expandedDetails = expandedDetails,
            sessionStartedAtMs = if (isActive) sessionStartedAtMs else 0L,
            lastUpdatedAtMs = nowMs,
        )
    }

    private fun resolveSpeed(obd2: Obd2State, gps: GpsState): Pair<Int, String> {
        return when {
            obd2.connected -> obd2.speedKmh.coerceAtLeast(0) to "OBD2"
            gps.hasFix -> (gps.speedMps.coerceAtLeast(0f) * 3.6f).roundToInt() to "GNSS"
            else -> 0 to "--"
        }
    }

    private fun detectInstantaneousSafetyEvent(
        isActive: Boolean,
        speedKmh: Int,
        linAcc: Vector3State,
        road: RoadIntelligenceState,
        gps: GpsState,
        obd2: Obd2State,
        streamerStatus: StreamerStatus,
        hardware: HardwarePermissionsState,
        isTelemetryStale: Boolean,
        nowMs: Long,
    ): SafetyEvent {
        // 1. Collision risk: severe longitudinal/planar deceleration spike while vehicle is moving
        val planarAccelMps2 = hypot(linAcc.x.toDouble(), linAcc.y.toDouble()).toFloat()
        val longitudinalBrakeG = planarAccelMps2 / GRAVITY_MPS2
        if (speedKmh >= COLLISION_MIN_SPEED_KMH && longitudinalBrakeG >= COLLISION_DECEL_G_THRESHOLD) {
            return SafetyEvent.CollisionRisk(
                decelerationG = longitudinalBrakeG,
                speedKmh = speedKmh,
                detectedAtMs = nowMs,
            )
        }

        // 2. Pothole / severe vertical shock impact
        if (road.impactDetected || road.surfaceClass == "IMPACT_ANOMALY") {
            return SafetyEvent.PotholeImpact(
                conditionScore = road.conditionScore,
                vibrationRms = road.vibrationRms,
                verticalAccelMps2 = abs(linAcc.z),
                detectedAtMs = nowMs,
            )
        }

        // 3. Hardware & transport disconnections during active telemetry
        if (!isActive) {
            if (obd2.status == Obd2ConnectionStatus.ERROR) {
                return SafetyEvent.HardwareDisconnected(
                    component = DisconnectedHardware.OBD2,
                    detail = obd2.lastError ?: "ELM327 link fault",
                    detectedAtMs = nowMs,
                )
            }
            return SafetyEvent.None
        }

        if (!streamerStatus.lastError.isNullOrBlank()) {
            return SafetyEvent.HardwareDisconnected(
                component = DisconnectedHardware.UDP_BRIDGE,
                detail = streamerStatus.lastError,
                detectedAtMs = nowMs,
            )
        }

        if (isTelemetryStale) {
            return SafetyEvent.HardwareDisconnected(
                component = DisconnectedHardware.STALE_TELEMETRY,
                detail = "No sensor update for >${staleTelemetryThresholdMs / 1000L}s",
                detectedAtMs = nowMs,
            )
        }

        val obd2Dropped = obd2.status == Obd2ConnectionStatus.ERROR ||
            obd2.status == Obd2ConnectionStatus.RECONNECTING ||
            (hadObd2ConnectionInSession && !obd2.connected)
        if (obd2Dropped) {
            val detail = when {
                !obd2.lastError.isNullOrBlank() -> obd2.lastError
                obd2.status == Obd2ConnectionStatus.RECONNECTING -> "Reconnecting ELM327"
                else -> "ELM327 link lost"
            }
            return SafetyEvent.HardwareDisconnected(
                component = DisconnectedHardware.OBD2,
                detail = detail,
                detectedAtMs = nowMs,
            )
        }

        if (!hardware.hasLocationPermission || (hadGpsFixInSession && !gps.hasFix)) {
            val detail = if (!hardware.hasLocationPermission) {
                "Location permission missing"
            } else {
                "GNSS signal lost"
            }
            return SafetyEvent.HardwareDisconnected(
                component = DisconnectedHardware.GNSS,
                detail = detail,
                detectedAtMs = nowMs,
            )
        }

        return SafetyEvent.None
    }

    private fun resolveEffectiveSafetyEvent(
        instantaneous: SafetyEvent,
        nowMs: Long,
    ): SafetyEvent {
        // Critical hazards (collision risk, pothole) are latched briefly so drivers can read them
        // even when 20-50Hz sensor spikes last <100ms, unless explicitly acknowledged.
        if (instantaneous is SafetyEvent.CollisionRisk || instantaneous is SafetyEvent.PotholeImpact) {
            if (nowMs < acknowledgedUntilMs &&
                eventPriority(instantaneous) <= eventPriority(latchedEvent)
            ) {
                return SafetyEvent.None
            }
            if (eventPriority(instantaneous) >= eventPriority(latchedEvent) ||
                nowMs - latchedEvent.detectedAtMs >= alertHoldDurationMs
            ) {
                latchedEvent = instantaneous
            }
            return latchedEvent
        }

        // Preserve recently latched shock/collision alert for hold duration
        if ((latchedEvent is SafetyEvent.CollisionRisk || latchedEvent is SafetyEvent.PotholeImpact) &&
            (nowMs - latchedEvent.detectedAtMs) < alertHoldDurationMs
        ) {
            return latchedEvent
        }
        latchedEvent = SafetyEvent.None

        // Hardware disconnection states reflect live condition immediately unless briefly suppressed
        if (instantaneous is SafetyEvent.HardwareDisconnected && nowMs < acknowledgedUntilMs) {
            return SafetyEvent.None
        }
        return instantaneous
    }

    private fun eventPriority(event: SafetyEvent): Int = when (event) {
        is SafetyEvent.CollisionRisk -> 3
        is SafetyEvent.PotholeImpact -> 2
        is SafetyEvent.HardwareDisconnected -> 1
        SafetyEvent.None -> 0
    }

    private fun resolveSeverity(
        event: SafetyEvent,
        road: RoadIntelligenceState,
        isActive: Boolean,
        isTelemetryStale: Boolean,
    ): LiveIslandSeverity = when {
        event is SafetyEvent.CollisionRisk -> LiveIslandSeverity.CRITICAL
        event is SafetyEvent.PotholeImpact -> LiveIslandSeverity.WARNING
        event is SafetyEvent.HardwareDisconnected -> {
            if (event.component == DisconnectedHardware.UDP_BRIDGE || isTelemetryStale) {
                LiveIslandSeverity.WARNING
            } else {
                LiveIslandSeverity.CAUTION
            }
        }
        isActive && road.surfaceClass == "ROUGH" -> LiveIslandSeverity.CAUTION
        else -> LiveIslandSeverity.NOMINAL
    }

    private fun resolveConnectionState(
        isActive: Boolean,
        streamerStatus: StreamerStatus,
        isTelemetryStale: Boolean,
        effectiveEvent: SafetyEvent,
    ): LiveIslandConnectionState = when {
        !isActive -> LiveIslandConnectionState.STANDBY
        !streamerStatus.lastError.isNullOrBlank() || isTelemetryStale -> LiveIslandConnectionState.DISCONNECTED
        effectiveEvent is SafetyEvent.HardwareDisconnected -> LiveIslandConnectionState.DEGRADED
        streamerStatus.thermalStatus == "THROTTLED" -> LiveIslandConnectionState.DEGRADED
        else -> LiveIslandConnectionState.LIVE
    }

    private fun buildConnectionBadge(
        isActive: Boolean,
        streamerStatus: StreamerStatus,
        recordingStatus: RecordingStatus,
        connectionState: LiveIslandConnectionState,
        event: SafetyEvent,
    ): String = when (event) {
        is SafetyEvent.CollisionRisk -> "COLLISION RISK"
        is SafetyEvent.PotholeImpact -> "POTHOLE IMPACT"
        is SafetyEvent.HardwareDisconnected -> when (event.component) {
            DisconnectedHardware.OBD2 -> "OBD-II LOST"
            DisconnectedHardware.GNSS -> "GPS LOST"
            DisconnectedHardware.UDP_BRIDGE -> "UDP ERROR"
            DisconnectedHardware.STALE_TELEMETRY -> "FEED STALE"
        }
        SafetyEvent.None -> when {
            !isActive -> "STANDBY"
            connectionState == LiveIslandConnectionState.DEGRADED -> "DEGRADED"
            streamerStatus.isStreaming -> "LIVE · ${streamerStatus.effectiveHz}HZ"
            recordingStatus.isRecording -> "LOGGING"
            else -> "STANDBY"
        }
    }

    /**
     * Produces <= 7 character status chip text per Android 16 Live Updates guidance
     * (status chips show the full text when under 7 characters).
     */
    private fun buildShortCriticalChipText(
        isActive: Boolean,
        speedKmh: Int,
        event: SafetyEvent,
    ): String = when (event) {
        is SafetyEvent.CollisionRisk -> "!BRAKE"
        is SafetyEvent.PotholeImpact -> "!POTHL"
        is SafetyEvent.HardwareDisconnected -> event.component.chipCode
        SafetyEvent.None -> {
            if (!isActive) {
                "IDLE"
            } else {
                val clamped = speedKmh.coerceIn(0, 999)
                "${clamped}kmh"
            }
        }
    }

    private fun buildCompactTitle(
        isActive: Boolean,
        speedKmh: Int,
        rpm: Int?,
        event: SafetyEvent,
    ): String = when (event) {
        is SafetyEvent.CollisionRisk -> String.format(
            Locale.US,
            "Collision Risk · %.1fG · %d km/h",
            event.decelerationG,
            event.speedKmh,
        )
        is SafetyEvent.PotholeImpact -> String.format(
            Locale.US,
            "Pothole Impact · %d km/h",
            speedKmh,
        )
        is SafetyEvent.HardwareDisconnected -> "${event.component.displayName} Offline"
        SafetyEvent.None -> when {
            !isActive -> "RoadEye Standby"
            rpm != null -> String.format(Locale.US, "%d km/h · %,d RPM", speedKmh, rpm)
            else -> "$speedKmh km/h · RoadEye Live"
        }
    }

    private fun buildCompactSubtitle(
        gpsStatus: String,
        obd2Status: String,
        road: RoadIntelligenceState,
        event: SafetyEvent,
        endpointSummary: String,
    ): String = when (event) {
        is SafetyEvent.CollisionRisk -> "Hard deceleration detected · GPS $gpsStatus · OBD $obd2Status"
        is SafetyEvent.PotholeImpact -> String.format(
            Locale.US,
            "Shock %.1f m/s² RMS · Road %d/100 · GPS %s",
            event.vibrationRms,
            road.conditionScore,
            gpsStatus,
        )
        is SafetyEvent.HardwareDisconnected -> "${event.detail} · $endpointSummary"
        SafetyEvent.None -> "GPS $gpsStatus · OBD $obd2Status · Road ${road.surfaceClass} (${road.conditionScore})"
    }

    private fun buildExpandedDetails(
        speedKmh: Int,
        speedSource: String,
        rpm: Int?,
        gpsStatus: String,
        obd2Status: String,
        road: RoadIntelligenceState,
        endpointSummary: String,
        event: SafetyEvent,
    ): String {
        val rpmText = rpm?.let { String.format(Locale.US, "%,d RPM", it) } ?: "--"
        val base = buildString {
            append("Speed: $speedKmh km/h ($speedSource)  ·  RPM: $rpmText\n")
            append("GPS: $gpsStatus  ·  OBD-II: $obd2Status\n")
            append(
                String.format(
                    Locale.US,
                    "Road: %s (%d/100, %.1f m/s² RMS)  ·  %s",
                    road.surfaceClass.replace("_", " "),
                    road.conditionScore,
                    road.vibrationRms,
                    endpointSummary,
                ),
            )
        }
        return when (event) {
            is SafetyEvent.CollisionRisk -> String.format(
                Locale.US,
                "ALERT: Rapid deceleration (%.2fG) at %d km/h\n%s",
                event.decelerationG,
                event.speedKmh,
                base,
            )
            is SafetyEvent.PotholeImpact -> String.format(
                Locale.US,
                "ALERT: Pothole shock (%.1f m/s² vertical, %.1f RMS)\n%s",
                event.verticalAccelMps2,
                event.vibrationRms,
                base,
            )
            is SafetyEvent.HardwareDisconnected -> "ALERT: ${event.component.displayName} — ${event.detail}\n$base"
            SafetyEvent.None -> base
        }
    }

    companion object {
        const val DEFAULT_ALERT_HOLD_MS = 5_000L
        const val DEFAULT_STALE_THRESHOLD_MS = 3_500L
        private const val ACKNOWLEDGE_SUPPRESSION_MS = 4_000L
        private const val GRAVITY_MPS2 = 9.80665f
        private const val COLLISION_MIN_SPEED_KMH = 15
        private const val COLLISION_DECEL_G_THRESHOLD = 0.65f
    }
}
