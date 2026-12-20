package com.brisbane.trainwidget.data

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.BufferedReader
import java.io.DataInputStream
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Loads bundled Queensland Rail GTFS static assets (155 stations, 78 routes, 17,214 trips)
 * and overlays live Translink SEQ GTFS-Realtime TripUpdates (public, no API key required).
 */
class RailRepository private constructor(private val appContext: Context) {

    private val loadMutex = Mutex()
    private val rtMutex = Mutex()

    @Volatile
    private var cachedMeta: RailMetadata? = null

    @Volatile
    private var cachedTrips: List<RailTrip>? = null

    @Volatile
    private var cachedTripIndexById: Map<String, Int>? = null

    @Volatile
    private var cachedRouteIds: Set<String>? = null

    @Volatile
    private var cachedRtFeed: RtFeed? = null

    @Volatile
    private var cachedRtFetchedEpochSec: Long = 0L

    private val stationScheduleCache = LinkedHashMap<String, List<ScheduledStop>>(8, 0.75f, true)

    suspend fun getMetadata(): RailMetadata = withContext(Dispatchers.IO) {
        cachedMeta ?: loadMutex.withLock {
            cachedMeta ?: loadMetadataFromAssets().also {
                cachedMeta = it
                cachedRouteIds = it.routes.mapTo(HashSet(it.routes.size)) { r -> r.id }
            }
        }
    }

    suspend fun getStationBoard(
        stationId: String,
        selectedLineCodes: Set<String> = emptySet(),
        forceRefreshRt: Boolean = false,
        allowNetwork: Boolean = true,
        destinationStationId: String? = null,
    ): StationBoard = withContext(Dispatchers.IO) {
        val meta = getMetadata()
        val (trips, tripIndexById) = ensureTripsLoaded()
        val station = meta.stationById[stationId]
            ?: meta.stationById[WidgetPrefs.DEFAULT_STATION_ID]
            ?: meta.stations.first()
        val stationIndex = meta.stationIndexById[station.id] ?: 0
        val stops = loadStationSchedule(station.id)
        val destStation = destinationStationId
            ?.takeIf { it.isNotEmpty() && it != station.id }
            ?.let { meta.stationById[it] }
        val destStationIndex = destStation?.let { meta.stationIndexById[it.id] }
        val destStops = destStation?.let { loadStationSchedule(it.id) }.orEmpty()
        val nowEpochSec = System.currentTimeMillis() / 1000L

        var statusMsg: String? = null
        val rtFeed = if (allowNetwork) {
            fetchRtFeedIfNeeded(meta, forceRefreshRt, nowEpochSec) { err -> statusMsg = err }
        } else {
            cachedRtFeed
        }

        GtfsScheduleEngine.buildStationBoard(
            station = station,
            stationIndex = stationIndex,
            meta = meta,
            trips = trips,
            tripIndexById = tripIndexById,
            scheduledStops = stops,
            rtFeed = rtFeed,
            nowEpochSec = nowEpochSec,
            selectedLineCodes = selectedLineCodes,
            statusMessage = statusMsg,
            destinationStation = destStation,
            destinationStationIndex = destStationIndex,
            destinationStops = destStops,
        )
    }

    private suspend fun ensureTripsLoaded(): Pair<List<RailTrip>, Map<String, Int>> {
        val t = cachedTrips
        val idx = cachedTripIndexById
        if (t != null && idx != null) return t to idx

        return loadMutex.withLock {
            val t2 = cachedTrips
            val idx2 = cachedTripIndexById
            if (t2 != null && idx2 != null) return@withLock t2 to idx2

            val list = ArrayList<RailTrip>(18000)
            val map = HashMap<String, Int>(24000)
            appContext.assets.open("rail_trips.tsv").use { raw ->
                BufferedReader(InputStreamReader(BufferedInputStream(raw, 16 * 1024), Charsets.UTF_8)).useLines { lines ->
                    lines.forEach { line ->
                        if (line.isBlank()) return@forEach
                        val parts = line.split('\t')
                        if (parts.size >= 5) {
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
                }
            }
            cachedTrips = list
            cachedTripIndexById = map
            list to map
        }
    }

    private fun loadStationSchedule(stationId: String): List<ScheduledStop> {
        synchronized(stationScheduleCache) {
            stationScheduleCache[stationId]?.let { return it }
        }

        val result = try {
            appContext.assets.open("schedules/$stationId.bin").use { raw ->
                val bytes = BufferedInputStream(raw, 16 * 1024).readBytes()
                val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
                val count = buf.int
                val list = ArrayList<ScheduledStop>(count)
                for (i in 0 until count) {
                    val depSec = buf.int
                    val tripIdx = buf.short.toInt() and 0xFFFF
                    val platIdx = buf.get().toInt() and 0xFF
                    list.add(ScheduledStop(depSec, tripIdx, platIdx))
                }
                list
            }
        } catch (_: Exception) {
            emptyList()
        }

        synchronized(stationScheduleCache) {
            if (stationScheduleCache.size >= 8) {
                val eldestKey = stationScheduleCache.keys.firstOrNull()
                if (eldestKey != null) stationScheduleCache.remove(eldestKey)
            }
            stationScheduleCache[stationId] = result
        }
        return result
    }

    private suspend fun fetchRtFeedIfNeeded(
        meta: RailMetadata,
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
                    val routeIds = cachedRouteIds ?: meta.routes.mapTo(HashSet()) { it.id }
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

    private fun loadMetadataFromAssets(): RailMetadata {
        val jsonText = appContext.assets.open("rail_meta.json").bufferedReader(Charsets.UTF_8).use {
            it.readText()
        }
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

    companion object {
        const val TRANSLINK_TRIP_UPDATES_URL =
            "https://gtfsrt.api.translink.com.au/api/realtime/SEQ/TripUpdates"
        private const val RT_CACHE_TTL_SEC = 60L

        @Volatile
        private var instance: RailRepository? = null

        fun getInstance(context: Context): RailRepository {
            return instance ?: synchronized(this) {
                instance ?: RailRepository(context.applicationContext).also { instance = it }
            }
        }
    }
}
