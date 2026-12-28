package com.example

import android.content.Context
import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import java.security.MessageDigest
import kotlinx.coroutines.flow.Flow

object RoadEyePayloadIntegrity {
    fun sha256Hex(payload: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(payload.toByteArray(Charsets.UTF_8))
        val sb = StringBuilder(digest.size * 2)
        for (b in digest) {
            val v = b.toInt() and 0xFF
            sb.append(HEX_CHARS[v ushr 4])
            sb.append(HEX_CHARS[v and 0x0F])
        }
        return sb.toString()
    }

    fun matchesChecksum(payload: String, expectedChecksum: String): Boolean {
        if (expectedChecksum.isBlank()) return true
        return sha256Hex(payload).equals(expectedChecksum, ignoreCase = true)
    }

    private const val HEX_CHARS = "0123456789abcdef"
}

/**
 * Local SQLite record buffering completed trip relation bundles for durable offline-first
 * synchronization with Firebase Firestore. Primary key `tripId` enforces duplicate prevention.
 *
 * Added in schema v2:
 * - [payloadChecksum]: SHA-256 hex digest guarding against truncated/corrupted payloads.
 * - [syncAttemptToken]: Unique lease identifier for in-flight uploads.
 * - [syncStartedAtMs]: Lease start timestamp so interrupted `SYNCING` rows can be recovered.
 */
@Entity(tableName = "pending_trips")
data class PendingTripEntity(
    @PrimaryKey val tripId: String,
    val userId: String,
    val deviceId: String,
    val payloadJson: String,
    val status: String = STATUS_QUEUED,
    val retryCount: Int = 0,
    val lastError: String? = null,
    val createdAtMs: Long = System.currentTimeMillis(),
    val updatedAtMs: Long = System.currentTimeMillis(),
    @ColumnInfo(defaultValue = "''") val payloadChecksum: String = "",
    val syncAttemptToken: String? = null,
    @ColumnInfo(defaultValue = "0") val syncStartedAtMs: Long = 0L,
) {
    companion object {
        const val STATUS_QUEUED = "QUEUED"
        const val STATUS_SYNCING = "SYNCING"
        const val STATUS_FAILED = "FAILED"
        const val STATUS_SYNCED = "SYNCED"
    }
}

/**
 * Periodic durable checkpoint of an active trip session so unexpected app termination,
 * process kill, or device reboot can recover the in-progress trip without losing recorded samples,
 * safety events, or telemetry frames.
 */
@Entity(tableName = "active_trip_checkpoints")
data class ActiveTripCheckpointEntity(
    @PrimaryKey val tripId: String,
    val deviceId: String,
    val sessionLabel: String,
    val startedAtMs: Long,
    val lastCheckpointAtMs: Long,
    val sampleCount: Long,
    val summaryJson: String,
    val safetyEventsJson: String,
    val telemetryFramesJson: String,
    val state: String = STATE_ACTIVE,
) {
    companion object {
        const val STATE_ACTIVE = "ACTIVE"
        const val STATE_RECOVERED = "RECOVERED"
        const val STATE_FINALIZED = "FINALIZED"
    }
}

@Dao
interface PendingTripDao {
    @Query("SELECT * FROM pending_trips ORDER BY createdAtMs DESC")
    fun observeAll(): Flow<List<PendingTripEntity>>

    @Query("SELECT * FROM pending_trips WHERE status != 'SYNCED' ORDER BY createdAtMs ASC")
    fun observePending(): Flow<List<PendingTripEntity>>

    @Query("SELECT COUNT(*) FROM pending_trips WHERE status != 'SYNCED'")
    fun observePendingCount(): Flow<Int>

    @Query("SELECT * FROM pending_trips WHERE status != 'SYNCED' ORDER BY createdAtMs ASC")
    suspend fun getPendingOnce(): List<PendingTripEntity>

    @Query("SELECT * FROM pending_trips WHERE tripId = :tripId LIMIT 1")
    suspend fun getById(tripId: String): PendingTripEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: PendingTripEntity)

    @Query(
        "UPDATE pending_trips SET status = 'SYNCING', syncAttemptToken = :token, " +
            "syncStartedAtMs = :nowMs, updatedAtMs = :nowMs " +
            "WHERE tripId = :tripId AND status IN ('QUEUED', 'FAILED')",
    )
    suspend fun claimForSync(
        tripId: String,
        token: String,
        nowMs: Long,
    ): Int

    @Query(
        "UPDATE pending_trips SET status = 'QUEUED', syncAttemptToken = NULL, " +
            "syncStartedAtMs = 0, lastError = 'Recovered interrupted sync', updatedAtMs = :nowMs " +
            "WHERE status = 'SYNCING' AND syncStartedAtMs <= :staleBeforeMs",
    )
    suspend fun recoverStaleSyncing(
        staleBeforeMs: Long,
        nowMs: Long,
    ): Int

    @Query(
        "UPDATE pending_trips SET status = :status, retryCount = retryCount + 1, " +
            "syncAttemptToken = NULL, syncStartedAtMs = 0, " +
            "lastError = :error, updatedAtMs = :updatedAtMs WHERE tripId = :tripId",
    )
    suspend fun markAttemptFailed(
        tripId: String,
        error: String?,
        status: String = PendingTripEntity.STATUS_FAILED,
        updatedAtMs: Long = System.currentTimeMillis(),
    )

    @Query(
        "UPDATE pending_trips SET status = 'SYNCED', syncAttemptToken = NULL, " +
            "syncStartedAtMs = 0, lastError = NULL, updatedAtMs = :updatedAtMs WHERE tripId = :tripId",
    )
    suspend fun markSynced(
        tripId: String,
        updatedAtMs: Long = System.currentTimeMillis(),
    )

    @Query("DELETE FROM pending_trips WHERE tripId = :tripId")
    suspend fun deleteById(tripId: String)

    @Query("DELETE FROM pending_trips WHERE status = 'SYNCED' AND updatedAtMs < :olderThanMs")
    suspend fun pruneSyncedOlderThan(olderThanMs: Long)
}

@Dao
interface ActiveTripCheckpointDao {
    @Query(
        "SELECT * FROM active_trip_checkpoints WHERE state = 'ACTIVE' " +
            "ORDER BY lastCheckpointAtMs DESC LIMIT 1",
    )
    suspend fun getLatestActive(): ActiveTripCheckpointEntity?

    @Query("SELECT * FROM active_trip_checkpoints ORDER BY lastCheckpointAtMs DESC")
    suspend fun getAll(): List<ActiveTripCheckpointEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: ActiveTripCheckpointEntity)

    @Query("DELETE FROM active_trip_checkpoints WHERE tripId = :tripId")
    suspend fun deleteById(tripId: String)

    @Query("DELETE FROM active_trip_checkpoints")
    suspend fun clearAll()
}

@Database(
    entities = [PendingTripEntity::class, ActiveTripCheckpointEntity::class],
    version = 2,
    exportSchema = false,
)
abstract class RoadEyeLocalDatabase : RoomDatabase() {
    abstract fun pendingTripDao(): PendingTripDao
    abstract fun activeTripCheckpointDao(): ActiveTripCheckpointDao

    companion object {
        private const val DB_NAME = "roadeye_offline_queue.db"

        /**
         * Non-destructive migration from schema v1 → v2 preserving every queued/synced trip row
         * while adding integrity checksums, sync lease columns, and active trip checkpoints.
         */
        val MIGRATION_1_2: Migration = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "ALTER TABLE pending_trips ADD COLUMN payloadChecksum TEXT NOT NULL DEFAULT ''",
                )
                db.execSQL(
                    "ALTER TABLE pending_trips ADD COLUMN syncAttemptToken TEXT",
                )
                db.execSQL(
                    "ALTER TABLE pending_trips ADD COLUMN syncStartedAtMs INTEGER NOT NULL DEFAULT 0",
                )
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS active_trip_checkpoints (
                        tripId TEXT NOT NULL,
                        deviceId TEXT NOT NULL,
                        sessionLabel TEXT NOT NULL,
                        startedAtMs INTEGER NOT NULL,
                        lastCheckpointAtMs INTEGER NOT NULL,
                        sampleCount INTEGER NOT NULL,
                        summaryJson TEXT NOT NULL,
                        safetyEventsJson TEXT NOT NULL,
                        telemetryFramesJson TEXT NOT NULL,
                        state TEXT NOT NULL,
                        PRIMARY KEY(tripId)
                    )
                    """.trimIndent(),
                )
            }
        }

        @Volatile
        private var instance: RoadEyeLocalDatabase? = null

        fun getInstance(context: Context): RoadEyeLocalDatabase {
            return instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(
                    context.applicationContext,
                    RoadEyeLocalDatabase::class.java,
                    DB_NAME,
                )
                    .addMigrations(MIGRATION_1_2)
                    .build()
                    .also { instance = it }
            }
        }
    }
}
