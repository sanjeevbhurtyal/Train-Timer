package com.brisbane.trainwidget.widget

import android.appwidget.AppWidgetManager
import android.content.Intent
import android.widget.RemoteViews
import android.widget.RemoteViewsService
import com.brisbane.trainwidget.R
import com.brisbane.trainwidget.data.RailRepository
import com.brisbane.trainwidget.data.WidgetPrefs
import com.brisbane.trainwidget.ui.DeparturePage
import kotlinx.coroutines.runBlocking

class DepartureListService : RemoteViewsService() {
    override fun onGetViewFactory(intent: Intent): RemoteViewsFactory {
        val id = intent.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID)
        return object : RemoteViewsFactory {
            private val page = DeparturePage()
            // Keep cached rows on the same palette as the widget that requested them.
            private val theme = WidgetTheme(
                applicationContext,
                intent.data?.lastPathSegment?.toBooleanStrictOrNull() ?: WidgetPrefs.isDarkMode(applicationContext),
            )
            private var hasDestination = false

            override fun onCreate() = Unit
            override fun onDestroy() = Unit

            // The launcher calls this on a worker thread. Reuse the provider's cached live feed.
            override fun onDataSetChanged() {
                val config = WidgetPrefs.getWidgetConfig(applicationContext, id)
                val board = runBlocking {
                    RailRepository.getInstance(applicationContext).getStationBoard(
                        stationId = config.stationId,
                        destinationStationId = config.destinationStationId,
                        selectedLineCodes = config.selectedLineCodes,
                        allowNetwork = false,
                    )
                }
                val options = AppWidgetManager.getInstance(applicationContext).getAppWidgetOptions(id)
                val height = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 240)
                page.limit = TrainWidgetProvider.resolveMaxDepartures(height) +
                    WidgetPrefs.extraDepartures(applicationContext, id)
                page.items = board.departures
                hasDestination = board.destinationStation != null
            }

            override fun getCount() = page.rowCount
            override fun getViewTypeCount() = 2
            override fun getLoadingView(): RemoteViews? = null
            override fun hasStableIds() = false
            override fun getItemId(position: Int) = position.toLong()

            override fun getViewAt(position: Int) = page.widgetRow(theme, position, hasDestination)
        }
    }
}

internal fun DeparturePage.widgetRow(theme: WidgetTheme, position: Int, hasDestination: Boolean): RemoteViews? {
    if (isFooter(position)) {
        return RemoteViews(theme.context.packageName, R.layout.widget_load_more).apply {
            setTextColor(R.id.btnLoadMore, theme.accent)
            setInt(R.id.btnLoadMore, "setBackgroundResource", theme.selected)
            setOnClickFillInIntent(R.id.btnLoadMore, Intent())
        }
    }
    val departure = items.getOrNull(position) ?: return null
    return TrainWidgetProvider.buildDepartureRowView(theme, departure, position > 0, hasDestination)
}
