package com.brisbane.trainwidget.widget

import android.appwidget.AppWidgetManager
import android.content.Context
import android.content.Intent
import android.widget.RemoteViews
import android.widget.RemoteViewsService
import com.brisbane.trainwidget.R
import com.brisbane.trainwidget.data.RailRepository
import com.brisbane.trainwidget.data.StationBoard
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
                page.setBoard(applicationContext, id, board)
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

internal fun DeparturePage.setBoard(context: Context, id: Int, board: StationBoard) {
    limit = DeparturePage.DEFAULT_LIMIT + WidgetPrefs.extraDepartures(context, id)
    previousLimit = WidgetPrefs.previousDepartures(context, id)
    previous = board.previousDepartures
    items = board.departures
}

internal fun DeparturePage.widgetRow(theme: WidgetTheme, position: Int, hasDestination: Boolean): RemoteViews? {
    val earlier = isHeader(position)
    if (earlier || isFooter(position)) {
        return RemoteViews(theme.context.packageName, R.layout.widget_load_more).apply {
            val label = if (earlier) R.string.load_previous else R.string.load_more
            setTextViewText(R.id.btnLoadMore, theme.context.getString(label))
            setTextColor(R.id.btnLoadMore, theme.tertiary)
            setOnClickFillInIntent(R.id.btnLoadMore, Intent().putExtra(TrainWidgetProvider.EXTRA_PREVIOUS, earlier))
        }
    }
    val departure = departureAt(position) ?: return null
    return TrainWidgetProvider.buildDepartureRowView(theme, departure, position > 0, hasDestination)
}
