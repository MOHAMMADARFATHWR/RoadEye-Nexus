package com.example

import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.example.ui.theme.RoadEyeNexusTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class LiveIslandRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun `notification channels satisfy Android Live Updates importance and safety alert channel requirements`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val manager = LiveIslandNotificationManager(context)
        manager.ensureChannels()

        val sysNotificationManager =
            context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

        val liveChannel = sysNotificationManager.getNotificationChannel(
            LiveIslandNotificationManager.LIVE_ISLAND_CHANNEL_ID,
        )
        assertNotNull(liveChannel)
        assertEquals(NotificationManager.IMPORTANCE_DEFAULT, liveChannel.importance)
        assertTrue(liveChannel.importance > NotificationManager.IMPORTANCE_MIN)

        val safetyChannel = sysNotificationManager.getNotificationChannel(
            LiveIslandNotificationManager.SAFETY_ALERT_CHANNEL_ID,
        )
        assertNotNull(safetyChannel)
        assertEquals(NotificationManager.IMPORTANCE_HIGH, safetyChannel.importance)
    }

    @Test
    fun `android 16 live island notification sets ongoing flag promoted extra non-colorized and action buttons`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val manager = LiveIslandNotificationManager(context)

        val liveState = LiveIslandState(
            isActive = true,
            speedKmh = 72,
            speedSource = "OBD2",
            rpm = 2600,
            gpsStatus = "±4m",
            hasGpsFix = true,
            obd2Status = "ECU LIVE",
            isObd2Connected = true,
            roadConditionLabel = "SMOOTH · 92",
            roadScore = 92,
            connectionState = LiveIslandConnectionState.LIVE,
            connectionBadge = "LIVE · 20HZ",
            endpointSummary = "20Hz · 192.168.43.100:5005",
            shortCriticalChipText = "72kmh",
            compactTitle = "72 km/h · 2,600 RPM",
            compactSubtitle = "GPS ±4m · OBD ECU LIVE · Road SMOOTH (92)",
            expandedDetails = "Speed: 72 km/h (OBD2) · RPM: 2,600 RPM",
        )

        val notification = manager.buildLiveIslandNotification(liveState)
        assertTrue((notification.flags and Notification.FLAG_ONGOING_EVENT) != 0)
        assertTrue(notification.extras.getBoolean(Notification.EXTRA_REQUEST_PROMOTED_ONGOING, false))
        assertFalse(notification.extras.getBoolean(Notification.EXTRA_COLORIZED, false))
        assertEquals("72 km/h · 2,600 RPM", notification.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString())
        assertEquals(2, notification.actions?.size)
        assertEquals("Record", notification.actions[0].title.toString())
        assertEquals("Stop", notification.actions[1].title.toString())
        assertNotNull(notification.deleteIntent)
        assertNotNull(notification.contentIntent)

        // When a safety alert is active, primary action switches to Acknowledge
        val hazardNotification = manager.buildLiveIslandNotification(
            liveState.copy(
                safetyEvent = SafetyEvent.PotholeImpact(
                    conditionScore = 30,
                    vibrationRms = 4.9f,
                    verticalAccelMps2 = 15.2f,
                    detectedAtMs = 5_000L,
                ),
                severity = LiveIslandSeverity.WARNING,
                shortCriticalChipText = "!POTHL",
                compactTitle = "Pothole Impact · 72 km/h",
            ),
        )
        assertEquals("Acknowledge", hazardNotification.actions[0].title.toString())
        assertEquals("Stop", hazardNotification.actions[1].title.toString())
    }

    @Test
    fun `safety alert posting enforces cooldown and user dismissal suppresses ongoing reposts`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val manager = LiveIslandNotificationManager(context)
        val sysNotificationManager =
            context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val shadowNm = shadowOf(sysNotificationManager)

        val collisionState = LiveIslandState(
            isActive = true,
            speedKmh = 64,
            safetyEvent = SafetyEvent.CollisionRisk(
                decelerationG = 0.85f,
                speedKmh = 64,
                detectedAtMs = 10_000L,
            ),
            severity = LiveIslandSeverity.CRITICAL,
            shortCriticalChipText = "!BRAKE",
            compactTitle = "Collision Risk · 0.9G · 64 km/h",
            compactSubtitle = "Hard deceleration detected",
        )

        // User-dismissed ongoing updates must not repost
        assertFalse(manager.postLiveIslandUpdate(collisionState, userDismissed = true))

        // Safety alert posts on first call, throttles within 6s cooldown, then allows after cooldown
        val postedFirst = manager.postSafetyAlertIfNeeded(collisionState, nowMs = 10_000L)
        val postedDuringCooldown = manager.postSafetyAlertIfNeeded(collisionState, nowMs = 12_000L)
        val postedAfterCooldown = manager.postSafetyAlertIfNeeded(collisionState, nowMs = 17_000L)

        // In Robolectric, POST_NOTIFICATIONS is granted by default or denied depending on shadow;
        // verify cooldown invariant consistently when notification permission is granted.
        if (manager.hasNotificationPermission()) {
            assertTrue(postedFirst)
            assertFalse(postedDuringCooldown)
            assertTrue(postedAfterCooldown)
            assertNotNull(shadowNm.getNotification(LiveIslandNotificationManager.SAFETY_ALERT_NOTIFICATION_ID))
            manager.cancelSafetyAlert()
        } else {
            assertFalse(postedFirst)
        }
    }

    @Test
    fun `vivo device detection reports transparent fallback and official promoted settings intent`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val manager = LiveIslandNotificationManager(context)
        val originalManufacturer = Build.MANUFACTURER
        val originalBrand = Build.BRAND

        try {
            ReflectionHelpers.setStaticField(Build::class.java, "MANUFACTURER", "vivo")
            ReflectionHelpers.setStaticField(Build::class.java, "BRAND", "vivo")

            assertTrue(LiveIslandNotificationManager.isVivoOrIqooDevice())
            assertTrue(LiveIslandNotificationManager.isVivoOrIqooDevice(manufacturer = "iQOO", brand = "iqoo"))
            assertFalse(LiveIslandNotificationManager.isVivoOrIqooDevice(manufacturer = "Google", brand = "google"))
            val capabilities = manager.inspectCapabilities(
                serviceError = null,
                userDismissed = false,
            )
            assertTrue(capabilities.isVivoOriginOsDevice)
            assertTrue(capabilities.oemCompatibilityNote.contains("OriginOS", ignoreCase = true))

            val promotedIntent = manager.createPromotedNotificationSettingsIntent()
            assertEquals(Settings.ACTION_APP_NOTIFICATION_PROMOTION_SETTINGS, promotedIntent.action)
            assertEquals(context.packageName, promotedIntent.getStringExtra(Settings.EXTRA_APP_PACKAGE))
        } finally {
            ReflectionHelpers.setStaticField(Build::class.java, "MANUFACTURER", originalManufacturer)
            ReflectionHelpers.setStaticField(Build::class.java, "BRAND", originalBrand)
        }
    }

    @Test
    fun `telemetry foreground service starts foreground handles actions and cleans up on stop`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val controller = TelemetrySessionController.getInstance(app)
        controller.resetLiveIslandDismissal()

        val serviceController = Robolectric.buildService(TelemetryForegroundService::class.java).create()
        val service = serviceController.get()
        val shadowService = shadowOf(service)

        val startIntent = Intent(app, TelemetryForegroundService::class.java).apply {
            action = TelemetryForegroundService.ACTION_START
            putExtra("extra_endpoint", "127.0.0.1:5005")
            putExtra("extra_rate_hz", 20)
        }
        service.onStartCommand(startIntent, 0, 1)

        assertNotNull(shadowService.lastForegroundNotification)
        assertEquals(
            LiveIslandNotificationManager.LIVE_ISLAND_NOTIFICATION_ID,
            shadowService.lastForegroundNotificationId,
        )

        // User dismisses notification -> controller records suppression
        service.onStartCommand(
            Intent(app, TelemetryForegroundService::class.java).apply {
                action = TelemetryForegroundService.ACTION_USER_DISMISSED
            },
            0,
            2,
        )
        assertTrue(controller.isLiveIslandNotificationDismissed())

        // Acknowledge action executes cleanly without crashing
        service.onStartCommand(
            Intent(app, TelemetryForegroundService::class.java).apply {
                action = TelemetryForegroundService.ACTION_ACKNOWLEDGE_ALERT
            },
            0,
            3,
        )

        // Stop action removes foreground notification and stops service
        service.onStartCommand(
            Intent(app, TelemetryForegroundService::class.java).apply {
                action = TelemetryForegroundService.ACTION_STOP
            },
            0,
            4,
        )
        assertTrue(shadowService.isStoppedBySelf)
        serviceController.destroy()
    }

    @Test
    fun `roadEyeLiveIsland compact pill expands to display metrics safety alert and acknowledge action`() {
        var expanded by mutableStateOf(false)
        var acknowledged = false
        var stopped = false

        val hazardState = LiveIslandState(
            isActive = true,
            speedKmh = 64,
            speedSource = "OBD2",
            rpm = 2400,
            gpsStatus = "±4m",
            hasGpsFix = true,
            obd2Status = "ECU LIVE",
            isObd2Connected = true,
            roadConditionLabel = "IMPACT ANOMALY · 38",
            roadScore = 38,
            connectionState = LiveIslandConnectionState.LIVE,
            connectionBadge = "POTHOLE IMPACT",
            endpointSummary = "20Hz · 192.168.43.100:5005",
            safetyEvent = SafetyEvent.PotholeImpact(
                conditionScore = 38,
                vibrationRms = 4.4f,
                verticalAccelMps2 = 14.5f,
                detectedAtMs = 1_000L,
            ),
            severity = LiveIslandSeverity.WARNING,
            shortCriticalChipText = "!POTHL",
        )

        val capabilities = LiveIslandCapabilities(
            hasNotificationPermission = true,
            areNotificationsEnabled = true,
            supportsAndroidLiveUpdates = true,
            canPostPromotedNotifications = true,
            isBatteryOptimizationIgnored = true,
            deliveryMode = LiveIslandDeliveryMode.ANDROID_LIVE_UPDATE,
            oemCompatibilityNote = "Android 16 Live Updates active",
        )

        composeRule.setContent {
            RoadEyeNexusTheme {
                RoadEyeLiveIsland(
                    state = hazardState,
                    capabilities = capabilities,
                    expanded = expanded,
                    onToggleExpanded = { expanded = !expanded },
                    onAcknowledgeAlert = { acknowledged = true },
                    onToggleRecording = {},
                    onStopStream = { stopped = true },
                    onRequestNotificationPermission = {},
                    onOpenPromotedSettings = {},
                    onOpenBatterySettings = {},
                )
            }
        }
        composeRule.waitForIdle()

        // Pothole alert auto-expands the island cleanly and displays metrics + safety banner
        composeRule.onNodeWithTag("roadeye_live_island").assertIsDisplayed()
        composeRule.onNodeWithTag("live_island_pill_toggle").assertIsDisplayed()
        composeRule.onNodeWithTag("live_island_speed_text", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithTag("live_island_expanded_body").assertIsDisplayed()
        composeRule.onNodeWithTag("live_island_safety_alert_banner").assertIsDisplayed()
        composeRule.onNodeWithText("14.5 m/s² vertical · 4.4 RMS").assertIsDisplayed()
        composeRule.onNodeWithText("2,400").assertIsDisplayed()
        composeRule.onNodeWithTag("live_island_metric_speed").assertIsDisplayed()
        composeRule.onNodeWithTag("live_island_metric_rpm").assertIsDisplayed()
        composeRule.onNodeWithTag("live_island_metric_gps").assertIsDisplayed()
        composeRule.onNodeWithTag("live_island_metric_obd").assertIsDisplayed()
        composeRule.onNodeWithTag("live_island_road_condition").assertIsDisplayed()

        composeRule.onNodeWithTag("live_island_acknowledge_button").performClick()
        assertTrue(acknowledged)

        composeRule.onNodeWithTag("live_island_stop_button").performClick()
        assertTrue(stopped)

        // Clicking pill collapses back to compact bar
        composeRule.onNodeWithTag("live_island_pill_toggle").performClick()
        composeRule.waitForIdle()
        assertFalse(expanded)
        composeRule.onNodeWithTag("live_island_expanded_body").assertDoesNotExist()
    }

    @Test
    fun `clicking live island notification resumes singleTask MainActivity without stopping active broadcast`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val activityInfo = app.packageManager.getActivityInfo(
            android.content.ComponentName(app, MainActivity::class.java),
            0,
        )
        assertEquals(android.content.pm.ActivityInfo.LAUNCH_SINGLE_TASK, activityInfo.launchMode)

        val manager = LiveIslandNotificationManager(app)
        val notification = manager.buildLiveIslandNotification(
            LiveIslandState(isActive = true, speedKmh = 48, connectionBadge = "LIVE · 20HZ"),
        )
        val savedIntent = shadowOf(notification.contentIntent).savedIntent
        assertEquals(Intent.ACTION_MAIN, savedIntent.action)
        assertTrue(savedIntent.hasCategory(Intent.CATEGORY_LAUNCHER))
        assertTrue((savedIntent.flags and Intent.FLAG_ACTIVITY_NEW_TASK) != 0)
        assertTrue((savedIntent.flags and Intent.FLAG_ACTIVITY_SINGLE_TOP) != 0)
        assertTrue((savedIntent.flags and Intent.FLAG_ACTIVITY_CLEAR_TOP) != 0)
        assertTrue((savedIntent.flags and Intent.FLAG_ACTIVITY_REORDER_TO_FRONT) != 0)
        assertTrue(savedIntent.getBooleanExtra(LiveIslandNotificationManager.EXTRA_EXPAND_LIVE_ISLAND, false))

        val controller = TelemetrySessionController.getInstance(app)
        controller.startStreaming("127.0.0.1", 5005, "RoadEye_Island_Resume", 20)
        try {
            assertTrue(controller.udpStreamer.status.value.isStreaming)

            // Cold/warm launch from notification intent must not crash or stop streaming
            val activityController = Robolectric.buildActivity(MainActivity::class.java, savedIntent)
                .create()
                .start()
                .resume()
            assertTrue(controller.udpStreamer.status.value.isStreaming)

            // Subsequent tap delivers onNewIntent without disrupting broadcast
            activityController.newIntent(savedIntent)
            assertTrue(controller.udpStreamer.status.value.isStreaming)

            activityController.pause().stop().destroy()
        } finally {
            controller.stopStreaming()
        }
    }
}
