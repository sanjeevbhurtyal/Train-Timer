package com.brisbane.trainwidget.data

import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlin.math.ceil

/**
 * Computes Brisbane (`Australia/Brisbane`, UTC+10) active service calendars, merges live
 * GTFS-RT updates (including delays, cancellations, platform overrides, and unscheduled trips),
 * handles overnight GTFS times (>= 24:00:00), and aggregates next train minutes by line.
 */
object GtfsScheduleEngine {

    val BRISBANE_ZONE: ZoneId = ZoneId.of("Australia/Brisbane")
    private val DATE_FMT: DateTimeFormatter = DateTimeFormatter.BASIC_ISO_DATE

    private val FALLBACK_LINE_NAMES = mapOf(
        "BD" to "Airport",
        "BN" to "Beenleigh",
        "BR" to "City",
        "CA" to "Caboolture",
        "CL" to "Cleveland",
        "DB" to "Doomben",
        "FG" to "Ferny Grove",
        "GY" to "Gympie North",
        "IP" to "Ipswich",
        "NA" to "Nambour",
        "RP" to "Redcliffe",
        "RW" to "Rosewood",
        "SH" to "Shorncliffe",
        "SP" to "Springfield",
        "VL" to "Gold Coast",
    )

    fun activeServiceIndicesForDate(
        meta: RailMetadata,
        date: LocalDate,
    ): Set<Int> {
        val ymd = date.format(DATE_FMT)
        val dayBit = date.dayOfWeek.value - 1 // Monday=0 .. Sunday=6
        val result = mutableSetOf<Int>()

        for ((idx, service) in meta.services.withIndex()) {
            val isAdded = ymd in service.addedDates
            val isRemoved = ymd in service.removedDates
            if (isRemoved) continue
            if (isAdded) {
                result.add(idx)
                continue
            }
            if (ymd >= service.startDate && ymd <= service.endDate) {
                if ((service.weekdayMask and (1 shl dayBit)) != 0) {
                    result.add(idx)
                }
            }
        }

        // If outside bundled feed window (e.g., months later without app rebuild),
        // gracefully fall back to the representative day-of-week timetable so the widget
        // still shows realistic Brisbane schedules alongside live GTFS-RT overrides.
        if (result.isEmpty()) {
            val key = when (date.dayOfWeek) {
                DayOfWeek.FRIDAY -> "friday"
                DayOfWeek.SATURDAY -> "saturday"
                DayOfWeek.SUNDAY -> "sunday"
                else -> "weekday"
            }
            val fallbackIds = meta.fallbackTemplates[key].orEmpty().toSet()
            for ((idx, service) in meta.services.withIndex()) {
                if (service.id in fallbackIds) {
                    result.add(idx)
                }
            }
        }

        return result
    }

    fun buildStationBoard(
        station: Station,
        stationIndex: Int,
        meta: RailMetadata,
        trips: List<RailTrip>,
        tripIndexById: Map<String, Int>,
        scheduledStops: List<ScheduledStop>,
        rtFeed: RtFeed?,
        nowEpochSec: Long,
        selectedLineCodes: Set<String> = emptySet(),
        windowHours: Long = 10,
        statusMessage: String? = null,
        destinationStation: Station? = null,
        destinationStationIndex: Int? = null,
        destinationStops: List<ScheduledStop> = emptyList(),
    ): StationBoard {
        val nowBrisbane = Instant.ofEpochSecond(nowEpochSec).atZone(BRISBANE_ZONE)
        val today = nowBrisbane.toLocalDate()
        val historyStartEpoch = nowEpochSec - 24 * 3600L
        val windowEndEpoch = nowEpochSec + windowHours * 3600L
        val graceEpoch = nowEpochSec - 30L // keep trains that just reached 0m briefly

        val activeDest = destinationStation?.takeIf { it.id != station.id }
        val activeDestIndex = if (activeDest != null) destinationStationIndex else null
        val destDepSecByTrip: Map<Int, Int>? = if (activeDest != null && destinationStops.isNotEmpty()) {
            HashMap<Int, Int>(destinationStops.size).apply {
                for (ds in destinationStops) {
                    val prev = this[ds.tripIndex]
                    if (prev == null || ds.departureSeconds > prev) {
                        this[ds.tripIndex] = ds.departureSeconds
                    }
                }
            }
        } else {
            null
        }

        fun destinationUpdate(trip: RtTripUpdate, origin: RtStopTimeUpdate): RtStopTimeUpdate? {
            if (activeDestIndex == null) return null
            return trip.stopTimeUpdates.firstOrNull {
                meta.platforms[it.stopId]?.stationIndex == activeDestIndex &&
                    (it.stopSequence == null || origin.stopSequence == null || it.stopSequence > origin.stopSequence)
            }
        }

        // Index live updates affecting this station keyed by tripId
        val rtByTripId = mutableMapOf<String, Pair<RtTripUpdate, RtStopTimeUpdate>>()
        val cancelledTripIds = mutableSetOf<String>()
        if (rtFeed != null) {
            for (tu in rtFeed.railTripUpdates) {
                if (tu.scheduleRelationship == GtfsRtParser.TRIP_SR_CANCELED ||
                    tu.scheduleRelationship == GtfsRtParser.TRIP_SR_DELETED
                ) {
                    cancelledTripIds.add(tu.tripId)
                    continue
                }
                for (stu in tu.stopTimeUpdates) {
                    val platInfo = meta.platforms[stu.stopId] ?: continue
                    if (platInfo.stationIndex == stationIndex) {
                        rtByTripId[tu.tripId] = tu to stu
                        break
                    }
                }
            }
        }

        val departures = mutableListOf<Departure>()
        val seenTripEpochs = mutableSetOf<String>()
        val matchedRtTrips = mutableSetOf<String>()
        val availableLineMap = linkedMapOf<String, RailLineOption>()

        // Yesterday's early trains can be stored as 24:xx on the preceding service day.
        for (dayOffset in -2L..1L) {
            val serviceDate = today.plusDays(dayOffset)
            val serviceMidnightEpoch = serviceDate.atStartOfDay(BRISBANE_ZONE).toEpochSecond()
            val activeServices = activeServiceIndicesForDate(meta, serviceDate)

            for (stop in scheduledStops) {
                val schedEpoch = serviceMidnightEpoch + stop.departureSeconds
                // Skip anything far outside our display window before looking up trips
                if (schedEpoch < historyStartEpoch - 3600L || schedEpoch > windowEndEpoch + 1800L) continue

                val trip = trips.getOrNull(stop.tripIndex) ?: continue
                if (trip.serviceIndex !in activeServices) continue
                if (activeDest != null) {
                    val destDepSec = destDepSecByTrip?.get(stop.tripIndex)
                    val stopsAfterOrigin = destDepSec != null && destDepSec > stop.departureSeconds
                    val terminatesAtDest = trip.headsign.equals(activeDest.name, ignoreCase = true)
                    if (!stopsAfterOrigin && !terminatesAtDest) continue
                }
                val route = meta.routes.getOrNull(trip.routeIndex) ?: continue

                availableLineMap.putIfAbsent(
                    route.lineCode,
                    RailLineOption(route.lineCode, route.lineName, route.colorHex, route.textColorHex),
                )

                var predictedEpoch = schedEpoch
                var delaySec = 0
                var platform = meta.platformCodes.getOrNull(stop.platformIndex).orEmpty()
                var isLive = false
                var isCancelled = trip.tripId in cancelledTripIds

                var destUpdate: RtStopTimeUpdate? = null
                val rtMatch = rtByTripId[trip.tripId]
                if (rtMatch != null) {
                    val (_, stu) = rtMatch
                    // Ensure this RT update matches this calendar instance (within 2h of scheduled)
                    val evTime = stu.departure?.timeEpochSec ?: stu.arrival?.timeEpochSec
                    val evDelay = stu.departure?.delaySeconds ?: stu.arrival?.delaySeconds
                    val nearMatch = evTime == null || kotlin.math.abs(evTime - schedEpoch) < 7200L
                    if (nearMatch) {
                        matchedRtTrips.add(trip.tripId)
                        destUpdate = destinationUpdate(rtMatch.first, stu)
                        if (destUpdate?.scheduleRelationship == GtfsRtParser.STOP_SR_SKIPPED) continue
                        // Skip terminus arrival-only RT updates with no departure event if another stop matches
                        if (stu.scheduleRelationship == GtfsRtParser.STOP_SR_SKIPPED) {
                            isCancelled = true
                        }
                        if (evTime != null) {
                            predictedEpoch = evTime
                            delaySec = evDelay ?: (evTime - schedEpoch).toInt()
                            isLive = true
                        } else if (evDelay != null) {
                            delaySec = evDelay
                            predictedEpoch = schedEpoch + evDelay
                            isLive = true
                        }
                        val livePlat = meta.platforms[stu.stopId]?.platformCode
                        if (!livePlat.isNullOrEmpty()) {
                            platform = livePlat
                        }
                    }
                }

                if (predictedEpoch < historyStartEpoch || predictedEpoch > windowEndEpoch) continue
                // Skip cancelled terminus arrivals (when RT says departure=null and arrival only at final stop)
                if (rtMatch != null && !isCancelled) {
                    val stu = rtMatch.second
                    if (stu.departure == null && stu.arrival != null && trip.headsign.equals(station.name, ignoreCase = true)) {
                        continue
                    }
                }

                // Static assets store the platform departure, a close estimate for arrival.
                val destSeconds = destDepSecByTrip?.get(stop.tripIndex)
                val arrival = destUpdate?.arrival?.timeEpochSec ?: destUpdate?.departure?.timeEpochSec
                    ?: destSeconds?.let {
                        serviceMidnightEpoch + it + (destUpdate?.arrival?.delaySeconds ?: delaySec)
                    }

                val dedupKey = "${trip.tripId}@${schedEpoch / 60}"
                if (!seenTripEpochs.add(dedupKey)) continue

                departures.add(
                    Departure(
                        tripId = trip.tripId,
                        routeShort = route.shortCode,
                        lineCode = route.lineCode,
                        lineName = route.lineName,
                        lineColorHex = route.colorHex,
                        lineTextColorHex = route.textColorHex,
                        headsign = trip.headsign.ifEmpty { route.lineName },
                        platform = platform,
                        scheduledEpochSec = schedEpoch,
                        predictedEpochSec = predictedEpoch,
                        delaySeconds = delaySec,
                        minutesAway = computeMinutesAway(predictedEpoch, nowEpochSec),
                        isLive = isLive,
                        isCancelled = isCancelled,
                        arrivalEpochSec = arrival?.takeIf { !isCancelled && it > predictedEpoch },
                    )
                )
            }
        }

        // Also surface any real-time rail trip for this station that wasn't matched in static schedules
        // (e.g., extra event trains or after bundled timetable end_date)
        if (rtFeed != null) {
            for ((tripId, pair) in rtByTripId) {
                if (tripId in matchedRtTrips) continue
                val (tu, stu) = pair
                val depTime = stu.departure?.timeEpochSec ?: continue
                if (depTime < historyStartEpoch || depTime > windowEndEpoch) continue

                val staticTripIdx = tripIndexById[tripId]
                val staticTrip = staticTripIdx?.let { trips.getOrNull(it) }
                val route = staticTrip?.let { meta.routes.getOrNull(it.routeIndex) }
                    ?: meta.routeIndexById[tu.routeId]?.let { meta.routes.getOrNull(it) }
                val lineCode = route?.lineCode ?: tu.routeId.take(4).takeLast(2)
                val lineName = route?.lineName ?: FALLBACK_LINE_NAMES[lineCode] ?: lineCode
                val headsign = staticTrip?.headsign?.ifEmpty { lineName } ?: lineName
                val destUpdate = destinationUpdate(tu, stu)
                if (destUpdate?.scheduleRelationship == GtfsRtParser.STOP_SR_SKIPPED) continue
                val arrival = destUpdate?.arrival?.timeEpochSec ?: destUpdate?.departure?.timeEpochSec
                if (activeDest != null) {
                    val matchesRtDest = arrival?.let { it > depTime }
                        ?: (destUpdate?.stopSequence != null && stu.stopSequence != null)
                    if (!matchesRtDest && !headsign.equals(activeDest.name, ignoreCase = true)) continue
                }
                val colorHex = route?.colorHex ?: "#1E6BB8"
                val textColorHex = route?.textColorHex ?: "#FFFFFF"
                val delaySec = stu.departure.delaySeconds ?: 0
                val plat = meta.platforms[stu.stopId]?.platformCode.orEmpty()

                availableLineMap.putIfAbsent(
                    lineCode,
                    RailLineOption(lineCode, lineName, colorHex, textColorHex),
                )

                departures.add(
                    Departure(
                        tripId = tripId,
                        routeShort = route?.shortCode ?: tu.routeId,
                        lineCode = lineCode,
                        lineName = lineName,
                        lineColorHex = colorHex,
                        lineTextColorHex = textColorHex,
                        headsign = headsign,
                        platform = plat,
                        scheduledEpochSec = depTime - delaySec,
                        predictedEpochSec = depTime,
                        delaySeconds = delaySec,
                        minutesAway = computeMinutesAway(depTime, nowEpochSec),
                        isLive = true,
                        isCancelled = stu.scheduleRelationship == GtfsRtParser.STOP_SR_SKIPPED,
                        arrivalEpochSec = arrival?.takeIf {
                            stu.scheduleRelationship != GtfsRtParser.STOP_SR_SKIPPED && it > depTime
                        },
                    )
                )
            }
        }

        // Sort all destination-matched departures first so line summaries stay complete
        // even when the user selects a single line filter in the widget or app.
        val allSorted = departures.sortedWith(compareBy<Departure> { it.predictedEpochSec }.thenBy { it.lineName })

        // Aggregate "minutes to next train by line" (non-cancelled, soonest first) across ALL lines
        // serving this station (or origin → destination pair).
        val byLine = linkedMapOf<String, MutableList<Departure>>()
        for (dep in allSorted) {
            if (dep.isCancelled || dep.predictedEpochSec < graceEpoch) continue
            val list = byLine.getOrPut(dep.lineCode) { mutableListOf() }
            if (list.size < 2) list.add(dep)
        }
        val lineSummaries = byLine.values.map { list ->
            val first = list[0]
            val second = list.getOrNull(1)
            LineNextSummary(
                lineCode = first.lineCode,
                lineName = first.lineName,
                colorHex = first.lineColorHex,
                textColorHex = first.lineTextColorHex,
                nextDeparture = first,
                followingMinutes = second?.minutesAway,
            )
        }.sortedBy { it.nextDeparture.predictedEpochSec }

        // Apply line filter to the departures list
        val filtered = if (selectedLineCodes.isEmpty()) {
            allSorted
        } else {
            allSorted.filter { it.lineCode in selectedLineCodes }
        }

        val (previous, upcoming) = filtered.partition { it.predictedEpochSec < graceEpoch }
        val anyLiveAtAll = rtFeed != null && rtFeed.railTripUpdates.isNotEmpty()
        return StationBoard(
            station = station,
            destinationStation = activeDest,
            generatedEpochSec = nowEpochSec,
            isLiveFeed = anyLiveAtAll,
            feedTimestampEpochSec = rtFeed?.timestampEpochSec?.takeIf { it > 0L },
            statusMessage = statusMessage,
            lineSummaries = lineSummaries,
            departures = upcoming,
            previousDepartures = previous,
            availableLines = availableLineMap.values.sortedBy { it.lineName },
        )
    }

    fun computeMinutesAway(predictedEpochSec: Long, nowEpochSec: Long): Int {
        val diff = predictedEpochSec - nowEpochSec
        if (diff < -30L) return (diff / 60).toInt().coerceAtMost(-1)
        if (diff <= 30L) return 0
        return ceil(diff / 60.0).toInt().coerceAtLeast(0)
    }

    fun formatTime(epochSec: Long): String {
        val zdt = Instant.ofEpochSecond(epochSec).atZone(BRISBANE_ZONE)
        val hour24 = zdt.hour
        val min = zdt.minute
        val amPm = if (hour24 < 12) "am" else "pm"
        val hour12 = when {
            hour24 == 0 -> 12
            hour24 > 12 -> hour24 - 12
            else -> hour24
        }
        return "$hour12:${min.toString().padStart(2, '0')} $amPm"
    }

    fun formatTime24(epochSec: Long): String {
        val zdt = Instant.ofEpochSecond(epochSec).atZone(BRISBANE_ZONE)
        return "${zdt.hour.toString().padStart(2, '0')}:${zdt.minute.toString().padStart(2, '0')}"
    }
}
