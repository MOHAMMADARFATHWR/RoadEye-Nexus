package com.example

/**
 * Semantic urgency level for the RoadEye Live Island pill, expanded panel, and system notifications.
 */
enum class LiveIslandSeverity {
    NOMINAL,
    CAUTION,
    WARNING,
    CRITICAL,
}

/**
 * Overall live telemetry bridge connectivity state surfaced in the compact pill.
 */
enum class LiveIslandConnectionState {
    LIVE,
    DEGRADED,
    DISCONNECTED,
    STANDBY,
}

/**
 * Hardware or transport subsystem that lost connectivity or freshness during an active session.
 */
enum class DisconnectedHardware(val displayName: String, val chipCode: String) {
    OBD2("OBD-II Adapter", "!OBD"),
    GNSS("GNSS Receiver", "!GPS"),
    UDP_BRIDGE("UDP Bridge", "!UDP"),
    STALE_TELEMETRY("Telemetry Feed", "STALE"),
}

/**
 * Distinct real-time safety and hardware health events derived strictly from live telemetry.
 */
sealed class SafetyEvent {
    abstract val detectedAtMs: Long

    data object None : SafetyEvent() {
        override val detectedAtMs: Long = 0L
    }

    data class PotholeImpact(
        val conditionScore: Int,
        val vibrationRms: Float,
        val verticalAccelMps2: Float,
        override val detectedAtMs: Long,
    ) : SafetyEvent()

    data class CollisionRisk(
        val decelerationG: Float,
        val speedKmh: Int,
        override val detectedAtMs: Long,
    ) : SafetyEvent()

    data class HardwareDisconnected(
        val component: DisconnectedHardware,
        val detail: String,
        override val detectedAtMs: Long,
    ) : SafetyEvent()
}

/**
 * System delivery channel currently used for the Live Island notification.
 */
enum class LiveIslandDeliveryMode(val label: String) {
    ANDROID_LIVE_UPDATE("Android Live Update"),
    ANDROID_ONGOING_FALLBACK("Ongoing Notification"),
    PERMISSION_REQUIRED("Notifications Off"),
    SUPPRESSED_BY_USER("Dismissed Until Next Session"),
}

/**
 * Runtime notification, Live Update promotion, battery, and OEM capability snapshot.
 */
data class LiveIslandCapabilities(
    val hasNotificationPermission: Boolean = true,
    val areNotificationsEnabled: Boolean = true,
    val supportsAndroidLiveUpdates: Boolean = false,
    val canPostPromotedNotifications: Boolean = false,
    val lastNotificationHasPromotableCharacteristics: Boolean = false,
    val isBatteryOptimizationIgnored: Boolean = true,
    val isVivoOriginOsDevice: Boolean = false,
    val oemCompatibilityNote: String = "Standard Android notification pipeline",
    val deliveryMode: LiveIslandDeliveryMode = LiveIslandDeliveryMode.ANDROID_ONGOING_FALLBACK,
    val serviceError: String? = null,
    val userDismissedSessionNotification: Boolean = false,
)

/**
 * Immutable UI & notification model for the RoadEye Live Island.
 */
data class LiveIslandState(
    val isActive: Boolean = false,
    val speedKmh: Int = 0,
    val speedSource: String = "--",
    val rpm: Int? = null,
    val gpsStatus: String = "SEARCH",
    val hasGpsFix: Boolean = false,
    val obd2Status: String = "OFFLINE",
    val isObd2Connected: Boolean = false,
    val roadConditionLabel: String = "SMOOTH",
    val roadScore: Int = 100,
    val vibrationRms: Float = 0f,
    val connectionState: LiveIslandConnectionState = LiveIslandConnectionState.STANDBY,
    val connectionBadge: String = "STANDBY",
    val endpointSummary: String = "Standby",
    val safetyEvent: SafetyEvent = SafetyEvent.None,
    val severity: LiveIslandSeverity = LiveIslandSeverity.NOMINAL,
    val isTelemetryStale: Boolean = false,
    val isRecording: Boolean = false,
    val shortCriticalChipText: String = "READY",
    val compactTitle: String = "RoadEye Standby",
    val compactSubtitle: String = "Tap to start telemetry",
    val expandedDetails: String = "",
    val sessionStartedAtMs: Long = 0L,
    val lastUpdatedAtMs: Long = 0L,
) {
    val hasActiveSafetyAlert: Boolean
        get() = safetyEvent !is SafetyEvent.None
}
