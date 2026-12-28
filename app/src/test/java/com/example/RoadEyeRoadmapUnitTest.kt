package com.example

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RoadEyeRoadmapUnitTest {

    @Test
    fun `latency tracker computes p50 p95 avg wraparound and reset`() {
        val tracker = MlLatencyTracker(capacity = 5)
        assertEquals(0, tracker.snapshot().sampleCount)
        assertEquals(0f, tracker.snapshot().p50Ms, 0.001f)

        // Ignore invalid readings
        tracker.record(Float.NaN)
        tracker.record(Float.POSITIVE_INFINITY)
        tracker.record(-1.5f)
        assertEquals(0, tracker.snapshot().sampleCount)

        // Record 7 values so ring buffer wraps and retains [3, 4, 5, 6, 7]
        listOf(10f, 20f, 3f, 4f, 5f, 6f, 7f).forEach { tracker.record(it) }
        val snap = tracker.snapshot()
        assertEquals(5, snap.sampleCount)
        assertEquals(5f, snap.p50Ms, 0.001f)
        assertEquals(6f, snap.p95Ms, 0.001f)
        assertEquals(5f, snap.avgMs, 0.001f)

        tracker.reset()
        assertEquals(0, tracker.snapshot().sampleCount)
    }

    @Test
    fun `ml evaluator confidence margin and uncertainty gating`() {
        val certainProbs = listOf(
            SurfaceClassProbability(SurfaceMlLabel.SMOOTH, 0.82f),
            SurfaceClassProbability(SurfaceMlLabel.MODERATE, 0.14f),
            SurfaceClassProbability(SurfaceMlLabel.ROUGH, 0.03f),
            SurfaceClassProbability(SurfaceMlLabel.HAZARD_SPIKE, 0.01f),
        )
        val certainMargin = RoadEyeMlEvaluator.confidenceMargin(certainProbs)
        assertEquals(0.68f, certainMargin, 0.001f)
        assertFalse(RoadEyeMlEvaluator.isUncertainPrediction(0.82f, certainMargin))

        val lowMarginProbs = listOf(
            SurfaceClassProbability(SurfaceMlLabel.MODERATE, 0.56f),
            SurfaceClassProbability(SurfaceMlLabel.ROUGH, 0.44f),
            SurfaceClassProbability(SurfaceMlLabel.SMOOTH, 0.0f),
            SurfaceClassProbability(SurfaceMlLabel.HAZARD_SPIKE, 0.0f),
        )
        val lowMargin = RoadEyeMlEvaluator.confidenceMargin(lowMarginProbs)
        assertEquals(0.12f, lowMargin, 0.001f)
        assertTrue(RoadEyeMlEvaluator.isUncertainPrediction(0.56f, lowMargin))
        assertTrue(RoadEyeMlEvaluator.isUncertainPrediction(0.50f, 0.30f))
    }

    @Test
    fun `ml evaluator computes precision recall f1 and confusion matrix accurately`() {
        val samples = listOf(
            SurfaceMlLabel.SMOOTH to floatArrayOf(0f),
            SurfaceMlLabel.SMOOTH to floatArrayOf(0f),
            SurfaceMlLabel.MODERATE to floatArrayOf(1f),
            SurfaceMlLabel.MODERATE to floatArrayOf(2f), // FP for ROUGH, FN for MODERATE
            SurfaceMlLabel.ROUGH to floatArrayOf(2f),
            SurfaceMlLabel.HAZARD_SPIKE to floatArrayOf(3f),
        )
        val report = RoadEyeMlEvaluator.evaluate(samples) { input ->
            FloatArray(4) { idx -> if (idx == input[0].toInt()) 1f else 0f }
        }
        assertEquals(6, report.totalSamples)
        assertEquals(5f / 6f, report.overallAccuracy, 0.001f)

        val smooth = report.perClass[SurfaceMlLabel.SMOOTH.ordinal]
        assertEquals(2, smooth.truePositives)
        assertEquals(1f, smooth.precision, 0.001f)
        assertEquals(1f, smooth.recall, 0.001f)
        assertEquals(1f, smooth.f1, 0.001f)

        val moderate = report.perClass[SurfaceMlLabel.MODERATE.ordinal]
        assertEquals(1, moderate.truePositives)
        assertEquals(0, moderate.falsePositives)
        assertEquals(1, moderate.falseNegatives)
        assertEquals(1f, moderate.precision, 0.001f)
        assertEquals(0.5f, moderate.recall, 0.001f)
        assertEquals(2f / 3f, moderate.f1, 0.001f)

        val rough = report.perClass[SurfaceMlLabel.ROUGH.ordinal]
        assertEquals(1, rough.truePositives)
        assertEquals(1, rough.falsePositives)
        assertEquals(0, rough.falseNegatives)
        assertEquals(0.5f, rough.precision, 0.001f)
        assertEquals(1f, rough.recall, 0.001f)
        assertEquals(2f / 3f, rough.f1, 0.001f)

        assertEquals(1, report.confusionMatrix[SurfaceMlLabel.MODERATE.ordinal][SurfaceMlLabel.ROUGH.ordinal])
    }

    @Test
    fun `mirrored surface model produces valid probability distributions across road regimes`() {
        val probes = listOf(
            // Smooth highway cruise
            SurfaceMlLabel.SMOOTH to floatArrayOf(0.08f, 0.05f, 0.04f, 0.05f, 0.6f, 0.2f, 0.2f, 0.2f),
            // High vertical spike + jerk + crest factor
            SurfaceMlLabel.HAZARD_SPIKE to floatArrayOf(0.85f, 1.4f, 1.6f, 0.5f, 0.4f, 0.5f, 0.5f, 1.2f),
        )
        for ((_, features) in probes) {
            val probs = RoadEyeSurfaceModelWeights.inferFallback(features)
            assertEquals(4, probs.size)
            assertEquals(1f, probs.sum(), 0.01f)
            assertTrue(probs.all { it in 0f..1f })
        }
        val report = RoadEyeMlEvaluator.evaluate(probes)
        assertEquals(2, report.totalSamples)
        assertTrue(report.overallAccuracy >= 0.5f)
    }

    @Test
    fun `hazard freshness decay confidence score and verification tiers`() {
        val now = 1_700_000_000_000L
        assertEquals(1f, CommunityHazardSpatial.freshnessScore(now, now), 0.001f)
        assertEquals(
            0.5f,
            CommunityHazardSpatial.freshnessScore(now - CommunityHazardSpatial.HALF_LIFE_MS, now),
            0.01f,
        )
        assertEquals(
            0f,
            CommunityHazardSpatial.freshnessScore(now - CommunityHazardSpatial.MAX_HAZARD_AGE_MS, now),
            0.001f,
        )

        val verified = CommunityHazardRecord(
            hazardId = "hz_pot_1",
            hazardType = CommunityHazardRecord.HAZARD_POTHOLE,
            severity = "CRITICAL",
            lat = 13.134,
            lng = 77.962,
            reportCount = 4,
            reporterUids = listOf("u1", "u2", "u3", "u4"),
            lastReportedAtMs = now,
        )
        val verifiedScore = CommunityHazardSpatial.confidenceScore(verified, now)
        assertTrue(verifiedScore >= 85)
        assertEquals(
            HazardVerificationTier.VERIFIED,
            CommunityHazardSpatial.verificationTier(verifiedScore, verified.reportCount),
        )

        val staleSingle = verified.copy(
            hazardId = "hz_pot_2",
            severity = "CAUTION",
            reportCount = 1,
            reporterUids = listOf("u1"),
            lastReportedAtMs = now - (10L * 24L * 60L * 60L * 1000L),
        )
        val staleScore = CommunityHazardSpatial.confidenceScore(staleSingle, now)
        assertTrue(staleScore < 25)
        assertEquals(
            HazardVerificationTier.UNVERIFIED,
            CommunityHazardSpatial.verificationTier(staleScore, staleSingle.reportCount),
        )
    }

    @Test
    fun `duplicate hazards within cluster radius merge unique reporters and newest timestamp`() {
        val baseTime = 1_700_000_000_000L
        val h1 = CommunityHazardRecord(
            hazardId = "hz_pot_a",
            hazardType = CommunityHazardRecord.HAZARD_POTHOLE,
            lat = 13.13400,
            lng = 77.96200,
            reportCount = 2,
            reporterUids = listOf("u1", "u2"),
            lastReportedAtMs = baseTime,
        )
        // ~22 m north (inside 75 m radius)
        val h2 = h1.copy(
            hazardId = "hz_pot_b",
            lat = 13.13420,
            reportCount = 1,
            reporterUids = listOf("u2", "u3"),
            lastReportedAtMs = baseTime + 5_000L,
        )
        // ~220 m away (outside 75 m radius)
        val h3 = h1.copy(
            hazardId = "hz_pot_c",
            lat = 13.13600,
            reportCount = 1,
            reporterUids = listOf("u4"),
            lastReportedAtMs = baseTime,
        )
        // Same spot as h1, different type -> must remain separate
        val h4 = h1.copy(
            hazardId = "hz_col_a",
            hazardType = CommunityHazardRecord.HAZARD_COLLISION,
            reportCount = 1,
            reporterUids = listOf("u5"),
            lastReportedAtMs = baseTime,
        )

        val clustered = CommunityHazardSpatial.clusterDuplicateHazards(listOf(h1, h2, h3, h4))
        assertEquals(3, clustered.size)
        val merged = clustered.first { it.hazardId == "hz_pot_a" }
        assertEquals(3, merged.reportCount)
        assertEquals(setOf("u1", "u2", "u3"), merged.reporterUids.toSet())
        assertEquals(baseTime + 5_000L, merged.lastReportedAtMs)
    }

    @Test
    fun `obd2 supported pid discovery categorizes dtcs and builds diagnostic report`() {
        // Standard Mode 01 PID 00 bitmask: 41 00 BE 1F A8 13
        val supported = Obd2PidParser.parseSupportedPids("41 00 BE 1F A8 13\r>", basePid = 0x00)
        assertTrue("0101" in supported)
        assertTrue("0105" in supported)
        assertTrue("010C" in supported)
        assertTrue("010D" in supported)
        assertTrue("0111" in supported)
        assertTrue("0120" in supported)
        assertFalse("0102" in supported)

        assertTrue(Obd2PidParser.parseSupportedPids("NO DATA").isEmpty())

        assertEquals("Powertrain", Obd2PidParser.categorizeDtc("P0300"))
        assertEquals("Chassis", Obd2PidParser.categorizeDtc("C0035"))
        assertEquals("Body", Obd2PidParser.categorizeDtc("B0001"))
        assertEquals("Network", Obd2PidParser.categorizeDtc("U0100"))

        val warningState = Obd2State(
            connected = true,
            protocol = "ISO 15765-4 (CAN 11/500)",
            coolantTempC = 108,
            rpm = 6200,
            dtcs = listOf("P0300", "U0100", "P0300"),
        )
        val report = Obd2PidParser.buildDiagnosticReport(
            obd2State = warningState,
            supportedPids = supported,
            generatedAtMs = 42L,
        )
        assertEquals("ATTENTION_REQUIRED", report.healthStatus)
        assertTrue(report.coolantWarning)
        assertTrue(report.highRpmWarning)
        assertEquals(supported.size, report.supportedPidCount)
        assertEquals(listOf("P0300"), report.dtcsBySystem["Powertrain"])
        assertEquals(listOf("U0100"), report.dtcsBySystem["Network"])

        val healthyReport = Obd2PidParser.buildDiagnosticReport(
            obd2State = Obd2State(connected = true, protocol = "CAN", coolantTempC = 88, rpm = 2100),
            supportedPids = setOf("010C", "010D"),
        )
        assertEquals("HEALTHY", healthyReport.healthStatus)
        assertFalse(healthyReport.coolantWarning)
        assertFalse(healthyReport.highRpmWarning)
    }
}
