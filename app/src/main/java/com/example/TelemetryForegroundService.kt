package com.example

import android.app.ForegroundServiceStartNotAllowedException
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Foreground service keeping RoadEye Nexus telemetry active in the background while driving
 * real-time Android Live Updates / ongoing notifications via [LiveIslandNotificationManager].
 */
class TelemetryForegroundService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var notificationSyncJob: Job? = null

    @Volatile
    private var lastPostedAtMs: Long = 0L

    @Volatile
    private var lastPostedRenderKey: RenderKey? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val controller = TelemetrySessionController.getInstance(applicationContext)
        val notificationManager = controller.liveIslandNotificationManager

        return when (intent?.action) {
            ACTION_STOP -> {
                notificationSyncJob?.cancel()
                notificationSyncJob = null
                notificationManager.cancelSafetyAlert()
                controller.stopStreamingFromService()
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                START_NOT_STICKY
            }

            ACTION_ACKNOWLEDGE_ALERT -> {
                controller.acknowledgeLiveIslandAlert()
                notificationManager.cancelSafetyAlert()
                pushNotificationNow(controller, force = true)
                START_STICKY
            }

            ACTION_TOGGLE_RECORDING -> {
                controller.toggleRecording()
                pushNotificationNow(controller, force = true)
                START_STICKY
            }

            ACTION_USER_DISMISSED -> {
                controller.onLiveIslandNotificationDismissed()
                START_STICKY
            }

            ACTION_START, null -> {
                controller.resetLiveIslandDismissal()
                controller.reportForegroundServiceError(null)
                val initialState = controller.currentLiveIslandStateForService(
                    fallbackEndpoint = intent?.getStringExtra(EXTRA_ENDPOINT),
                    fallbackRateHz = intent?.getIntExtra(EXTRA_RATE_HZ, 20) ?: 20,
                )
                val notification = notificationManager.buildLiveIslandNotification(initialState)
                controller.refreshLiveIslandCapabilities()
                try {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        startForeground(
                            LiveIslandNotificationManager.LIVE_ISLAND_NOTIFICATION_ID,
                            notification,
                            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
                        )
                    } else {
                        startForeground(
                            LiveIslandNotificationManager.LIVE_ISLAND_NOTIFICATION_ID,
                            notification,
                        )
                    }
                    lastPostedAtMs = System.currentTimeMillis()
                    lastPostedRenderKey = RenderKey.from(initialState)
                    startLiveNotificationSync(controller)
                    START_STICKY
                } catch (e: Exception) {
                    controller.reportForegroundServiceError(
                        e.message ?: "Foreground service restricted by system",
                    )
                    stopSelf()
                    START_NOT_STICKY
                }
            }

            else -> START_NOT_STICKY
        }
    }

    private fun startLiveNotificationSync(controller: TelemetrySessionController) {
        if (notificationSyncJob?.isActive == true) return
        notificationSyncJob = serviceScope.launch {
            controller.liveIslandState.collect { state ->
                val nowMs = System.currentTimeMillis()
                val renderKey = RenderKey.from(state)
                val previousKey = lastPostedRenderKey
                val isSafetyTransition = state.hasActiveSafetyAlert &&
                    (previousKey == null || previousKey.safetyEventKey != renderKey.safetyEventKey)
                val isSeverityEscalation = previousKey != null &&
                    state.severity.ordinal > previousKey.severity.ordinal
                val elapsedMs = nowMs - lastPostedAtMs

                val shouldUpdate = when {
                    renderKey == previousKey -> false
                    isSafetyTransition || isSeverityEscalation -> elapsedMs >= SAFETY_DEBOUNCE_MS
                    else -> elapsedMs >= REGULAR_UPDATE_INTERVAL_MS
                }

                if (shouldUpdate) {
                    val posted = controller.liveIslandNotificationManager.postLiveIslandUpdate(
                        state = state,
                        userDismissed = controller.isLiveIslandNotificationDismissed(),
                    )
                    if (posted) {
                        lastPostedAtMs = nowMs
                        lastPostedRenderKey = renderKey
                    }
                    if (isSafetyTransition) {
                        controller.liveIslandNotificationManager.postSafetyAlertIfNeeded(state, nowMs)
                    }
                    if (!state.hasActiveSafetyAlert) {
                        controller.liveIslandNotificationManager.cancelSafetyAlert()
                    }
                }
            }
        }
    }

    private fun pushNotificationNow(controller: TelemetrySessionController, force: Boolean) {
        val state = controller.liveIslandState.value
        val renderKey = RenderKey.from(state)
        if (!force && renderKey == lastPostedRenderKey) return
        val posted = controller.liveIslandNotificationManager.postLiveIslandUpdate(
            state = state,
            userDismissed = controller.isLiveIslandNotificationDismissed(),
        )
        if (posted) {
            lastPostedAtMs = System.currentTimeMillis()
            lastPostedRenderKey = renderKey
        }
    }

    override fun onDestroy() {
        notificationSyncJob?.cancel()
        notificationSyncJob = null
        serviceScope.cancel()
        super.onDestroy()
    }

    private data class RenderKey(
        val title: String,
        val subtitle: String,
        val chipText: String,
        val roadScore: Int,
        val isRecording: Boolean,
        val severity: LiveIslandSeverity,
        val safetyEventKey: String,
    ) {
        companion object {
            fun from(state: LiveIslandState): RenderKey {
                val eventKey = when (val event = state.safetyEvent) {
                    SafetyEvent.None -> "none"
                    is SafetyEvent.CollisionRisk -> "collision:${event.detectedAtMs}"
                    is SafetyEvent.PotholeImpact -> "pothole:${event.detectedAtMs}"
                    is SafetyEvent.HardwareDisconnected -> "hw:${event.component.name}:${event.detail}"
                }
                return RenderKey(
                    title = state.compactTitle,
                    subtitle = state.compactSubtitle,
                    chipText = state.shortCriticalChipText,
                    roadScore = state.roadScore,
                    isRecording = state.isRecording,
                    severity = state.severity,
                    safetyEventKey = eventKey,
                )
            }
        }
    }

    companion object {
        const val ACTION_START = "com.example.action.START_TELEMETRY_FGS"
        const val ACTION_STOP = "com.example.action.STOP_TELEMETRY_FGS"
        const val ACTION_TOGGLE_RECORDING = "com.example.action.TOGGLE_RECORDING_FGS"
        const val ACTION_ACKNOWLEDGE_ALERT = "com.example.action.ACKNOWLEDGE_ALERT_FGS"
        const val ACTION_USER_DISMISSED = "com.example.action.DISMISSED_LIVE_ISLAND_FGS"

        private const val EXTRA_ENDPOINT = "extra_endpoint"
        private const val EXTRA_RATE_HZ = "extra_rate_hz"

        // ~1.5 Hz update cadence for smooth telemetry without IPC spam
        private const val REGULAR_UPDATE_INTERVAL_MS = 650L
        private const val SAFETY_DEBOUNCE_MS = 200L

        fun start(context: Context, endpoint: String, rateHz: Int): String? {
            val intent = Intent(context, TelemetryForegroundService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_ENDPOINT, endpoint)
                putExtra(EXTRA_RATE_HZ, rateHz)
            }
            return try {
                ContextCompat.startForegroundService(context, intent)
                null
            } catch (e: Exception) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                    e is ForegroundServiceStartNotAllowedException
                ) {
                    "Background service start blocked by battery or OS policy"
                } else {
                    e.message ?: "Unable to start foreground telemetry service"
                }
            }
        }

        fun stop(context: Context) {
            val intent = Intent(context, TelemetryForegroundService::class.java)
            context.stopService(intent)
        }
    }
}
