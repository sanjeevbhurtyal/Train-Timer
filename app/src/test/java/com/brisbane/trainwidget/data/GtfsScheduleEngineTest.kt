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

        val config = WidgetConfig(1, meta.stations.first().id, selectedLineCodes = emptySet(), walkMinutes = 6, carMinutes = 2)
        assertEquals("T_CL_1", board.nextReachableTrain(config.walkMinutes, nowEpoch)?.tripId)
        assertEquals("T_FG_1", board.nextReachableTrain(config.carMinutes, nowEpoch)?.tripId)
        val cancelled = board.departures.map { it.copy(isCancelled = it.tripId == "T_CL_1") }
        assertEquals("T_CL_2", board.copy(departures = cancelled).nextReachableTrain(config.walkMinutes, nowEpoch)?.tripId)
        assertEquals(null, board.nextReachableTrain(config.walkMinutes, nowEpoch + 20 * 60))
        assertEquals(null, board.nextReachableTrain(0, nowEpoch))

        // Line summary sorted by soonest
        assertEquals(2, board.lineSummaries.size)
        assertEquals("FG", board.lineSummaries[0].lineCode)
        assertEquals("CL", board.lineSummaries[1].lineCode)
        assertEquals(20, board.lineSummaries[1].followingMinutes)
    }

    @Test
    fun earlierServicesRespectTheLineAndDestinationWithoutChangingUpcomingTrains() {
        val meta = sampleMeta()
        val now = LocalDateTime.of(2026, 12, 21, 0, 10)
            .atZone(GtfsScheduleEngine.BRISBANE_ZONE).toEpochSecond()
        val trips = listOf(
            RailTrip("yesterday", 0, 0, 0, "Cleveland"),
            RailTrip("overnight", 0, 0, 0, "Cleveland"),
            RailTrip("otherLine", 1, 1, 0, "Cleveland"),
            RailTrip("otherDestination", 0, 1, 0, "Milton"),
            RailTrip("due", 0, 1, 0, "Cleveland"),
            RailTrip("next", 0, 1, 0, "Cleveland"),
        )
        val stops = listOf(23 * 3600, 24 * 3600 + 300, 360, 420, 570, 900)
            .mapIndexed { index, seconds -> ScheduledStop(seconds, index, 1) }
        val board = GtfsScheduleEngine.buildStationBoard(
            meta.stations.first(), 0, meta, trips, emptyMap(), stops, null, now,
            selectedLineCodes = setOf("CL"),
            destinationStation = Station("dest", "Cleveland", "Cleveland", 0.0, 0.0),
        )

        assertEquals(listOf("yesterday", "overnight"), board.previousDepartures.map { it.tripId })
        assertEquals("5 min ago", board.previousDepartures.last().minutesLabel())
        assertEquals(listOf("due", "next"), board.departures.map { it.tripId })
        assertEquals("due", board.lineSummaries.single().nextDeparture.tripId)
        assertEquals("next", board.nextReachableTrain(1, now)?.tripId)
    }

    @Test
    fun historyIncludesYesterdayMorningEvenWhenTheTripStartedTwoDaysAgo() {
        val meta = sampleMeta()
        val now = LocalDateTime.of(2026, 12, 22, 0, 10)
            .atZone(GtfsScheduleEngine.BRISBANE_ZONE).toEpochSecond()
        val board = GtfsScheduleEngine.buildStationBoard(
            meta.stations.first(), 0, meta,
            trips = listOf(RailTrip("sundayNight", 0, 0, 0, "Cleveland")),
            tripIndexById = emptyMap(),
            scheduledStops = listOf(ScheduledStop(24 * 3600 + 15 * 60, 0, 1)),
            rtFeed = null,
            nowEpochSec = now,
        )
        assertEquals(now - 24 * 3600 + 300, board.previousDepartures.single().predictedEpochSec)
        assertTrue(board.departures.isEmpty())
    }

    @Test
    fun fallsBackOutsideBundledCalendarDateRange() {
        val meta = sampleMeta()
        val futureMonday = LocalDate.of(2027, 6, 7) // outside 2026-12 window
        val active = GtfsScheduleEngine.activeServiceIndicesForDate(meta, futureMonday)
        assertEquals(setOf(1), active)
    }

    @Test
    fun keepsAllLineSummariesVisibleWhenFilteringByOneLine() {
        val meta = sampleMeta()
        val trips = listOf(
            RailTrip("T_CL_1", routeIndex = 0, serviceIndex = 0, directionId = 0, headsign = "Cleveland"),
            RailTrip("T_FG_1", routeIndex = 1, serviceIndex = 0, directionId = 1, headsign = "Ferny Grove"),
            RailTrip("T_CL_2", routeIndex = 0, serviceIndex = 0, directionId = 0, headsign = "Cleveland"),
        )
        val tripIndexById = trips.withIndex().associate { (i, t) -> t.tripId to i }
        val nowEpoch = LocalDateTime.of(2026, 12, 20, 10, 20, 0)
            .atZone(GtfsScheduleEngine.BRISBANE_ZONE).toEpochSecond()
        val scheduled = listOf(
            ScheduledStop(10 * 3600 + 25 * 60, tripIndex = 0, platformIndex = 1),
            ScheduledStop(10 * 3600 + 26 * 60, tripIndex = 1, platformIndex = 2),
            ScheduledStop(10 * 3600 + 40 * 60, tripIndex = 2, platformIndex = 1),
        )

        val board = GtfsScheduleEngine.buildStationBoard(
            station = meta.stations.first(),
            stationIndex = 0,
            meta = meta,
            trips = trips,
            tripIndexById = tripIndexById,
            scheduledStops = scheduled,
            rtFeed = null,
            nowEpochSec = nowEpoch,
            selectedLineCodes = setOf("FG"),
        )

        // Departures are filtered to FG only
        assertEquals(1, board.departures.size)
        assertEquals("FG", board.departures[0].lineCode)
        // Both CL and FG stay in lineSummaries so user can switch lines inside the widget
        assertEquals(setOf("CL", "FG"), board.lineSummaries.map { it.lineCode }.toSet())
    }

    @Test
    fun filtersServicesBetweenOriginAndDestinationIncludingTerminusAndReverse() {
        val central = Station("place_censta", "Central", "Central station", -27.466, 153.026)
        val milton = Station("place_milsta", "Milton", "Milton station", -27.468, 153.005)
        val cleveland = Station("place_clesta", "Cleveland", "Cleveland station", -27.526, 153.258)
        val stations = listOf(central, milton, cleveland)
        val platforms = mapOf(
            "600018" to PlatformInfo(0, "1"),
            "600020" to PlatformInfo(1, "1"),
            "600030" to PlatformInfo(2, "1"),
        )
        val routes = listOf(
            RailRoute("BRCL-5", "BRCL", "CL", "Cleveland", "Brisbane City - Cleveland", "#4778B2", "#FFFFFF"),
            RailRoute("IPBR-5", "IPBR", "BR", "City", "Ipswich - Brisbane City", "#666666", "#FFFFFF"),
            RailRoute("BRFG-5", "BRFG", "FG", "Ferny Grove", "Brisbane City - Ferny Grove", "#D53E45", "#FFFFFF"),
        )
        val services = listOf(
            ServiceCalendar("SUN", 1 shl 6, "20261201", "20261231", emptySet(), emptySet()),
        )
        val meta = RailMetadata(
            generatedAt = "2026-12-20T10:00:00+10:00",
            feedVersion = "test",
            minDate = "20261201",
            maxDate = "20261231",
            stations = stations,
            platforms = platforms,
            platformCodes = listOf("", "1"),
            routes = routes,
            services = services,
            fallbackTemplates = mapOf("sunday" to listOf("SUN")),
        )
        val trips = listOf(
            // Intermediate stop: Central 10:25 -> Milton 10:30 (matches Central->Milton)
            RailTrip("T_CEN_MIL_OUT", routeIndex = 0, serviceIndex = 0, directionId = 0, headsign = "Ipswich"),
            // Reverse direction: Milton 10:22 -> Central 10:27 (should NOT match Central->Milton!)
            RailTrip("T_MIL_CEN_IN", routeIndex = 1, serviceIndex = 0, directionId = 1, headsign = "Caboolture"),
            // Terminus headsign: Central 10:35 -> Cleveland (no pickup stop in Cleveland bin)
            RailTrip("T_CEN_CLE_TERM", routeIndex = 0, serviceIndex = 0, directionId = 0, headsign = "Cleveland"),
            // Unrelated trip going Central -> Ferny Grove
            RailTrip("T_CEN_FG", routeIndex = 2, serviceIndex = 0, directionId = 0, headsign = "Ferny Grove"),
        )
        val tripIndexById = trips.withIndex().associate { (i, t) -> t.tripId to i }
        val nowEpoch = LocalDateTime.of(2026, 12, 20, 10, 20, 0)
            .atZone(GtfsScheduleEngine.BRISBANE_ZONE).toEpochSecond()

        val centralStops = listOf(
            ScheduledStop(10 * 3600 + 25 * 60, tripIndex = 0, platformIndex = 1),
            ScheduledStop(10 * 3600 + 27 * 60, tripIndex = 1, platformIndex = 1),
            ScheduledStop(10 * 3600 + 35 * 60, tripIndex = 2, platformIndex = 1),
            ScheduledStop(10 * 3600 + 30 * 60, tripIndex = 3, platformIndex = 1),
        )
        val miltonStops = listOf(
            ScheduledStop(10 * 3600 + 30 * 60, tripIndex = 0, platformIndex = 1), // after Central 10:25
            ScheduledStop(10 * 3600 + 22 * 60, tripIndex = 1, platformIndex = 1), // before Central 10:27
        )

        // Central -> Milton
        val cenToMil = GtfsScheduleEngine.buildStationBoard(
            station = central,
            stationIndex = 0,
            meta = meta,
            trips = trips,
            tripIndexById = tripIndexById,
            scheduledStops = centralStops,
            rtFeed = null,
            nowEpochSec = nowEpoch,
            destinationStation = milton,
            destinationStationIndex = 1,
            destinationStops = miltonStops,
        )
        assertEquals(listOf("T_CEN_MIL_OUT"), cenToMil.departures.map { it.tripId })
        assertEquals("Milton", cenToMil.destinationStation?.name)
        assertEquals(nowEpoch + 600, cenToMil.departures.single().arrivalEpochSec)

        val live = RtFeed(nowEpoch, listOf(
            RtTripUpdate("T_CEN_MIL_OUT", "BRCL-5", "20261220", 0, listOf(
                RtStopTimeUpdate(1, "600018", null, RtStopTimeEvent(60, nowEpoch + 360), 0),
                RtStopTimeUpdate(2, "600020", RtStopTimeEvent(30, nowEpoch + 630), null, 0),
            ))
        ))
        for (originStops in listOf(centralStops, emptyList())) {
            val board = GtfsScheduleEngine.buildStationBoard(
                central, 0, meta, trips, tripIndexById, originStops, live, nowEpoch,
                destinationStation = milton, destinationStationIndex = 1, destinationStops = miltonStops,
            )
            assertEquals(nowEpoch + 630, board.departures.single().arrivalEpochSec)
        }

        // Reversed: Milton -> Central
        val milToCen = GtfsScheduleEngine.buildStationBoard(
            station = milton,
            stationIndex = 1,
            meta = meta,
            trips = trips,
            tripIndexById = tripIndexById,
            scheduledStops = miltonStops,
            rtFeed = null,
            nowEpochSec = nowEpoch,
            destinationStation = central,
            destinationStationIndex = 0,
            destinationStops = centralStops,
        )
        assertEquals(listOf("T_MIL_CEN_IN"), milToCen.departures.map { it.tripId })

        // Terminus destination match via headsign (empty destinationStops simulating skipped pickup_type=1)
        val cenToCle = GtfsScheduleEngine.buildStationBoard(
            station = central,
            stationIndex = 0,
            meta = meta,
            trips = trips,
            tripIndexById = tripIndexById,
            scheduledStops = centralStops,
            rtFeed = null,
            nowEpochSec = nowEpoch,
            destinationStation = cleveland,
            destinationStationIndex = 2,
            destinationStops = emptyList(),
        )
        assertEquals(listOf("T_CEN_CLE_TERM"), cenToCle.departures.map { it.tripId })
        assertEquals(null, cenToCle.departures.single().arrivalEpochSec)
    }

    @Test
    fun widgetClampsLinePages() {
        assertEquals(0 to 4, com.brisbane.trainwidget.widget.TrainWidgetProvider.resolveLinePage(15, 4, -1))
        assertEquals(2 to 4, com.brisbane.trainwidget.widget.TrainWidgetProvider.resolveLinePage(15, 4, 2))
        assertEquals(3 to 4, com.brisbane.trainwidget.widget.TrainWidgetProvider.resolveLinePage(15, 4, 99))
        assertEquals(0 to 1, com.brisbane.trainwidget.widget.TrainWidgetProvider.resolveLinePage(0, 4, 3))
    }
}
