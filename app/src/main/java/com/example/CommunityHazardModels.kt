package com.example

import androidx.annotation.Keep
import com.google.firebase.Timestamp
import com.google.firebase.firestore.DocumentId
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.IgnoreExtraProperties
import com.google.firebase.firestore.ServerTimestamp
import java.util.Locale
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Shared anonymized road hazard cluster stored at `/community_hazards/{hazardId}`.
 * Never stores personal emails, device IDs, or vehicle identifiers.
 */
@Keep
@IgnoreExtraProperties
data class CommunityHazardRecord(
    @DocumentId val hazardId: String = "",
    val hazardType: String = HAZARD_POTHOLE,
    val severity: String = "WARNING",
    val cellId: String = "",
    val latBucket: Long = 0L,
    val lngBucket: Long = 0L,
    val lat: Double = 0.0,
    val lng: Double = 0.0,
    val reportCount: Int = 1,
    val reporterUids: List<String> = emptyList(),
    val createdByUid: String = "",
    val lastReportedAtMs: Long = 0L,
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null,
) {
    companion object {
        const val COLLECTION = "community_hazards"
        const val HAZARD_POTHOLE = "POTHOLE_IMPACT"
        const val HAZARD_COLLISION = "COLLISION_RISK"
    }
}

enum class HazardRadarStatus(val label: String) {
    OFF("OFF"),
    SIGN_IN_REQUIRED("SIGN IN"),
    WAITING_FOR_GPS("GPS WAIT"),
    ACTIVE("LIVE RADAR"),
    ERROR("SYNC ERR"),
}

enum class AlertProximityStage {
    APPROACHING,
    IMMEDIATE,
}

enum class HazardVerificationTier(val label: String) {
    UNVERIFIED("REPORTED"),
    CORROBORATED("CORROBORATED"),
    VERIFIED("VERIFIED"),
}

data class NearbyHazardAlert(
    val hazard: CommunityHazardRecord,
    val distanceMeters: Int,
    val bearingDeg: Float,
    val isAhead: Boolean,
    val spokenPrompt: String,
    val stage: AlertProximityStage,
    val freshnessScore: Float = 1f,
    val confidenceScore: Int = 50,
    val verificationTier: HazardVerificationTier = HazardVerificationTier.UNVERIFIED,
)

data class CommunityHazardUiState(
    val status: HazardRadarStatus = HazardRadarStatus.WAITING_FOR_GPS,
    val isEnabled: Boolean = true,
    val alertRadiusM: Int = CommunityHazardSpatial.DEFAULT_ALERT_RADIUS_M,
    val nearbyHazards: List<NearbyHazardAlert> = emptyList(),
    val activeAlert: NearbyHazardAlert? = null,
    val lastSpokenPrompt: String? = null,
    val lastSpokenAtMs: Long = 0L,
    val lastReportMessage: String? = null,
    val trackedCellCount: Int = 0,
)

/**
 * Pure spatial bucketing, Haversine distance, heading-cone filtering, and Google Maps–style
 * spoken phrasing utilities for community road hazard alerts.
 */
object CommunityHazardSpatial {
    const val COARSE_CELL_DEG = 0.01 // ~1.11 km latitude cell
    const val FINE_BUCKET_DEG = 0.0005 // ~55 m cluster bucket
    const val DEFAULT_ALERT_RADIUS_M = 500
    const val IMMEDIATE_RANGE_M = 120
    const val MIN_HEADING_SPEED_MPS = 2.5f // ~9 km/h
    const val AHEAD_HALF_CONE_DEG = 80f
    const val MAX_HAZARD_AGE_MS = 14L * 24L * 60L * 60L * 1000L // 14 days
    private const val EARTH_RADIUS_M = 6_371_000.0

    fun isValidCoordinate(lat: Double, lng: Double): Boolean {
        if (!lat.isFinite() || !lng.isFinite()) return false
        if (lat !in -90.0..90.0 || lng !in -180.0..180.0) return false
        // Reject uninitialized 0.0, 0.0 Null Island fixes
        return !(abs(lat) < 0.0001 && abs(lng) < 0.0001)
    }

    fun coarseCellLat(lat: Double): Long = floor(lat / COARSE_CELL_DEG).toLong()
    fun coarseCellLng(lng: Double): Long = floor(lng / COARSE_CELL_DEG).toLong()

    fun cellIdFor(lat: Double, lng: Double): String =
        "cell_${coarseCellLat(lat)}_${coarseCellLng(lng)}"

    /**
     * Returns the 3x3 neighborhood of coarse cells (~3.3 km x 3.3 km) around the driver.
     * Safe for Firestore `whereIn("cellId", ...)` queries (9 values <= 30 limit).
     */
    fun nearbyCellIds(lat: Double, lng: Double): List<String> {
        val cLat = coarseCellLat(lat)
        val cLng = coarseCellLng(lng)
        return buildList(9) {
            for (dLat in -1..1) {
                for (dLng in -1..1) {
                    add("cell_${cLat + dLat}_${cLng + dLng}")
                }
            }
        }
    }

    fun fineLatBucket(lat: Double): Long = floor(lat / FINE_BUCKET_DEG).toLong()
    fun fineLngBucket(lng: Double): Long = floor(lng / FINE_BUCKET_DEG).toLong()

    fun buildHazardId(hazardType: String, lat: Double, lng: Double): String {
        val shortType = when (hazardType) {
            CommunityHazardRecord.HAZARD_COLLISION -> "col"
            else -> "pot"
        }
        val bLat = fineLatBucket(lat)
        val bLng = fineLngBucket(lng)
        // Firestore doc IDs strictly match `^[a-zA-Z0-9_\-]+$`
        val safeLat = if (bLat < 0) "s${abs(bLat)}" else "n$bLat"
        val safeLng = if (bLng < 0) "w${abs(bLng)}" else "e$bLng"
        return "hz_${shortType}_${safeLat}_${safeLng}"
    }

    fun distanceMeters(lat1: Double, lng1: Double, lat2: Double, lng2: Double): Double {
        val dLat = Math.toRadians(lat2 - lat1)
        val dLng = Math.toRadians(lng2 - lng1)
        val rLat1 = Math.toRadians(lat1)
        val rLat2 = Math.toRadians(lat2)
        val sinLat = sin(dLat / 2.0)
        val sinLng = sin(dLng / 2.0)
        val a = sinLat * sinLat + cos(rLat1) * cos(rLat2) * sinLng * sinLng
        val c = 2.0 * atan2(sqrt(a), sqrt((1.0 - a).coerceAtLeast(0.0)))
        return EARTH_RADIUS_M * c
    }

    fun bearingDegrees(lat1: Double, lng1: Double, lat2: Double, lng2: Double): Float {
        val rLat1 = Math.toRadians(lat1)
        val rLat2 = Math.toRadians(lat2)
        val dLng = Math.toRadians(lng2 - lng1)
        val y = sin(dLng) * cos(rLat2)
        val x = cos(rLat1) * sin(rLat2) - sin(rLat1) * cos(rLat2) * cos(dLng)
        val deg = Math.toDegrees(atan2(y, x))
        return ((deg + 360.0) % 360.0).toFloat()
    }

    fun isWithinHeadingCone(targetBearingDeg: Float, headingDeg: Float, halfConeDeg: Float = AHEAD_HALF_CONE_DEG): Boolean {
        var diff = abs(targetBearingDeg - headingDeg) % 360f
        if (diff > 180f) diff = 360f - diff
        return diff <= halfConeDeg
    }

    fun formatSpokenDistance(distanceMeters: Int): String {
        val d = distanceMeters.coerceAtLeast(0)
        return when {
            d < 40 -> "just ahead"
            d < 100 -> {
                val rounded = ((d + 5) / 10) * 10
                "$rounded metres ahead"
            }
            d < 1000 -> {
                val rounded = ((d + 25) / 50) * 50
                "$rounded metres ahead"
            }
            else -> {
                val km = ((d / 100.0).roundToInt()) / 10.0
                if (km == km.toInt().toDouble()) {
                    "${km.toInt()} kilometres ahead"
                } else {
                    String.format(Locale.US, "%.1f kilometres ahead", km)
                }
            }
        }
    }

    fun formatCompactDistance(distanceMeters: Int): String {
        val d = distanceMeters.coerceAtLeast(0)
        return if (d < 1000) "${d}m" else String.format(Locale.US, "%.1f km", d / 1000.0)
    }

    fun displayHazardLabel(hazardType: String): String = when (hazardType) {
        CommunityHazardRecord.HAZARD_COLLISION -> "Hard Braking Zone"
        else -> "Pothole"
    }

    fun buildVoicePrompt(hazardType: String, distanceMeters: Int, reportCount: Int): String {
        val distPhrase = formatSpokenDistance(distanceMeters)
        val subject = when (hazardType) {
            CommunityHazardRecord.HAZARD_COLLISION -> "Hard braking zone"
            else -> "Pothole"
        }
        val prefix = if (reportCount >= 3 || hazardType == CommunityHazardRecord.HAZARD_COLLISION) {
            "Caution,"
        } else {
            "Heads up,"
        }
        return when {
            reportCount >= 2 -> "$prefix $subject $distPhrase, reported by $reportCount drivers."
            else -> "$prefix $subject reported $distPhrase."
        }
    }

    fun stageForDistance(distanceMeters: Int): AlertProximityStage =
        if (distanceMeters <= IMMEDIATE_RANGE_M) {
            AlertProximityStage.IMMEDIATE
        } else {
            AlertProximityStage.APPROACHING
        }

    const val HALF_LIFE_MS = 48L * 60L * 60L * 1000L // 48 hours
    const val DUPLICATE_CLUSTER_RADIUS_M = 75.0

    fun freshnessScore(lastReportedAtMs: Long, nowMs: Long = System.currentTimeMillis()): Float {
        if (lastReportedAtMs <= 0L) return 0.5f
        val ageMs = (nowMs - lastReportedAtMs).coerceAtLeast(0L)
        if (ageMs >= MAX_HAZARD_AGE_MS) return 0f
        return Math.pow(0.5, ageMs.toDouble() / HALF_LIFE_MS.toDouble()).toFloat().coerceIn(0f, 1f)
    }

    fun confidenceScore(
        hazard: CommunityHazardRecord,
        nowMs: Long = System.currentTimeMillis(),
    ): Int {
        val freshness = freshnessScore(hazard.lastReportedAtMs, nowMs)
        val reportFactor = (hazard.reportCount.coerceAtLeast(1).coerceAtMost(5) / 5f)
        val severityBonus = when (hazard.severity.uppercase(Locale.US)) {
            "CRITICAL" -> 15f
            "WARNING" -> 8f
            else -> 0f
        }
        return ((freshness * 45f) + (reportFactor * 40f) + severityBonus)
            .roundToInt()
            .coerceIn(0, 100)
    }

    fun verificationTier(confidenceScore: Int, reportCount: Int): HazardVerificationTier = when {
        reportCount >= 3 && confidenceScore >= 65 -> HazardVerificationTier.VERIFIED
        reportCount >= 2 || confidenceScore >= 50 -> HazardVerificationTier.CORROBORATED
        else -> HazardVerificationTier.UNVERIFIED
    }

    /**
     * Merges nearby same-type duplicate hazard reports within [clusterRadiusM] meters,
     * preserving the newest report timestamp and unioned unique driver count.
     */
    fun clusterDuplicateHazards(
        hazards: List<CommunityHazardRecord>,
        clusterRadiusM: Double = DUPLICATE_CLUSTER_RADIUS_M,
    ): List<CommunityHazardRecord> {
        if (hazards.size <= 1) return hazards
        val sorted = hazards.sortedWith(
            compareByDescending<CommunityHazardRecord> { it.reportCount }
                .thenByDescending { it.lastReportedAtMs },
        )
        val clusters = mutableListOf<CommunityHazardRecord>()
        for (candidate in sorted) {
            if (!isValidCoordinate(candidate.lat, candidate.lng)) continue
            val matchIdx = clusters.indexOfFirst { existing ->
                existing.hazardType == candidate.hazardType &&
                    distanceMeters(existing.lat, existing.lng, candidate.lat, candidate.lng) <= clusterRadiusM
            }
            if (matchIdx < 0) {
                clusters.add(candidate)
            } else {
                val primary = clusters[matchIdx]
                val unionUids = (primary.reporterUids + candidate.reporterUids).distinct()
                val mergedCount = maxOf(primary.reportCount, candidate.reportCount, unionUids.size)
                clusters[matchIdx] = primary.copy(
                    reportCount = mergedCount,
                    reporterUids = unionUids,
                    lastReportedAtMs = maxOf(primary.lastReportedAtMs, candidate.lastReportedAtMs),
                )
            }
        }
        return clusters
    }

    fun evaluateNearbyHazards(
        hazards: List<CommunityHazardRecord>,
        userLat: Double,
        userLng: Double,
        speedMps: Float,
        bearingDeg: Float,
        alertRadiusM: Int,
        nowMs: Long = System.currentTimeMillis(),
    ): List<NearbyHazardAlert> {
        if (!isValidCoordinate(userLat, userLng)) return emptyList()
        val useHeadingFilter = speedMps >= MIN_HEADING_SPEED_MPS && bearingDeg.isFinite()

        return clusterDuplicateHazards(hazards)
            .asSequence()
            .filter { isValidCoordinate(it.lat, it.lng) }
            .filter { it.lastReportedAtMs <= 0L || (nowMs - it.lastReportedAtMs) <= MAX_HAZARD_AGE_MS }
            .map { hazard ->
                val dist = distanceMeters(userLat, userLng, hazard.lat, hazard.lng).roundToInt()
                val brg = bearingDegrees(userLat, userLng, hazard.lat, hazard.lng)
                val ahead = !useHeadingFilter || dist <= 45 || isWithinHeadingCone(brg, bearingDeg)
                val fresh = freshnessScore(hazard.lastReportedAtMs, nowMs)
                val conf = confidenceScore(hazard, nowMs)
                val tier = verificationTier(conf, hazard.reportCount)
                NearbyHazardAlert(
                    hazard = hazard,
                    distanceMeters = dist,
                    bearingDeg = brg,
                    isAhead = ahead,
                    spokenPrompt = buildVoicePrompt(hazard.hazardType, dist, hazard.reportCount),
                    stage = stageForDistance(dist),
                    freshnessScore = fresh,
                    confidenceScore = conf,
                    verificationTier = tier,
                )
            }
            .filter { it.distanceMeters <= alertRadiusM }
            .sortedWith(
                compareByDescending<NearbyHazardAlert> { it.isAhead }
                    .thenBy { it.distanceMeters }
                    .thenByDescending { it.confidenceScore },
            )
            .toList()
    }

    fun toCreateMap(
        hazardType: String,
        severity: String,
        lat: Double,
        lng: Double,
        uid: String,
        nowMs: Long,
    ): Map<String, Any> = mapOf(
        "hazardType" to if (hazardType == CommunityHazardRecord.HAZARD_COLLISION) {
            CommunityHazardRecord.HAZARD_COLLISION
        } else {
            CommunityHazardRecord.HAZARD_POTHOLE
        },
        "severity" to severity.takeIf { it in VALID_SEVERITIES }.orEmpty().ifEmpty { "WARNING" },
        "cellId" to cellIdFor(lat, lng),
        "latBucket" to fineLatBucket(lat),
        "lngBucket" to fineLngBucket(lng),
        "lat" to lat.coerceIn(-90.0, 90.0),
        "lng" to lng.coerceIn(-180.0, 180.0),
        "reportCount" to 1,
        "reporterUids" to listOf(uid),
        "createdByUid" to uid,
        "lastReportedAtMs" to nowMs,
        "createdAt" to FieldValue.serverTimestamp(),
        "updatedAt" to FieldValue.serverTimestamp(),
    )

    private val VALID_SEVERITIES = setOf("CAUTION", "WARNING", "CRITICAL")
}

/**
 * Per-hazard, per-stage cooldown tracker so approaching a multi-user hazard triggers a Google Maps–
 * style advance callout (e.g. 300m ahead) and one close-range callout (<=120m) without nagging.
 */
class CommunityHazardAnnouncer(
    private val repeatCooldownMs: Long = DEFAULT_REPEAT_COOLDOWN_MS,
) {
    private val spokenStages = mutableMapOf<String, Long>()

    @Synchronized
    fun shouldAnnounce(alert: NearbyHazardAlert, nowMs: Long = System.currentTimeMillis()): Boolean {
        if (!alert.isAhead) return false
        val key = "${alert.hazard.hazardId}_${alert.stage.name}"
        val prev = spokenStages[key]
        if (prev != null && (nowMs - prev) < repeatCooldownMs) return false
        spokenStages[key] = nowMs
        return true
    }

    @Synchronized
    fun reset() {
        spokenStages.clear()
    }

    companion object {
        const val DEFAULT_REPEAT_COOLDOWN_MS = 180_000L // 3 minutes per hazard stage
    }
}
