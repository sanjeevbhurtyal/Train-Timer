package com.brisbane.trainwidget.widget

import android.app.AlarmManager
import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.view.View
import android.widget.RemoteViews
import androidx.core.graphics.ColorUtils
import com.brisbane.trainwidget.R
import com.brisbane.trainwidget.TrainApplication
import com.brisbane.trainwidget.data.Departure
import com.brisbane.trainwidget.data.FavouriteRoute
import com.brisbane.trainwidget.data.GtfsScheduleEngine
import com.brisbane.trainwidget.data.LineNextSummary
import com.brisbane.trainwidget.data.RailRepository
import com.brisbane.trainwidget.data.StationBoard
import com.brisbane.trainwidget.data.WidgetConfig
import com.brisbane.trainwidget.data.WidgetPrefs
import com.brisbane.trainwidget.ui.DepartureAdapter
import com.brisbane.trainwidget.ui.DeparturePage
import com.brisbane.trainwidget.ui.DestinationPickerActivity
import com.brisbane.trainwidget.ui.MainActivity
import com.brisbane.trainwidget.ui.WidgetConfigActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class TrainWidgetProvider : AppWidgetProvider() {

    override fun onUpdate(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetIds: IntArray,
    ) {
        GtfsUpdateWorker.schedulePeriodic(context)
        TrainRefreshWorker.schedulePeriodic(context)
        // The periodic worker handles live data. Never hold a receiver open for HTTP.
        renderFromCache(context, appWidgetManager, appWidgetIds)
    }

    override fun onAppWidgetOptionsChanged(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetId: Int,
        newOptions: Bundle,
    ) {
        renderFromCache(context, appWidgetManager, intArrayOf(appWidgetId))
    }

    private fun renderFromCache(
        context: Context,
        manager: AppWidgetManager,
        ids: IntArray,
        refreshId: Int? = null,
        forceRefresh: Boolean = false,
    ) {
        val pendingResult = goAsync()
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                for (id in ids) {
                    renderOffline(context, manager, id, WidgetPrefs.getWidgetConfig(context, id), refreshId != null)
                }
                if (refreshId != null) TrainRefreshWorker.enqueueImmediate(context, refreshId, forceRefresh)
            } finally {
                pendingResult.finish()
            }
        }
    }

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        val action = intent.action ?: return
        val widgetId = intent.getIntExtra(
            AppWidgetManager.EXTRA_APPWIDGET_ID,
            AppWidgetManager.INVALID_APPWIDGET_ID,
        )
        val manager = AppWidgetManager.getInstance(context)

        when (action) {
            ACTION_LOAD_MORE, ACTION_RESET_DEPARTURES -> {
                if (widgetId == AppWidgetManager.INVALID_APPWIDGET_ID) return
                if (action == ACTION_RESET_DEPARTURES) {
                    WidgetPrefs.resetDepartures(context, widgetId)
                } else if (intent.getBooleanExtra(EXTRA_PREVIOUS, false)) {
                    WidgetPrefs.loadPreviousDepartures(context, widgetId, DeparturePage.PREVIOUS_PAGE_SIZE)
                } else {
                    WidgetPrefs.loadMoreDepartures(context, widgetId, DepartureAdapter.PAGE_SIZE)
                }
                renderFromCache(context, manager, intArrayOf(widgetId))
            }

            ACTION_TOGGLE_THEME -> {
                if (widgetId == AppWidgetManager.INVALID_APPWIDGET_ID) return
                val app = context.applicationContext as TrainApplication
                val dark = intent.getBooleanExtra(EXTRA_DARK_MODE, !WidgetPrefs.isDarkMode(app))
                app.setDarkMode(dark)
                val ids = manager.getAppWidgetIds(ComponentName(app, TrainWidgetProvider::class.java))
                renderFromCache(app, manager, (setOf(widgetId) + ids.toList()).toIntArray())
            }

            ACTION_REFRESH -> {
                val ids = if (widgetId != AppWidgetManager.INVALID_APPWIDGET_ID) {
                    intArrayOf(widgetId)
                } else {
                    manager.getAppWidgetIds(ComponentName(context, TrainWidgetProvider::class.java))
                }
                renderFromCache(context, manager, ids, widgetId, intent.getBooleanExtra(EXTRA_FORCE_REFRESH, true))
            }

            ACTION_SELECT_LINE -> {
                if (widgetId == AppWidgetManager.INVALID_APPWIDGET_ID) return
                val lineCode = intent.getStringExtra(EXTRA_LINE_CODE).orEmpty()
                val current = WidgetPrefs.getWidgetConfig(context, widgetId)
                val newSelection = when {
                    lineCode.isEmpty() -> emptySet()
                    current.selectedLineCodes == setOf(lineCode) -> emptySet()
                    else -> setOf(lineCode)
                }
                val updated = current.copy(selectedLineCodes = newSelection)
                WidgetPrefs.saveWidgetConfig(context, updated)
                renderFromCache(context, manager, intArrayOf(widgetId))
            }

            ACTION_PREV_FAVOURITES, ACTION_NEXT_FAVOURITES -> {
                if (widgetId == AppWidgetManager.INVALID_APPWIDGET_ID) return
                val current = WidgetPrefs.getWidgetConfig(context, widgetId)
                val updated = current.moveFavouritePage(if (action == ACTION_NEXT_FAVOURITES) 1 else -1)
                if (current == updated) return
                WidgetPrefs.saveWidgetConfig(context, updated)
                val pendingResult = goAsync()
                CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
                    try {
                        val theme = WidgetTheme(context)
                        val views = RemoteViews(context.packageName, theme.layout)
                        bindFavourites(views, theme, updated)
                        if (updated == WidgetPrefs.getWidgetConfig(context, widgetId)) {
                            manager.partiallyUpdateAppWidget(widgetId, views)
                        }
                    } finally {
                        pendingResult.finish()
                    }
                }
            }

            ACTION_LEAVE_TIME, ACTION_TOGGLE_FAVOURITE, ACTION_SELECT_FAVOURITE -> {
                if (widgetId == AppWidgetManager.INVALID_APPWIDGET_ID) return
                val current = WidgetPrefs.getWidgetConfig(context, widgetId)
                val updated = when (action) {
                    ACTION_TOGGLE_FAVOURITE -> {
                        val route = FavouriteRoute(current.stationId, current.destinationStationId ?: return)
                        val pinned = route in current.favourites
                        // A second tap on the same star must not undo the first tap.
                        if (intent.getBooleanExtra(EXTRA_SAVE_FAVOURITE, !pinned) == pinned) return
                        current.toggleFavourite(route)
                    }
                    ACTION_SELECT_FAVOURITE -> current.selectFavourite(intent.getIntExtra(EXTRA_FAVOURITE, -1))
                    else -> current
                }
                if (updated != current) WidgetPrefs.saveWidgetConfig(context, updated)
                if (action == ACTION_TOGGLE_FAVOURITE) {
                    val views = RemoteViews(context.packageName, WidgetTheme(context).layout)
                    bindFavouriteStar(views, context, widgetId, pinned = updated.favourites.size > current.favourites.size)
                    manager.partiallyUpdateAppWidget(widgetId, views)
                }
                renderFromCache(context, manager, intArrayOf(widgetId))
            }

            ACTION_REVERSE_DIRECTION -> {
                if (widgetId == AppWidgetManager.INVALID_APPWIDGET_ID) return
                val current = WidgetPrefs.getWidgetConfig(context, widgetId)
                val destId = current.destinationStationId ?: return
                val updated = current.copy(
                    stationId = destId,
                    destinationStationId = current.stationId,
                    // Opposite-direction services can carry different line codes.
                    selectedLineCodes = emptySet(),
                    linePage = 0,
                )
                WidgetPrefs.saveWidgetConfig(context, updated)
                renderFromCache(context, manager, intArrayOf(widgetId), widgetId)
            }

            ACTION_CLEAR_DESTINATION -> {
                if (widgetId == AppWidgetManager.INVALID_APPWIDGET_ID) return
                val current = WidgetPrefs.getWidgetConfig(context, widgetId)
                val updated = current.copy(
                    destinationStationId = null,
                    linePage = 0,
                )
                WidgetPrefs.saveWidgetConfig(context, updated)
                renderFromCache(context, manager, intArrayOf(widgetId))
            }

            ACTION_LINE_PAGE -> {
                if (widgetId == AppWidgetManager.INVALID_APPWIDGET_ID) return
                val delta = intent.getIntExtra(EXTRA_PAGE_DELTA, 0)
                val current = WidgetPrefs.getWidgetConfig(context, widgetId)
                val updated = current.copy(linePage = (current.linePage + delta).coerceAtLeast(0))
                WidgetPrefs.saveWidgetConfig(context, updated)
                renderFromCache(context, manager, intArrayOf(widgetId))
            }
        }
    }

    override fun onDeleted(context: Context, appWidgetIds: IntArray) {
        for (id in appWidgetIds) {
            context.getSystemService(AlarmManager::class.java).cancel(leavePending(context, id))
            WidgetPrefs.deleteWidgetConfig(context, id)
        }
    }

    override fun onEnabled(context: Context) {
        GtfsUpdateWorker.schedulePeriodic(context)
        TrainRefreshWorker.schedulePeriodic(context)
    }

    override fun onDisabled(context: Context) {
        TrainRefreshWorker.cancelPeriodic(context)
    }

    companion object {
        private const val EXTRA_FORCE_REFRESH = "extra_force_refresh"
        private const val EXTRA_DARK_MODE = "extra_dark_mode"
        private const val ACTION_TOGGLE_THEME = "com.brisbane.trainwidget.TOGGLE_THEME"
        private const val ACTION_RESET_DEPARTURES = "com.brisbane.trainwidget.RESET_DEPARTURES"
        private const val ACTION_LOAD_MORE = "com.brisbane.trainwidget.LOAD_MORE"
        private const val ACTION_LEAVE_TIME = "com.brisbane.trainwidget.LEAVE_TIME"
        private const val ACTION_TOGGLE_FAVOURITE = "com.brisbane.trainwidget.TOGGLE_FAVOURITE"
        private const val ACTION_PREV_FAVOURITES = "com.brisbane.trainwidget.PREV_FAVOURITES"
        private const val ACTION_NEXT_FAVOURITES = "com.brisbane.trainwidget.NEXT_FAVOURITES"
        private const val ACTION_SELECT_FAVOURITE = "com.brisbane.trainwidget.SELECT_FAVOURITE"
        private const val EXTRA_SAVE_FAVOURITE = "extra_save_favourite"
        private const val EXTRA_FAVOURITE = "extra_favourite"
        const val ACTION_REFRESH = "com.brisbane.trainwidget.ACTION_REFRESH"
        const val ACTION_SELECT_LINE = "com.brisbane.trainwidget.ACTION_SELECT_LINE"
        const val ACTION_REVERSE_DIRECTION = "com.brisbane.trainwidget.ACTION_REVERSE_DIRECTION"
        const val ACTION_CLEAR_DESTINATION = "com.brisbane.trainwidget.ACTION_CLEAR_DESTINATION"
        const val ACTION_LINE_PAGE = "com.brisbane.trainwidget.ACTION_LINE_PAGE"

        const val EXTRA_LINE_CODE = "extra_line_code"
        internal const val EXTRA_PREVIOUS = "extra_previous"
        const val EXTRA_PAGE_DELTA = "extra_page_delta"

        private suspend fun renderOffline(
            context: Context,
            manager: AppWidgetManager,
            appWidgetId: Int,
            config: WidgetConfig,
            isLoading: Boolean = false,
        ) {
            val board = RailRepository.getInstance(context).getStationBoard(
                stationId = config.stationId,
                destinationStationId = config.destinationStationId,
                selectedLineCodes = config.selectedLineCodes,
                allowNetwork = false,
            )
            renderWidget(context, manager, appWidgetId, config, board, isLoading)
        }

        fun updateSingleWidget(context: Context, appWidgetId: Int, forceRefresh: Boolean = false) {
            context.sendBroadcast(Intent(context, TrainWidgetProvider::class.java).apply {
                action = ACTION_REFRESH
                addFlags(Intent.FLAG_RECEIVER_FOREGROUND)
                putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId)
                putExtra(EXTRA_FORCE_REFRESH, forceRefresh)
            })
        }

        fun updateAllWidgets(context: Context, forceRefresh: Boolean = false, allowNetwork: Boolean = true) {
            val manager = AppWidgetManager.getInstance(context)
            val ids = manager.getAppWidgetIds(ComponentName(context, TrainWidgetProvider::class.java))
            if (ids.isEmpty()) return
            CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
                val repo = RailRepository.getInstance(context)
                for ((idx, id) in ids.withIndex()) {
                    val config = WidgetPrefs.getWidgetConfig(context, id)
                    val board = repo.getStationBoard(
                        stationId = config.stationId,
                        destinationStationId = config.destinationStationId,
                        selectedLineCodes = config.selectedLineCodes,
                        forceRefreshRt = forceRefresh && idx == 0,
                        allowNetwork = allowNetwork,
                    )
                    renderWidget(context, manager, id, config, board)
                }
            }
        }

        internal fun resolveLinePage(totalItems: Int, pageSize: Int, requestedPage: Int): Pair<Int, Int> {
            if (totalItems <= 0 || pageSize <= 0) return 0 to 1
            val totalPages = ((totalItems - 1) / pageSize) + 1
            val safePage = requestedPage.coerceIn(0, totalPages - 1)
            return safePage to totalPages
        }

        suspend fun renderWidget(
            baseContext: Context,
            appWidgetManager: AppWidgetManager,
            appWidgetId: Int,
            config: WidgetConfig,
            board: StationBoard,
            isLoading: Boolean = false,
        ) {
            val theme = WidgetTheme(baseContext)
            val context = theme.context
            // A network response for the previous route can arrive after a shortcut tap.
            if (WidgetPrefs.getWidgetConfig(context, appWidgetId) != config) return
            val options = appWidgetManager.getAppWidgetOptions(appWidgetId)
            val minHeightDp = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 240)
            val minWidthDp = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 280)

            // Reserve space for at least one scrollable departure below the fixed controls.
            val favouriteHeight = if (config.favourites.isEmpty()) 0 else 33
            val countdownHeight = listOf(config.walkMinutes, config.carMinutes).count { it > 0 } * 18
            val availableHeight = minHeightDp - favouriteHeight - countdownHeight
            val chipsPerRow = if (minWidthDp >= 220) 2 else 1
            val maxLinesPerPage = when {
                !config.showLineSummary || availableHeight < 205 -> 0
                availableHeight < 235 -> chipsPerRow
                availableHeight >= 340 && chipsPerRow == 2 -> 6
                else -> 2 * chipsPerRow
            }

            var renderedPage = config.linePage
            val views = RemoteViews(context.packageName, theme.layout)
            theme.applyTo(views)
            views.setOnClickPendingIntent(
                R.id.btnWidgetTheme,
                broadcastPending(context, appWidgetId * 100 + if (theme.dark) 18 else 17, ACTION_TOGGLE_THEME, appWidgetId) {
                    putExtra(EXTRA_DARK_MODE, !theme.dark)
                },
            )

            // Header
            views.setTextViewText(R.id.tvStationName, board.station.name)
            val lineFilterLabel = when {
                config.selectedLineCodes.isEmpty() -> null
                config.selectedLineCodes.size == 1 -> {
                    val code = config.selectedLineCodes.first()
                    board.availableLines.firstOrNull { it.lineCode == code }?.lineName ?: code
                }
                else -> "${config.selectedLineCodes.size} lines"
            }
            val destStation = board.destinationStation
            val subtitle = when {
                destStation != null && lineFilterLabel != null -> "To ${destStation.name} · $lineFilterLabel"
                destStation != null -> "To ${destStation.name} · Direct"
                lineFilterLabel != null -> "$lineFilterLabel Line"
                else -> "Brisbane Rail"
            }
            views.setTextViewText(R.id.tvSubtitle, subtitle)

            // Live/Sched badge & timestamp
            val timeStr = GtfsScheduleEngine.formatTime24(board.generatedEpochSec)
            when {
                isLoading -> {
                    views.setTextViewText(R.id.tvStatusBadge, "Sync")
                    views.setTextColor(R.id.tvStatusBadge, theme.sync)
                    views.setTextViewText(R.id.tvUpdatedAt, timeStr)
                }
                board.isLiveFeed -> {
                    views.setTextViewText(R.id.tvStatusBadge, "Live")
                    views.setTextColor(R.id.tvStatusBadge, theme.live)
                    views.setTextViewText(R.id.tvUpdatedAt, timeStr)
                }
                else -> {
                    views.setTextViewText(R.id.tvStatusBadge, "Sched")
                    views.setTextColor(R.id.tvStatusBadge, theme.scheduled)
                    views.setTextViewText(R.id.tvUpdatedAt, timeStr)
                }
            }

            // Destination & Reverse bar
            if (destStation != null) {
                views.setTextViewText(R.id.tvDestinationStation, destStation.name)
                views.setTextColor(R.id.tvDestinationStation, theme.primary)
                views.setTextColor(R.id.tvDestPrefix, theme.accent)
                views.setViewVisibility(R.id.btnReverseDirection, View.VISIBLE)
                views.setViewVisibility(R.id.btnClearDestination, View.VISIBLE)
            } else {
                views.setTextViewText(
                    R.id.tvDestinationStation,
                    context.getString(R.string.select_destination),
                )
                views.setTextColor(R.id.tvDestinationStation, theme.secondary)
                views.setTextColor(R.id.tvDestPrefix, theme.tertiary)
                views.setViewVisibility(R.id.btnReverseDirection, View.GONE)
                views.setViewVisibility(R.id.btnClearDestination, View.GONE)
            }

            val pinned = destStation != null && FavouriteRoute(board.station.id, destStation.id) in config.favourites
            views.setViewVisibility(R.id.btnFavourite, if (destStation != null) View.VISIBLE else View.GONE)
            bindFavouriteStar(views, context, appWidgetId, pinned)
            bindFavourites(views, theme, config)
            if (WidgetPrefs.getWidgetConfig(context, appWidgetId) != config) return

            // Click handlers
            val openAppIntent = Intent(context, MainActivity::class.java).apply {
                putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId)
                putExtra(MainActivity.EXTRA_STATION_ID, board.station.id)
                putExtra(MainActivity.EXTRA_DEST_STATION_ID, destStation?.id)
                putExtra(MainActivity.EXTRA_LINE_CODE, config.selectedLineCodes.joinToString(","))
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            }
            val openAppPending = PendingIntent.getActivity(
                context,
                appWidgetId * 100 + 1,
                openAppIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            views.setOnClickPendingIntent(R.id.widgetHeaderInfo, openAppPending)
            views.setOnClickPendingIntent(R.id.tvDeparturesHeader, openAppPending)

            val configIntent = Intent(context, WidgetConfigActivity::class.java).apply {
                putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId)
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            }
            val configPending = PendingIntent.getActivity(
                context,
                appWidgetId * 100 + 2,
                configIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            views.setOnClickPendingIntent(R.id.btnConfig, configPending)

            views.setOnClickPendingIntent(
                R.id.btnRefresh,
                broadcastPending(context, appWidgetId * 100 + 3, ACTION_REFRESH, appWidgetId),
            )

            val destPickerIntent = Intent(context, DestinationPickerActivity::class.java).apply {
                putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId)
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            }
            val destPickerPending = PendingIntent.getActivity(
                context,
                appWidgetId * 100 + 4,
                destPickerIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            views.setOnClickPendingIntent(R.id.btnSelectDestination, destPickerPending)

            views.setOnClickPendingIntent(
                R.id.btnReverseDirection,
                broadcastPending(context, appWidgetId * 100 + 5, ACTION_REVERSE_DIRECTION, appWidgetId),
            )
            views.setOnClickPendingIntent(
                R.id.btnClearDestination,
                broadcastPending(context, appWidgetId * 100 + 6, ACTION_CLEAR_DESTINATION, appWidgetId),
            )

            // "ALL" line filter pill
            val allSelected = config.selectedLineCodes.isEmpty()
            views.setInt(
                R.id.btnAllLines,
                "setBackgroundResource",
                if (allSelected) theme.selected else theme.pill,
            )
            views.setTextColor(
                R.id.btnAllLines,
                if (allSelected) theme.accent else theme.secondary,
            )
            views.setOnClickPendingIntent(
                R.id.btnAllLines,
                broadcastPending(context, appWidgetId * 100 + 7, ACTION_SELECT_LINE, appWidgetId) {
                    putExtra(EXTRA_LINE_CODE, "")
                },
            )

            // Populate selectable lines section with pagination
            views.removeAllViews(R.id.lineSummaryContainer)
            if (maxLinesPerPage > 0 && board.lineSummaries.isNotEmpty()) {
                views.setViewVisibility(R.id.lineSummarySection, View.VISIBLE)
                val (safePage, totalPages) = resolveLinePage(
                    totalItems = board.lineSummaries.size,
                    pageSize = maxLinesPerPage,
                    requestedPage = config.linePage,
                )
                renderedPage = safePage

                if (totalPages > 1) {
                    views.setViewVisibility(R.id.linePagerContainer, View.VISIBLE)
                    views.setTextViewText(R.id.tvLinePage, "${safePage + 1}/$totalPages")
                    views.setOnClickPendingIntent(
                        R.id.btnLinePrev,
                        broadcastPending(context, appWidgetId * 100 + 8, ACTION_LINE_PAGE, appWidgetId) {
                            putExtra(EXTRA_PAGE_DELTA, -1)
                        },
                    )
                    views.setOnClickPendingIntent(
                        R.id.btnLineNext,
                        broadcastPending(context, appWidgetId * 100 + 9, ACTION_LINE_PAGE, appWidgetId) {
                            putExtra(EXTRA_PAGE_DELTA, 1)
                        },
                    )
                } else {
                    views.setViewVisibility(R.id.linePagerContainer, View.GONE)
                }

                val startIdx = safePage * maxLinesPerPage
                val pageItems = board.lineSummaries.drop(startIdx).take(maxLinesPerPage)
                var index = 0
                while (index < pageItems.size) {
                    val rowView = RemoteViews(context.packageName, R.layout.widget_line_pair_row)
                    val first = pageItems[index]
                    rowView.addView(
                        R.id.pairContainer,
                        buildLineChipView(
                            theme = theme,
                            appWidgetId = appWidgetId,
                            slotIndex = index,
                            summary = first,
                            isSelected = first.lineCode in config.selectedLineCodes,
                        ),
                    )
                    if (chipsPerRow == 2 && index + 1 < pageItems.size) {
                        val second = pageItems[index + 1]
                        rowView.addView(
                            R.id.pairContainer,
                            buildLineChipView(
                                theme = theme,
                                appWidgetId = appWidgetId,
                                slotIndex = index + 1,
                                summary = second,
                                isSelected = second.lineCode in config.selectedLineCodes,
                            ),
                        )
                        index += 2
                    } else {
                        index += 1
                    }
                    views.addView(R.id.lineSummaryContainer, rowView)
                }
            } else {
                views.setViewVisibility(R.id.lineSummarySection, View.GONE)
            }

            // Departures section header
            val depHeading = when {
                config.selectedLineCodes.size == 1 -> {
                    val code = config.selectedLineCodes.first()
                    val name = board.availableLines.firstOrNull { it.lineCode == code }?.lineName ?: code
                    "Upcoming · $name"
                }
                destStation != null -> "Direct to ${destStation.name}"
                else -> context.getString(R.string.upcoming_departures)
            }
            views.setTextViewText(R.id.tvDeparturesHeader, depHeading)
            val page = DeparturePage().apply { setBoard(context, appWidgetId, board) }
            views.setViewVisibility(R.id.btnResetDepartures, if (page.isExpanded) View.VISIBLE else View.GONE)
            views.setTextColor(R.id.btnResetDepartures, theme.tertiary)
            views.setOnClickPendingIntent(
                R.id.btnResetDepartures,
                broadcastPending(context, appWidgetId * 100 + 26, ACTION_RESET_DEPARTURES, appWidgetId),
            )

            // Deliver the rows with the header so a deferred service callback cannot split the update.
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val rows = RemoteViews.RemoteCollectionItems.Builder().setViewTypeCount(2)
                repeat(page.rowCount) { position ->
                    val row = page.widgetRow(theme, position, destStation != null)
                    if (row != null) rows.addItem(position.toLong(), row)
                }
                views.setRemoteAdapter(R.id.departuresContainer, rows.build())
            } else {
                val listIntent = Intent(context, DepartureListService::class.java).apply {
                    putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId)
                    data = Uri.parse("widget://departures/$appWidgetId/${theme.dark}")
                }
                views.setRemoteAdapter(R.id.departuresContainer, listIntent)
            }
            if (!page.isExpanded) views.setScrollPosition(R.id.departuresContainer, 0)
            views.setPendingIntentTemplate(
                R.id.departuresContainer,
                broadcastPending(context, appWidgetId * 100 + 16, ACTION_LOAD_MORE, appWidgetId),
            )
            views.setTextViewText(
                R.id.tvEmptyState,
                context.getString(if (destStation != null) R.string.no_direct_departures else R.string.no_departures),
            )
            views.setEmptyView(R.id.departuresContainer, R.id.tvEmptyState)

            val now = System.currentTimeMillis()
            fun showCountdown(viewId: Int, formatId: Int, minutes: Int): Long? {
                val train = board.nextReachableTrain(minutes, now / 1000)
                if (train == null) {
                    views.setViewVisibility(viewId, View.GONE)
                    views.setChronometer(viewId, 0L, null, false)
                    return null
                }
                val leave = train.predictedEpochSec - minutes * 60L
                val format = context.getString(
                    formatId,
                    GtfsScheduleEngine.formatTime24(leave),
                    GtfsScheduleEngine.formatTime24(train.predictedEpochSec),
                )
                views.setViewVisibility(viewId, View.VISIBLE)
                views.setChronometerCountDown(viewId, true)
                views.setChronometer(viewId, SystemClock.elapsedRealtime() + leave * 1000 - now, format, true)
                return leave
            }

            val walk = showCountdown(R.id.walkCountdown, R.string.walk_countdown, config.walkMinutes)
            val car = showCountdown(R.id.carCountdown, R.string.car_countdown, config.carMinutes)
            val nextLeave = listOfNotNull(walk, car).minOrNull()
            val alarm = context.getSystemService(AlarmManager::class.java)
            val rollover = leavePending(context, appWidgetId)
            if (nextLeave == null) {
                alarm.cancel(rollover)
            } else {
                alarm.set(AlarmManager.RTC, nextLeave * 1000, rollover)
            }
            if (theme.dark != WidgetPrefs.isDarkMode(context)) return
            if (WidgetPrefs.getWidgetConfig(context, appWidgetId) != config) return
            if (renderedPage != config.linePage) WidgetPrefs.saveLinePage(context, appWidgetId, renderedPage)
            appWidgetManager.updateAppWidget(appWidgetId, views)
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
                appWidgetManager.notifyAppWidgetViewDataChanged(appWidgetId, R.id.departuresContainer)
            }
        }

        private fun bindFavouriteStar(views: RemoteViews, context: Context, id: Int, pinned: Boolean) {
            views.setTextViewText(R.id.btnFavourite, if (pinned) "★" else "☆")
            views.setContentDescription(
                R.id.btnFavourite,
                context.getString(if (pinned) R.string.remove_favourite else R.string.add_favourite),
            )
            val requestCode = id * 100 + if (pinned) 19 else 10
            views.setOnClickPendingIntent(
                R.id.btnFavourite,
                broadcastPending(context, requestCode, ACTION_TOGGLE_FAVOURITE, id) {
                    putExtra(EXTRA_SAVE_FAVOURITE, !pinned)
                },
            )
        }

        private suspend fun bindFavourites(views: RemoteViews, theme: WidgetTheme, config: WidgetConfig) {
            val context = theme.context
            val id = config.appWidgetId
            val indices = config.visibleFavouriteIndices
            views.setViewVisibility(R.id.favouriteBar, if (indices.isEmpty()) View.GONE else View.VISIBLE)
            if (indices.isEmpty()) return

            views.setViewVisibility(R.id.btnFavouritePrev, if (indices.first > 0) View.VISIBLE else View.GONE)
            views.setViewVisibility(
                R.id.btnFavouriteNext,
                if (indices.last < config.favourites.lastIndex) View.VISIBLE else View.GONE,
            )
            views.setOnClickPendingIntent(
                R.id.btnFavouritePrev,
                broadcastPending(context, id * 100 + 14, ACTION_PREV_FAVOURITES, id),
            )
            views.setOnClickPendingIntent(
                R.id.btnFavouriteNext,
                broadcastPending(context, id * 100 + 15, ACTION_NEXT_FAVOURITES, id),
            )
            val stations = RailRepository.getInstance(context).getMetadata().stationById
            val slots = intArrayOf(R.id.favouriteFirst, R.id.favouriteSecond)
            for ((slot, viewId) in slots.withIndex()) {
                val index = indices.first + slot
                views.setViewVisibility(viewId, if (index in indices) View.VISIBLE else View.GONE)
                if (index !in indices) continue
                val route = config.favourites[index]
                val from = stations[route.from]?.name ?: route.from
                val to = stations[route.to]?.name ?: route.to
                views.setInt(viewId, "setBackgroundResource", theme.pill)
                views.setTextColor(viewId, theme.accent)
                views.setTextViewText(viewId, context.getString(R.string.favourite_route, from, to))
                views.setOnClickPendingIntent(
                    viewId,
                    broadcastPending(context, id * 100 + 11 + slot, ACTION_SELECT_FAVOURITE, id) {
                        data = Uri.parse("widget://favourites/$id/$index")
                        putExtra(EXTRA_FAVOURITE, index)
                    },
                )
            }
        }

        private fun leavePending(context: Context, appWidgetId: Int) =
            broadcastPending(context, appWidgetId * 100 + 13, ACTION_LEAVE_TIME, appWidgetId)

        private fun broadcastPending(
            context: Context,
            requestCode: Int,
            action: String,
            appWidgetId: Int,
            extras: (Intent.() -> Unit)? = null,
        ): PendingIntent {
            val intent = Intent(context, TrainWidgetProvider::class.java).apply {
                this.action = action
                if (action != ACTION_LEAVE_TIME) addFlags(Intent.FLAG_RECEIVER_FOREGROUND)
                putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId)
                extras?.invoke(this)
            }
            // Only the explicit list template needs the row's paging direction filled in by the host.
            val mutability = when {
                action != ACTION_LOAD_MORE -> PendingIntent.FLAG_IMMUTABLE
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> PendingIntent.FLAG_MUTABLE
                else -> 0
            }
            return PendingIntent.getBroadcast(context, requestCode, intent, PendingIntent.FLAG_UPDATE_CURRENT or mutability)
        }

        private fun buildLineChipView(
            theme: WidgetTheme,
            appWidgetId: Int,
            slotIndex: Int,
            summary: LineNextSummary,
            isSelected: Boolean,
        ): RemoteViews {
            val context = theme.context
            val chip = RemoteViews(context.packageName, R.layout.widget_line_chip)
            chip.setInt(
                R.id.chipRoot,
                "setBackgroundResource",
                if (isSelected) theme.selected else theme.pill,
            )
            val bgColor = parseColorSafe(summary.colorHex, Color.parseColor("#1E6BB8"))
            val fgColor = badgeTextColor(bgColor, summary.textColorHex)
            chip.setInt(R.id.ivChipDot, "setColorFilter", bgColor)
            chip.setTextViewText(R.id.tvChipCode, summary.lineCode)
            chip.setTextColor(R.id.tvChipCode, fgColor)
            chip.setTextViewText(R.id.tvChipLineName, summary.lineName)
            chip.setTextColor(
                R.id.tvChipLineName,
                if (isSelected) theme.accent else theme.primary,
            )
            chip.setTextViewText(R.id.tvChipMinutes, summary.nextDeparture.compactMinutesLabel())
            val minsColor = when {
                summary.nextDeparture.minutesAway <= 2 -> theme.accent
                summary.nextDeparture.delaySeconds >= 180 -> theme.late
                else -> theme.primary
            }
            chip.setTextColor(R.id.tvChipMinutes, minsColor)

            chip.setOnClickPendingIntent(
                R.id.chipRoot,
                broadcastPending(
                    context = context,
                    requestCode = appWidgetId * 100 + 20 + slotIndex,
                    action = ACTION_SELECT_LINE,
                    appWidgetId = appWidgetId,
                ) {
                    putExtra(EXTRA_LINE_CODE, summary.lineCode)
                },
            )
            return chip
        }

        internal fun buildDepartureRowView(
            theme: WidgetTheme,
            dep: Departure,
            showDivider: Boolean,
            hasDestination: Boolean,
        ): RemoteViews {
            val row = RemoteViews(theme.context.packageName, R.layout.widget_departure_row)
            row.setInt(R.id.departureRow, "setBackgroundColor", theme.surface)
            row.setInt(R.id.rowDivider, "setBackgroundColor", theme.divider)
            row.setTextColor(R.id.tvDestination, theme.primary)
            row.setTextColor(R.id.tvDepartureMeta, theme.secondary)
            row.setViewVisibility(R.id.rowDivider, if (showDivider) View.VISIBLE else View.GONE)

            val bgColor = parseColorSafe(dep.lineColorHex, Color.parseColor("#1E6BB8"))
            val fgColor = badgeTextColor(bgColor, dep.lineTextColorHex)
            row.setInt(R.id.ivLineBadgeBg, "setColorFilter", bgColor)
            row.setTextViewText(R.id.tvLineBadgeCode, dep.lineCode)
            row.setTextColor(R.id.tvLineBadgeCode, fgColor)

            row.setTextViewText(R.id.tvDestination, dep.headsign)

            val metaParts = mutableListOf<String>()
            if (dep.platform.isNotEmpty()) metaParts.add("Plat ${dep.platform}")
            if (hasDestination) {
                val departure = GtfsScheduleEngine.formatTime24(dep.predictedEpochSec)
                val arrival = dep.arrivalEpochSec?.let { GtfsScheduleEngine.formatTime24(it) }
                metaParts.add(if (arrival != null) "$departure → ~$arrival" else departure)
                metaParts.add(dep.routeShort)
            } else {
                metaParts.add(dep.routeShort)
                metaParts.add(GtfsScheduleEngine.formatTime(dep.predictedEpochSec))
            }
            if (dep.isCancelled) {
                metaParts.add("Cancelled")
            } else if (dep.isLive && dep.delaySeconds >= 60) {
                metaParts.add("+${dep.delaySeconds / 60}m")
            } else if (dep.isLive && dep.delaySeconds <= -60) {
                metaParts.add("${dep.delaySeconds / 60}m")
            }
            row.setTextViewText(R.id.tvDepartureMeta, metaParts.joinToString(" · "))

            row.setTextViewText(R.id.tvMinutesAway, dep.minutesLabel())
            val minsColor = when {
                dep.isCancelled -> theme.cancelled
                dep.minutesAway in 0..2 -> theme.accent
                dep.isLive && dep.delaySeconds >= 180 -> theme.late
                else -> theme.primary
            }
            row.setTextColor(R.id.tvMinutesAway, minsColor)

            val statusLabel = when {
                dep.isCancelled -> "Cancelled"
                dep.isLive -> "Live"
                else -> "Sched"
            }
            val statusColor = when {
                dep.isCancelled -> theme.cancelled
                dep.isLive -> theme.live
                else -> theme.secondary
            }
            row.setTextViewText(R.id.tvRowStatus, statusLabel)
            row.setTextColor(R.id.tvRowStatus, statusColor)

            return row
        }

        private fun badgeTextColor(background: Int, textColorHex: String): Int {
            val preferred = parseColorSafe(textColorHex, Color.WHITE)
            val opaque = background or Color.BLACK
            if (ColorUtils.calculateContrast(preferred, opaque) >= 4.5) return preferred
            return if (ColorUtils.calculateContrast(Color.WHITE, opaque) >= 4.5) Color.WHITE else Color.BLACK
        }

        private fun parseColorSafe(hex: String, fallback: Int): Int {
            return try {
                Color.parseColor(hex)
            } catch (_: Exception) {
                fallback
            }
        }
    }
}
