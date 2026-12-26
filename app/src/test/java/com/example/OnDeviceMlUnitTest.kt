package com.example

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OnDeviceMlUnitTest {

    @Test
    fun bundledTfliteAsset_hasValidTfl3HeaderAndAlignedBuffers() {
        val candidates = listOf(
            File("src/main/assets/roadeye_surface_classifier.tflite"),
            File("app/src/main/assets/roadeye_surface_classifier.tflite"),
        )
        val modelFile = candidates.firstOrNull { it.isFile }
        assertTrue("Expected bundled .tflite asset in app/src/main/assets", modelFile != null)
        val bytes = modelFile!!.readBytes()
        assertTrue("Model should be non-empty", bytes.size > 1000)
        assertEquals("TFL3", String(bytes, 4, 4, Charsets.US_ASCII))

        val bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val root = bb.getInt(0)
        val vtable = root - bb.getInt(root)
        val versionFieldOffset = bb.getShort(vtable + 4).toInt()
        assertEquals(3, bb.getInt(root + versionFieldOffset))
    }

    @Test
    fun surfaceModel_classifiesAllFourRoadRegimesWithNormalizedProbabilities() {
        val cases = listOf(
            SurfaceMlLabel.SMOOTH to floatArrayOf(0.08f, 0.06f, 0.05f, 0.04f, 0.40f, 0.30f, 0.20f, 0.20f),
            SurfaceMlLabel.MODERATE to floatArrayOf(0.38f, 0.32f, 0.30f, 0.25f, 0.50f, 0.55f, 0.45f, 0.42f),
            SurfaceMlLabel.ROUGH to floatArrayOf(0.95f, 0.52f, 0.72f, 0.65f, 0.45f, 0.80f, 0.65f, 0.50f),
            SurfaceMlLabel.HAZARD_SPIKE to floatArrayOf(0.85f, 1.45f, 1.40f, 0.90f, 0.50f, 0.85f, 0.70f, 1.25f),
        )

        cases.forEach { (expected, input) ->
            val raw = RoadEyeSurfaceModelWeights.inferFallback(input)
            assertEquals(4, raw.size)
            val sum = raw.sum()
            assertEquals("Probabilities must sum to 1 for $expected", 1.0f, sum, 0.01f)
            val bestIdx = raw.indices.maxByOrNull { raw[it] } ?: -1
            assertEquals(expected, SurfaceMlLabel.entries[bestIdx])
            assertTrue("Expected confident prediction for $expected, got ${raw[bestIdx]}", raw[bestIdx] > 0.7f)
        }
    }

    @Test
    fun featureExtractor_normalizesAndClampsExtremeTelemetry() {
        val snap = TelemetrySnapshot(
            sensors = SensorsState(
                linearAccel = Vector3State(x = 0.2f, y = 0.3f, z = 45f),
                gyro = Vector3State(x = 1.0f, y = 1.0f, z = 1.0f),
                audio = AudioTelemetryState(active = true, rmsDbfs = -10f, zcrHz = 2400f),
                gps = GpsState(speedMps = 100f, hasFix = true),
            ),
            roadIntelligence = RoadIntelligenceState(vibrationRms = 2.0f),
        )
        val features = RoadEyeFeatureExtractor.extract(
            snapshot = snap,
            accelJerkMps3 = 120f,
            peakLinearAccelMps2 = 50f,
        )
        assertTrue(features.verticalPeak in 0f..3.0f)
        assertTrue(features.accelJerk in 0f..3.0f)
        assertTrue(features.speed in 0f..2.0f)
        assertTrue(features.audioRms in 0f..1.5f)
        assertTrue(features.crestFactor in 0f..2.0f)
    }

    @Test
    fun onlineAnomalyDetector_learnsBaselineFlagsSpikeAndResets() {
        val detector = OnlineDrivingAnomalyDetector(warmupSamples = 20)
        val calmSnapshot = TelemetrySnapshot(
            sensors = SensorsState(linearAccel = Vector3State(0.1f, 0.1f, 0.2f)),
            obd2 = Obd2State(connected = true, throttlePos = 10f),
        )
        val calmFeatures = MlFeatureVector(
            vibrationRms = 0.08f,
            verticalPeak = 0.07f,
            accelJerk = 0.06f,
            gyroMag = 0.05f,
            speed = 0.4f,
            audioRms = 0.30f,
            audioZcr = 0.25f,
            crestFactor = 0.25f,
        )

        repeat(20) {
            val eval = detector.evaluate(calmFeatures, calmSnapshot)
            assertFalse("Calm baseline should not trigger anomaly", eval.isAnomalyDetected)
        }

        val calibratedEval = detector.evaluate(calmFeatures, calmSnapshot)
        assertEquals(1.0f, calibratedEval.baselineProgress, 0.001f)
        assertEquals(DrivingStyleClass.ECO_SMOOTH, calibratedEval.drivingStyle)

        val spikeSnapshot = TelemetrySnapshot(
            sensors = SensorsState(
                linearAccel = Vector3State(5.5f, 6.2f, 14.0f),
                gyro = Vector3State(1.2f, 0.8f, 1.5f),
            ),
            obd2 = Obd2State(connected = true, throttlePos = 85f),
        )
        val spikeFeatures = MlFeatureVector(
            vibrationRms = 1.6f,
            verticalPeak = 1.8f,
            accelJerk = 1.9f,
            gyroMag = 1.4f,
            speed = 0.5f,
            audioRms = 1.1f,
            audioZcr = 0.9f,
            crestFactor = 1.4f,
        )
        val spikeEval = detector.evaluate(spikeFeatures, spikeSnapshot)
        assertTrue("Expected sharp spike to trigger anomaly (z=${spikeEval.zScore})", spikeEval.isAnomalyDetected)
        assertTrue("Expected elevated anomaly score", spikeEval.anomalyScore >= 60)

        detector.reset()
        val afterReset = detector.evaluate(calmFeatures, calmSnapshot)
        assertEquals(1, afterReset.baselineSampleCount)
        assertEquals(DrivingStyleClass.CALIBRATING, afterReset.drivingStyle)
    }

    @Test
    fun shouldAutoReportHazard_enforcesThresholdsAndCooldown() {
        assertFalse(
            OnDeviceMlManager.shouldAutoReportHazard(
                predictedSurface = SurfaceMlLabel.ROUGH,
                confidence = 0.95f,
                isAnomalyDetected = false,
                anomalyScore = 40,
                lastReportAtMs = 0L,
                nowMs = 10_000L,
            ),
        )
        assertFalse(
            OnDeviceMlManager.shouldAutoReportHazard(
                predictedSurface = SurfaceMlLabel.HAZARD_SPIKE,
                confidence = 0.65f,
                isAnomalyDetected = false,
                anomalyScore = 50,
                lastReportAtMs = 0L,
                nowMs = 10_000L,
            ),
        )
        assertTrue(
            OnDeviceMlManager.shouldAutoReportHazard(
                predictedSurface = SurfaceMlLabel.HAZARD_SPIKE,
                confidence = 0.80f,
                isAnomalyDetected = false,
                anomalyScore = 40,
                lastReportAtMs = 0L,
                nowMs = 10_000L,
            ),
        )
        // Cooldown blocks repeat inside 20s window
        assertFalse(
            OnDeviceMlManager.shouldAutoReportHazard(
                predictedSurface = SurfaceMlLabel.HAZARD_SPIKE,
                confidence = 0.95f,
                isAnomalyDetected = true,
                anomalyScore = 95,
                lastReportAtMs = 10_000L,
                nowMs = 25_000L,
            ),
        )
        // Severe anomaly after cooldown triggers even on non-HAZARD surface class
        assertTrue(
            OnDeviceMlManager.shouldAutoReportHazard(
                predictedSurface = SurfaceMlLabel.MODERATE,
                confidence = 0.80f,
                isAnomalyDetected = true,
                anomalyScore = 88,
                lastReportAtMs = 10_000L,
                nowMs = 35_000L,
            ),
        )
    }
}
