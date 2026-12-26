package com.example

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CommunityHazardUnitTest {

    @Test
    fun cellIdsAndHazardIds_matchFirestoreRuleRegex_forAllHemispheres() {
        val cellRegex = Regex("^cell_-?[0-9]+_-?[0-9]+$")
        val idRegex = Regex("^[a-zA-Z0-9_\\-]+$")

        val samples = listOf(
            13.134 to 77.962,
            -33.868 to 151.209,
            37.774 to -122.419,
            -23.550 to -46.633,
        )
        samples.forEach { (lat, lng) ->
            val cell = CommunityHazardSpatial.cellIdFor(lat, lng)
            assertTrue("Bad cellId: $cell", cellRegex.matches(cell))
            val neighbors = CommunityHazardSpatial.nearbyCellIds(lat, lng)
            assertEquals(9, neighbors.size)
            assertEquals(9, neighbors.toSet().size)
            neighbors.forEach { assertTrue("Bad neighbor cellId: $it", cellRegex.matches(it)) }

            val potId = CommunityHazardSpatial.buildHazardId(CommunityHazardRecord.HAZARD_POTHOLE, lat, lng)
            val colId = CommunityHazardSpatial.buildHazardId(CommunityHazardRecord.HAZARD_COLLISION, lat, lng)
            assertTrue("Bad potId: $potId", idRegex.matches(potId))
            assertTrue("Bad colId: $colId", idRegex.matches(colId))
        }
        assertFalse(CommunityHazardSpatial.isValidCoordinate(0.0, 0.0))
        assertFalse(CommunityHazardSpatial.isValidCoordinate(Double.NaN, 77.0))
        assertTrue(CommunityHazardSpatial.isValidCoordinate(13.134, 77.962))
    }

    @Test
    fun buildVoicePrompt_formatsGoogleMapsStyleDistanceAndDriverCount() {
        assertEquals(
            "Heads up, Pothole reported 250 metres ahead.",
            CommunityHazardSpatial.buildVoicePrompt(CommunityHazardRecord.HAZARD_POTHOLE, 242, 1),
        )
        assertEquals(
            "Caution, Pothole 300 metres ahead, reported by 4 drivers.",
            CommunityHazardSpatial.buildVoicePrompt(CommunityHazardRecord.HAZARD_POTHOLE, 290, 4),
        )
        assertEquals(
            "Caution, Hard braking zone just ahead, reported by 2 drivers.",
            CommunityHazardSpatial.buildVoicePrompt(CommunityHazardRecord.HAZARD_COLLISION, 25, 2),
        )
        assertEquals(
            "Caution, Pothole 1.2 kilometres ahead, reported by 6 drivers.",
            CommunityHazardSpatial.buildVoicePrompt(CommunityHazardRecord.HAZARD_POTHOLE, 1210, 6),
        )
    }

    @Test
    fun evaluateNearbyHazards_prioritizesAheadWithinRadiusAndFiltersStale() {
        val userLat = 13.0000
        val userLng = 77.0000
        // ~278m north (ahead when heading 0 deg)
        val northAhead = CommunityHazardRecord(
            hazardId = "hz_pot_north",
            hazardType = CommunityHazardRecord.HAZARD_POTHOLE,
            lat = 13.0025,
            lng = 77.0000,
            reportCount = 5,
            lastReportedAtMs = 1_000_000L,
        )
        // ~167m south (behind when heading 0 deg)
        val southBehind = CommunityHazardRecord(
            hazardId = "hz_pot_south",
            hazardType = CommunityHazardRecord.HAZARD_POTHOLE,
            lat = 12.9985,
            lng = 77.0000,
            reportCount = 3,
            lastReportedAtMs = 1_000_000L,
        )
        // ~1.5km away (outside 500m radius)
        val farAway = CommunityHazardRecord(
            hazardId = "hz_pot_far",
            hazardType = CommunityHazardRecord.HAZARD_POTHOLE,
            lat = 13.0140,
            lng = 77.0000,
            reportCount = 9,
            lastReportedAtMs = 1_000_000L,
        )
        val results = CommunityHazardSpatial.evaluateNearbyHazards(
            hazards = listOf(southBehind, farAway, northAhead),
            userLat = userLat,
            userLng = userLng,
            speedMps = 12f,
            bearingDeg = 0f,
            alertRadiusM = 500,
            nowMs = 1_010_000L,
        )

        assertEquals(2, results.size)
        assertEquals("hz_pot_north", results.first().hazard.hazardId)
        assertTrue(results.first().isAhead)
        assertTrue(results.first().spokenPrompt.contains("reported by 5 drivers"))
        assertEquals("hz_pot_south", results[1].hazard.hazardId)
        assertFalse(results[1].isAhead)
    }

    @Test
    fun hazardAnnouncer_speaksOncePerStageWithCooldownAndSkipsBehindHazards() {
        val announcer = CommunityHazardAnnouncer(repeatCooldownMs = 60_000L)
        val record = CommunityHazardRecord(
            hazardId = "hz_pot_1",
            hazardType = CommunityHazardRecord.HAZARD_POTHOLE,
            reportCount = 3,
        )
        val approachingAhead = NearbyHazardAlert(
            hazard = record,
            distanceMeters = 300,
            bearingDeg = 0f,
            isAhead = true,
            spokenPrompt = "Caution, Pothole 300 metres ahead, reported by 3 drivers.",
            stage = AlertProximityStage.APPROACHING,
        )
        val approachingBehind = approachingAhead.copy(isAhead = false)
        val immediateAhead = approachingAhead.copy(
            distanceMeters = 80,
            stage = AlertProximityStage.IMMEDIATE,
        )

        assertFalse(announcer.shouldAnnounce(approachingBehind, nowMs = 1_000L))
        assertTrue(announcer.shouldAnnounce(approachingAhead, nowMs = 1_000L))
        assertFalse(announcer.shouldAnnounce(approachingAhead, nowMs = 15_000L))
        // Immediate stage fires once even inside approaching cooldown
        assertTrue(announcer.shouldAnnounce(immediateAhead, nowMs = 20_000L))
        assertFalse(announcer.shouldAnnounce(immediateAhead, nowMs = 30_000L))
        // After cooldown window expires, repeats cleanly
        assertTrue(announcer.shouldAnnounce(approachingAhead, nowMs = 70_000L))
    }

    @Test
    fun classifyMlHazard_mapsSurfaceAndAnomalyToCommunityTypes() {
        assertEquals(
            null,
            CommunityHazardRepository.classifyMlHazard(SurfaceMlLabel.SMOOTH, 0.99f, 20),
        )
        assertEquals(
            null,
            CommunityHazardRepository.classifyMlHazard(SurfaceMlLabel.HAZARD_SPIKE, 0.50f, 30),
        )
        assertEquals(
            CommunityHazardRecord.HAZARD_POTHOLE to LiveIslandSeverity.WARNING.name,
            CommunityHazardRepository.classifyMlHazard(SurfaceMlLabel.HAZARD_SPIKE, 0.78f, 45),
        )
        assertEquals(
            CommunityHazardRecord.HAZARD_POTHOLE to LiveIslandSeverity.CRITICAL.name,
            CommunityHazardRepository.classifyMlHazard(SurfaceMlLabel.HAZARD_SPIKE, 0.92f, 45),
        )
        assertEquals(
            CommunityHazardRecord.HAZARD_COLLISION to LiveIslandSeverity.CRITICAL.name,
            CommunityHazardRepository.classifyMlHazard(SurfaceMlLabel.ROUGH, 0.80f, 90),
        )
    }
}
