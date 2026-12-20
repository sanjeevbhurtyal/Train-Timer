package com.brisbane.trainwidget.data

import android.content.Context
import android.content.SharedPreferences

/**
 * Stores per-widget station configuration and app default station.
 */
object WidgetPrefs {
    private const val PREFS_NAME = "brisbane_train_widget_prefs"
    private const val KEY_DEFAULT_STATION = "default_station_id"
    const val DEFAULT_STATION_ID = "place_censta" // Central station

    private fun prefs(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun getDefaultStationId(context: Context): String =
        prefs(context).getString(KEY_DEFAULT_STATION, DEFAULT_STATION_ID) ?: DEFAULT_STATION_ID

    fun setDefaultStationId(context: Context, stationId: String) {
        prefs(context).edit().putString(KEY_DEFAULT_STATION, stationId).apply()
    }

    fun getWidgetConfig(context: Context, appWidgetId: Int): WidgetConfig {
        val p = prefs(context)
        val stationId = p.getString(stationKey(appWidgetId), null) ?: getDefaultStationId(context)
        val lines = p.getStringSet(linesKey(appWidgetId), emptySet())?.toSet() ?: emptySet()
        val showSummary = p.getBoolean(summaryKey(appWidgetId), true)
        return WidgetConfig(
            appWidgetId = appWidgetId,
            stationId = stationId,
            selectedLineCodes = lines,
            showLineSummary = showSummary,
        )
    }

    fun saveWidgetConfig(context: Context, config: WidgetConfig) {
        prefs(context).edit()
            .putString(stationKey(config.appWidgetId), config.stationId)
            .putStringSet(linesKey(config.appWidgetId), config.selectedLineCodes.toSet())
            .putBoolean(summaryKey(config.appWidgetId), config.showLineSummary)
            .apply()
    }

    fun deleteWidgetConfig(context: Context, appWidgetId: Int) {
        prefs(context).edit()
            .remove(stationKey(appWidgetId))
            .remove(linesKey(appWidgetId))
            .remove(summaryKey(appWidgetId))
            .apply()
    }

    private fun stationKey(id: Int) = "widget_${id}_station"
    private fun linesKey(id: Int) = "widget_${id}_lines"
    private fun summaryKey(id: Int) = "widget_${id}_show_summary"
}
