package com.example

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.example.ui.theme.RoadEyeNexusTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class FirestoreRelationRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    private fun sampleState(): CloudRelationState {
        val device = DeviceRecord(
            deviceId = "RoadEye_Node01",
            userId = "uid_123",
            nodeLabel = "RoadEye Node 01",
            lastSeenAtMs = 1_735_000_120_000L,
        )
        val vehicle = VehicleRecord(
            vehicleId = "veh_aa_bb_cc_dd_ee_ff",
            userId = "uid_123",
            deviceId = device.deviceId,
            obdDeviceName = "OBDII ELM327",
            obdDeviceAddress = "AA:BB:CC:DD:EE:FF",
            protocol = "ISO 15765-4",
            lastConnectedAtMs = 1_735_000_120_000L,
        )
        val trip = TripRecord(
            tripId = "trip_RoadEye_Node01_1735000000000_1735000120000",
            userId = "uid_123",
            deviceId = device.deviceId,
            vehicleId = vehicle.vehicleId,
            startedAtMs = 1_735_000_000_000L,
            endedAtMs = 1_735_000_120_000L,
            averageSpeedKmh = 54.2f,
            maxAltitudeChangeM = 28.4f,
        )
        val event = SafetyEventRecord(
            eventId = "ev_1",
            userId = "uid_123",
            tripId = trip.tripId,
            deviceId = device.deviceId,
            eventType = "POTHOLE_IMPACT",
            severity = "WARNING",
            detail = "12.5 m/s² vertical · 3.1 RMS",
            detectedAtMs = 1_735_000_050_000L,
        )
        val frame = TelemetryFrameRecord(
            frameId = "fr_1",
            userId = "uid_123",
            tripId = trip.tripId,
            deviceId = device.deviceId,
            seq = 12L,
            timestampMs = 1_735_000_051_000L,
            speedKmh = 58,
            rpm = 2400,
            roadScore = 82,
            surfaceClass = "MODERATE",
            pressureHpa = 910.4f,
            audioRmsDbfs = -32.1f,
        )
        return CloudRelationState(
            connectionState = CloudConnectionState.CONNECTED,
            userId = "uid_123",
            userEmail = "driver@example.com",
            databaseId = "ai-studio-android-roadeyen-test",
            counts = CloudCollectionCounts(1, 1, 1, 1, 1),
            trips = listOf(
                TripWithRelations(
                    trip = trip,
                    device = device,
                    vehicle = vehicle,
                    safetyEvents = listOf(event),
                    telemetryFrameCount = 1,
                    syncStatus = CloudSyncStatus.SYNCED,
                ),
            ),
            devices = listOf(device),
            vehicles = listOf(vehicle),
            safetyEvents = listOf(event),
            recentFrames = listOf(frame),
        )
    }

    @Test
    fun firestorePanel_switchesAllFiveTabsExpandsTripJoinsAndTriggersCallbacks() {
        var deletedTripId: String? = null
        var signedOut = false
        val state = sampleState()
        val tripId = state.trips.single().trip.tripId

        composeRule.setContent {
            RoadEyeNexusTheme(pureOledBlack = true) {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    FirestoreRelationTablePanel(
                        cloudState = state,
                        onSyncNow = {},
                        onRefresh = {},
                        onDeleteTrip = { deletedTripId = it },
                        onSignOut = { signedOut = true },
                    )
                }
            }
        }

        composeRule.onNodeWithTag("firestore_schema_map").assertIsDisplayed()
        composeRule.onNodeWithText("driver@example.com").assertIsDisplayed()

        composeRule.onNodeWithTag("firestore_trip_row_$tripId").performScrollTo().performClick()
        composeRule.onNodeWithText("ROAD ROUGHNESS · 100/100").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("firestore_trip_breakdown_$tripId", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithText("Potholes: 1").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("Braking: 0").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("Links: 0").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("FK deviceId → RoadEye Node 01").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("FK vehicleId → OBDII ELM327").performScrollTo().assertIsDisplayed()

        composeRule.onNodeWithTag("firestore_delete_trip_$tripId").performScrollTo().performClick()
        assertEquals(tripId, deletedTripId)

        // Collapse trip row so the tab strip is unobstructed in the test scroll container
        composeRule.onNodeWithTag("firestore_trip_row_$tripId").performScrollTo().performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("firestore_tab_devices").performScrollTo().assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("RoadEye Node 01").performScrollTo().assertIsDisplayed()

        composeRule.onNodeWithTag("firestore_tab_vehicles").performScrollTo().performClick()
        composeRule.onNodeWithText("OBDII ELM327").performScrollTo().assertIsDisplayed()

        composeRule.onNodeWithTag("firestore_tab_events").performScrollTo().performClick()
        composeRule.onNodeWithText("POTHOLE_IMPACT").performScrollTo().assertIsDisplayed()

        composeRule.onNodeWithTag("firestore_tab_frames").performScrollTo().performClick()
        composeRule.onNodeWithText("seq #12").performScrollTo().assertIsDisplayed()

        composeRule.onNodeWithTag("cloud_sign_out_button").performScrollTo().performClick()
        assertTrue(signedOut)
    }

    @Test
    fun authScreen_rendersGoogleSignInButton() {
        composeRule.setContent {
            RoadEyeNexusTheme(pureOledBlack = true) {
                RoadEyeAuthScreen(
                    onAuthSuccess = {},
                    autoAttemptSignIn = false,
                )
            }
        }

        composeRule.onNodeWithTag("auth_screen").assertIsDisplayed()
        composeRule.onNodeWithTag("google_sign_in_button").assertIsDisplayed()
        composeRule.onNodeWithText("Sign in with Google").assertIsDisplayed()
    }

    @Test
    fun firestorePanel_resetsEventsViaDialogAndSelectsAutoResetDuration() {
        var resetCalled = false
        var selectedInterval: EventAutoResetInterval? = null
        val state = sampleState()

        composeRule.setContent {
            RoadEyeNexusTheme(pureOledBlack = true) {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    FirestoreRelationTablePanel(
                        cloudState = state,
                        onSyncNow = {},
                        onRefresh = {},
                        onDeleteTrip = {},
                        onResetEvents = { resetCalled = true },
                        onSetEventsAutoResetInterval = { selectedInterval = it },
                        onSignOut = {},
                    )
                }
            }
        }

        composeRule.onNodeWithTag("events_reset_controls_card").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("events_auto_reset_chip_24h").performScrollTo().performClick()
        assertEquals(EventAutoResetInterval.ONE_DAY, selectedInterval)

        composeRule.onNodeWithTag("reset_events_button").performScrollTo().performClick()
        composeRule.onNodeWithTag("confirm_reset_events_button").performClick()
        assertTrue(resetCalled)
    }

    @Test
    fun firestorePanel_filtersEventsBySeverityAndShowsCompactSchemaChips() {
        val base = sampleState()
        val criticalEvent = SafetyEventRecord(
            eventId = "ev_crit",
            userId = "uid_123",
            tripId = base.trips.single().trip.tripId,
            deviceId = base.devices.single().deviceId,
            eventType = "COLLISION_RISK",
            severity = "CRITICAL",
            detail = "0.78G deceleration at 72 km/h",
            detectedAtMs = 1_735_000_060_000L,
        )
        val state = base.copy(
            counts = base.counts.copy(safetyEvents = 2),
            safetyEvents = listOf(criticalEvent) + base.safetyEvents,
        )

        composeRule.setContent {
            RoadEyeNexusTheme(pureOledBlack = true) {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    FirestoreRelationTablePanel(
                        cloudState = state,
                        onSyncNow = {},
                        onRefresh = {},
                        onDeleteTrip = {},
                        onSignOut = {},
                    )
                }
            }
        }

        composeRule.onNodeWithTag("schema_chip_telemetry_frames").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("firestore_table_content").performScrollTo()
        composeRule.onNodeWithTag("firestore_tab_events").performScrollTo().assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("events_filter_critical").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("COLLISION_RISK").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("POTHOLE_IMPACT").performScrollTo().assertIsDisplayed()

        composeRule.onNodeWithTag("events_filter_critical").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("COLLISION_RISK").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("POTHOLE_IMPACT").assertDoesNotExist()
    }

    @Test
    fun cockpitHeaderBanner_switchesToTripsTab() {
        var selected = HudMode.COCKPIT
        composeRule.setContent {
            RoadEyeNexusTheme(pureOledBlack = true) {
                CockpitHeaderBanner(
                    streamerStatus = StreamerStatus(),
                    recordingStatus = RecordingStatus(),
                    deviceId = "RoadEye_Node01",
                    hudMode = selected,
                    onHudModeSelected = { selected = it },
                )
            }
        }

        composeRule.onNodeWithTag("hud_mode_trips").assertIsDisplayed().performClick()
        assertEquals(HudMode.TRIPS, selected)
    }
}
