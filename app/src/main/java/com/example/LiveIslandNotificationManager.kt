package com.example

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color as AndroidColor
import android.graphics.drawable.Icon
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import androidx.annotation.RequiresApi
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat

/**
 * Manages RoadEye Live Island system notifications using official Android Live Updates (API 36+)
 * with automatic fallback to standard Android ongoing expandable notifications (API 26–35).
 *
 * Strictly adheres to Android Live Updates requirements:
 * - No RemoteViews / custom content views
 * - No setColorized(true)
 * - Channel importance above IMPORTANCE_MIN (IMPORTANCE_DEFAULT with silent ongoing updates)
 * - setOngoing(true) + valid contentTitle + setShortCriticalText (<= 7 chars)
 * - Respects user dismissal via setDeleteIntent
 * - Zero undocumented OEM APIs or reflection for Vivo OriginOS
 */
class LiveIslandNotificationManager(context: Context) {

    private val appContext = context.applicationContext
    private val notificationManager =
        appContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
    private val powerManager =
        appContext.getSystemService(Context.POWER_SERVICE) as? PowerManager

    @Volatile
    private var lastNotificationPromotable: Boolean = false

    @Volatile
    private var lastSafetyAlertPostMs: Long = 0L

    @Volatile
    private var lastSafetyAlertKey: String = ""

    fun ensureChannels() {
        val ongoingChannel = NotificationChannel(
            LIVE_ISLAND_CHANNEL_ID,
            appContext.getString(R.string.fgs_channel_name),
            NotificationManager.IMPORTANCE_DEFAULT,
        ).apply {
            description = appContext.getString(R.string.fgs_channel_desc)
            setShowBadge(false)
            setSound(null, null)
            enableVibration(false)
            lockscreenVisibility = Notification.VISIBILITY_PUBLIC
        }

        val safetyChannel = NotificationChannel(
            SAFETY_ALERT_CHANNEL_ID,
            appContext.getString(R.string.safety_alert_channel_name),
            NotificationManager.IMPORTANCE_HIGH,
        ).apply {
            description = appContext.getString(R.string.safety_alert_channel_desc)
            setShowBadge(true)
            enableVibration(true)
            lockscreenVisibility = Notification.VISIBILITY_PUBLIC
        }

        notificationManager.createNotificationChannel(ongoingChannel)
        notificationManager.createNotificationChannel(safetyChannel)
    }

    fun buildLiveIslandNotification(state: LiveIslandState): Notification {
        ensureChannels()

        val openAppPending = createOpenAppPendingIntent()
        val dismissPending = createServiceActionPendingIntent(
            action = TelemetryForegroundService.ACTION_USER_DISMISSED,
            requestCode = REQ_DISMISS,
        )
        val stopPending = createServiceActionPendingIntent(
            action = TelemetryForegroundService.ACTION_STOP,
            requestCode = REQ_STOP,
        )
        val primaryActionPending = if (state.hasActiveSafetyAlert) {
            createServiceActionPendingIntent(
                action = TelemetryForegroundService.ACTION_ACKNOWLEDGE_ALERT,
                requestCode = REQ_ACKNOWLEDGE,
            )
        } else {
            createServiceActionPendingIntent(
                action = TelemetryForegroundService.ACTION_TOGGLE_RECORDING,
                requestCode = REQ_RECORD,
            )
        }
        val primaryActionLabel = when {
            state.hasActiveSafetyAlert -> appContext.getString(R.string.live_island_action_acknowledge)
            state.isRecording -> appContext.getString(R.string.live_island_action_stop_record)
            else -> appContext.getString(R.string.live_island_action_record)
        }
        val primaryActionIcon = when {
            state.hasActiveSafetyAlert -> android.R.drawable.ic_menu_close_clear_cancel
            state.isRecording -> android.R.drawable.ic_media_pause
            else -> android.R.drawable.ic_btn_speak_now
        }

        val notification = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA) {
            buildAndroid16LiveUpdateNotification(
                state = state,
                openAppPending = openAppPending,
                dismissPending = dismissPending,
                primaryActionIcon = primaryActionIcon,
                primaryActionLabel = primaryActionLabel,
                primaryActionPending = primaryActionPending,
                stopPending = stopPending,
            )
        } else {
            buildLegacyOngoingNotification(
                state = state,
                openAppPending = openAppPending,
                dismissPending = dismissPending,
                primaryActionIcon = primaryActionIcon,
                primaryActionLabel = primaryActionLabel,
                primaryActionPending = primaryActionPending,
                stopPending = stopPending,
            )
        }

        lastNotificationPromotable = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA) {
            try {
                notification.hasPromotableCharacteristics()
            } catch (_: Throwable) {
                false
            }
        } else {
            false
        }

        return notification
    }

    @RequiresApi(Build.VERSION_CODES.BAKLAVA)
    private fun buildAndroid16LiveUpdateNotification(
        state: LiveIslandState,
        openAppPending: PendingIntent,
        dismissPending: PendingIntent,
        primaryActionIcon: Int,
        primaryActionLabel: String,
        primaryActionPending: PendingIntent,
        stopPending: PendingIntent,
    ): Notification {
        val progressColor = when (state.severity) {
            LiveIslandSeverity.CRITICAL -> AndroidColor.parseColor("#FF4D6D")
            LiveIslandSeverity.WARNING -> AndroidColor.parseColor("#FFB300")
            LiveIslandSeverity.CAUTION -> AndroidColor.parseColor("#FFB300")
            LiveIslandSeverity.NOMINAL -> AndroidColor.parseColor("#00E676")
        }

        val progressStyle = Notification.ProgressStyle()
            .setStyledByProgress(false)
            .setProgress(state.roadScore.coerceIn(0, 100))
            .setProgressTrackerIcon(Icon.createWithResource(appContext, R.drawable.ic_stat_roadeye))
            .setProgressSegments(
                listOf(
                    Notification.ProgressStyle.Segment(40)
                        .setColor(AndroidColor.parseColor("#FF4D6D")),
                    Notification.ProgressStyle.Segment(30)
                        .setColor(AndroidColor.parseColor("#FFB300")),
                    Notification.ProgressStyle.Segment(30)
                        .setColor(AndroidColor.parseColor("#00E676")),
                ),
            )
            .setProgressPoints(
                listOf(
                    Notification.ProgressStyle.Point(state.roadScore.coerceIn(0, 100))
                        .setColor(progressColor),
                ),
            )

        val extras = Bundle().apply {
            if (Build.VERSION.SDK_INT_FULL >= Build.VERSION_CODES_FULL.BAKLAVA_1) {
                putBoolean(Notification.EXTRA_REQUEST_PROMOTED_ONGOING, true)
            } else {
                putBoolean("android.requestPromotedOngoing", true)
            }
        }

        val builder = Notification.Builder(appContext, LIVE_ISLAND_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_roadeye)
            .setSubText("RoadEye · ${state.connectionBadge}")
            .setContentTitle(state.compactTitle)
            .setContentText(state.compactSubtitle)
            .setShortCriticalText(state.shortCriticalChipText.take(MAX_CHIP_TEXT_LEN))
            .setStyle(progressStyle)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setColorized(false)
            .setCategory(Notification.CATEGORY_NAVIGATION)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setContentIntent(openAppPending)
            .setDeleteIntent(dismissPending)
            .addExtras(extras)
            .addAction(
                Notification.Action.Builder(
                    Icon.createWithResource(appContext, primaryActionIcon),
                    primaryActionLabel,
                    primaryActionPending,
                ).build(),
            )
            .addAction(
                Notification.Action.Builder(
                    Icon.createWithResource(appContext, android.R.drawable.ic_media_pause),
                    appContext.getString(R.string.live_island_action_stop),
                    stopPending,
                ).build(),
            )

        return builder.build()
    }

    private fun buildLegacyOngoingNotification(
        state: LiveIslandState,
        openAppPending: PendingIntent,
        dismissPending: PendingIntent,
        primaryActionIcon: Int,
        primaryActionLabel: String,
        primaryActionPending: PendingIntent,
        stopPending: PendingIntent,
    ): Notification {
        val accentColor = when (state.severity) {
            LiveIslandSeverity.CRITICAL -> AndroidColor.parseColor("#FF4D6D")
            LiveIslandSeverity.WARNING -> AndroidColor.parseColor("#FFB300")
            LiveIslandSeverity.CAUTION -> AndroidColor.parseColor("#FFB300")
            LiveIslandSeverity.NOMINAL -> AndroidColor.parseColor("#00E5FF")
        }

        return NotificationCompat.Builder(appContext, LIVE_ISLAND_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_roadeye)
            .setColor(accentColor)
            .setColorized(false)
            .setSubText("RoadEye · ${state.connectionBadge}")
            .setContentTitle(state.compactTitle)
            .setContentText(state.compactSubtitle)
            .setStyle(
                NotificationCompat.BigTextStyle()
                    .setBigContentTitle(state.compactTitle)
                    .bigText(state.expandedDetails),
            )
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setCategory(NotificationCompat.CATEGORY_NAVIGATION)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setContentIntent(openAppPending)
            .setDeleteIntent(dismissPending)
            .setRequestPromotedOngoing(true)
            .setShortCriticalText(state.shortCriticalChipText.take(MAX_CHIP_TEXT_LEN))
            .addAction(primaryActionIcon, primaryActionLabel, primaryActionPending)
            .addAction(
                android.R.drawable.ic_media_pause,
                appContext.getString(R.string.live_island_action_stop),
                stopPending,
            )
            .build()
    }

    /**
     * Updates the active Live Island notification if permitted and not dismissed by the user.
     */
    @SuppressLint("MissingPermission")
    fun postLiveIslandUpdate(
        state: LiveIslandState,
        userDismissed: Boolean = false,
    ): Boolean {
        if (userDismissed || !hasNotificationPermission() || !areNotificationsEnabled()) {
            return false
        }
        return try {
            val notification = buildLiveIslandNotification(state)
            NotificationManagerCompat.from(appContext).notify(LIVE_ISLAND_NOTIFICATION_ID, notification)
            true
        } catch (_: SecurityException) {
            false
        } catch (_: Exception) {
            false
        }
    }

    /**
     * Posts a high-priority heads-up safety alert for critical pothole or collision events,
     * rate-limited by [SAFETY_ALERT_COOLDOWN_MS] to prevent repetitive interruption.
     */
    @SuppressLint("MissingPermission")
    fun postSafetyAlertIfNeeded(
        state: LiveIslandState,
        nowMs: Long = System.currentTimeMillis(),
    ): Boolean {
        val event = state.safetyEvent
        if (event !is SafetyEvent.CollisionRisk && event !is SafetyEvent.PotholeImpact) {
            return false
        }
        if (!hasNotificationPermission() || !areNotificationsEnabled()) {
            return false
        }

        val eventKey = when (event) {
            is SafetyEvent.CollisionRisk -> "collision"
            is SafetyEvent.PotholeImpact -> "pothole"
            else -> return false
        }
        if (eventKey == lastSafetyAlertKey && (nowMs - lastSafetyAlertPostMs) < SAFETY_ALERT_COOLDOWN_MS) {
            return false
        }

        ensureChannels()
        val ackPending = createServiceActionPendingIntent(
            action = TelemetryForegroundService.ACTION_ACKNOWLEDGE_ALERT,
            requestCode = REQ_SAFETY_ACK,
        )
        val notification = NotificationCompat.Builder(appContext, SAFETY_ALERT_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_roadeye)
            .setContentTitle(state.compactTitle)
            .setContentText(state.compactSubtitle)
            .setStyle(NotificationCompat.BigTextStyle().bigText(state.expandedDetails))
            .setAutoCancel(true)
            .setTimeoutAfter(SAFETY_ALERT_TIMEOUT_MS)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setContentIntent(createOpenAppPendingIntent())
            .addAction(
                android.R.drawable.ic_menu_close_clear_cancel,
                appContext.getString(R.string.live_island_action_acknowledge),
                ackPending,
            )
            .build()

        return try {
            NotificationManagerCompat.from(appContext).notify(SAFETY_ALERT_NOTIFICATION_ID, notification)
            lastSafetyAlertKey = eventKey
            lastSafetyAlertPostMs = nowMs
            true
        } catch (_: SecurityException) {
            false
        } catch (_: Exception) {
            false
        }
    }

    fun cancelSafetyAlert() {
        notificationManager.cancel(SAFETY_ALERT_NOTIFICATION_ID)
    }

    fun cancelAll() {
        notificationManager.cancel(LIVE_ISLAND_NOTIFICATION_ID)
        notificationManager.cancel(SAFETY_ALERT_NOTIFICATION_ID)
    }

    fun hasNotificationPermission(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(
                appContext,
                Manifest.permission.POST_NOTIFICATIONS,
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
    }

    fun areNotificationsEnabled(): Boolean {
        return try {
            notificationManager.areNotificationsEnabled()
        } catch (_: Exception) {
            true
        }
    }

    fun canPostPromotedNotifications(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA) {
            try {
                notificationManager.canPostPromotedNotifications()
            } catch (_: Throwable) {
                false
            }
        } else {
            false
        }
    }

    fun isBatteryOptimizationIgnored(): Boolean {
        return try {
            powerManager?.isIgnoringBatteryOptimizations(appContext.packageName) ?: true
        } catch (_: Exception) {
            true
        }
    }

    fun inspectCapabilities(
        userDismissed: Boolean = false,
        serviceError: String? = null,
    ): LiveIslandCapabilities {
        val hasPerm = hasNotificationPermission()
        val enabled = areNotificationsEnabled()
        val supportsLiveUpdates = Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA
        val canPromote = canPostPromotedNotifications()
        val isVivo = isVivoOrIqooDevice()

        val deliveryMode = when {
            !hasPerm || !enabled -> LiveIslandDeliveryMode.PERMISSION_REQUIRED
            userDismissed -> LiveIslandDeliveryMode.SUPPRESSED_BY_USER
            supportsLiveUpdates && canPromote -> LiveIslandDeliveryMode.ANDROID_LIVE_UPDATE
            else -> LiveIslandDeliveryMode.ANDROID_ONGOING_FALLBACK
        }

        val oemNote = when {
            isVivo && supportsLiveUpdates && canPromote ->
                "OriginOS / Android 16: Using official Android Live Updates"
            isVivo && supportsLiveUpdates ->
                "OriginOS / Android 16: Enable Live Updates in Settings (ongoing fallback active)"
            isVivo ->
                "Vivo device detected: No public OriginOS Island SDK; using standard Android ongoing fallback"
            supportsLiveUpdates && canPromote ->
                "Android 16 Live Updates active"
            supportsLiveUpdates ->
                "Android 16: Enable Live Updates in system settings for status bar chip"
            else ->
                "Android ${Build.VERSION.RELEASE}: Standard ongoing notification fallback"
        }

        return LiveIslandCapabilities(
            hasNotificationPermission = hasPerm,
            areNotificationsEnabled = enabled,
            supportsAndroidLiveUpdates = supportsLiveUpdates,
            canPostPromotedNotifications = canPromote,
            lastNotificationHasPromotableCharacteristics = lastNotificationPromotable,
            isBatteryOptimizationIgnored = isBatteryOptimizationIgnored(),
            isVivoOriginOsDevice = isVivo,
            oemCompatibilityNote = oemNote,
            deliveryMode = deliveryMode,
            serviceError = serviceError,
            userDismissedSessionNotification = userDismissed,
        )
    }

    fun createPromotedNotificationSettingsIntent(): Intent {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA) {
            return Intent(Settings.ACTION_APP_NOTIFICATION_PROMOTION_SETTINGS).apply {
                putExtra(Settings.EXTRA_APP_PACKAGE, appContext.packageName)
            }
        }
        return Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
            putExtra(Settings.EXTRA_APP_PACKAGE, appContext.packageName)
        }
    }

    fun createBatteryOptimizationSettingsIntent(): Intent {
        return Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
    }

    private fun createOpenAppPendingIntent(): PendingIntent {
        val openAppIntent = Intent(appContext, MainActivity::class.java).apply {
            action = Intent.ACTION_MAIN
            addCategory(Intent.CATEGORY_LAUNCHER)
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                Intent.FLAG_ACTIVITY_SINGLE_TOP or
                Intent.FLAG_ACTIVITY_CLEAR_TOP or
                Intent.FLAG_ACTIVITY_REORDER_TO_FRONT
            putExtra(EXTRA_EXPAND_LIVE_ISLAND, true)
        }
        return PendingIntent.getActivity(
            appContext,
            REQ_OPEN_APP,
            openAppIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    private fun createServiceActionPendingIntent(
        action: String,
        requestCode: Int,
    ): PendingIntent {
        val intent = Intent(appContext, TelemetryForegroundService::class.java).apply {
            this.action = action
        }
        return PendingIntent.getService(
            appContext,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    companion object {
        const val LIVE_ISLAND_CHANNEL_ID = "roadeye_live_island_channel"
        const val SAFETY_ALERT_CHANNEL_ID = "roadeye_safety_alert_channel"
        const val LIVE_ISLAND_NOTIFICATION_ID = 4091
        const val SAFETY_ALERT_NOTIFICATION_ID = 4092
        const val EXTRA_EXPAND_LIVE_ISLAND = "extra_expand_live_island"

        private const val MAX_CHIP_TEXT_LEN = 7
        private const val SAFETY_ALERT_COOLDOWN_MS = 6_000L
        private const val SAFETY_ALERT_TIMEOUT_MS = 8_000L

        private const val REQ_OPEN_APP = 100
        private const val REQ_STOP = 101
        private const val REQ_RECORD = 102
        private const val REQ_ACKNOWLEDGE = 103
        private const val REQ_DISMISS = 104
        private const val REQ_SAFETY_ACK = 105

        fun isVivoOrIqooDevice(
            manufacturer: String = Build.MANUFACTURER.orEmpty(),
            brand: String = Build.BRAND.orEmpty(),
        ): Boolean {
            val m = manufacturer.lowercase()
            val b = brand.lowercase()
            return m.contains("vivo") || b.contains("vivo") || m.contains("iqoo") || b.contains("iqoo")
        }
    }
}
