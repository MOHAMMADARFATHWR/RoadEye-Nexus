package com.example

import android.content.Context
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
import androidx.test.core.app.ApplicationProvider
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
class OnDeviceMlRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun onDeviceMlCard_rendersRuntimeMetricsProbabilitiesAndResetAction() {
        var resetClicked = false
        val state = OnDeviceMlState(
            enabled = true,
            runtime = MlRuntimeKind.LITERT_GPU,
            predictedSurface = SurfaceMlLabel.HAZARD_SPIKE,
            confidence = 0.94f,
            probabilities = listOf(
                SurfaceClassProbability(SurfaceMlLabel.SMOOTH, 0.01f),
                SurfaceClassProbability(SurfaceMlLabel.MODERATE, 0.02f),
                SurfaceClassProbability(SurfaceMlLabel.ROUGH, 0.03f),
                SurfaceClassProbability(SurfaceMlLabel.HAZARD_SPIKE, 0.94f),
            ),
            anomalyScore = 78,
            anomalyZScore = 3.9f,
            isAnomalyDetected = true,
            drivingStyle = DrivingStyleClass.SPIRITED,
            baselineProgress = 1.0f,
            baselineSampleCount = 40,
            inferenceLatencyMs = 1.24f,
            totalInferences = 25L,
        )

        composeRule.setContent {
            RoadEyeNexusTheme(pureOledBlack = true) {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    OnDeviceMlCard(
                        mlState = state,
                        onResetBaseline = { resetClicked = true },
                    )
                }
            }
        }

        composeRule.onNodeWithTag("on_device_ml_card").assertIsDisplayed()
        composeRule.onNodeWithText("LITERT GPU").assertIsDisplayed()
        composeRule.onNodeWithText("SPIRITED").assertIsDisplayed()
        composeRule.onNodeWithTag("ml_anomaly_banner").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("ml_reset_baseline_button").performScrollTo().performClick()
        assertTrue(resetClicked)
    }

    @Test
    fun onDeviceMlCard_showsPausedMessageWhenDisabled() {
        composeRule.setContent {
            RoadEyeNexusTheme(pureOledBlack = true) {
                OnDeviceMlCard(
                    mlState = OnDeviceMlState(enabled = false, runtime = MlRuntimeKind.DISABLED),
                    onResetBaseline = {},
                )
            }
        }

        composeRule.onNodeWithText("OFF").assertIsDisplayed()
        composeRule.onNodeWithText("Local ML inference is paused. Re-enable On-Device ML in Setup to resume real-time LiteRT surface classification and anomaly detection.")
            .assertIsDisplayed()
    }

    @Test
    fun liteRtSurfaceClassifier_initializesAndInfersSafelyInJvmEnvironment() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val classifier = LiteRtSurfaceClassifier(context)
        try {
            val runtime = classifier.initialize()
            assertTrue(
                runtime == MlRuntimeKind.LITERT_GPU ||
                    runtime == MlRuntimeKind.LITERT_CPU ||
                    runtime == MlRuntimeKind.KOTLIN_FALLBACK,
            )
            val out = classifier.infer(floatArrayOf(0.08f, 0.06f, 0.05f, 0.04f, 0.4f, 0.3f, 0.2f, 0.2f))
            assertEquals(4, out.size)
            assertEquals(1.0f, out.sum(), 0.02f)
            assertTrue(out[SurfaceMlLabel.SMOOTH.ordinal] > 0.7f)
        } finally {
            classifier.close()
        }
    }
}
