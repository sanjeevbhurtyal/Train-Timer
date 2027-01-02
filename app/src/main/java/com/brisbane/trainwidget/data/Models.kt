package com.brisbane.trainwidget.data

data class Station(
    val id: String,
    val name: String,
    val fullName: String,
    val lat: Double,
    val lon: Double,
)

data class RailRoute(
    val id: String,
    val shortCode: String,
    val lineCode: String,
    val lineName: String,
    val longName: String,
    val colorHex: String,
    val textColorHex: String,
)

data class ServiceCalendar(
    val id: String,
    val weekdayMask: Int, // bit 0=Mon .. bit 6=Sun
    val startDate: String, // YYYYMMDD
    val endDate: String,   // YYYYMMDD
    val addedDates: Set<String>,
    val removedDates: Set<String>,
)

data class RailTrip(
    val tripId: String,
    val routeIndex: Int,
    val serviceIndex: Int,
    val directionId: Int,
    val headsign: String,
)

data class ScheduledStop(
    val departureSeconds: Int,
    val tripIndex: Int,
    val platformIndex: Int,
)

data class PlatformInfo(
    val stationIndex: Int,
    val platformCode: String,
)

data class RailMetadata(
    val generatedAt: String,
    val feedVersion: String,
    val minDate: String,
    val maxDate: String,
    val stations: List<Station>,
    val platforms: Map<String, PlatformInfo>,
    val platformCodes: List<String>,
    val routes: List<RailRoute>,
    val services: List<ServiceCalendar>,
    val fallbackTemplates: Map<String, List<String>>,
) {
    val routeIndexById: Map<String, Int> by lazy {
        routes.withIndex().associate { (i, r) -> r.id to i }
    }
    val stationById: Map<String, Station> by lazy {
        stations.associateBy { it.id }
    }
    val stationIndexById: Map<String, Int> by lazy {
        stations.withIndex().associate { (i, s) -> s.id to i }
    }
}

data class Departure(
    val tripId: String,
    val routeShort: String,
    val lineCode: String,
    val lineName: String,
    val lineColorHex: String,
    val lineTextColorHex: String,
    val headsign: String,
    val platform: String,
    val scheduledEpochSec: Long,
    val predictedEpochSec: Long,
    val delaySeconds: Int,
    val minutesAway: Int,
    val isLive: Boolean,
    val isCancelled: Boolean = false,
    val arrivalEpochSec: Long? = null,
) {
    fun minutesLabel(): String = when {
        isCancelled -> "Canc"
        minutesAway <= -60 -> "${-minutesAway / 60}h ${-minutesAway % 60}m ago"
        minutesAway < 0 -> "${-minutesAway} min ago"
        minutesAway == 0 -> "Due"
        minutesAway < 60 -> "$minutesAway min"
        else -> {
            val h = minutesAway / 60
            val m = minutesAway % 60
            if (m == 0) "${h}h" else "${h}h ${m}m"
        }
    }

    fun compactMinutesLabel(): String = when {
        isCancelled -> "CXL"
        minutesAway <= 0 -> "Due"
        minutesAway < 60 -> "${minutesAway}m"
        else -> {
            val h = minutesAway / 60
            val m = minutesAway % 60
            if (m == 0) "${h}h" else "${h}h${m}"
        }
    }
}

data class LineNextSummary(
    val lineCode: String,
    val lineName: String,
    val colorHex: String,
    val textColorHex: String,
    val nextDeparture: Departure,
    val followingMinutes: Int?, // second train on the same line, if available
)

data class StationBoard(
    val station: Station,
    val destinationStation: Station? = null,
    val generatedEpochSec: Long,
    val isLiveFeed: Boolean,
    val feedTimestampEpochSec: Long?,
    val statusMessage: String?,
    val lineSummaries: List<LineNextSummary>,
    val departures: List<Departure>,
    val availableLines: List<RailLineOption>,
    val previousDepartures: List<Departure> = emptyList(),
) {
    fun nextReachableTrain(travelMinutes: Int, nowEpochSec: Long): Departure? {
        if (travelMinutes <= 0) return null
        val earliest = nowEpochSec + travelMinutes * 60L
        return departures.firstOrNull { !it.isCancelled && it.predictedEpochSec > earliest }
    }
}

data class RailLineOption(
    val lineCode: String,
    val lineName: String,
    val colorHex: String,
    val textColorHex: String,
)

data class FavouriteRoute(val from: String, val to: String)

data class WidgetConfig(
    val appWidgetId: Int,
    val stationId: String,
    val destinationStationId: String? = null,
    val selectedLineCodes: Set<String>, // empty = show all lines
    val showLineSummary: Boolean = true,
    val linePage: Int = 0,
    val favourites: List<FavouriteRoute> = emptyList(),
    val favouritePage: Int = 0,
    val walkMinutes: Int = 0,
    val carMinutes: Int = 0,
) {
    companion object {
        const val FAVOURITES_PER_PAGE = 2
    }

    val visibleFavouriteIndices: IntRange
        get() {
            val start = favouritePage * FAVOURITES_PER_PAGE
            return start until minOf(start + FAVOURITES_PER_PAGE, favourites.size)
        }

    fun moveFavouritePage(delta: Int): WidgetConfig {
        val lastPage = favourites.lastIndex.coerceAtLeast(0) / FAVOURITES_PER_PAGE
        return copy(favouritePage = (favouritePage + delta).coerceIn(0, lastPage))
    }

    fun toggleFavourite(route: FavouriteRoute? = destinationStationId?.let { FavouriteRoute(stationId, it) }): WidgetConfig {
        if (route == null) return this
        if (route in favourites) {
            return copy(favourites = favourites - route).moveFavouritePage(0)
        }
        return copy(favourites = favourites + route, favouritePage = favourites.size / FAVOURITES_PER_PAGE)
    }

    fun selectFavourite(index: Int): WidgetConfig {
        val route = favourites.getOrNull(index) ?: return this
        return copy(
            stationId = route.from,
            destinationStationId = route.to,
            selectedLineCodes = emptySet(),
            linePage = 0,
        )
    }
}

data class RtStopTimeEvent(
    val delaySeconds: Int?,
    val timeEpochSec: Long?,
)

data class RtStopTimeUpdate(
    val stopSequence: Int?,
    val stopId: String,
    val arrival: RtStopTimeEvent?,
    val departure: RtStopTimeEvent?,
    val scheduleRelationship: Int, // 0=SCHEDULED, 1=SKIPPED, 2=NO_DATA
)

data class RtTripUpdate(
    val tripId: String,
    val routeId: String,
    val startDate: String,
    val scheduleRelationship: Int, // 0=SCHEDULED, 3=CANCELED, 5=DUPLICATED/REPLACEMENT (active in SEQ), 7=DELETED
    val stopTimeUpdates: List<RtStopTimeUpdate>,
)

data class RtFeed(
    val timestampEpochSec: Long,
    val railTripUpdates: List<RtTripUpdate>,
)
