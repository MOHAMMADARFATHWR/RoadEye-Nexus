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
class MlEvalDashboardRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun selfEvaluation_runsAll16ProbesAndProducesValidConfusionMatrix() {
        val report = RoadEyeMlEvaluator.runSelfEvaluation(evaluatedAtMs = 1_700_000_000_000L)
        assertEquals(16, report.totalSamples)
        assertEquals(RoadEyeMlEvaluator.SYNTHETIC_DATASET_LABEL, report.datasetLabel)
        assertEquals(4, report.perClass.size)
        assertEquals(4, report.confusionMatrix.size)
        assertEquals(16, report.confusionMatrix.sumOf { it.sum() })
        assertTrue("Expected avg probe latency >= 0", report.avgProbeLatencyMs >= 0f)
        assertTrue("Expected high accuracy on canonical synthetic probes, got ${report.overallAccuracy}", report.overallAccuracy >= 0.85f)
        assertTrue("Expected high macro F1, got ${report.macroF1}", report.macroF1 >= 0.85f)
    }

    @Test
    fun onDeviceMlCard_expandsEvaluationPanelAndTriggersBenchmarkRun() {
        var runClicked = false
        val state = OnDeviceMlState(
            enabled = true,
            runtime = MlRuntimeKind.LITERT_CPU,
            p50LatencyMs = 0.42f,
            p95LatencyMs = 1.18f,
            avgLatencyMs = 0.55f,
            totalLatencySamples = 32,
            uncertainCount = 3L,
            totalInferences = 40L,
        )

        composeRule.setContent {
            RoadEyeNexusTheme(pureOledBlack = true) {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    OnDeviceMlCard(
                        mlState = state,
                        onResetBaseline = {},
                        onRunEvaluation = { runClicked = true },
                    )
                }
            }
        }

        composeRule.onNodeWithTag("ml_eval_toggle_button").performScrollTo().performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("ml_eval_dashboard_panel").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("0.42ms").assertIsDisplayed()
        composeRule.onNodeWithText("1.18ms").assertIsDisplayed()
        composeRule.onNodeWithText("0.55ms").assertIsDisplayed()
        composeRule.onNodeWithText("3").assertIsDisplayed()
        composeRule.onNodeWithTag("ml_run_eval_button").performScrollTo().performClick()
        assertTrue(runClicked)
    }

    @Test
    fun onDeviceMlCard_rendersPerClassMetricsAndConfusionMatrixWhenReportPresent() {
        val report = RoadEyeMlEvaluator.runSelfEvaluation(evaluatedAtMs = 1_700_000_000_000L)
        val state = OnDeviceMlState(
            enabled = true,
            runtime = MlRuntimeKind.LITERT_CPU,
            p50LatencyMs = 0.35f,
            p95LatencyMs = 0.90f,
            avgLatencyMs = 0.41f,
            totalLatencySamples = 16,
            totalInferences = 16L,
            evaluationReport = report,
        )

        composeRule.setContent {
            RoadEyeNexusTheme(pureOledBlack = true) {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    OnDeviceMlCard(
                        mlState = state,
                        onResetBaseline = {},
                        onRunEvaluation = {},
                    )
                }
            }
        }

        composeRule.onNodeWithTag("ml_eval_toggle_button").performScrollTo().performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithText("N=16").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("ml_eval_row_smooth").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("ml_eval_row_moderate").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("ml_eval_row_rough").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("ml_eval_row_hazard_spike").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("ml_confusion_matrix").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("Re-run").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun udpDiagnosticsCard_displaysRealDroppedLossJitterAndErrorCount() {
        val status = StreamerStatus(
            isStreaming = true,
            packetsSent = 117L,
            packetsDropped = 3L,
            consecutiveErrors = 2,
            lossRatePct = 2.5f,
            avgInterPacketJitterMs = 14.2f,
            lastPacketBytes = 640,
            targetEndpoint = "192.168.1.50:5005",
        )

        composeRule.setContent {
            RoadEyeNexusTheme(pureOledBlack = true) {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    UdpDiagnosticsCard(
                        streamerStatus = status,
                        snapshot = TelemetrySnapshot(),
                    )
                }
            }
        }

        composeRule.onNodeWithTag("udp_reliability_metrics").assertIsDisplayed()
        composeRule.onNodeWithText("DROPPED").assertIsDisplayed()
        composeRule.onNodeWithText("3").assertIsDisplayed()
        composeRule.onNodeWithText("LOSS %").assertIsDisplayed()
        composeRule.onNodeWithText("2.5%").assertIsDisplayed()
        composeRule.onNodeWithText("JITTER").assertIsDisplayed()
        composeRule.onNodeWithText("14.2 ms").assertIsDisplayed()
        composeRule.onNodeWithText("Consecutive send errors: 2").assertIsDisplayed()
    }
}
