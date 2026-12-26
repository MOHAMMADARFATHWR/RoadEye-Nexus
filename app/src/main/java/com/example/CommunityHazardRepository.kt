package com.example

import android.content.Context
import com.google.firebase.Firebase
import com.google.firebase.FirebaseApp
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.auth
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.snapshots
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await

/**
 * Syncs and evaluates anonymized multi-driver road hazard clusters in `/community_hazards`
 * using the named database from `R.string.firestore_database_id`.
 *
 * Queries only the 3x3 grid of coarse cells (~3.3 km x 3.3 km) surrounding the driver's live
 * GPS fix and triggers Google Maps–style TTS proximity alerts via [SafetyVoiceAlerter].
 */
class CommunityHazardRepository(
    context: Context,
    private val voiceAlerter: SafetyVoiceAlerter,
    private val injectedDb: FirebaseFirestore? = null,
    private val databaseId: String = context.applicationContext.getString(R.string.firestore_database_id),
) {
    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val announcer = CommunityHazardAnnouncer()

    private val _state = MutableStateFlow(CommunityHazardUiState())
    val state: StateFlow<CommunityHazardUiState> = _state.asStateFlow()

    @Volatile
    private var activeUserId: String? = null

    @Volatile
    private var isEnabled: Boolean = true

    @Volatile
    private var alertRadiusM: Int = CommunityHazardSpatial.DEFAULT_ALERT_RADIUS_M

    @Volatile
    private var autoReportMlHazards: Boolean = true

    @Volatile
    private var activeCenterCell: String? = null

    @Volatile
    private var cachedHazards: List<CommunityHazardRecord> = emptyList()

    @Volatile
    private var lastReportedBucketAtMs = mutableMapOf<String, Long>()

    private var cellListenerJob: Job? = null

    private fun currentAuth(): FirebaseAuth? =
        if (FirebaseApp.getApps(appContext).isNotEmpty()) Firebase.auth else null

    private fun requireDb(): FirebaseFirestore {
        injectedDb?.let { return it }
        if (FirebaseApp.getApps(appContext).isEmpty()) {
            FirebaseApp.initializeApp(appContext)
        }
        return FirebaseFirestore.getInstance(databaseId)
    }

    fun configure(
        enabled: Boolean,
        alertRadiusM: Int,
        autoReportMlHazards: Boolean = this.autoReportMlHazards,
    ) {
        val clampedRadius = alertRadiusM.coerceIn(150, 2000)
        val changed = (isEnabled != enabled) || (this.alertRadiusM != clampedRadius)
        isEnabled = enabled
        this.alertRadiusM = clampedRadius
        this.autoReportMlHazards = autoReportMlHazards
        if (!enabled) {
            detachListener()
            _state.update {
                it.copy(
                    status = HazardRadarStatus.OFF,
                    isEnabled = false,
                    alertRadiusM = clampedRadius,
                    nearbyHazards = emptyList(),
                    activeAlert = null,
                    trackedCellCount = 0,
                )
            }
        } else if (changed) {
            _state.update {
                it.copy(
                    isEnabled = true,
                    alertRadiusM = clampedRadius,
                    status = if (activeUserId.isNullOrBlank()) {
                        HazardRadarStatus.SIGN_IN_REQUIRED
                    } else if (activeCenterCell.isNullOrBlank()) {
                        HazardRadarStatus.WAITING_FOR_GPS
                    } else {
                        HazardRadarStatus.ACTIVE
                    },
                )
            }
        }
    }

    fun bindUser(uid: String?) {
        val cleanUid = uid?.takeIf { it.isNotBlank() }
        if (activeUserId == cleanUid) return
        activeUserId = cleanUid
        announcer.reset()
        lastReportedBucketAtMs.clear()
        cachedHazards = emptyList()
        detachListener()
        if (cleanUid == null) {
            _state.update {
                it.copy(
                    status = if (isEnabled) HazardRadarStatus.SIGN_IN_REQUIRED else HazardRadarStatus.OFF,
                    nearbyHazards = emptyList(),
                    activeAlert = null,
                    trackedCellCount = 0,
                    lastReportMessage = null,
                )
            }
        } else if (isEnabled) {
            _state.update {
                it.copy(status = HazardRadarStatus.WAITING_FOR_GPS)
            }
        }
    }

    fun onSignedOut() {
        bindUser(null)
    }

    fun resetCooldowns() {
        announcer.reset()
    }

    fun detachListener() {
        cellListenerJob?.cancel()
        cellListenerJob = null
        activeCenterCell = null
    }

    /**
     * Called on telemetry updates; subscribes to nearby 3x3 cells when the driver crosses into
     * a new ~1.1 km cell, recalculates distances & heading-cone matches, and speaks due alerts.
     */
    fun onTelemetrySnapshot(snapshot: TelemetrySnapshot, nowMs: Long = System.currentTimeMillis()) {
        if (!isEnabled) return
        val uid = activeUserId
        if (uid.isNullOrBlank()) {
            if (_state.value.status != HazardRadarStatus.SIGN_IN_REQUIRED) {
                _state.update { it.copy(status = HazardRadarStatus.SIGN_IN_REQUIRED) }
            }
            return
        }
        val gps = snapshot.sensors.gps
        if (!CommunityHazardSpatial.isValidCoordinate(gps.lat, gps.lng)) {
            if (_state.value.status != HazardRadarStatus.WAITING_FOR_GPS) {
                _state.update { it.copy(status = HazardRadarStatus.WAITING_FOR_GPS, nearbyHazards = emptyList(), activeAlert = null) }
            }
            return
        }

        val centerCell = CommunityHazardSpatial.cellIdFor(gps.lat, gps.lng)
        if (centerCell != activeCenterCell || cellListenerJob == null) {
            subscribeNearbyCells(uid, gps.lat, gps.lng, centerCell)
        }

        evaluateAndMaybeAnnounce(
            hazards = cachedHazards,
            userLat = gps.lat,
            userLng = gps.lng,
            speedMps = gps.speedMps,
            bearingDeg = gps.bearing,
            nowMs = nowMs,
        )
    }

    private fun subscribeNearbyCells(uid: String, lat: Double, lng: Double, centerCell: String) {
        detachListener()
        activeCenterCell = centerCell
        val cells = CommunityHazardSpatial.nearbyCellIds(lat, lng)
        val col = requireDb().collection(CommunityHazardRecord.COLLECTION)

        _state.update { it.copy(status = HazardRadarStatus.ACTIVE, trackedCellCount = cells.size) }

        cellListenerJob = scope.launch {
            col.whereIn("cellId", cells)
                .snapshots()
                .catch { error ->
                    val fsError = generateSequence(error) { it.cause }
                        .filterIsInstance<FirebaseFirestoreException>()
                        .firstOrNull()
                    if (fsError == null && error is CancellationException) throw error
                    val toLog = fsError ?: (error as? Exception)
                    if (toLog != null && currentAuth()?.currentUser?.uid == uid) {
                        handleFirestoreError(toLog, OperationType.LIST, col.path)
                        _state.update {
                            it.copy(
                                status = HazardRadarStatus.ERROR,
                                lastReportMessage = "Nearby hazard sync paused",
                            )
                        }
                    }
                }
                .collect { snap ->
                    if (activeUserId != uid) return@collect
                    cachedHazards = snap.toObjects(
                        CommunityHazardRecord::class.java,
                        DocumentSnapshot.ServerTimestampBehavior.ESTIMATE,
                    )
                    if (_state.value.status == HazardRadarStatus.ERROR) {
                        _state.update { it.copy(status = HazardRadarStatus.ACTIVE) }
                    }
                }
        }
    }

    private fun evaluateAndMaybeAnnounce(
        hazards: List<CommunityHazardRecord>,
        userLat: Double,
        userLng: Double,
        speedMps: Float,
        bearingDeg: Float,
        nowMs: Long,
    ) {
        val nearby = CommunityHazardSpatial.evaluateNearbyHazards(
            hazards = hazards,
            userLat = userLat,
            userLng = userLng,
            speedMps = speedMps,
            bearingDeg = bearingDeg,
            alertRadiusM = alertRadiusM,
            nowMs = nowMs,
        )
        val primary = nearby.firstOrNull { it.isAhead } ?: nearby.firstOrNull()
        var spokenPrompt: String? = _state.value.lastSpokenPrompt
        var spokenAtMs = _state.value.lastSpokenAtMs

        val candidate = nearby.firstOrNull { it.isAhead }
        if (candidate != null && announcer.shouldAnnounce(candidate, nowMs)) {
            val spoke = voiceAlerter.announceCommunityHazard(
                prompt = candidate.spokenPrompt,
                utteranceKey = "${candidate.hazard.hazardId}_${candidate.stage.name}",
                nowMs = nowMs,
            )
            if (spoke) {
                spokenPrompt = candidate.spokenPrompt
                spokenAtMs = nowMs
            }
        }

        _state.update {
            it.copy(
                nearbyHazards = nearby.take(5),
                activeAlert = primary,
                lastSpokenPrompt = spokenPrompt,
                lastSpokenAtMs = spokenAtMs,
            )
        }
    }

    /**
     * Publishes or confirms a road hazard at the given GPS location in a Firestore transaction so
     * multiple drivers hitting the same spot accurately increment `reportCount` once per user.
     */
    suspend fun reportOrConfirmHazard(
        hazardType: String,
        severity: String,
        lat: Double,
        lng: Double,
        nowMs: Long = System.currentTimeMillis(),
        sourceTag: String? = null,
    ): Result<Int> {
        val uid = currentAuth()?.currentUser?.uid?.takeIf { it.isNotBlank() }
            ?: return Result.failure(IllegalStateException("Sign in with Google to report road hazards."))
        if (!CommunityHazardSpatial.isValidCoordinate(lat, lng)) {
            _state.update { it.copy(lastReportMessage = "Waiting for valid GPS lock before reporting") }
            return Result.failure(IllegalStateException("Valid GPS coordinates required to report a hazard."))
        }

        val normalizedType = if (hazardType == CommunityHazardRecord.HAZARD_COLLISION) {
            CommunityHazardRecord.HAZARD_COLLISION
        } else {
            CommunityHazardRecord.HAZARD_POTHOLE
        }
        val hazardId = CommunityHazardSpatial.buildHazardId(normalizedType, lat, lng)
        val prevReportMs = synchronized(lastReportedBucketAtMs) { lastReportedBucketAtMs[hazardId] }
        if (prevReportMs != null && (nowMs - prevReportMs) < LOCAL_REPORT_DEBOUNCE_MS) {
            return Result.success(0)
        }
        synchronized(lastReportedBucketAtMs) { lastReportedBucketAtMs[hazardId] = nowMs }

        val db = requireDb()
        val docRef = db.collection(CommunityHazardRecord.COLLECTION).document(hazardId)

        return try {
            val resultingCount = db.runTransaction { tx ->
                val existing = tx.get(docRef)
                if (!existing.exists()) {
                    tx.set(
                        docRef,
                        CommunityHazardSpatial.toCreateMap(
                            hazardType = normalizedType,
                            severity = severity,
                            lat = lat,
                            lng = lng,
                            uid = uid,
                            nowMs = nowMs,
                        ),
                    )
                    1
                } else {
                    val currentCount = (existing.get("reportCount") as? Number)?.toInt() ?: 1
                    @Suppress("UNCHECKED_CAST")
                    val currentUids = (existing.get("reporterUids") as? List<String>).orEmpty()
                    val shouldIncrement = uid !in currentUids && currentUids.size < MAX_REPORTER_UIDS
                    val nextCount = if (shouldIncrement) currentCount + 1 else currentCount
                    val nextUids = if (shouldIncrement) currentUids + uid else currentUids
                    tx.update(
                        docRef,
                        mapOf(
                            "severity" to severity.takeIf { it in VALID_SEVERITIES }.orEmpty().ifEmpty { "WARNING" },
                            "lat" to lat.coerceIn(-90.0, 90.0),
                            "lng" to lng.coerceIn(-180.0, 180.0),
                            "reportCount" to nextCount,
                            "reporterUids" to nextUids,
                            "lastReportedAtMs" to nowMs,
                            "updatedAt" to FieldValue.serverTimestamp(),
                        ),
                    )
                    nextCount
                }
            }.await()

            val label = CommunityHazardSpatial.displayHazardLabel(normalizedType)
            val suffix = sourceTag?.takeIf { it.isNotBlank() }?.let { " ($it)" }.orEmpty()
            val msg = if (resultingCount > 1) {
                "$label confirmed ($resultingCount drivers)$suffix"
            } else {
                "$label shared with nearby drivers$suffix"
            }
            _state.update { it.copy(lastReportMessage = msg) }
            Result.success(resultingCount)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, docRef.path)
            _state.update { it.copy(lastReportMessage = "Could not share hazard report") }
            Result.failure(e)
        }
    }

    fun reportFromSafetyEvent(event: SafetyEvent, snapshot: TelemetrySnapshot) {
        val gps = snapshot.sensors.gps
        if (!CommunityHazardSpatial.isValidCoordinate(gps.lat, gps.lng)) return
        val (type, severity) = when (event) {
            is SafetyEvent.PotholeImpact -> CommunityHazardRecord.HAZARD_POTHOLE to LiveIslandSeverity.WARNING.name
            is SafetyEvent.CollisionRisk -> CommunityHazardRecord.HAZARD_COLLISION to LiveIslandSeverity.CRITICAL.name
            else -> return
        }
        scope.launch {
            reportOrConfirmHazard(
                hazardType = type,
                severity = severity,
                lat = gps.lat,
                lng = gps.lng,
                nowMs = event.detectedAtMs,
            )
        }
    }

    fun reportFromMlDetection(
        surfaceLabel: SurfaceMlLabel,
        confidence: Float,
        anomalyScore: Int,
        snapshot: TelemetrySnapshot,
        detectedAtMs: Long = System.currentTimeMillis(),
    ): Boolean {
        if (!isEnabled || !autoReportMlHazards) return false
        val gps = snapshot.sensors.gps
        if (!CommunityHazardSpatial.isValidCoordinate(gps.lat, gps.lng)) return false
        val (type, severity) = classifyMlHazard(surfaceLabel, confidence, anomalyScore) ?: return false
        scope.launch {
            reportOrConfirmHazard(
                hazardType = type,
                severity = severity,
                lat = gps.lat,
                lng = gps.lng,
                nowMs = detectedAtMs,
                sourceTag = "LiteRT ML",
            )
        }
        return true
    }

    companion object {
        private const val LOCAL_REPORT_DEBOUNCE_MS = 30_000L
        private const val MAX_REPORTER_UIDS = 50
        private val VALID_SEVERITIES = setOf("CAUTION", "WARNING", "CRITICAL")

        fun classifyMlHazard(
            surfaceLabel: SurfaceMlLabel,
            confidence: Float,
            anomalyScore: Int,
        ): Pair<String, String>? {
            return when {
                surfaceLabel == SurfaceMlLabel.HAZARD_SPIKE &&
                    confidence >= OnDeviceMlManager.ML_AUTO_REPORT_CONFIDENCE_MIN -> {
                    val severity = if (anomalyScore >= OnDeviceMlManager.ML_AUTO_REPORT_ANOMALY_MIN || confidence >= 0.90f) {
                        LiveIslandSeverity.CRITICAL.name
                    } else {
                        LiveIslandSeverity.WARNING.name
                    }
                    CommunityHazardRecord.HAZARD_POTHOLE to severity
                }
                anomalyScore >= OnDeviceMlManager.ML_AUTO_REPORT_ANOMALY_MIN -> {
                    CommunityHazardRecord.HAZARD_COLLISION to LiveIslandSeverity.CRITICAL.name
                }
                else -> null
            }
        }
    }
}
