package com.example

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.google.firebase.Firebase
import com.google.firebase.FirebaseApp
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.auth
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.Query
import com.google.firebase.firestore.SetOptions
import com.google.firebase.firestore.snapshots
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import org.json.JSONArray

private val Context.cloudRelationsDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "roadeye_firestore_relations",
)

/**
 * Direct Firebase Firestore repository managing the 5 normalized relational collections under
 * `/users/{userId}/...` with atomic WriteBatch foreign-key integrity, real-time `snapshots()`
 * listeners, and a durable local DataStore offline queue.
 */
class FirestoreRelationRepository(
    context: Context,
    private val injectedDb: FirebaseFirestore?,
    private val databaseId: String,
) {
    constructor(context: Context) : this(
        context = context.applicationContext,
        injectedDb = null,
        databaseId = context.applicationContext.getString(R.string.firestore_database_id),
    )

    private val appContext = context.applicationContext
    private val dataStore = appContext.cloudRelationsDataStore
    private val listenerScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _state = MutableStateFlow(
        CloudRelationState(
            connectionState = CloudConnectionState.SIGNED_OUT,
            databaseId = databaseId,
        ),
    )
    val state: StateFlow<CloudRelationState> = _state.asStateFlow()

    @Volatile
    private var localBundles: List<TripRelationBundle> = emptyList()

    @Volatile
    private var remoteDevices: List<DeviceRecord> = emptyList()

    @Volatile
    private var remoteVehicles: List<VehicleRecord> = emptyList()

    @Volatile
    private var remoteTrips: List<TripRecord> = emptyList()

    @Volatile
    private var remoteEvents: List<SafetyEventRecord> = emptyList()

    @Volatile
    private var remoteFrames: List<TelemetryFrameRecord> = emptyList()

    @Volatile
    private var activeUserId: String? = null

    @Volatile
    private var persistedLoaded: Boolean = false

    @Volatile
    private var eventsAutoResetInterval: EventAutoResetInterval = EventAutoResetInterval.OFF

    @Volatile
    private var eventsLastResetAtMs: Long = 0L

    @Volatile
    var onEventsResetListener: (() -> Unit)? = null

    private var listenerJobs: List<Job> = emptyList()
    private var autoResetJob: Job? = null

    private fun currentAuth(): FirebaseAuth? =
        if (FirebaseApp.getApps(appContext).isNotEmpty()) Firebase.auth else null

    private fun requireDb(): FirebaseFirestore {
        injectedDb?.let { return it }
        if (FirebaseApp.getApps(appContext).isEmpty()) {
            FirebaseApp.initializeApp(appContext)
        }
        return FirebaseFirestore.getInstance(databaseId)
    }

    private fun requireUserId(): String {
        return currentAuth()?.currentUser?.uid?.takeIf { it.isNotBlank() }
            ?: throw IllegalStateException("User must be signed in with Google before accessing Firestore.")
    }

    suspend fun loadPersistedState() {
        val prefs = dataStore.data.first()
        localBundles = parseBundles(prefs[KEY_LOCAL_BUNDLES_JSON])
        persistedLoaded = true
        val lastSynced = prefs[KEY_LAST_SYNCED_AT_MS] ?: 0L
        val currentUser = currentAuth()?.currentUser
        publishMergedState(
            connectionState = if (currentUser != null) {
                if (pendingCount() > 0) CloudConnectionState.OFFLINE_QUEUED else CloudConnectionState.CONNECTED
            } else {
                CloudConnectionState.SIGNED_OUT
            },
            userId = currentUser?.uid,
            userEmail = currentUser?.email,
            lastSyncedAtMs = lastSynced,
        )
    }

    private suspend fun ensureLoaded() {
        if (!persistedLoaded) {
            loadPersistedState()
        }
    }

    fun bindUser(
        userId: String,
        userEmail: String?,
        defaultDeviceId: String = TelemetrySnapshot.DEFAULT_DEVICE_ID,
    ) {
        if (userId.isBlank()) return
        if (activeUserId == userId && listenerJobs.isNotEmpty()) return
        detachListeners()
        activeUserId = userId

        publishMergedState(
            connectionState = CloudConnectionState.SYNCING,
            userId = userId,
            userEmail = userEmail,
            lastError = null,
        )

        val userDoc = requireDb().collection(RelationSchema.USERS_COLLECTION).document(userId)

        val jobs = listOf(
            listenerScope.launch {
                userDoc.collection(RelationSchema.DEVICES_COLLECTION)
                    .snapshots()
                    .catch { error -> handleListenerError(userId, error, OperationType.LIST, "${userDoc.path}/devices") }
                    .collect { snap ->
                        remoteDevices = snap.toObjects(
                            DeviceRecord::class.java,
                            DocumentSnapshot.ServerTimestampBehavior.ESTIMATE,
                        )
                        publishMergedState(connectionState = resolvedOnlineState(), lastError = null)
                    }
            },
            listenerScope.launch {
                userDoc.collection(RelationSchema.VEHICLES_COLLECTION)
                    .snapshots()
                    .catch { error -> handleListenerError(userId, error, OperationType.LIST, "${userDoc.path}/vehicles") }
                    .collect { snap ->
                        remoteVehicles = snap.toObjects(
                            VehicleRecord::class.java,
                            DocumentSnapshot.ServerTimestampBehavior.ESTIMATE,
                        )
                        publishMergedState(connectionState = resolvedOnlineState(), lastError = null)
                    }
            },
            listenerScope.launch {
                userDoc.collection(RelationSchema.TRIPS_COLLECTION)
                    .orderBy("startedAtMs", Query.Direction.DESCENDING)
                    .limit(MAX_STORED_BUNDLES.toLong())
                    .snapshots()
                    .catch { error -> handleListenerError(userId, error, OperationType.LIST, "${userDoc.path}/trips") }
                    .collect { snap ->
                        remoteTrips = snap.toObjects(
                            TripRecord::class.java,
                            DocumentSnapshot.ServerTimestampBehavior.ESTIMATE,
                        )
                        publishMergedState(connectionState = resolvedOnlineState(), lastError = null)
                    }
            },
            listenerScope.launch {
                userDoc.collection(RelationSchema.SAFETY_EVENTS_COLLECTION)
                    .orderBy("detectedAtMs", Query.Direction.DESCENDING)
                    .limit(MAX_PREVIEW_ROWS.toLong())
                    .snapshots()
                    .catch { error -> handleListenerError(userId, error, OperationType.LIST, "${userDoc.path}/safety_events") }
                    .collect { snap ->
                        remoteEvents = snap.toObjects(
                            SafetyEventRecord::class.java,
                            DocumentSnapshot.ServerTimestampBehavior.ESTIMATE,
                        )
                        publishMergedState(connectionState = resolvedOnlineState(), lastError = null)
                    }
            },
            listenerScope.launch {
                userDoc.collection(RelationSchema.TELEMETRY_FRAMES_COLLECTION)
                    .orderBy("timestampMs", Query.Direction.DESCENDING)
                    .limit(MAX_PREVIEW_ROWS.toLong())
                    .snapshots()
                    .catch { error -> handleListenerError(userId, error, OperationType.LIST, "${userDoc.path}/telemetry_frames") }
                    .collect { snap ->
                        remoteFrames = snap.toObjects(
                            TelemetryFrameRecord::class.java,
                            DocumentSnapshot.ServerTimestampBehavior.ESTIMATE,
                        )
                        publishMergedState(connectionState = resolvedOnlineState(), lastError = null)
                    }
            },
        )
        listenerJobs = jobs

        listenerScope.launch {
            ensureLoaded()
            loadUserResetPreferences(userId)
            maybeAutoResetEvents(userId)
            startAutoResetWatcher(userId)
            registerDeviceNode(deviceId = defaultDeviceId, nodeLabel = defaultDeviceId)
            if (pendingCount() > 0) {
                flushPendingQueue(defaultDeviceId)
            }
        }
    }

    private fun autoResetDurationKey(uid: String) =
        longPreferencesKey("events_auto_reset_ms_${RelationMapper.sanitizeKeySegment(uid, "user")}")

    private fun lastResetAtKey(uid: String) =
        longPreferencesKey("events_last_reset_ms_${RelationMapper.sanitizeKeySegment(uid, "user")}")

    private suspend fun loadUserResetPreferences(uid: String) {
        val prefs = dataStore.data.first()
        val durationMs = prefs[autoResetDurationKey(uid)] ?: 0L
        val interval = EventAutoResetInterval.fromDurationMs(durationMs)
        var lastReset = prefs[lastResetAtKey(uid)] ?: 0L
        if (interval != EventAutoResetInterval.OFF && lastReset <= 0L) {
            lastReset = System.currentTimeMillis()
            dataStore.edit { it[lastResetAtKey(uid)] = lastReset }
        }
        eventsAutoResetInterval = interval
        eventsLastResetAtMs = lastReset
        publishMergedState(
            eventsAutoResetInterval = interval,
            eventsLastResetAtMs = lastReset,
        )
    }

    private fun startAutoResetWatcher(uid: String) {
        autoResetJob?.cancel()
        if (eventsAutoResetInterval == EventAutoResetInterval.OFF) return
        autoResetJob = listenerScope.launch {
            while (isActive && activeUserId == uid && eventsAutoResetInterval != EventAutoResetInterval.OFF) {
                delay(AUTO_RESET_CHECK_INTERVAL_MS)
                if (activeUserId == uid) {
                    maybeAutoResetEvents(uid)
                }
            }
        }
    }

    private suspend fun maybeAutoResetEvents(uid: String) {
        if (shouldAutoResetEvents(eventsAutoResetInterval, eventsLastResetAtMs, System.currentTimeMillis())) {
            resetAllSafetyEvents(targetUid = uid)
        }
    }

    suspend fun setEventsAutoResetInterval(interval: EventAutoResetInterval) {
        val uid = activeUserId ?: currentAuth()?.currentUser?.uid
        val nowMs = System.currentTimeMillis()
        eventsAutoResetInterval = interval
        if (interval != EventAutoResetInterval.OFF) {
            eventsLastResetAtMs = nowMs
        }
        if (!uid.isNullOrBlank()) {
            dataStore.edit { prefs ->
                prefs[autoResetDurationKey(uid)] = interval.durationMs
                if (interval != EventAutoResetInterval.OFF) {
                    prefs[lastResetAtKey(uid)] = nowMs
                }
            }
            startAutoResetWatcher(uid)
        } else {
            autoResetJob?.cancel()
        }
        publishMergedState(
            eventsAutoResetInterval = interval,
            eventsLastResetAtMs = eventsLastResetAtMs,
        )
    }

    suspend fun resetAllSafetyEvents(targetUid: String? = null): Result<Int> {
        ensureLoaded()
        val nowMs = System.currentTimeMillis()
        val uid = targetUid ?: activeUserId ?: currentAuth()?.currentUser?.uid

        publishMergedState(isResettingEvents = true, lastError = null)
        onEventsResetListener?.invoke()

        localBundles = localBundles.map { it.copy(safetyEvents = emptyList()) }
        remoteEvents = emptyList()
        eventsLastResetAtMs = nowMs
        persistBundles(localBundles)
        if (!uid.isNullOrBlank()) {
            dataStore.edit { prefs -> prefs[lastResetAtKey(uid)] = nowMs }
        }
        publishMergedState(
            isResettingEvents = true,
            eventsLastResetAtMs = nowMs,
        )

        if (uid.isNullOrBlank()) {
            publishMergedState(isResettingEvents = false, eventsLastResetAtMs = nowMs)
            return Result.success(0)
        }

        val eventsCol = requireDb()
            .collection(RelationSchema.USERS_COLLECTION)
            .document(uid)
            .collection(RelationSchema.SAFETY_EVENTS_COLLECTION)

        return try {
            val snap = eventsCol.get().await()
            val refs = snap.documents.map { it.reference }
            refs.chunked(MAX_BATCH_OPS).forEach { chunk ->
                val batch = requireDb().batch()
                chunk.forEach { batch.delete(it) }
                batch.commit().await()
            }
            publishMergedState(
                connectionState = resolvedOnlineState(),
                isResettingEvents = false,
                eventsLastResetAtMs = nowMs,
                lastError = null,
            )
            Result.success(refs.size)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.DELETE, eventsCol.path)
            publishMergedState(
                connectionState = if (pendingCount() > 0) CloudConnectionState.OFFLINE_QUEUED else CloudConnectionState.ERROR,
                isResettingEvents = false,
                eventsLastResetAtMs = nowMs,
                lastError = e.localizedMessage ?: "Failed to reset safety events",
            )
            Result.failure(e)
        }
    }

    suspend fun registerDeviceNode(
        deviceId: String,
        nodeLabel: String = deviceId,
    ): Result<Unit> {
        val uid = try {
            requireUserId()
        } catch (e: Exception) {
            return Result.failure(e)
        }
        val safeDeviceId = RelationMapper.sanitizeKeySegment(deviceId, "device")
        val nowMs = System.currentTimeMillis()
        val deviceRef = requireDb()
            .collection(RelationSchema.USERS_COLLECTION)
            .document(uid)
            .collection(RelationSchema.DEVICES_COLLECTION)
            .document(safeDeviceId)

        return try {
            val deviceRecord = DeviceRecord(
                deviceId = safeDeviceId,
                userId = uid,
                nodeLabel = nodeLabel.ifBlank { safeDeviceId }.take(120),
                platform = "android",
                appVersion = BuildConfig.VERSION_NAME,
                lastSeenAtMs = nowMs,
                createdAtMs = nowMs,
            )
            if (deviceRef.get().await().exists()) {
                deviceRef.set(RelationMapper.deviceToUpdateMap(deviceRecord), SetOptions.merge()).await()
            } else {
                deviceRef.set(RelationMapper.deviceToCreateMap(deviceRecord, uid)).await()
            }
            dataStore.edit { prefs -> prefs[KEY_LAST_SYNCED_AT_MS] = nowMs }
            publishMergedState(
                connectionState = resolvedOnlineState(),
                lastSyncedAtMs = nowMs,
                lastError = null,
            )
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, deviceRef.path)
            publishMergedState(
                connectionState = if (pendingCount() > 0) CloudConnectionState.OFFLINE_QUEUED else CloudConnectionState.ERROR,
                lastError = e.localizedMessage ?: "Failed to register device node in Firestore",
            )
            Result.failure(e)
        }
    }

    fun detachListeners() {
        listenerJobs.forEach { it.cancel() }
        listenerJobs = emptyList()
        autoResetJob?.cancel()
        autoResetJob = null
        activeUserId = null
    }

    fun onSignedOut() {
        detachListeners()
        remoteDevices = emptyList()
        remoteVehicles = emptyList()
        remoteTrips = emptyList()
        remoteEvents = emptyList()
        remoteFrames = emptyList()
        eventsAutoResetInterval = EventAutoResetInterval.OFF
        eventsLastResetAtMs = 0L
        publishMergedState(
            connectionState = CloudConnectionState.SIGNED_OUT,
            userId = null,
            userEmail = null,
            isSyncing = false,
            isResettingEvents = false,
            eventsAutoResetInterval = EventAutoResetInterval.OFF,
            eventsLastResetAtMs = 0L,
            lastError = null,
        )
    }

    suspend fun enqueueAndSyncTrip(bundle: TripRelationBundle) {
        val normalized = bundle.copy(syncStatus = CloudSyncStatus.QUEUED)
        localBundles = (listOf(normalized) + localBundles.filterNot { it.trip.tripId == normalized.trip.tripId })
            .take(MAX_STORED_BUNDLES)
        persistBundles(localBundles)
        publishMergedState()

        if (currentAuth()?.currentUser?.uid.isNullOrBlank()) {
            publishMergedState(connectionState = CloudConnectionState.SIGNED_OUT)
            return
        }

        flushPendingQueue()
    }

    suspend fun flushPendingQueue(
        defaultDeviceId: String = TelemetrySnapshot.DEFAULT_DEVICE_ID,
    ): Result<Int> {
        ensureLoaded()
        val uid = try {
            requireUserId()
        } catch (e: Exception) {
            publishMergedState(
                connectionState = CloudConnectionState.SIGNED_OUT,
                lastError = e.message,
            )
            return Result.failure(e)
        }

        val queued = localBundles.filter { it.syncStatus == CloudSyncStatus.QUEUED }
        if (queued.isEmpty()) {
            registerDeviceNode(deviceId = defaultDeviceId, nodeLabel = defaultDeviceId)
            return refreshFromFirestore().map { 0 }
        }

        _state.update { it.copy(isSyncing = true, lastError = null) }
        var syncedCount = 0
        var lastFailure: Throwable? = null
        val updatedList = localBundles.toMutableList()

        for (bundle in queued.asReversed()) {
            val result = syncTripBundle(uid, bundle)
            if (result.isSuccess) {
                syncedCount++
                val idx = updatedList.indexOfFirst { it.trip.tripId == bundle.trip.tripId }
                if (idx >= 0) {
                    updatedList[idx] = bundle.copy(
                        syncStatus = CloudSyncStatus.SYNCED,
                        syncedAtMs = System.currentTimeMillis(),
                    )
                }
            } else {
                lastFailure = result.exceptionOrNull()
                break
            }
        }

        localBundles = updatedList
        val nowMs = System.currentTimeMillis()
        persistBundles(localBundles, if (syncedCount > 0) nowMs else null)

        val newState = when {
            lastFailure != null -> if (pendingCount() > 0) CloudConnectionState.OFFLINE_QUEUED else CloudConnectionState.ERROR
            else -> CloudConnectionState.CONNECTED
        }
        publishMergedState(
            connectionState = newState,
            isSyncing = false,
            lastSyncedAtMs = if (syncedCount > 0) nowMs else _state.value.lastSyncedAtMs,
            lastError = lastFailure?.localizedMessage,
        )

        return if (lastFailure != null) {
            Result.failure(lastFailure)
        } else {
            Result.success(syncedCount)
        }
    }

    suspend fun syncTripBundle(uid: String, bundle: TripRelationBundle): Result<Unit> {
        val basePath = "users/$uid/trips/${bundle.trip.tripId}"
        return try {
            val currentUid = requireUserId()
            check(currentUid == uid) { "Signed-in user changed; refusing cross-user write." }

            val db = requireDb()
            val userDoc = db.collection(RelationSchema.USERS_COLLECTION).document(uid)
            val deviceId = RelationMapper.sanitizeKeySegment(bundle.device.deviceId)
            val tripId = RelationMapper.sanitizeKeySegment(bundle.trip.tripId)
            val vehicle = bundle.vehicle

            val deviceRef = userDoc.collection(RelationSchema.DEVICES_COLLECTION).document(deviceId)
            val vehicleRef = vehicle?.let {
                userDoc.collection(RelationSchema.VEHICLES_COLLECTION)
                    .document(RelationMapper.sanitizeKeySegment(it.vehicleId))
            }
            val tripRef = userDoc.collection(RelationSchema.TRIPS_COLLECTION).document(tripId)

            val deviceExists = deviceRef.get().await().exists()
            val vehicleExists = vehicleRef?.get()?.await()?.exists() ?: false
            val tripExists = tripRef.get().await().exists()

            // Primary atomic WriteBatch ensuring parent PKs and FKs satisfy `existsAfter(...)` rules
            val primaryBatch = db.batch()
            if (deviceExists) {
                primaryBatch.set(deviceRef, RelationMapper.deviceToUpdateMap(bundle.device), SetOptions.merge())
            } else {
                primaryBatch.set(deviceRef, RelationMapper.deviceToCreateMap(bundle.device, uid))
            }

            if (vehicle != null && vehicleRef != null) {
                if (vehicleExists) {
                    primaryBatch.set(vehicleRef, RelationMapper.vehicleToUpdateMap(vehicle), SetOptions.merge())
                } else {
                    primaryBatch.set(vehicleRef, RelationMapper.vehicleToCreateMap(vehicle, uid))
                }
            }

            if (!tripExists) {
                primaryBatch.set(tripRef, RelationMapper.tripToCreateMap(bundle.trip, uid))
            }

            val partition = partitionTripBatch(
                safetyEvents = bundle.safetyEvents,
                telemetryFrames = bundle.telemetryFrames,
            )
            val eventsToWrite = partition.eventsInPrimary
            val framesInPrimary = partition.framesInPrimary
            val framesOverflow = partition.framesOverflow

            eventsToWrite.forEach { ev ->
                val evRef = userDoc.collection(RelationSchema.SAFETY_EVENTS_COLLECTION)
                    .document(RelationMapper.sanitizeKeySegment(ev.eventId))
                primaryBatch.set(evRef, RelationMapper.safetyEventToCreateMap(ev, uid))
            }

            framesInPrimary.forEach { fr ->
                val frRef = userDoc.collection(RelationSchema.TELEMETRY_FRAMES_COLLECTION)
                    .document(RelationMapper.sanitizeKeySegment(fr.frameId))
                primaryBatch.set(frRef, RelationMapper.frameToCreateMap(fr, uid))
            }

            primaryBatch.commit().await()

            // Overflow frames (if any) in a follow-up batch (parent trip & device already exist)
            if (framesOverflow.isNotEmpty()) {
                framesOverflow.chunked(MAX_BATCH_OPS).forEach { chunk ->
                    val extraBatch = db.batch()
                    chunk.forEach { fr ->
                        val frRef = userDoc.collection(RelationSchema.TELEMETRY_FRAMES_COLLECTION)
                            .document(RelationMapper.sanitizeKeySegment(fr.frameId))
                        extraBatch.set(frRef, RelationMapper.frameToCreateMap(fr, uid))
                    }
                    extraBatch.commit().await()
                }
            }

            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, basePath)
            Result.failure(e)
        }
    }

    suspend fun refreshFromFirestore(): Result<Unit> {
        val uid = try {
            requireUserId()
        } catch (e: Exception) {
            publishMergedState(connectionState = CloudConnectionState.SIGNED_OUT, lastError = e.message)
            return Result.failure(e)
        }

        val userDoc = requireDb().collection(RelationSchema.USERS_COLLECTION).document(uid)
        _state.update { it.copy(isSyncing = true, lastError = null) }

        return try {
            val devicesSnap = userDoc.collection(RelationSchema.DEVICES_COLLECTION).get().await()
            val vehiclesSnap = userDoc.collection(RelationSchema.VEHICLES_COLLECTION).get().await()
            val tripsSnap = userDoc.collection(RelationSchema.TRIPS_COLLECTION)
                .orderBy("startedAtMs", Query.Direction.DESCENDING)
                .limit(MAX_STORED_BUNDLES.toLong())
                .get()
                .await()
            val eventsSnap = userDoc.collection(RelationSchema.SAFETY_EVENTS_COLLECTION)
                .orderBy("detectedAtMs", Query.Direction.DESCENDING)
                .limit(MAX_PREVIEW_ROWS.toLong())
                .get()
                .await()
            val framesSnap = userDoc.collection(RelationSchema.TELEMETRY_FRAMES_COLLECTION)
                .orderBy("timestampMs", Query.Direction.DESCENDING)
                .limit(MAX_PREVIEW_ROWS.toLong())
                .get()
                .await()

            remoteDevices = devicesSnap.toObjects(DeviceRecord::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
            remoteVehicles = vehiclesSnap.toObjects(VehicleRecord::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
            remoteTrips = tripsSnap.toObjects(TripRecord::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
            remoteEvents = eventsSnap.toObjects(SafetyEventRecord::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
            remoteFrames = framesSnap.toObjects(TelemetryFrameRecord::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)

            publishMergedState(
                connectionState = resolvedOnlineState(),
                isSyncing = false,
                lastError = null,
            )
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.LIST, userDoc.path)
            publishMergedState(
                connectionState = if (pendingCount() > 0) CloudConnectionState.OFFLINE_QUEUED else CloudConnectionState.ERROR,
                isSyncing = false,
                lastError = e.localizedMessage ?: "Failed to refresh Firestore collections",
            )
            Result.failure(e)
        }
    }

    suspend fun deleteTripCascade(tripId: String): Result<Unit> {
        val localMatch = localBundles.firstOrNull { it.trip.tripId == tripId }
        localBundles = localBundles.filterNot { it.trip.tripId == tripId }
        remoteTrips = remoteTrips.filterNot { it.tripId == tripId }
        remoteEvents = remoteEvents.filterNot { it.tripId == tripId }
        remoteFrames = remoteFrames.filterNot { it.tripId == tripId }
        persistBundles(localBundles)
        publishMergedState()

        val uid = currentAuth()?.currentUser?.uid
        if (uid.isNullOrBlank() || (localMatch != null && localMatch.syncStatus == CloudSyncStatus.QUEUED)) {
            return Result.success(Unit)
        }

        val db = requireDb()
        val userDoc = db.collection(RelationSchema.USERS_COLLECTION).document(uid)
        val safeTripId = RelationMapper.sanitizeKeySegment(tripId)
        val tripPath = "${userDoc.path}/trips/$safeTripId"

        return try {
            val eventsSnap = userDoc.collection(RelationSchema.SAFETY_EVENTS_COLLECTION)
                .whereEqualTo("tripId", safeTripId)
                .get()
                .await()
            val framesSnap = userDoc.collection(RelationSchema.TELEMETRY_FRAMES_COLLECTION)
                .whereEqualTo("tripId", safeTripId)
                .get()
                .await()

            val refsToDelete = buildList {
                eventsSnap.documents.forEach { add(it.reference) }
                framesSnap.documents.forEach { add(it.reference) }
                add(userDoc.collection(RelationSchema.TRIPS_COLLECTION).document(safeTripId))
            }

            refsToDelete.chunked(MAX_BATCH_OPS).forEach { chunk ->
                val batch = db.batch()
                chunk.forEach { batch.delete(it) }
                batch.commit().await()
            }

            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.DELETE, tripPath)
            publishMergedState(
                connectionState = CloudConnectionState.ERROR,
                lastError = e.localizedMessage ?: "Failed to delete trip records",
            )
            Result.failure(e)
        }
    }

    private fun handleListenerError(
        uid: String,
        error: Throwable,
        operationType: OperationType,
        path: String,
    ) {
        val firestoreError = generateSequence(error) { it.cause }
            .filterIsInstance<FirebaseFirestoreException>()
            .firstOrNull()
        if (firestoreError == null && error is CancellationException) throw error
        val exceptionToLog = firestoreError ?: (error as? Exception)
        if (exceptionToLog != null && currentAuth()?.currentUser?.uid == uid) {
            handleFirestoreError(exceptionToLog, operationType, path)
            publishMergedState(
                connectionState = if (pendingCount() > 0) CloudConnectionState.OFFLINE_QUEUED else CloudConnectionState.ERROR,
                lastError = exceptionToLog.localizedMessage ?: "Firestore sync error",
            )
        }
    }

    private fun resolvedOnlineState(): CloudConnectionState =
        if (pendingCount() > 0) CloudConnectionState.OFFLINE_QUEUED else CloudConnectionState.CONNECTED

    private fun pendingCount(): Int =
        localBundles.count { it.syncStatus == CloudSyncStatus.QUEUED }

    private fun publishMergedState(
        connectionState: CloudConnectionState = _state.value.connectionState,
        userId: String? = _state.value.userId,
        userEmail: String? = _state.value.userEmail,
        isSyncing: Boolean = _state.value.isSyncing,
        isResettingEvents: Boolean = _state.value.isResettingEvents,
        lastSyncedAtMs: Long = _state.value.lastSyncedAtMs,
        eventsAutoResetInterval: EventAutoResetInterval = this.eventsAutoResetInterval,
        eventsLastResetAtMs: Long = this.eventsLastResetAtMs,
        lastError: String? = _state.value.lastError,
    ) {
        val devicesById = linkedMapOf<String, DeviceRecord>()
        remoteDevices.forEach { devicesById[it.deviceId] = it }
        localBundles.forEach { b ->
            val prev = devicesById[b.device.deviceId]
            if (prev == null || b.device.lastSeenAtMs >= prev.lastSeenAtMs) {
                devicesById[b.device.deviceId] = b.device
            }
        }

        val vehiclesById = linkedMapOf<String, VehicleRecord>()
        remoteVehicles.forEach { vehiclesById[it.vehicleId] = it }
        localBundles.mapNotNull { it.vehicle }.forEach { v ->
            val prev = vehiclesById[v.vehicleId]
            if (prev == null || v.lastConnectedAtMs >= prev.lastConnectedAtMs) {
                vehiclesById[v.vehicleId] = v
            }
        }

        val allEventsById = linkedMapOf<String, SafetyEventRecord>()
        remoteEvents.forEach { allEventsById[it.eventId] = it }
        localBundles.flatMap { it.safetyEvents }.forEach { allEventsById.putIfAbsent(it.eventId, it) }

        val allFramesById = linkedMapOf<String, TelemetryFrameRecord>()
        remoteFrames.forEach { allFramesById[it.frameId] = it }
        localBundles.flatMap { it.telemetryFrames }.forEach { allFramesById.putIfAbsent(it.frameId, it) }

        val eventsByTrip = allEventsById.values.groupBy { it.tripId }
        val frameCountByTrip = allFramesById.values.groupingBy { it.tripId }.eachCount()

        val joinedTripsById = linkedMapOf<String, TripWithRelations>()
        remoteTrips.forEach { t ->
            joinedTripsById[t.tripId] = TripWithRelations(
                trip = t,
                device = devicesById[t.deviceId],
                vehicle = t.vehicleId?.let { vehiclesById[it] },
                safetyEvents = eventsByTrip[t.tripId].orEmpty().sortedByDescending { it.detectedAtMs },
                telemetryFrameCount = frameCountByTrip[t.tripId] ?: 0,
                syncStatus = CloudSyncStatus.SYNCED,
            )
        }
        localBundles.forEach { bundle ->
            val existing = joinedTripsById[bundle.trip.tripId]
            if (existing == null || bundle.syncStatus == CloudSyncStatus.QUEUED) {
                joinedTripsById[bundle.trip.tripId] = TripWithRelations(
                    trip = bundle.trip,
                    device = bundle.device,
                    vehicle = bundle.vehicle,
                    safetyEvents = bundle.safetyEvents,
                    telemetryFrameCount = maxOf(bundle.telemetryFrames.size, existing?.telemetryFrameCount ?: 0),
                    syncStatus = bundle.syncStatus,
                )
            }
        }

        val sortedTrips = joinedTripsById.values.sortedByDescending { it.trip.startedAtMs }
        val sortedDevices = devicesById.values.sortedByDescending { it.lastSeenAtMs }
        val sortedVehicles = vehiclesById.values.sortedByDescending { it.lastConnectedAtMs }
        val sortedEvents = allEventsById.values.sortedByDescending { it.detectedAtMs }.take(MAX_PREVIEW_ROWS)
        val sortedFrames = allFramesById.values.sortedByDescending { it.timestampMs }.take(MAX_PREVIEW_ROWS)

        _state.value = CloudRelationState(
            connectionState = connectionState,
            userId = userId,
            userEmail = userEmail,
            databaseId = databaseId,
            isSyncing = isSyncing,
            isResettingEvents = isResettingEvents,
            pendingQueueCount = pendingCount(),
            lastSyncedAtMs = lastSyncedAtMs,
            eventsAutoResetInterval = eventsAutoResetInterval,
            eventsLastResetAtMs = eventsLastResetAtMs,
            lastError = lastError,
            counts = CloudCollectionCounts(
                devices = sortedDevices.size.toLong(),
                vehicles = sortedVehicles.size.toLong(),
                trips = sortedTrips.size.toLong(),
                safetyEvents = allEventsById.size.toLong(),
                telemetryFrames = allFramesById.size.toLong(),
            ),
            trips = sortedTrips,
            devices = sortedDevices,
            vehicles = sortedVehicles,
            safetyEvents = sortedEvents,
            recentFrames = sortedFrames,
            schemaEdges = RelationSchema.FOREIGN_KEYS,
        )
    }

    private suspend fun persistBundles(
        bundles: List<TripRelationBundle>,
        syncedAtMs: Long? = null,
    ) {
        val compact = bundles.take(MAX_STORED_BUNDLES).map { bundle ->
            bundle.copy(telemetryFrames = bundle.telemetryFrames.takeLast(MAX_PERSISTED_FRAMES_PER_TRIP))
        }
        val arr = JSONArray()
        compact.forEach { arr.put(RelationJson.bundleToJson(it)) }
        dataStore.edit { prefs ->
            prefs[KEY_LOCAL_BUNDLES_JSON] = arr.toString()
            if (syncedAtMs != null) {
                prefs[KEY_LAST_SYNCED_AT_MS] = syncedAtMs
            }
        }
    }

    private fun parseBundles(raw: String?): List<TripRelationBundle> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            buildList(arr.length()) {
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    add(RelationJson.bundleFromJson(obj))
                }
            }
        }.getOrDefault(emptyList())
    }

    internal data class TripBatchPartition(
        val eventsInPrimary: List<SafetyEventRecord>,
        val framesInPrimary: List<TelemetryFrameRecord>,
        val framesOverflow: List<TelemetryFrameRecord>,
    )

    internal companion object {
        const val MAX_BATCH_OPS = 450
        const val MAX_EVENTS_PER_BUNDLE = 150
        const val MAX_FRAMES_PER_BUNDLE = 300
        const val MAX_STORED_BUNDLES = 30
        const val MAX_PERSISTED_FRAMES_PER_TRIP = 60
        const val MAX_PREVIEW_ROWS = 50
        const val AUTO_RESET_CHECK_INTERVAL_MS = 60_000L
        val KEY_LOCAL_BUNDLES_JSON = stringPreferencesKey("local_bundles_json")
        val KEY_LAST_SYNCED_AT_MS = longPreferencesKey("last_synced_at_ms")

        fun shouldAutoResetEvents(
            interval: EventAutoResetInterval,
            lastResetAtMs: Long,
            nowMs: Long,
        ): Boolean {
            if (interval == EventAutoResetInterval.OFF || interval.durationMs <= 0L) return false
            if (lastResetAtMs <= 0L) return false
            return (nowMs - lastResetAtMs) >= interval.durationMs
        }

        fun partitionTripBatch(
            safetyEvents: List<SafetyEventRecord>,
            telemetryFrames: List<TelemetryFrameRecord>,
        ): TripBatchPartition {
            val eventsToWrite = safetyEvents.take(MAX_EVENTS_PER_BUNDLE)
            val framesToWrite = telemetryFrames.take(MAX_FRAMES_PER_BUNDLE)
            val remainingSlots = (MAX_BATCH_OPS - 3 - eventsToWrite.size).coerceAtLeast(0)
            return TripBatchPartition(
                eventsInPrimary = eventsToWrite,
                framesInPrimary = framesToWrite.take(remainingSlots),
                framesOverflow = framesToWrite.drop(remainingSlots),
            )
        }
    }
}
