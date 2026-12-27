package com.brisbane.trainwidget.data

import android.content.Context
import android.content.SharedPreferences

/**
 * Stores per-widget station configuration and app default station.
 */
object WidgetPrefs {
    private const val PREFS_NAME = "brisbane_train_widget_prefs"
    private const val KEY_DEFAULT_STATION = "default_station_id"
    private const val KEY_RECENT_DESTINATIONS = "recent_destination_ids"
    const val DEFAULT_STATION_ID = "place_censta" // Central station

    private fun prefs(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun getDefaultStationId(context: Context): String =
        prefs(context).getString(KEY_DEFAULT_STATION, DEFAULT_STATION_ID) ?: DEFAULT_STATION_ID

    fun setDefaultStationId(context: Context, stationId: String) {
        prefs(context).edit().putString(KEY_DEFAULT_STATION, stationId).apply()
    }

    fun getRecentDestinationIds(context: Context): List<String> =
        prefs(context).getString(KEY_RECENT_DESTINATIONS, null)?.split(",").orEmpty()

    internal fun updatedRecentDestinations(recent: List<String>, stationId: String): List<String> =
        (listOf(stationId) + recent).distinct().take(3)

    fun rememberDestination(context: Context, stationId: String) {
        val recent = updatedRecentDestinations(getRecentDestinationIds(context), stationId)
        prefs(context).edit().putString(KEY_RECENT_DESTINATIONS, recent.joinToString(",")).apply()
    }

    fun getWidgetConfig(context: Context, appWidgetId: Int): WidgetConfig {
        val p = prefs(context)
        val stationId = p.getString(stationKey(appWidgetId), null) ?: getDefaultStationId(context)
        val destId = p.getString(destStationKey(appWidgetId), null)?.takeIf { it.isNotEmpty() && it != stationId }
        val lines = p.getStringSet(linesKey(appWidgetId), emptySet())?.toSet() ?: emptySet()
        val showSummary = p.getBoolean(summaryKey(appWidgetId), true)
        val linePage = p.getInt(linePageKey(appWidgetId), 0).coerceAtLeast(0)
        return WidgetConfig(
            appWidgetId = appWidgetId,
            stationId = stationId,
            destinationStationId = destId,
            selectedLineCodes = lines,
            showLineSummary = showSummary,
            linePage = linePage,
            walkMinutes = p.getInt(walkKey(appWidgetId), 0),
            carMinutes = p.getInt(carKey(appWidgetId), 0),
            favourites = p.getString(favouritesKey(appWidgetId), null)
                ?.split(",")?.filter { it.isNotEmpty() }?.map {
                    FavouriteRoute(it.substringBefore(">"), it.substringAfter(">"))
                }.orEmpty(),
        )
    }

    fun saveWidgetConfig(context: Context, config: WidgetConfig) {
        val cleanDest = config.destinationStationId?.takeIf { it.isNotEmpty() && it != config.stationId }
        prefs(context).edit()
            .putString(favouritesKey(config.appWidgetId), config.favourites.joinToString(",") { "${it.from}>${it.to}" })
            .putInt(walkKey(config.appWidgetId), config.walkMinutes)
            .putInt(carKey(config.appWidgetId), config.carMinutes)
            .putString(stationKey(config.appWidgetId), config.stationId)
            .putString(destStationKey(config.appWidgetId), cleanDest)
            .putStringSet(linesKey(config.appWidgetId), config.selectedLineCodes.toSet())
            .putBoolean(summaryKey(config.appWidgetId), config.showLineSummary)
            .putInt(linePageKey(config.appWidgetId), config.linePage.coerceAtLeast(0))
            .apply()
    }

    fun deleteWidgetConfig(context: Context, appWidgetId: Int) {
        prefs(context).edit()
            .remove(favouritesKey(appWidgetId))
            .remove(walkKey(appWidgetId))
            .remove(carKey(appWidgetId))
            .remove(stationKey(appWidgetId))
            .remove(destStationKey(appWidgetId))
            .remove(linesKey(appWidgetId))
            .remove(summaryKey(appWidgetId))
            .remove(linePageKey(appWidgetId))
            .apply()
    }

    private fun walkKey(id: Int) = "widget_${id}_travel_minutes" // Keep the original travel time.
    private fun carKey(id: Int) = "widget_${id}_car_minutes"
    private fun favouritesKey(id: Int) = "widget_${id}_favourites"
    private fun stationKey(id: Int) = "widget_${id}_station"
    private fun destStationKey(id: Int) = "widget_${id}_dest_station"
    private fun linesKey(id: Int) = "widget_${id}_lines"
    private fun summaryKey(id: Int) = "widget_${id}_show_summary"
    private fun linePageKey(id: Int) = "widget_${id}_line_page"
}
