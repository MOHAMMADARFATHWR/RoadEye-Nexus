package com.example

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.example.ui.theme.RoadEyeNexusTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CommunityHazardRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun hazardCard_displaysActiveAlertAndTriggersReportAndVoiceCallbacks() {
        var potholeReports = 0
        var brakingReports = 0
        var voicePreviews = 0

        val alert = NearbyHazardAlert(
            hazard = CommunityHazardRecord(
                hazardId = "hz_pot_1",
                hazardType = CommunityHazardRecord.HAZARD_POTHOLE,
                reportCount = 4,
            ),
            distanceMeters = 250,
            bearingDeg = 10f,
            isAhead = true,
            spokenPrompt = "Caution, Pothole 250 metres ahead, reported by 4 drivers.",
            stage = AlertProximityStage.APPROACHING,
        )

        composeRule.setContent {
            RoadEyeNexusTheme(pureOledBlack = true) {
                CommunityHazardCard(
                    hazardState = CommunityHazardUiState(
                        status = HazardRadarStatus.ACTIVE,
                        activeAlert = alert,
                        nearbyHazards = listOf(alert),
                    ),
                    hasValidGpsFix = true,
                    isSignedIn = true,
                    voiceAlertsEnabled = true,
                    onReportPothole = { potholeReports++ },
                    onReportBraking = { brakingReports++ },
                    onPreviewVoice = { voicePreviews++ },
                )
            }
        }

        composeRule.onNodeWithTag("community_active_alert_banner").assertIsDisplayed()
        composeRule.onNodeWithText("Caution, Pothole 250 metres ahead, reported by 4 drivers.")
            .assertIsDisplayed()
        composeRule.onNodeWithTag("community_report_pothole_button").assertIsEnabled().performClick()
        composeRule.onNodeWithTag("community_report_braking_button").assertIsEnabled().performClick()
        composeRule.onNodeWithTag("community_test_voice_button").assertIsEnabled().performClick()

        assertEquals(1, potholeReports)
        assertEquals(1, brakingReports)
        assertEquals(1, voicePreviews)
    }

    @Test
    fun hazardCard_disablesReportsWhenWaitingForGps() {
        composeRule.setContent {
            RoadEyeNexusTheme(pureOledBlack = true) {
                CommunityHazardCard(
                    hazardState = CommunityHazardUiState(
                        status = HazardRadarStatus.WAITING_FOR_GPS,
                        alertRadiusM = 500,
                    ),
                    hasValidGpsFix = false,
                    isSignedIn = true,
                    voiceAlertsEnabled = false,
                    onReportPothole = {},
                    onReportBraking = {},
                    onPreviewVoice = {},
                )
            }
        }

        composeRule.onNodeWithTag("community_radar_status_text").assertIsDisplayed()
        composeRule.onNodeWithTag("community_report_pothole_button").assertIsNotEnabled()
        composeRule.onNodeWithTag("community_report_braking_button").assertIsNotEnabled()
    }

    @Test
    fun voiceAlerter_respectsCategoryFilterConfiguration() {
        val context = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
        val alerter = SafetyVoiceAlerter(context)
        alerter.configureVoice(
            potholesEnabled = false,
            brakingEnabled = true,
            hardwareEnabled = false,
            communityEnabled = true,
            speechRate = 1.15f,
        )

        val pothole = SafetyEvent.PotholeImpact(
            conditionScore = 50,
            vibrationRms = 3.0f,
            verticalAccelMps2 = 12f,
            detectedAtMs = 1L,
        )
        val braking = SafetyEvent.CollisionRisk(decelerationG = 0.7f, speedKmh = 60, detectedAtMs = 1L)
        val linkDrop = SafetyEvent.HardwareDisconnected(DisconnectedHardware.OBD2, "lost", detectedAtMs = 1L)

        org.junit.Assert.assertFalse(alerter.isCategoryAllowed(pothole))
        org.junit.Assert.assertTrue(alerter.isCategoryAllowed(braking))
        org.junit.Assert.assertFalse(alerter.isCategoryAllowed(linkDrop))
    }

    @Test
    fun settingsPanel_displaysVoiceCategoriesSpeedAndMlAutoReportControls() {
        var potholesToggled: Boolean? = null
        var selectedSpeed: Float? = null
        var autoReportToggled: Boolean? = null

        val uiState = CockpitUiState(
            settings = TelemetrySettings(
                voiceAlertsEnabled = true,
                voicePotholesEnabled = true,
                voiceBrakingEnabled = true,
                voiceHardwareEnabled = false,
                voiceCommunityEnabled = true,
                voiceSpeechRate = 1.0f,
                onDeviceMlEnabled = true,
                communityAlertsEnabled = true,
                autoReportMlHazards = true,
            ),
        )

        composeRule.setContent {
            RoadEyeNexusTheme(pureOledBlack = true) {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                ) {
                    SettingsAndCalibrationPanel(
                        uiState = uiState,
                        onDeviceIdChange = {},
                        onStreamRateSelected = {},
                        onObdPollDelaySelected = {},
                        onAutoReconnectChanged = {},
                        onPureOledChanged = {},
                        onAcousticSensingChanged = {},
                        onVoiceAlertsChanged = {},
                        onVoicePotholesChanged = { potholesToggled = it },
                        onVoiceSpeechRateSelected = { selectedSpeed = it },
                        onAutoReportMlHazardsChanged = { autoReportToggled = it },
                        onCalibrateImu = {},
                        onResetCalibration = {},
                        onScanDtcs = {},
                        onToggleRecording = {},
                        onShareLatestRecording = {},
                    )
                }
            }
        }

        composeRule.onNodeWithTag("voice_cat_potholes_chip")
            .performScrollTo()
            .assertIsDisplayed()
            .performClick()
        assertEquals(false, potholesToggled)

        composeRule.onNodeWithTag("voice_speed_1_15_chip")
            .performScrollTo()
            .assertIsDisplayed()
            .performClick()
        assertEquals(1.15f, selectedSpeed)

        composeRule.onNodeWithTag("ml_auto_report_switch")
            .performScrollTo()
            .assertIsDisplayed()
            .performClick()
        assertEquals(false, autoReportToggled)
    }
}
