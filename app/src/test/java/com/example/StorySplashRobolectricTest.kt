package com.example

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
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
class StorySplashRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun timeline_progressesThroughAllFourActsAndOpensIrisAtEnd() {
        val fStart = StorySplashTimeline.evaluate(0f)
        assertEquals(StorySplashAct.OPEN_ROAD, fStart.act)
        assertEquals(0f, fStart.eyeMorph, 0.001f)
        assertEquals(0f, fStart.irisRevealFraction, 0.001f)
        assertEquals(1f, fStart.overlayAlpha, 0.001f)

        val fConverge = StorySplashTimeline.evaluate(0.42f)
        assertEquals(StorySplashAct.CONVERGENCE, fConverge.act)
        assertTrue(fConverge.eyeMorph > 0.5f)
        assertTrue(fConverge.irisLock > 0.0f)

        val fRadar = StorySplashTimeline.evaluate(0.65f)
        assertEquals(StorySplashAct.RADAR_PULSE, fRadar.act)
        assertTrue(fRadar.radarRing1 > 0.3f)
        assertTrue(fRadar.brandAlpha > 0.8f)

        val fZoom = StorySplashTimeline.evaluate(0.90f)
        assertEquals(StorySplashAct.IRIS_ZOOM, fZoom.act)
        assertTrue(fZoom.irisRevealFraction > 0.5f)

        val fEnd = StorySplashTimeline.evaluate(1f)
        assertEquals(1f, fEnd.irisRevealFraction, 0.001f)
        assertEquals(0f, fEnd.overlayAlpha, 0.001f)
    }

    @Test
    fun overlay_rendersAndInvokesOnFinishedOnTapToSkip() {
        var finishedCount = 0
        composeRule.mainClock.autoAdvance = false
        composeRule.setContent {
            RoadEyeNexusTheme(pureOledBlack = false) {
                RoadEyeStorySplashOverlay(
                    pureOledBlack = false,
                    onFinished = { finishedCount++ },
                )
            }
        }

        // Advance one frame so LaunchedEffect starts the Animatable, then step into Act III
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.mainClock.advanceTimeBy(1800L)
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("story_splash_overlay").assertIsDisplayed()
        composeRule.onNodeWithTag("story_splash_title", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithTag("story_splash_skip_hint", useUnmergedTree = true).assertIsDisplayed()

        // Tap anywhere to skip immediately
        composeRule.onNodeWithTag("story_splash_overlay").performClick()
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.mainClock.advanceTimeBy(250L)
        composeRule.waitForIdle()
        assertEquals(1, finishedCount)
    }

    @Test
    fun overlay_completesImmediatelyWhenSkipImmediatelyTrue() {
        var finished = false
        composeRule.setContent {
            RoadEyeNexusTheme(pureOledBlack = true) {
                RoadEyeStorySplashOverlay(
                    pureOledBlack = true,
                    skipImmediately = true,
                    onFinished = { finished = true },
                )
            }
        }

        composeRule.waitForIdle()
        assertTrue(finished)
    }
}
