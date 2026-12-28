package com.example

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

class TelemetrySessionController private constructor(context: Context) {

    private val appContext = context.applicationContext
    private val controllerScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    val appContainer = RoadEyeAppContainer(appContext)
    val preferencesRepository = appContainer.preferencesRepository
    val stateHolder = TelemetryStateHolder()
    val audioManager = AudioTelemetryManager(appContext, stateHolder)
    val sensorManager = SensorTelemetryManager(
        context = appContext,
        stateHolder = stateHolder,
        audioTelemetryManager = audioManager,
    )
    val deviceDiagnosticsManager = DeviceDiagnosticsManager(appContext, stateHolder)
    val obd2Manager = Obd2BluetoothManager(appContext, stateHolder)
    val sessionRecorder = SessionRecorder(appContext)
    val tripStatisticsService = TripStatisticsService()
    val tripExportRepository = TripStatisticsExportRepository(appContext)
    val cloudRelationRepository = FirestoreRelationRepository(appContext)
    val liveIslandMapper = LiveIslandStateMapper()
    val liveIslandNotificationManager = LiveIslandNotificationManager(appContext)
    val voiceAlerter = SafetyVoiceAlerter(appContext)
    val eventDeduplicator = SafetyEventDeduplicator()
    val communityHazardRepository = CommunityHazardRepository(appContext, voiceAlerter)
    val onDeviceMlManager = OnDeviceMlManager(appContext)
    val udpStreamer = UdpTelemetryStreamer(
        context = appContext,
        stateHolder = stateHolder,
        sessionRecorder = sessionRecorder,
        onSnapshotSampled = { snapshot, sampleTimeMs ->
            tripStatisticsService.recordSnapshot(snapshot, sampleTimeMs)
            recordRelationalFrameIfDue(snapshot, sampleTimeMs)
        },
    )

    private val _isCalibrating = MutableStateFlow(false)
    val isCalibrating: StateFlow<Boolean> = _isCalibrating.asStateFlow()

    private val _liveIslandState = MutableStateFlow(LiveIslandState())
    val liveIslandState: StateFlow<LiveIslandState> = _liveIslandState.asStateFlow()

    private val _liveIslandCapabilities = MutableStateFlow(
        liveIslandNotificationManager.inspectCapabilities(),
    )
    val liveIslandCapabilities: StateFlow<LiveIslandCapabilities> =
        _liveIslandCapabilities.asStateFlow()

    private val liveIslandRefreshSignal = MutableStateFlow(0L)

    @Volatile
    private var userDismissedSessionNotification = false

    @Volatile
    private var foregroundServiceError: String? = null

    @Volatile
    private var isSensorsActive = false

    @Volatile
    private var acousticSensingEnabled = true

    @Volatile
    private var recordingStatsJob: Job? = null

    @Volatile
    private var activeCheckpointJob: Job? = null

    private val relationLock = Any()
    private val activeSafetyEvents = linkedMapOf<String, SafetyEventRecord>()
    private val activeTelemetryFrames = mutableListOf<TelemetryFrameRecord>()
    private var lastFrameCaptureMs: Long = 0L
    private var activeRelationalDeviceId: String = TelemetrySnapshot.DEFAULT_DEVICE_ID
    private var activeRelationalStartMs: Long = 0L
    @Volatile
    private var lastKnownObdName: String = ""
    @Volatile
    private var lastKnownObdAddress: String = ""

    init {
        stateHolder.updateAudioAvailability(audioManager.hasAudioPermission())
        controllerScope.launch {
            val exportState = tripExportRepository.exportStateFlow.first()
            tripStatisticsService.restoreLastCompletedSummary(exportState.latestSummary)
        }
        cloudRelationRepository.onEventsResetListener = {
            synchronized(relationLock) {
                activeSafetyEvents.clear()
                eventDeduplicator.reset()
            }
            voiceAlerter.resetCooldowns()
        }
        onDeviceMlManager.onHazardDetected = { surfaceLabel, confidence, anomalyScore, snapshot, detectedAtMs ->
            communityHazardRepository.reportFromMlDetection(
                surfaceLabel = surfaceLabel,
                confidence = confidence,
                anomalyScore = anomalyScore,
                snapshot = snapshot,
                detectedAtMs = detectedAtMs,
            )
        }
        controllerScope.launch {
            cloudRelationRepository.loadPersistedState()
            runCatching { appContainer.offlineSyncRepository.recoverStaleSyncing() }
            runCatching { recoverInterruptedTripIfAny() }
        }
        controllerScope.launch {
            preferencesRepository.settingsFlow.collect { settings ->
                acousticSensingEnabled = settings.acousticSensingEnabled
                voiceAlerter.configureVoice(
                    potholesEnabled = settings.voicePotholesEnabled,
                    brakingEnabled = settings.voiceBrakingEnabled,
                    hardwareEnabled = settings.voiceHardwareEnabled,
                    communityEnabled = settings.voiceCommunityEnabled,
                    speechRate = settings.voiceSpeechRate,
                )
                voiceAlerter.setEnabled(settings.voiceAlertsEnabled)
                communityHazardRepository.configure(
                    enabled = settings.communityAlertsEnabled,
                    alertRadiusM = settings.communityAlertRadiusM,
                    autoReportMlHazards = settings.autoReportMlHazards,
                )
                onDeviceMlManager.setEnabled(settings.onDeviceMlEnabled)
                lastKnownObdName = settings.lastObdDeviceName
                lastKnownObdAddress = settings.lastObdDeviceAddress
                sensorManager.setCalibrationOffsets(
                    accelBiasX = settings.accelBiasX,
                    accelBiasY = settings.accelBiasY,
                    gyroBiasX = settings.gyroBiasX,
                    gyroBiasY = settings.gyroBiasY,
                    gyroBiasZ = settings.gyroBiasZ,
                )
                obd2Manager.configure(
                    autoReconnect = settings.autoReconnectObd,
                    pollDelayMs = settings.obdPollDelayMs,
                )
                stateHolder.setMetadata(
                    deviceId = settings.deviceId,
                    streamHz = settings.streamRateHz,
                    thermalStatus = udpStreamer.status.value.thermalStatus,
                )
                syncAudioCaptureState()
            }
        }
        controllerScope.launch(Dispatchers.Default) {
            val stalenessTicker = flow {
                emit(0L)
                while (true) {
                    delay(1_000L)
                    emit(System.currentTimeMillis())
                }
            }
            combine(
                stateHolder.stateFlow,
                udpStreamer.status,
                sessionRecorder.status,
                stalenessTicker,
                liveIslandRefreshSignal,
            ) { snapshot, streamer, recording, _, _ ->
                liveIslandMapper.map(
                    snapshot = snapshot,
                    streamerStatus = streamer,
                    recordingStatus = recording,
                    hardware = currentHardwareSnapshot(),
                    lastTelemetryUpdateMs = stateHolder.lastUpdatedAtMs(),
                    nowMs = System.currentTimeMillis(),
                )
            }.collect { mapped ->
                _liveIslandState.value = mapped
                val latestSnapshot = stateHolder.snapshot()
                onDeviceMlManager.onTelemetrySnapshot(latestSnapshot)
                communityHazardRepository.onTelemetrySnapshot(latestSnapshot)
                if (mapped.isActive && mapped.safetyEvent !is SafetyEvent.None) {
                    recordRelationalSafetyEvent(mapped.safetyEvent, latestSnapshot)
                    communityHazardRepository.reportFromSafetyEvent(mapped.safetyEvent, latestSnapshot)
                    voiceAlerter.announceIfDue(mapped.safetyEvent)
                }
            }
        }
    }

    private fun currentHardwareSnapshot(): HardwarePermissionsState {
        return runCatching {
            HardwarePermissionsState(
                isBluetoothSupported = obd2Manager.isBluetoothSupported(),
                isBluetoothEnabled = obd2Manager.isBluetoothEnabled(),
                hasBluetoothPermission = obd2Manager.hasConnectPermission(),
                hasLocationPermission = sensorManager.hasLocationPermission(),
                hasAudioPermission = audioManager.hasAudioPermission(),
                hasNotificationPermission = liveIslandNotificationManager.hasNotificationPermission(),
            )
        }.getOrDefault(HardwarePermissionsState())
    }

    fun startSensors() {
        isSensorsActive = true
        sensorManager.start()
        deviceDiagnosticsManager.start()
        onDeviceMlManager.start()
        syncAudioCaptureState()
        refreshLiveIslandCapabilities()
    }

    fun stopSensors() {
        if (!udpStreamer.status.value.isStreaming) {
            isSensorsActive = false
            sensorManager.stop()
            audioManager.stop()
            deviceDiagnosticsManager.stop()
        }
    }

    fun onPermissionsUpdated() {
        sensorManager.startLocationUpdates()
        syncAudioCaptureState()
        refreshLiveIslandCapabilities()
        liveIslandRefreshSignal.value = System.currentTimeMillis()
    }

    fun refreshLiveIslandCapabilities() {
        _liveIslandCapabilities.value = liveIslandNotificationManager.inspectCapabilities(
            userDismissed = userDismissedSessionNotification,
            serviceError = foregroundServiceError,
        )
    }

    fun acknowledgeLiveIslandAlert() {
        liveIslandMapper.acknowledgeActiveAlert()
        liveIslandNotificationManager.cancelSafetyAlert()
        liveIslandRefreshSignal.value = System.currentTimeMillis()
    }

    fun resetMlBaseline() {
        onDeviceMlManager.resetBaseline()
    }

    fun runMlEvaluation() {
        onDeviceMlManager.runSelfEvaluation()
    }

    fun previewVoiceAlert(): Boolean {
        controllerScope.launch {
            preferencesRepository.setVoiceAlertsEnabled(true)
        }
        return voiceAlerter.speakPreview()
    }

    fun reportCommunityHazardNow(hazardType: String) {
        val gps = stateHolder.snapshot().sensors.gps
        val severity = if (hazardType == CommunityHazardRecord.HAZARD_COLLISION) {
            LiveIslandSeverity.CRITICAL.name
        } else {
            LiveIslandSeverity.WARNING.name
        }
        controllerScope.launch {
            communityHazardRepository.reportOrConfirmHazard(
                hazardType = hazardType,
                severity = severity,
                lat = gps.lat,
                lng = gps.lng,
            )
        }
    }

    fun onLiveIslandNotificationDismissed() {
        userDismissedSessionNotification = true
        refreshLiveIslandCapabilities()
    }

    fun resetLiveIslandDismissal() {
        userDismissedSessionNotification = false
        refreshLiveIslandCapabilities()
    }

    fun isLiveIslandNotificationDismissed(): Boolean = userDismissedSessionNotification

    fun reportForegroundServiceError(message: String?) {
        foregroundServiceError = message
        refreshLiveIslandCapabilities()
    }

    fun currentLiveIslandStateForService(
        fallbackEndpoint: String?,
        fallbackRateHz: Int,
    ): LiveIslandState {
        val current = _liveIslandState.value
        if (current.isActive) return current
        val streamer = udpStreamer.status.value.let { existing ->
            if (existing.isStreaming) {
                existing
            } else {
                existing.copy(
                    isStreaming = true,
                    effectiveHz = fallbackRateHz.coerceAtLeast(1),
                    targetEndpoint = fallbackEndpoint.orEmpty(),
                )
            }
        }
        return liveIslandMapper.map(
            snapshot = stateHolder.snapshot(),
            streamerStatus = streamer,
            recordingStatus = sessionRecorder.status.value,
            hardware = currentHardwareSnapshot(),
            lastTelemetryUpdateMs = stateHolder.lastUpdatedAtMs(),
            nowMs = System.currentTimeMillis(),
        )
    }

    private fun syncAudioCaptureState() {
        val permitted = audioManager.hasAudioPermission()
        stateHolder.updateAudioAvailability(permitted)
        if (isSensorsActive && acousticSensingEnabled && permitted) {
            audioManager.start()
        } else {
            audioManager.stop()
        }
    }

    fun startStreaming(targetIp: String, targetPort: Int, deviceId: String, rateHz: Int) {
        recordingStatsJob?.cancel()
        recordingStatsJob = null
        userDismissedSessionNotification = false
        foregroundServiceError = null
        liveIslandMapper.resetSession()
        val startMs = System.currentTimeMillis()
        beginRelationalSession(deviceId, startMs)
        tripStatisticsService.startSession(
            sessionId = deviceId,
            sessionLabel = "UDP ${rateHz}Hz → $targetIp:$targetPort",
            startTimeMs = startMs,
        )
        startCheckpointLoop()
        sensorManager.setHighRateMode(rateHz >= 50)
        startSensors()
        udpStreamer.start(
            targetIp = targetIp,
            targetPort = targetPort,
            deviceId = deviceId,
            rateHz = rateHz,
        )
        val serviceError = TelemetryForegroundService.start(
            context = appContext,
            endpoint = "$targetIp:$targetPort",
            rateHz = rateHz,
        )
        reportForegroundServiceError(serviceError)
        liveIslandRefreshSignal.value = System.currentTimeMillis()
    }

    fun stopStreaming() {
        stopStreamingInternal(stopService = true)
    }

    internal fun stopStreamingFromService() {
        stopStreamingInternal(stopService = false)
    }

    private fun stopStreamingInternal(stopService: Boolean) {
        udpStreamer.stop()
        sensorManager.setHighRateMode(false)
        liveIslandNotificationManager.cancelSafetyAlert()
        if (stopService) {
            TelemetryForegroundService.stop(appContext)
        }
        if (tripStatisticsService.isSessionActive.value) {
            stopCheckpointLoop()
            val summary = tripStatisticsService.endSession()
            val bundle = finalizeRelationalBundle(summary)
            controllerScope.launch {
                tripExportRepository.saveCompletedSession(summary)
                persistAndSyncTripBundle(bundle)
            }
        }
        userDismissedSessionNotification = false
        refreshLiveIslandCapabilities()
        liveIslandRefreshSignal.value = System.currentTimeMillis()
    }

    fun connectObd2(device: PairedBluetoothDevice) {
        controllerScope.launch {
            preferencesRepository.setLastObdDevice(device.name, device.address)
        }
        obd2Manager.connectAndPoll(
            deviceAddress = device.address,
            deviceName = device.name,
        )
    }

    fun quickConnectLastObd2() {
        controllerScope.launch {
            val settings = preferencesRepository.settingsFlow.first()
            if (settings.lastObdDeviceAddress.isNotBlank()) {
                obd2Manager.connectAndPoll(
                    deviceAddress = settings.lastObdDeviceAddress,
                    deviceName = settings.lastObdDeviceName.ifBlank { "ELM327 Adapter" },
                )
            }
        }
    }

    fun disconnectObd2() {
        obd2Manager.disconnect(clearSelectedDevice = false)
    }

    fun scanDtcs() {
        obd2Manager.requestDtcScan()
    }

    fun toggleRecording() {
        if (sessionRecorder.status.value.isRecording) {
            sessionRecorder.stopSession()
            recordingStatsJob?.cancel()
            recordingStatsJob = null
            if (!udpStreamer.status.value.isStreaming && tripStatisticsService.isSessionActive.value) {
                stopCheckpointLoop()
                val summary = tripStatisticsService.endSession()
                val bundle = finalizeRelationalBundle(summary)
                controllerScope.launch {
                    tripExportRepository.saveCompletedSession(summary)
                    persistAndSyncTripBundle(bundle)
                }
            }
        } else {
            sessionRecorder.startNewSession()
            if (!udpStreamer.status.value.isStreaming && !tripStatisticsService.isSessionActive.value) {
                val deviceId = stateHolder.stateFlow.value.deviceId
                val startMs = System.currentTimeMillis()
                beginRelationalSession(deviceId, startMs)
                tripStatisticsService.startSession(
                    sessionId = deviceId,
                    sessionLabel = "Local JSONL Recording",
                    startTimeMs = startMs,
                )
                startCheckpointLoop()
                recordingStatsJob?.cancel()
                recordingStatsJob = controllerScope.launch {
                    while (isActive && sessionRecorder.status.value.isRecording && !udpStreamer.status.value.isStreaming) {
                        val snap = stateHolder.snapshot()
                        val nowMs = System.currentTimeMillis()
                        tripStatisticsService.recordSnapshot(snap, nowMs)
                        recordRelationalFrameIfDue(snap, nowMs)
                        delay(100L)
                    }
                }
            }
        }
        liveIslandRefreshSignal.value = System.currentTimeMillis()
    }

    fun bindCloudUser(uid: String, email: String?) {
        communityHazardRepository.bindUser(uid)
        controllerScope.launch {
            val deviceId = runCatching { preferencesRepository.settingsFlow.first().deviceId }
                .getOrDefault(stateHolder.stateFlow.value.deviceId)
                .ifBlank { TelemetrySnapshot.DEFAULT_DEVICE_ID }
            cloudRelationRepository.bindUser(uid, email, deviceId)
        }
    }

    fun onCloudSignOut() {
        cloudRelationRepository.onSignedOut()
        communityHazardRepository.onSignedOut()
        voiceAlerter.resetCooldowns()
    }

    fun syncCloudQueue() {
        controllerScope.launch {
            runCatching { appContainer.offlineSyncRepository.recoverStaleSyncing() }
            val deviceId = runCatching { preferencesRepository.settingsFlow.first().deviceId }
                .getOrDefault(stateHolder.stateFlow.value.deviceId)
                .ifBlank { TelemetrySnapshot.DEFAULT_DEVICE_ID }
            val result = cloudRelationRepository.flushPendingQueue(deviceId)
            if (result.isSuccess) {
                reconcileSyncedTripsToRoom()
            }
        }
    }

    fun refreshCloudRelations() {
        controllerScope.launch {
            cloudRelationRepository.refreshFromFirestore()
        }
    }

    fun deleteCloudTrip(tripId: String) {
        controllerScope.launch {
            cloudRelationRepository.deleteTripCascade(tripId)
        }
    }

    fun resetCloudSafetyEvents() {
        controllerScope.launch {
            cloudRelationRepository.resetAllSafetyEvents()
        }
    }

    fun setEventsAutoResetInterval(interval: EventAutoResetInterval) {
        controllerScope.launch {
            cloudRelationRepository.setEventsAutoResetInterval(interval)
        }
    }

    private fun beginRelationalSession(deviceId: String, startMs: Long) {
        synchronized(relationLock) {
            activeRelationalDeviceId = RelationMapper.sanitizeKeySegment(deviceId)
            activeRelationalStartMs = startMs
            activeSafetyEvents.clear()
            activeTelemetryFrames.clear()
            eventDeduplicator.reset()
            lastFrameCaptureMs = 0L
        }
        voiceAlerter.resetCooldowns()
    }

    private fun recordRelationalSafetyEvent(event: SafetyEvent, snapshot: TelemetrySnapshot) {
        synchronized(relationLock) {
            if (activeSafetyEvents.size >= MAX_SESSION_EVENTS) return
            if (!eventDeduplicator.shouldRecord(event)) return
            val provisionalTripId = "trip_${activeRelationalDeviceId}_${activeRelationalStartMs}"
            val record = RelationMapper.toSafetyEventRecord(
                tripId = provisionalTripId,
                deviceId = activeRelationalDeviceId,
                event = event,
                snapshot = snapshot,
            ) ?: return
            activeSafetyEvents.putIfAbsent(record.eventId, record)
        }
    }

    private fun recordRelationalFrameIfDue(snapshot: TelemetrySnapshot, sampleTimeMs: Long) {
        synchronized(relationLock) {
            if (activeTelemetryFrames.size >= MAX_SESSION_FRAMES) return
            if (lastFrameCaptureMs > 0L && (sampleTimeMs - lastFrameCaptureMs) < RELATIONAL_FRAME_INTERVAL_MS) {
                return
            }
            lastFrameCaptureMs = sampleTimeMs
            val provisionalTripId = "trip_${activeRelationalDeviceId}_${activeRelationalStartMs}"
            activeTelemetryFrames.add(
                RelationMapper.toTelemetryFrameRecord(
                    tripId = provisionalTripId,
                    deviceId = activeRelationalDeviceId,
                    snapshot = snapshot,
                    timestampMs = sampleTimeMs,
                ),
            )
        }
    }

    private fun finalizeRelationalBundle(summary: TripStatisticsSummary): TripRelationBundle {
        val (events, frames) = synchronized(relationLock) {
            val evCopy = activeSafetyEvents.values.toList()
            val frCopy = activeTelemetryFrames.toList()
            activeSafetyEvents.clear()
            activeTelemetryFrames.clear()
            lastFrameCaptureMs = 0L
            evCopy to frCopy
        }
        return RelationMapper.buildTripBundle(
            summary = summary,
            obd2State = stateHolder.snapshot().obd2,
            lastKnownObdName = lastKnownObdName,
            lastKnownObdAddress = lastKnownObdAddress,
            safetyEvents = events,
            telemetryFrames = frames,
            nodeLabel = summary.sessionId,
        )
    }

    fun dismissTripSummary() {
        tripStatisticsService.dismissSummary()
    }

    fun reopenLastTripSummary() {
        tripStatisticsService.reopenLastSummary()
    }

    suspend fun exportTripStatsToJson(
        summary: TripStatisticsSummary? = null,
    ): TripJsonExportResult? {
        val target = summary ?: tripStatisticsService.lastCompletedSummary.value
        if (target != null) {
            tripExportRepository.saveCompletedSession(target)
        }
        return tripExportRepository.exportSummaryToJsonFile(target)
    }

    suspend fun exportAllSavedTripsToJson(): TripJsonExportResult? {
        return tripExportRepository.exportAllSavedSessionsToJsonFile()
    }

    suspend fun exportTripStatsToCsv(
        summary: TripStatisticsSummary? = null,
    ): TripJsonExportResult? {
        val target = summary ?: tripStatisticsService.lastCompletedSummary.value
        if (target != null) {
            tripExportRepository.saveCompletedSession(target)
        }
        return tripExportRepository.exportSummaryToCsvFile(target)
    }

    suspend fun exportAllSavedTripsToCsv(): TripJsonExportResult? {
        return tripExportRepository.exportAllSavedSessionsToCsvFile()
    }

    private fun startCheckpointLoop() {
        activeCheckpointJob?.cancel()
        activeCheckpointJob = controllerScope.launch(Dispatchers.IO) {
            while (isActive && tripStatisticsService.isSessionActive.value) {
                saveActiveTripCheckpoint()
                delay(CHECKPOINT_INTERVAL_MS)
            }
        }
    }

    private fun stopCheckpointLoop() {
        activeCheckpointJob?.cancel()
        activeCheckpointJob = null
    }

    private suspend fun saveActiveTripCheckpoint() {
        val summary = tripStatisticsService.snapshotCurrentSummary() ?: return
        val (tripId, deviceId, events, frames) = synchronized(relationLock) {
            val safeDev = activeRelationalDeviceId.ifBlank { TelemetrySnapshot.DEFAULT_DEVICE_ID }
            val id = "trip_${safeDev}_${activeRelationalStartMs}"
            CheckpointTuple(
                tripId = id,
                deviceId = safeDev,
                events = activeSafetyEvents.values.toList(),
                frames = activeTelemetryFrames.toList(),
            )
        }
        runCatching {
            appContainer.tripRecoveryRepository.saveCheckpoint(
                tripId = tripId,
                deviceId = deviceId,
                summary = summary,
                safetyEvents = events,
                telemetryFrames = frames,
            )
        }
    }

    private suspend fun persistAndSyncTripBundle(bundle: TripRelationBundle) {
        val uid = cloudRelationRepository.state.value.userId.orEmpty()
        val payloadJson = RelationJson.bundleToJson(bundle).toString()
        val enqueued = runCatching {
            appContainer.offlineSyncRepository.enqueueTrip(
                tripId = bundle.trip.tripId,
                userId = uid,
                deviceId = bundle.device.deviceId,
                payloadJson = payloadJson,
            )
        }.getOrDefault(true)
        runCatching { appContainer.tripRecoveryRepository.clearCheckpoint(bundle.trip.tripId) }
        if (enqueued) {
            cloudRelationRepository.enqueueAndSyncTrip(bundle)
            reconcileSyncedTripsToRoom()
        }
    }

    private suspend fun recoverInterruptedTripIfAny() {
        val recovered = appContainer.tripRecoveryRepository.loadInterruptedTrip() ?: return
        val alreadySynced = runCatching {
            appContainer.offlineSyncRepository.isAlreadySynced(recovered.tripId)
        }.getOrDefault(false)
        if (!alreadySynced) {
            val bundle = RelationMapper.buildTripBundle(
                summary = recovered.summary,
                obd2State = Obd2State(),
                lastKnownObdName = "",
                lastKnownObdAddress = "",
                safetyEvents = recovered.safetyEvents,
                telemetryFrames = recovered.telemetryFrames,
                nodeLabel = recovered.summary.sessionId,
            )
            val fixedTrip = bundle.trip.copy(tripId = recovered.tripId)
            val fixedBundle = bundle.copy(trip = fixedTrip)
            tripExportRepository.saveCompletedSession(recovered.summary)
            tripStatisticsService.restoreLastCompletedSummary(recovered.summary)
            val uid = cloudRelationRepository.state.value.userId.orEmpty()
            appContainer.offlineSyncRepository.enqueueTrip(
                tripId = fixedTrip.tripId,
                userId = uid,
                deviceId = fixedBundle.device.deviceId,
                payloadJson = RelationJson.bundleToJson(fixedBundle).toString(),
            )
            cloudRelationRepository.enqueueAndSyncTrip(fixedBundle)
            reconcileSyncedTripsToRoom()
        }
        appContainer.tripRecoveryRepository.clearCheckpoint(recovered.tripId)
    }

    private suspend fun reconcileSyncedTripsToRoom() {
        val syncedTripIds = cloudRelationRepository.state.value.trips
            .filter { it.syncStatus == CloudSyncStatus.SYNCED }
            .map { it.trip.tripId }
        for (id in syncedTripIds) {
            runCatching { appContainer.offlineSyncRepository.markSynced(id) }
        }
    }

    private data class CheckpointTuple(
        val tripId: String,
        val deviceId: String,
        val events: List<SafetyEventRecord>,
        val frames: List<TelemetryFrameRecord>,
    )

    fun getLatestRecordingShareUri(): Uri? = sessionRecorder.getLatestShareUri()

    fun calibrateImuZero() {
        if (_isCalibrating.value) return
        _isCalibrating.value = true
        controllerScope.launch {
            sensorManager.setHighRateMode(true)
            sensorManager.startImuSensors()
            sensorManager.beginCalibrationSampleWindow()
            delay(1000L)
            val result = sensorManager.finishCalibrationSampleWindow()
            preferencesRepository.setCalibrationOffsets(
                accelBiasX = result.accelBiasX,
                accelBiasY = result.accelBiasY,
                gyroBiasX = result.gyroBiasX,
                gyroBiasY = result.gyroBiasY,
                gyroBiasZ = result.gyroBiasZ,
            )
            if (!udpStreamer.status.value.isStreaming) {
                sensorManager.setHighRateMode(false)
            }
            _isCalibrating.value = false
        }
    }

    fun resetImuCalibration() {
        controllerScope.launch {
            sensorManager.setCalibrationOffsets(0f, 0f, 0f, 0f, 0f)
            preferencesRepository.setCalibrationOffsets(0f, 0f, 0f, 0f, 0f)
        }
    }

    companion object {
        private const val RELATIONAL_FRAME_INTERVAL_MS = 1_000L
        private const val CHECKPOINT_INTERVAL_MS = 5_000L
        private const val MAX_SESSION_FRAMES = 300
        private const val MAX_SESSION_EVENTS = 200

        @Volatile
        private var instance: TelemetrySessionController? = null

        fun getInstance(context: Context): TelemetrySessionController {
            return instance ?: synchronized(this) {
                instance ?: TelemetrySessionController(context).also { instance = it }
            }
        }
    }
}
