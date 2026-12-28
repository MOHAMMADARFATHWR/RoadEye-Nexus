package com.example

import android.content.Context
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class TripRecoveryIntegrityRobolectricTest {

    private lateinit var context: Context
    private lateinit var database: RoadEyeLocalDatabase
    private lateinit var syncRepo: RoomOfflineSyncRepository
    private lateinit var recoveryRepo: RoomTripRecoveryRepository

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        database = Room.inMemoryDatabaseBuilder(context, RoadEyeLocalDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        syncRepo = RoomOfflineSyncRepository(database.pendingTripDao())
        recoveryRepo = RoomTripRecoveryRepository(database.activeTripCheckpointDao())
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun `migration 1 to 2 preserves queued trips and adds recovery checkpoint table`() {
        val dbName = "migration_test_${System.nanoTime()}.db"
        val factory = FrameworkSQLiteOpenHelperFactory()
        val helperConfig = SupportSQLiteOpenHelper.Configuration.builder(context)
            .name(dbName)
            .callback(object : SupportSQLiteOpenHelper.Callback(1) {
                override fun onCreate(db: SupportSQLiteDatabase) {
                    db.execSQL(
                        """
                        CREATE TABLE pending_trips (
                            tripId TEXT NOT NULL,
                            userId TEXT NOT NULL,
                            deviceId TEXT NOT NULL,
                            payloadJson TEXT NOT NULL,
                            status TEXT NOT NULL,
                            retryCount INTEGER NOT NULL,
                            lastError TEXT,
                            createdAtMs INTEGER NOT NULL,
                            updatedAtMs INTEGER NOT NULL,
                            PRIMARY KEY(tripId)
                        )
                        """.trimIndent(),
                    )
                    db.execSQL(
                        """
                        INSERT INTO pending_trips VALUES (
                            'trip_v1_saved', 'uid_1', 'node_1', '{"trip":"legacy"}',
                            'QUEUED', 2, 'timeout', 1000, 2000
                        )
                        """.trimIndent(),
                    )
                }

                override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
            })
            .build()

        val v1Helper = factory.create(helperConfig)
        val v1Db = v1Helper.writableDatabase
        RoadEyeLocalDatabase.MIGRATION_1_2.migrate(v1Db)

        v1Db.query("SELECT tripId, payloadJson, retryCount, payloadChecksum, syncStartedAtMs FROM pending_trips")
            .use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals("trip_v1_saved", cursor.getString(0))
                assertEquals("""{"trip":"legacy"}""", cursor.getString(1))
                assertEquals(2, cursor.getInt(2))
                assertEquals("", cursor.getString(3))
                assertEquals(0L, cursor.getLong(4))
            }

        v1Db.execSQL(
            """
            INSERT INTO active_trip_checkpoints VALUES (
                'trip_cp_1', 'node_1', 'Test Drive', 100, 200, 5, '{}', '[]', '[]', 'ACTIVE'
            )
            """.trimIndent(),
        )
        v1Db.query("SELECT COUNT(*) FROM active_trip_checkpoints").use { cursor ->
            assertTrue(cursor.moveToFirst())
            assertEquals(1, cursor.getInt(0))
        }
        v1Helper.close()
        context.deleteDatabase(dbName)
    }

    @Test
    fun `active trip checkpoint recovers summary events and frames after termination`() = runTest {
        val summary = sampleSummary(sessionId = "NodeAlpha", label = "Highway, \"Morning\" Run")
        val events = listOf(
            SafetyEventRecord(
                eventId = "ev_pot_1",
                tripId = "trip_NodeAlpha_1700000000000",
                deviceId = "NodeAlpha",
                eventType = "POTHOLE_IMPACT",
                severity = "WARNING",
                detail = "7.2 m/s2 vertical",
                speedKmh = 48,
                verticalAccelMps2 = 7.2f,
                vibrationRms = 1.9f,
                roadScore = 76,
                lat = 13.134,
                lng = 77.962,
                detectedAtMs = 1_700_000_010_000L,
            ),
        )
        val frames = listOf(
            TelemetryFrameRecord(
                frameId = "fr_1",
                tripId = "trip_NodeAlpha_1700000000000",
                deviceId = "NodeAlpha",
                seq = 12L,
                timestampMs = 1_700_000_005_000L,
                speedKmh = 48,
                rpm = 2100,
                throttlePos = 22.5f,
                coolantTempC = 88,
                lat = 13.134,
                lng = 77.962,
                altitudeM = 910.0,
                pressureHpa = 912.5f,
                audioRmsDbfs = -35.0f,
                roadScore = 84,
                surfaceClass = "MODERATE",
                vibrationRms = 1.4f,
                accelX = 0.2f,
                accelY = 9.8f,
                accelZ = -0.3f,
            ),
        )

        recoveryRepo.saveCheckpoint(
            tripId = "trip_NodeAlpha_1700000000000",
            deviceId = "NodeAlpha",
            summary = summary,
            safetyEvents = events,
            telemetryFrames = frames,
            nowMs = 1_700_000_020_000L,
        )

        val recovered = recoveryRepo.loadInterruptedTrip()
        assertNotNull(recovered)
        assertEquals("trip_NodeAlpha_1700000000000", recovered?.tripId)
        assertEquals(summary.sampleCount, recovered?.summary?.sampleCount)
        assertEquals(1, recovered?.safetyEvents?.size)
        assertEquals("ev_pot_1", recovered?.safetyEvents?.first()?.eventId)
        assertEquals(1, recovered?.telemetryFrames?.size)
        assertEquals(12L, recovered?.telemetryFrames?.first()?.seq)

        recoveryRepo.clearCheckpoint("trip_NodeAlpha_1700000000000")
        assertNull(recoveryRepo.loadInterruptedTrip())
    }

    @Test
    fun `synced trip cannot be downgraded or re-queued as duplicate upload`() = runTest {
        val inserted = syncRepo.enqueueTrip(
            tripId = "trip_dup_1",
            userId = "uid_1",
            deviceId = "node_1",
            payloadJson = """{"step":1}""",
            nowMs = 1_000L,
        )
        assertTrue(inserted)
        syncRepo.markSynced("trip_dup_1", nowMs = 2_000L)
        assertTrue(syncRepo.isAlreadySynced("trip_dup_1"))

        val reInserted = syncRepo.enqueueTrip(
            tripId = "trip_dup_1",
            userId = "uid_1",
            deviceId = "node_1",
            payloadJson = """{"step":2}""",
            nowMs = 3_000L,
        )
        assertFalse(reInserted)
        assertEquals(0, syncRepo.pendingCount.first())
        val stored = database.pendingTripDao().getById("trip_dup_1")
        assertEquals(PendingTripEntity.STATUS_SYNCED, stored?.status)
        assertEquals("""{"step":1}""", stored?.payloadJson)
    }

    @Test
    fun `interrupted syncing lease recovers while fresh lease stays protected`() = runTest {
        val t0 = 1_000_000L
        syncRepo.enqueueTrip("trip_stale", "uid_1", "node_1", """{"id":"stale"}""", nowMs = t0)
        syncRepo.enqueueTrip("trip_fresh", "uid_1", "node_1", """{"id":"fresh"}""", nowMs = t0)

        val staleToken = syncRepo.claimForSync("trip_stale", nowMs = t0)
        val freshToken = syncRepo.claimForSync("trip_fresh", nowMs = t0 + 110_000L)
        assertNotNull(staleToken)
        assertNotNull(freshToken)
        // Second claim while actively SYNCING must be rejected
        assertNull(syncRepo.claimForSync("trip_fresh", nowMs = t0 + 111_000L))

        val recoveredCount = syncRepo.recoverStaleSyncing(
            staleAfterMs = 120_000L,
            nowMs = t0 + 130_000L,
        )
        assertEquals(1, recoveredCount)
        assertEquals(
            PendingTripEntity.STATUS_QUEUED,
            database.pendingTripDao().getById("trip_stale")?.status,
        )
        assertNull(database.pendingTripDao().getById("trip_stale")?.syncAttemptToken)
        assertEquals(
            PendingTripEntity.STATUS_SYNCING,
            database.pendingTripDao().getById("trip_fresh")?.status,
        )
    }

    @Test
    fun `payload sha256 checksum detects tampering and corruption`() = runTest {
        syncRepo.enqueueTrip("trip_int_1", "uid_1", "node_1", """{"samples":42}""", nowMs = 100L)
        val stored = database.pendingTripDao().getById("trip_int_1")!!
        assertTrue(syncRepo.verifyIntegrity(stored))
        val tampered = stored.copy(payloadJson = """{"samples":99}""")
        assertFalse(syncRepo.verifyIntegrity(tampered))
    }

    @Test
    fun `csv and json serializers escape special characters and preserve values`() {
        val summary = sampleSummary(sessionId = "Node,01", label = "Morning \"Loop\", NH44")
        val json = TripStatisticsJsonSerializer.toJsonString(summary, prettyPrint = false)
        val roundTripped = TripStatisticsJsonSerializer.fromJson(json)
        assertEquals(summary.sessionId, roundTripped.sessionId)
        assertEquals(summary.sessionLabel, roundTripped.sessionLabel)
        assertEquals(summary.sampleCount, roundTripped.sampleCount)
        assertEquals(summary.averageRoadScore, roundTripped.averageRoadScore)

        val csv = TripStatisticsCsvSerializer.toCsv(listOf(summary))
        val lines = csv.trim().lines()
        assertEquals(2, lines.size)
        assertTrue(lines[0].startsWith("session_id,session_label,started_at_ms"))
        assertTrue(lines[1].startsWith("\"Node,01\",\"Morning \"\"Loop\"\", NH44\""))
        assertTrue(lines[1].contains("84"))
    }

    private fun sampleSummary(sessionId: String, label: String): TripStatisticsSummary =
        TripStatisticsSummary(
            sessionId = sessionId,
            sessionLabel = label,
            startedAtMs = 1_700_000_000_000L,
            endedAtMs = 1_700_000_060_000L,
            durationSec = 60.0,
            sampleCount = 1200L,
            averageSpeedKmh = 46.5f,
            maxSpeedKmh = 72.0f,
            estimatedDistanceKm = 0.775,
            minAltitudeM = 900f,
            maxAltitudeM = 925f,
            maxAltitudeChangeM = 25f,
            totalElevationGainM = 28f,
            netAltitudeChangeM = 12f,
            altitudeSource = "Barometer (5 Hz)",
            pressureMinHpa = 910.2f,
            pressureMaxHpa = 913.4f,
            totalRoadNoiseExposureDbSec = 2400.0,
            totalNoiseEnergyDosage = 0.12,
            noiseExposureIndexPct = 20f,
            equivalentNoiseDbfs = -34.2f,
            peakNoiseDbfs = -18.5f,
            elevatedNoiseDurationSec = 10.5,
            hasAudioSamples = true,
            averageRoadScore = 84,
            worstSurfaceClass = "MODERATE",
            peakVibrationRms = 1.95f,
            impactCount = 2,
            peakLateralG = 0.42f,
            peakLongitudinalG = 0.58f,
            obd2ConnectedDuringTrip = true,
            peakRpm = 4200,
            averageRpm = 2300,
            maxCoolantTempC = 91,
            averageStreamHz = 20.0f,
        )
}
