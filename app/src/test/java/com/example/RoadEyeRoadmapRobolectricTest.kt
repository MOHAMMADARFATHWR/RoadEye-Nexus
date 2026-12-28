package com.example

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class RoadEyeRoadmapRobolectricTest {

    private lateinit var database: RoadEyeLocalDatabase
    private lateinit var repository: RoomOfflineSyncRepository

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        database = Room.inMemoryDatabaseBuilder(context, RoadEyeLocalDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        repository = RoomOfflineSyncRepository(database.pendingTripDao())
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun `offline trip queue deduplicates retries marks synced and prunes old entries`() = runTest {
        val t0 = 1_000_000L
        repository.enqueueTrip(
            tripId = "trip_001",
            userId = "uid_alpha",
            deviceId = "node_01",
            payloadJson = """{"v":1}""",
            nowMs = t0,
        )
        assertEquals(1, repository.pendingCount.first())

        // Record failure -> retryCount increments and status becomes FAILED
        repository.recordFailure("trip_001", "Offline timeout", nowMs = t0 + 1_000L)
        val afterFail = database.pendingTripDao().getById("trip_001")
        assertNotNull(afterFail)
        assertEquals(PendingTripEntity.STATUS_FAILED, afterFail?.status)
        assertEquals(1, afterFail?.retryCount)
        assertEquals("Offline timeout", afterFail?.lastError)

        // Re-enqueue same tripId updates payload without creating a duplicate row or wiping retryCount
        repository.enqueueTrip(
            tripId = "trip_001",
            userId = "uid_alpha",
            deviceId = "node_01",
            payloadJson = """{"v":2}""",
            nowMs = t0 + 2_000L,
        )
        assertEquals(1, repository.getPendingBatch().size)
        val afterUpdate = database.pendingTripDao().getById("trip_001")
        assertEquals("""{"v":2}""", afterUpdate?.payloadJson)
        assertEquals(1, afterUpdate?.retryCount)
        assertEquals(t0, afterUpdate?.createdAtMs)

        // Mark synced removes from pending batch and count
        repository.markSynced("trip_001", nowMs = t0 + 3_000L)
        assertEquals(0, repository.pendingCount.first())
        assertEquals(PendingTripEntity.STATUS_SYNCED, database.pendingTripDao().getById("trip_001")?.status)

        // Prune synced records older than 1 day
        repository.pruneSynced(maxAgeMs = 24L * 60L * 60L * 1000L)
        assertNull(database.pendingTripDao().getById("trip_001"))
    }
}
