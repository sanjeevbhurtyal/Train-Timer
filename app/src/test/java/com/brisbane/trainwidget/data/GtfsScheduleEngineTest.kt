package com.brisbane.trainwidget.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime

class GtfsScheduleEngineTest {

    private fun sampleMeta(): RailMetadata {
        val stations = listOf(
            Station("place_censta", "Central", "Central station", -27.466, 153.026)
        )
        val platforms = mapOf(
            "600018" to PlatformInfo(0, "1"),
            "600017" to PlatformInfo(0, "2"),
            "600016" to PlatformInfo(0, "3"),
        )
        val routes = listOf(
            RailRoute("BRCL-5", "BRCL", "CL", "Cleveland", "Brisbane City - Cleveland", "#4778B2", "#FFFFFF"),
            RailRoute("BRFG-5", "BRFG", "FG", "Ferny Grove", "Brisbane City - Ferny Grove", "#D53E45", "#FFFFFF"),
        )
        val services = listOf(
            ServiceCalendar(
                id = "SUN",
                weekdayMask = 1 shl 6, // Sunday
                startDate = "20261201",
                endDate = "20261231",
                addedDates = emptySet(),
                removedDates = emptySet(),
            ),
            ServiceCalendar(
                id = "MON",
                weekdayMask = 1 shl 0, // Monday
                startDate = "20261201",
                endDate = "20261231",
                addedDates = emptySet(),
                removedDates = emptySet(),
            ),
        )
        return RailMetadata(
            generatedAt = "2026-12-20T10:00:00+10:00",
            feedVersion = "test",
            minDate = "20261201",
            maxDate = "20261231",
            stations = stations,
            platforms = platforms,
            platformCodes = listOf("", "1", "2", "3"),
            routes = routes,
            services = services,
            fallbackTemplates = mapOf("sunday" to listOf("SUN"), "weekday" to listOf("MON")),
        )
    }

    @Test
    fun buildsBoardWithNextByLineLiveDelayAndPlatformOverride() {
        val meta = sampleMeta()
        val trips = listOf(
            RailTrip("T_CL_1", routeIndex = 0, serviceIndex = 0, directionId = 0, headsign = "Cleveland"),
            RailTrip("T_FG_1", routeIndex = 1, serviceIndex = 0, directionId = 1, headsign = "Ferny Grove"),
            RailTrip("T_CL_2", routeIndex = 0, serviceIndex = 0, directionId = 0, headsign = "Cleveland"),
        )
        val tripIndexById = trips.withIndex().associate { (i, t) -> t.tripId to i }

        // Sunday 2026-12-20 10:20:00 AEST
        val nowEpoch = LocalDateTime.of(2026, 12, 20, 10, 20, 0)
            .atZone(GtfsScheduleEngine.BRISBANE_ZONE).toEpochSecond()

        val scheduled = listOf(
            ScheduledStop(10 * 3600 + 25 * 60, tripIndex = 0, platformIndex = 1), // CL 10:25 -> delayed +3m to 10:28
            ScheduledStop(10 * 3600 + 26 * 60, tripIndex = 1, platformIndex = 2), // FG 10:26 (on schedule)
            ScheduledStop(10 * 3600 + 40 * 60, tripIndex = 2, platformIndex = 1), // CL 10:40
        )

        val rtFeed = RtFeed(
            timestampEpochSec = nowEpoch,
            railTripUpdates = listOf(
                RtTripUpdate(
                    tripId = "T_CL_1",
                    routeId = "BRCL-5",
                    startDate = "20261220",
                    scheduleRelationship = 5, // active in Translink SEQ
                    stopTimeUpdates = listOf(
                        RtStopTimeUpdate(
                            stopSequence = 1,
                            stopId = "600016", // platform override to 3!
                            arrival = null,
                            departure = RtStopTimeEvent(delaySeconds = 180, timeEpochSec = nowEpoch + 8 * 60),
                            scheduleRelationship = 0,
                        )
                    ),
                )
            ),
        )

        val board = GtfsScheduleEngine.buildStationBoard(
            station = meta.stations.first(),
            stationIndex = 0,
            meta = meta,
            trips = trips,
            tripIndexById = tripIndexById,
            scheduledStops = scheduled,
            rtFeed = rtFeed,
            nowEpochSec = nowEpoch,
        )

        assertTrue(board.isLiveFeed)
        assertEquals(3, board.departures.size)
        // FG at 10:26 (6m) now beats delayed CL at 10:28 (8m)!
        assertEquals("FG", board.departures[0].lineCode)
        assertEquals(6, board.departures[0].minutesAway)
        assertFalse(board.departures[0].isLive)

        assertEquals("CL", board.departures[1].lineCode)
        assertEquals(8, board.departures[1].minutesAway)
        assertEquals("3", board.departures[1].platform)
        assertTrue(board.departures[1].isLive)
        assertEquals(180, board.departures[1].delaySeconds)

        // Line summary sorted by soonest
        assertEquals(2, board.lineSummaries.size)
        assertEquals("FG", board.lineSummaries[0].lineCode)
        assertEquals("CL", board.lineSummaries[1].lineCode)
        assertEquals(20, board.lineSummaries[1].followingMinutes)
    }

    @Test
    fun fallsBackOutsideBundledCalendarDateRange() {
        val meta = sampleMeta()
        val futureMonday = LocalDate.of(2027, 6, 7) // outside 2026-12 window
        val active = GtfsScheduleEngine.activeServiceIndicesForDate(meta, futureMonday)
        assertEquals(setOf(1), active)
    }
}
