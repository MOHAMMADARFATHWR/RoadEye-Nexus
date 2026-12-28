package com.example

import android.content.Context
import java.util.UUID
import kotlinx.coroutines.flow.Flow
import org.json.JSONArray

/**
 * Contract for durable offline-first trip bundle queuing, duplicate upload prevention,
 * interrupted sync lease recovery, and payload integrity verification.
 */
interface OfflineSyncRepository {
    val pendingTrips: Flow<List<PendingTripEntity>>
    val pendingCount: Flow<Int>

    /**
     * Persists a trip payload for upload. Returns `false` if [tripId] was already marked `SYNCED`
     * so duplicate uploads cannot re-enter the queue after crash recovery or retries.
     */
    suspend fun enqueueTrip(
        tripId: String,
        userId: String,
        deviceId: String,
        payloadJson: String,
        nowMs: Long = System.currentTimeMillis(),
    ): Boolean

    suspend fun getPendingBatch(): List<PendingTripEntity>

    suspend fun isAlreadySynced(tripId: String): Boolean

    suspend fun claimForSync(tripId: String, nowMs: Long = System.currentTimeMillis()): String?

    suspend fun recoverStaleSyncing(
        staleAfterMs: Long = DEFAULT_SYNC_LEASE_MS,
        nowMs: Long = System.currentTimeMillis(),
    ): Int

    fun verifyIntegrity(entity: PendingTripEntity): Boolean

    suspend fun markSynced(tripId: String, nowMs: Long = System.currentTimeMillis())

    suspend fun recordFailure(
        tripId: String,
        errorMessage: String?,
        nowMs: Long = System.currentTimeMillis(),
    )

    suspend fun removeTrip(tripId: String)

    suspend fun pruneSynced(maxAgeMs: Long = DEFAULT_SYNCED_RETENTION_MS)

    companion object {
        const val DEFAULT_SYNCED_RETENTION_MS = 7L * 24L * 60L * 60L * 1000L
        const val DEFAULT_SYNC_LEASE_MS = 2L * 60L * 1000L
    }
}

class RoomOfflineSyncRepository(
    private val dao: PendingTripDao,
) : OfflineSyncRepository {

    override val pendingTrips: Flow<List<PendingTripEntity>> = dao.observePending()
    override val pendingCount: Flow<Int> = dao.observePendingCount()

    override suspend fun enqueueTrip(
        tripId: String,
        userId: String,
        deviceId: String,
        payloadJson: String,
        nowMs: Long,
    ): Boolean {
        val existing = dao.getById(tripId)
        if (existing?.status == PendingTripEntity.STATUS_SYNCED) {
            return false
        }
        val checksum = RoadEyePayloadIntegrity.sha256Hex(payloadJson)
        dao.upsert(
            PendingTripEntity(
                tripId = tripId,
                userId = userId,
                deviceId = deviceId,
                payloadJson = payloadJson,
                status = PendingTripEntity.STATUS_QUEUED,
                retryCount = existing?.retryCount ?: 0,
                lastError = null,
                createdAtMs = existing?.createdAtMs ?: nowMs,
                updatedAtMs = nowMs,
                payloadChecksum = checksum,
                syncAttemptToken = null,
                syncStartedAtMs = 0L,
            ),
        )
        return true
    }

    override suspend fun getPendingBatch(): List<PendingTripEntity> = dao.getPendingOnce()

    override suspend fun isAlreadySynced(tripId: String): Boolean =
        dao.getById(tripId)?.status == PendingTripEntity.STATUS_SYNCED

    override suspend fun claimForSync(tripId: String, nowMs: Long): String? {
        val token = UUID.randomUUID().toString()
        val updatedRows = dao.claimForSync(tripId = tripId, token = token, nowMs = nowMs)
        return if (updatedRows > 0) token else null
    }

    override suspend fun recoverStaleSyncing(staleAfterMs: Long, nowMs: Long): Int {
        val staleBeforeMs = nowMs - staleAfterMs.coerceAtLeast(0L)
        return dao.recoverStaleSyncing(staleBeforeMs = staleBeforeMs, nowMs = nowMs)
    }

    override fun verifyIntegrity(entity: PendingTripEntity): Boolean =
        RoadEyePayloadIntegrity.matchesChecksum(entity.payloadJson, entity.payloadChecksum)

    override suspend fun markSynced(tripId: String, nowMs: Long) {
        dao.markSynced(tripId = tripId, updatedAtMs = nowMs)
    }

    override suspend fun recordFailure(tripId: String, errorMessage: String?, nowMs: Long) {
        dao.markAttemptFailed(
            tripId = tripId,
            error = errorMessage?.take(240),
            updatedAtMs = nowMs,
        )
    }

    override suspend fun removeTrip(tripId: String) {
        dao.deleteById(tripId)
    }

    override suspend fun pruneSynced(maxAgeMs: Long) {
        dao.pruneSyncedOlderThan(System.currentTimeMillis() - maxAgeMs.coerceAtLeast(0L))
    }
}

data class RecoveredTripData(
    val tripId: String,
    val summary: TripStatisticsSummary,
    val safetyEvents: List<SafetyEventRecord>,
    val telemetryFrames: List<TelemetryFrameRecord>,
    val lastCheckpointAtMs: Long,
)

/**
 * Persists periodic checkpoints of an active trip so app termination, crashes, or reboots
 * can recover recorded samples and safety events without silent data loss.
 */
interface TripRecoveryRepository {
    suspend fun saveCheckpoint(
        tripId: String,
        deviceId: String,
        summary: TripStatisticsSummary,
        safetyEvents: List<SafetyEventRecord>,
        telemetryFrames: List<TelemetryFrameRecord>,
        nowMs: Long = System.currentTimeMillis(),
    )

    suspend fun loadInterruptedTrip(): RecoveredTripData?

    suspend fun clearCheckpoint(tripId: String)
}

class RoomTripRecoveryRepository(
    private val dao: ActiveTripCheckpointDao,
) : TripRecoveryRepository {

    override suspend fun saveCheckpoint(
        tripId: String,
        deviceId: String,
        summary: TripStatisticsSummary,
        safetyEvents: List<SafetyEventRecord>,
        telemetryFrames: List<TelemetryFrameRecord>,
        nowMs: Long,
    ) {
        val eventsArr = JSONArray().apply {
            safetyEvents.forEach { put(RelationJson.safetyEventToJson(it)) }
        }
        val framesArr = JSONArray().apply {
            telemetryFrames.forEach { put(RelationJson.frameToJson(it)) }
        }
        dao.upsert(
            ActiveTripCheckpointEntity(
                tripId = tripId,
                deviceId = deviceId,
                sessionLabel = summary.sessionLabel,
                startedAtMs = summary.startedAtMs,
                lastCheckpointAtMs = nowMs,
                sampleCount = summary.sampleCount,
                summaryJson = TripStatisticsJsonSerializer.toJsonString(summary, prettyPrint = false),
                safetyEventsJson = eventsArr.toString(),
                telemetryFramesJson = framesArr.toString(),
                state = ActiveTripCheckpointEntity.STATE_ACTIVE,
            ),
        )
    }

    override suspend fun loadInterruptedTrip(): RecoveredTripData? {
        val entity = dao.getLatestActive() ?: return null
        val summary = runCatching {
            TripStatisticsJsonSerializer.fromJson(entity.summaryJson)
        }.getOrNull() ?: return null

        val events = runCatching {
            val arr = JSONArray(entity.safetyEventsJson)
            buildList(arr.length()) {
                for (i in 0 until arr.length()) {
                    arr.optJSONObject(i)?.let { add(RelationJson.safetyEventFromJson(it)) }
                }
            }
        }.getOrDefault(emptyList())

        val frames = runCatching {
            val arr = JSONArray(entity.telemetryFramesJson)
            buildList(arr.length()) {
                for (i in 0 until arr.length()) {
                    arr.optJSONObject(i)?.let { add(RelationJson.frameFromJson(it)) }
                }
            }
        }.getOrDefault(emptyList())

        return RecoveredTripData(
            tripId = entity.tripId,
            summary = summary,
            safetyEvents = events,
            telemetryFrames = frames,
            lastCheckpointAtMs = entity.lastCheckpointAtMs,
        )
    }

    override suspend fun clearCheckpoint(tripId: String) {
        dao.deleteById(tripId)
    }
}

/**
 * Lightweight manual dependency injection container organizing local storage, preferences,
 * crash recovery, and repository abstractions for RoadEye Nexus 2.0.
 */
class RoadEyeAppContainer(context: Context) {
    private val appContext = context.applicationContext

    val localDatabase: RoadEyeLocalDatabase by lazy {
        RoadEyeLocalDatabase.getInstance(appContext)
    }

    val offlineSyncRepository: OfflineSyncRepository by lazy {
        RoomOfflineSyncRepository(localDatabase.pendingTripDao())
    }

    val tripRecoveryRepository: TripRecoveryRepository by lazy {
        RoomTripRecoveryRepository(localDatabase.activeTripCheckpointDao())
    }

    val preferencesRepository: TelemetryPreferencesRepository by lazy {
        TelemetryPreferencesRepository(appContext)
    }
}
