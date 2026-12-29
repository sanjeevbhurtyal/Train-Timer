package com.brisbane.trainwidget.data

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Loads downloaded or bundled Queensland Rail GTFS static assets
 * and overlays live Translink SEQ GTFS-Realtime TripUpdates (public, no API key required).
 */
class RailRepository internal constructor(private val bundles: GtfsBundleManager) {

    private val loadMutex = Mutex()
    private val updateMutex = Mutex()
    private val rtMutex = Mutex()

    private var cachedMeta: RailMetadata? = null
    private var cachedTrips: List<RailTrip>? = null
    private var cachedTripIndexById: Map<String, Int>? = null
    private var cachedRouteIds: Set<String>? = null
    private val stationScheduleCache = LinkedHashMap<String, List<ScheduledStop>>(8, 0.75f, true)

    @Volatile
    private var cachedRtFeed: RtFeed? = null

    @Volatile
    private var cachedRtFetchedEpochSec: Long = 0L

    internal suspend fun updateStaticSchedule(manifest: GtfsManifest, download: () -> InputStream): Boolean =
        updateMutex.withLock {
            if (loadMutex.withLock { bundles.isCurrent(manifest) }) return@withLock false
            bundles.prepare(manifest, download)
            reloadStaticSchedule { bundles.activate(manifest) }
            bundles.cleanUp(manifest.sha256)
            true
        }

    internal suspend fun reloadStaticSchedule(activate: () -> Unit = {}) = loadMutex.withLock {
        activate()
        clearStaticCaches()
    }

    private fun clearStaticCaches() {
        cachedMeta = null
        cachedTrips = null
        cachedTripIndexById = null
        cachedRouteIds = null
        stationScheduleCache.clear()
    }

    // All indices in one board must come from the same version, including on fallback.
    private suspend fun <T> readStatic(block: () -> T): T = loadMutex.withLock {
        try {
            block()
        } catch (e: Exception) {
            if (!bundles.fallBackToApk()) throw e
            clearStaticCaches()
            block()
        }
    }

    suspend fun getMetadata(): RailMetadata = withContext(Dispatchers.IO) {
        readStatic { metadata() }
    }

    private fun metadata(): RailMetadata =
        cachedMeta ?: RailAssets.readMetadata(bundles.openAsset("rail_meta.json")).also {
            cachedMeta = it
            cachedRouteIds = it.routes.mapTo(HashSet(it.routes.size)) { r -> r.id }
        }

    private data class BoardData(
        val meta: RailMetadata,
        val routeIds: Set<String>,
        val trips: List<RailTrip>,
        val tripIndexById: Map<String, Int>,
        val station: Station,
        val stops: List<ScheduledStop>,
        val destination: Station?,
        val destinationStops: List<ScheduledStop>,
    )

    suspend fun getStationBoard(
        stationId: String,
        selectedLineCodes: Set<String> = emptySet(),
        forceRefreshRt: Boolean = false,
        allowNetwork: Boolean = true,
        destinationStationId: String? = null,
    ): StationBoard = withContext(Dispatchers.IO) {
        val data = readStatic {
            val meta = metadata()
            if (cachedTrips == null) {
                val (trips, index) = RailAssets.readTrips(bundles.openAsset("rail_trips.tsv"))
                cachedTrips = trips
                cachedTripIndexById = index
            }
            val station = meta.stationById[stationId]
                ?: meta.stationById[WidgetPrefs.DEFAULT_STATION_ID]
                ?: meta.stations.first()
            val dest = destinationStationId
                ?.takeIf { it.isNotEmpty() && it != station.id }
                ?.let { meta.stationById[it] }
            BoardData(
                meta, checkNotNull(cachedRouteIds), checkNotNull(cachedTrips), checkNotNull(cachedTripIndexById),
                station, loadStationSchedule(station.id), dest, dest?.let { loadStationSchedule(it.id) }.orEmpty(),
            )
        }
        val nowEpochSec = System.currentTimeMillis() / 1000L
        var statusMsg: String? = null
        val rtFeed = if (allowNetwork) {
            fetchRtFeedIfNeeded(data.meta, data.routeIds, forceRefreshRt, nowEpochSec) { err -> statusMsg = err }
        } else {
            cachedRtFeed
        }

        GtfsScheduleEngine.buildStationBoard(
            station = data.station,
            stationIndex = data.meta.stationIndexById[data.station.id] ?: 0,
            meta = data.meta,
            trips = data.trips,
            tripIndexById = data.tripIndexById,
            scheduledStops = data.stops,
            rtFeed = rtFeed,
            nowEpochSec = nowEpochSec,
            selectedLineCodes = selectedLineCodes,
            statusMessage = statusMsg,
            destinationStation = data.destination,
            destinationStationIndex = data.destination?.let { data.meta.stationIndexById[it.id] },
            destinationStops = data.destinationStops,
        )
    }

    private fun loadStationSchedule(stationId: String): List<ScheduledStop> {
        stationScheduleCache[stationId]?.let { return it }
        val result = RailAssets.readStops(bundles.openAsset("schedules/$stationId.bin"))
        if (stationScheduleCache.size >= 8) stationScheduleCache.remove(stationScheduleCache.keys.first())
        stationScheduleCache[stationId] = result
        return result
    }

    private suspend fun fetchRtFeedIfNeeded(
        meta: RailMetadata,
        routeIds: Set<String>,
        forceRefresh: Boolean,
        nowEpochSec: Long,
        onError: (String) -> Unit,
    ): RtFeed? = rtMutex.withLock {
        val current = cachedRtFeed
        val age = nowEpochSec - cachedRtFetchedEpochSec
        if (!forceRefresh && current != null && age in 0..RT_CACHE_TTL_SEC) {
            return@withLock current
        }

        return@withLock try {
            val conn = (URL(TRANSLINK_TRIP_UPDATES_URL).openConnection() as HttpURLConnection).apply {
                connectTimeout = 8000
                readTimeout = 12000
                requestMethod = "GET"
                setRequestProperty("Accept", "application/x-protobuf")
                setRequestProperty("User-Agent", "BrisbaneTrainWidget/1.0 (Android)")
            }
            try {
                val code = conn.responseCode
                if (code !in 200..299) {
                    onError("Live feed HTTP $code • showing timetable")
                    current
                } else {
                    val bytes = conn.inputStream.use { it.readBytes() }
                    val parsed = GtfsRtParser.parseRailFeed(bytes, routeIds, meta.platforms.keys)
                    cachedRtFeed = parsed
                    cachedRtFetchedEpochSec = System.currentTimeMillis() / 1000L
                    parsed
                }
            } finally {
                conn.disconnect()
            }
        } catch (_: Exception) {
            onError("Offline • showing scheduled times")
            current
        }
    }

    companion object {
        const val TRANSLINK_TRIP_UPDATES_URL =
            "https://gtfsrt.api.translink.com.au/api/realtime/SEQ/TripUpdates"
        private const val RT_CACHE_TTL_SEC = 60L

        @Volatile
        private var instance: RailRepository? = null

        fun getInstance(context: Context): RailRepository {
            return instance ?: synchronized(this) {
                instance ?: RailRepository(GtfsBundleManager.from(context.applicationContext)).also { instance = it }
            }
        }
    }
}

internal object RailAssets {
    fun readTrips(input: InputStream): Pair<List<RailTrip>, Map<String, Int>> {
        val list = ArrayList<RailTrip>(18000)
        val map = HashMap<String, Int>(24000)
        input.bufferedReader().useLines { lines ->
            lines.forEach { line ->
                if (line.isBlank()) return@forEach
                val parts = line.split('\t')
                require(parts.size == 5 && list.size < 65535)
                val tripId = parts[0]
                map[tripId] = list.size
                list.add(
                    RailTrip(
                        tripId = tripId,
                        routeIndex = parts[1].toInt(),
                        serviceIndex = parts[2].toInt(),
                        directionId = parts[3].toInt(),
                        headsign = parts[4],
                    )
                )
            }
        }
        return list to map
    }

    fun readStops(input: InputStream): List<ScheduledStop> {
        val bytes = input.use { it.readBytes() }
        val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val count = buf.int
        require(count * 7L == buf.remaining().toLong())
        return List(count) {
            val depSec = buf.int
            val tripIdx = buf.short.toInt() and 0xFFFF
            val platIdx = buf.get().toInt() and 0xFF
            ScheduledStop(depSec, tripIdx, platIdx)
        }
    }

    fun readMetadata(input: InputStream): RailMetadata {
        val jsonText = input.bufferedReader().use { it.readText() }
        val root = JSONObject(jsonText)

        val stationsArr = root.getJSONArray("stations")
        val stations = ArrayList<Station>(stationsArr.length())
        for (i in 0 until stationsArr.length()) {
            val o = stationsArr.getJSONObject(i)
            stations.add(
                Station(
                    id = o.getString("id"),
                    name = o.getString("name"),
                    fullName = o.getString("fullName"),
                    lat = o.getDouble("lat"),
                    lon = o.getDouble("lon"),
                )
            )
        }

        val platObj = root.getJSONObject("platforms")
        val platforms = HashMap<String, PlatformInfo>(platObj.length())
        val keys = platObj.keys()
        while (keys.hasNext()) {
            val stopId = keys.next()
            val arr = platObj.getJSONArray(stopId)
            platforms[stopId] = PlatformInfo(arr.getInt(0), arr.getString(1))
        }

        val platCodesArr = root.getJSONArray("platformCodes")
        val platCodes = List(platCodesArr.length()) { platCodesArr.getString(it) }

        val routesArr = root.getJSONArray("routes")
        val routes = ArrayList<RailRoute>(routesArr.length())
        for (i in 0 until routesArr.length()) {
            val o = routesArr.getJSONObject(i)
            routes.add(
                RailRoute(
                    id = o.getString("id"),
                    shortCode = o.getString("short"),
                    lineCode = o.getString("lineCode"),
                    lineName = o.getString("lineName"),
                    longName = o.getString("longName"),
                    colorHex = o.getString("color"),
                    textColorHex = o.getString("textColor"),
                )
            )
        }

        val servicesArr = root.getJSONArray("services")
        val services = ArrayList<ServiceCalendar>(servicesArr.length())
        for (i in 0 until servicesArr.length()) {
            val o = servicesArr.getJSONObject(i)
            val added = o.getJSONArray("added").let { a -> List(a.length()) { a.getString(it) }.toSet() }
            val removed = o.getJSONArray("removed").let { a -> List(a.length()) { a.getString(it) }.toSet() }
            services.add(
                ServiceCalendar(
                    id = o.getString("id"),
                    weekdayMask = o.getInt("mask"),
                    startDate = o.getString("start"),
                    endDate = o.getString("end"),
                    addedDates = added,
                    removedDates = removed,
                )
            )
        }

        val fallbackObj = root.getJSONObject("fallbackTemplates")
        val fallbacks = mutableMapOf<String, List<String>>()
        val fKeys = fallbackObj.keys()
        while (fKeys.hasNext()) {
            val k = fKeys.next()
            val a = fallbackObj.getJSONArray(k)
            fallbacks[k] = List(a.length()) { a.getString(it) }
        }

        return RailMetadata(
            generatedAt = root.optString("generatedAt"),
            feedVersion = root.optString("feedVersion"),
            minDate = root.optString("minDate"),
            maxDate = root.optString("maxDate"),
            stations = stations,
            platforms = platforms,
            platformCodes = platCodes,
            routes = routes,
            services = services,
            fallbackTemplates = fallbacks,
        )
    }
}
