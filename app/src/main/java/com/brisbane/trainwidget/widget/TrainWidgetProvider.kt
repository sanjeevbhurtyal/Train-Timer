package com.brisbane.trainwidget.widget

import android.app.AlarmManager
import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.os.SystemClock
import android.view.View
import android.widget.RemoteViews
import com.brisbane.trainwidget.R
import com.brisbane.trainwidget.data.Departure
import com.brisbane.trainwidget.data.FavouriteRoute
import com.brisbane.trainwidget.data.GtfsScheduleEngine
import com.brisbane.trainwidget.data.LineNextSummary
import com.brisbane.trainwidget.data.RailRepository
import com.brisbane.trainwidget.data.StationBoard
import com.brisbane.trainwidget.data.WidgetConfig
import com.brisbane.trainwidget.data.WidgetPrefs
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
        val pendingResult = goAsync()
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                val repo = RailRepository.getInstance(context)
                for ((idx, id) in appWidgetIds.withIndex()) {
                    refreshWidget(context, appWidgetManager, repo, id, forceRefreshRt = idx == 0)
                }
            } catch (_: Exception) {
                TrainRefreshWorker.enqueueImmediate(context, forceRefresh = true)
            } finally {
                pendingResult.finish()
            }
        }
    }

    override fun onAppWidgetOptionsChanged(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetId: Int,
        newOptions: Bundle,
    ) {
        val pendingResult = goAsync()
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                val config = WidgetPrefs.getWidgetConfig(context, appWidgetId)
                val board = RailRepository.getInstance(context).getStationBoard(
                    stationId = config.stationId,
                    destinationStationId = config.destinationStationId,
                    selectedLineCodes = config.selectedLineCodes,
                    allowNetwork = false,
                )
                renderWidget(context, appWidgetManager, appWidgetId, config, board)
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
            ACTION_REFRESH -> {
                val ids = if (widgetId != AppWidgetManager.INVALID_APPWIDGET_ID) {
                    intArrayOf(widgetId)
                } else {
                    manager.getAppWidgetIds(ComponentName(context, TrainWidgetProvider::class.java))
                }
                val pendingResult = goAsync()
                CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
                    try {
                        val repo = RailRepository.getInstance(context)
                        for ((idx, id) in ids.withIndex()) {
                            refreshWidget(context, manager, repo, id, forceRefreshRt = idx == 0)
                        }
                    } catch (_: Exception) {
                        TrainRefreshWorker.enqueueImmediate(context, widgetId, forceRefresh = true)
                    } finally {
                        pendingResult.finish()
                    }
                }
            }

            ACTION_SELECT_LINE -> {
                if (widgetId == AppWidgetManager.INVALID_APPWIDGET_ID) return
                val lineCode = intent.getStringExtra(EXTRA_LINE_CODE).orEmpty()
                val pendingResult = goAsync()
                CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
                    try {
                        val current = WidgetPrefs.getWidgetConfig(context, widgetId)
                        val newSelection = when {
                            lineCode.isEmpty() -> emptySet()
                            current.selectedLineCodes == setOf(lineCode) -> emptySet()
                            else -> setOf(lineCode)
                        }
                        val updated = current.copy(selectedLineCodes = newSelection)
                        WidgetPrefs.saveWidgetConfig(context, updated)
                        renderOffline(context, manager, widgetId, updated)
                    } finally {
                        pendingResult.finish()
                    }
                }
            }

            ACTION_LEAVE_TIME, ACTION_TOGGLE_FAVOURITE, ACTION_SELECT_FAVOURITE -> {
                if (widgetId == AppWidgetManager.INVALID_APPWIDGET_ID) return
                val current = WidgetPrefs.getWidgetConfig(context, widgetId)
                val updated = when (action) {
                    ACTION_TOGGLE_FAVOURITE -> current.toggleFavourite()
                    ACTION_SELECT_FAVOURITE -> current.selectFavourite(intent.getIntExtra(EXTRA_FAVOURITE, -1))
                    else -> current
                }
                if (updated != current) WidgetPrefs.saveWidgetConfig(context, updated)
                val pendingResult = goAsync()
                CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
                    try {
                        renderOffline(context, manager, widgetId, updated)
                    } finally {
                        pendingResult.finish()
                    }
                }
            }

            ACTION_REVERSE_DIRECTION -> {
                if (widgetId == AppWidgetManager.INVALID_APPWIDGET_ID) return
                val pendingResult = goAsync()
                CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
                    try {
                        val current = WidgetPrefs.getWidgetConfig(context, widgetId)
                        val destId = current.destinationStationId
                        if (!destId.isNullOrEmpty() && destId != current.stationId) {
                            val updated = current.copy(
                                stationId = destId,
                                destinationStationId = current.stationId,
                                // Clear line filter on reverse because opposite-direction
                                // services often carry different line codes in Brisbane Rail.
                                selectedLineCodes = emptySet(),
                                linePage = 0,
                            )
                            WidgetPrefs.saveWidgetConfig(context, updated)
                            val repo = RailRepository.getInstance(context)
                            refreshWidget(context, manager, repo, widgetId, forceRefreshRt = false)
                        }
                    } finally {
                        pendingResult.finish()
                    }
                }
            }

            ACTION_CLEAR_DESTINATION -> {
                if (widgetId == AppWidgetManager.INVALID_APPWIDGET_ID) return
                val pendingResult = goAsync()
                CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
                    try {
                        val current = WidgetPrefs.getWidgetConfig(context, widgetId)
                        val updated = current.copy(
                            destinationStationId = null,
                            linePage = 0,
                        )
                        WidgetPrefs.saveWidgetConfig(context, updated)
                        renderOffline(context, manager, widgetId, updated)
                    } finally {
                        pendingResult.finish()
                    }
                }
            }

            ACTION_LINE_PAGE -> {
                if (widgetId == AppWidgetManager.INVALID_APPWIDGET_ID) return
                val delta = intent.getIntExtra(EXTRA_PAGE_DELTA, 0)
                val pendingResult = goAsync()
                CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
                    try {
                        val current = WidgetPrefs.getWidgetConfig(context, widgetId)
                        val updated = current.copy(linePage = (current.linePage + delta).coerceAtLeast(0))
                        WidgetPrefs.saveWidgetConfig(context, updated)
                        renderOffline(context, manager, widgetId, updated)
                    } finally {
                        pendingResult.finish()
                    }
                }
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
        private const val ACTION_LEAVE_TIME = "com.brisbane.trainwidget.LEAVE_TIME"
        private const val ACTION_TOGGLE_FAVOURITE = "com.brisbane.trainwidget.TOGGLE_FAVOURITE"
        private const val ACTION_SELECT_FAVOURITE = "com.brisbane.trainwidget.SELECT_FAVOURITE"
        private const val EXTRA_FAVOURITE = "extra_favourite"
        const val ACTION_REFRESH = "com.brisbane.trainwidget.ACTION_REFRESH"
        const val ACTION_SELECT_LINE = "com.brisbane.trainwidget.ACTION_SELECT_LINE"
        const val ACTION_REVERSE_DIRECTION = "com.brisbane.trainwidget.ACTION_REVERSE_DIRECTION"
        const val ACTION_CLEAR_DESTINATION = "com.brisbane.trainwidget.ACTION_CLEAR_DESTINATION"
        const val ACTION_LINE_PAGE = "com.brisbane.trainwidget.ACTION_LINE_PAGE"

        const val EXTRA_LINE_CODE = "extra_line_code"
        const val EXTRA_PAGE_DELTA = "extra_page_delta"

        private suspend fun renderOffline(
            context: Context,
            manager: AppWidgetManager,
            appWidgetId: Int,
            config: WidgetConfig,
        ) {
            val board = RailRepository.getInstance(context).getStationBoard(
                stationId = config.stationId,
                destinationStationId = config.destinationStationId,
                selectedLineCodes = config.selectedLineCodes,
                allowNetwork = false,
            )
            renderWidget(context, manager, appWidgetId, config, board, isLoading = false)
        }

        private suspend fun refreshWidget(
            context: Context,
            manager: AppWidgetManager,
            repo: RailRepository,
            appWidgetId: Int,
            forceRefreshRt: Boolean,
        ) {
            val config = WidgetPrefs.getWidgetConfig(context, appWidgetId)
            val offlineBoard = repo.getStationBoard(
                stationId = config.stationId,
                destinationStationId = config.destinationStationId,
                selectedLineCodes = config.selectedLineCodes,
                allowNetwork = false,
            )
            renderWidget(context, manager, appWidgetId, config, offlineBoard, isLoading = true)

            val liveBoard = repo.getStationBoard(
                stationId = config.stationId,
                destinationStationId = config.destinationStationId,
                selectedLineCodes = config.selectedLineCodes,
                forceRefreshRt = forceRefreshRt,
                allowNetwork = true,
            )
            renderWidget(context, manager, appWidgetId, config, liveBoard, isLoading = false)
        }

        fun updateSingleWidget(context: Context, appWidgetId: Int, forceRefresh: Boolean = false) {
            val manager = AppWidgetManager.getInstance(context)
            CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
                val repo = RailRepository.getInstance(context)
                refreshWidget(context, manager, repo, appWidgetId, forceRefreshRt = forceRefresh)
            }
        }

        fun updateAllWidgets(context: Context, forceRefresh: Boolean = false) {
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
                        allowNetwork = true,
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

        internal fun resolveMaxDepartures(minHeightDp: Int): Int = when {
            minHeightDp >= 380 -> 6
            minHeightDp >= 320 -> 5
            else -> 4
        }

        suspend fun renderWidget(
            context: Context,
            appWidgetManager: AppWidgetManager,
            appWidgetId: Int,
            config: WidgetConfig,
            board: StationBoard,
            isLoading: Boolean = false,
        ) {
            // A network response for the previous route can arrive after a shortcut tap.
            if (WidgetPrefs.getWidgetConfig(context, appWidgetId) != config) return
            val options = appWidgetManager.getAppWidgetOptions(appWidgetId)
            val minHeightDp = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 240)
            val minWidthDp = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 280)

            val showSummarySection = config.showLineSummary && board.lineSummaries.isNotEmpty()
            val chipsPerRow = if (minWidthDp >= 220) 2 else 1
            val maxLinesPerPage = when {
                !showSummarySection -> 0
                minHeightDp >= 340 && chipsPerRow == 2 -> 6
                chipsPerRow == 2 -> 4
                else -> 2
            }
            val maxDepartures = resolveMaxDepartures(minHeightDp)

            val views = RemoteViews(context.packageName, R.layout.widget_train_schedule)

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
                    views.setTextColor(R.id.tvStatusBadge, context.getColor(R.color.accent_blue))
                    views.setTextViewText(R.id.tvUpdatedAt, timeStr)
                }
                board.isLiveFeed -> {
                    views.setTextViewText(R.id.tvStatusBadge, "Live")
                    views.setTextColor(R.id.tvStatusBadge, context.getColor(R.color.status_live))
                    views.setTextViewText(R.id.tvUpdatedAt, timeStr)
                }
                else -> {
                    views.setTextViewText(R.id.tvStatusBadge, "Sched")
                    views.setTextColor(R.id.tvStatusBadge, context.getColor(R.color.status_sched))
                    views.setTextViewText(R.id.tvUpdatedAt, timeStr)
                }
            }

            // Destination & Reverse bar
            if (destStation != null) {
                views.setTextViewText(R.id.tvDestinationStation, destStation.name)
                views.setTextColor(R.id.tvDestinationStation, context.getColor(R.color.text_primary))
                views.setTextColor(R.id.tvDestPrefix, context.getColor(R.color.eucalyptus))
                views.setViewVisibility(R.id.btnReverseDirection, View.VISIBLE)
                views.setViewVisibility(R.id.btnClearDestination, View.VISIBLE)
            } else {
                views.setTextViewText(
                    R.id.tvDestinationStation,
                    context.getString(R.string.select_destination),
                )
                views.setTextColor(R.id.tvDestinationStation, context.getColor(R.color.text_secondary))
                views.setTextColor(R.id.tvDestPrefix, context.getColor(R.color.text_tertiary))
                views.setViewVisibility(R.id.btnReverseDirection, View.GONE)
                views.setViewVisibility(R.id.btnClearDestination, View.GONE)
            }

            val pinned = destStation != null && FavouriteRoute(board.station.id, destStation.id) in config.favourites
            val canPin = destStation != null && (pinned || config.favourites.size < 2)
            views.setViewVisibility(R.id.btnFavourite, if (canPin) View.VISIBLE else View.GONE)
            views.setTextViewText(R.id.btnFavourite, if (pinned) "★" else "☆")
            views.setContentDescription(R.id.btnFavourite, if (pinned) "Remove favourite" else "Add favourite")
            views.setOnClickPendingIntent(
                R.id.btnFavourite,
                broadcastPending(context, appWidgetId * 100 + 10, ACTION_TOGGLE_FAVOURITE, appWidgetId),
            )
            views.removeAllViews(R.id.favouriteRoutes)
            views.setViewVisibility(R.id.favouriteRoutes, if (config.favourites.isEmpty()) View.GONE else View.VISIBLE)
            if (config.favourites.isNotEmpty()) {
                val stations = RailRepository.getInstance(context).getMetadata().stationById
                for ((index, route) in config.favourites.withIndex()) {
                    val from = stations[route.from]?.name ?: continue
                    val to = stations[route.to]?.name ?: continue
                    val shortcut = RemoteViews(context.packageName, R.layout.widget_favourite)
                    shortcut.setTextViewText(R.id.favouriteRoute, "★ $from → $to")
                    shortcut.setOnClickPendingIntent(
                        R.id.favouriteRoute,
                        broadcastPending(context, appWidgetId * 100 + 11 + index, ACTION_SELECT_FAVOURITE, appWidgetId) {
                            putExtra(EXTRA_FAVOURITE, index)
                        },
                    )
                    views.addView(R.id.favouriteRoutes, shortcut)
                }
            }

            // Click handlers
            val openAppIntent = Intent(context, MainActivity::class.java).apply {
                putExtra(MainActivity.EXTRA_STATION_ID, board.station.id)
                putExtra(MainActivity.EXTRA_DEST_STATION_ID, destStation?.id)
                if (config.selectedLineCodes.size == 1) {
                    putExtra(MainActivity.EXTRA_LINE_CODE, config.selectedLineCodes.first())
                }
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            }
            val openAppPending = PendingIntent.getActivity(
                context,
                appWidgetId * 100 + 1,
                openAppIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            views.setOnClickPendingIntent(R.id.widgetHeaderInfo, openAppPending)
            views.setOnClickPendingIntent(R.id.departuresContainer, openAppPending)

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
                if (allSelected) R.drawable.bg_chip_surface_selected else R.drawable.bg_route_pill,
            )
            views.setTextColor(
                R.id.btnAllLines,
                context.getColor(if (allSelected) R.color.eucalyptus else R.color.text_secondary),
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
                if (safePage != config.linePage) {
                    WidgetPrefs.saveWidgetConfig(context, config.copy(linePage = safePage))
                }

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
                            context = context,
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
                                context = context,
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

            // Populate upcoming departures schedule rows (at least 4)
            views.removeAllViews(R.id.departuresContainer)
            val upcoming = board.departures.take(maxDepartures)
            if (upcoming.isEmpty()) {
                views.setTextViewText(
                    R.id.tvEmptyState,
                    context.getString(
                        if (destStation != null) R.string.no_direct_departures else R.string.no_departures
                    ),
                )
                views.setViewVisibility(R.id.tvEmptyState, View.VISIBLE)
                views.setViewVisibility(R.id.departuresContainer, View.GONE)
            } else {
                views.setViewVisibility(R.id.tvEmptyState, View.GONE)
                views.setViewVisibility(R.id.departuresContainer, View.VISIBLE)
                for ((i, dep) in upcoming.withIndex()) {
                    views.addView(
                        R.id.departuresContainer,
                        buildDepartureRowView(context, dep, showDivider = i > 0, hasDestination = destStation != null),
                    )
                }
            }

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
            appWidgetManager.updateAppWidget(appWidgetId, views)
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
                putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId)
                extras?.invoke(this)
            }
            return PendingIntent.getBroadcast(
                context,
                requestCode,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        }

        private fun buildLineChipView(
            context: Context,
            appWidgetId: Int,
            slotIndex: Int,
            summary: LineNextSummary,
            isSelected: Boolean,
        ): RemoteViews {
            val chip = RemoteViews(context.packageName, R.layout.widget_line_chip)
            chip.setInt(
                R.id.chipRoot,
                "setBackgroundResource",
                if (isSelected) R.drawable.bg_chip_surface_selected else R.drawable.bg_chip_surface,
            )
            val bgColor = parseColorSafe(summary.colorHex, Color.parseColor("#1E6BB8"))
            val fgColor = parseColorSafe(summary.textColorHex, Color.WHITE)
            chip.setInt(R.id.ivChipDot, "setColorFilter", bgColor)
            chip.setTextViewText(R.id.tvChipCode, summary.lineCode)
            chip.setTextColor(R.id.tvChipCode, fgColor)
            chip.setTextViewText(R.id.tvChipLineName, summary.lineName)
            chip.setTextColor(
                R.id.tvChipLineName,
                if (isSelected) context.getColor(R.color.eucalyptus) else context.getColor(R.color.text_primary),
            )
            chip.setTextViewText(R.id.tvChipMinutes, summary.nextDeparture.compactMinutesLabel())
            val minsColor = when {
                summary.nextDeparture.minutesAway <= 2 -> context.getColor(R.color.status_live)
                summary.nextDeparture.delaySeconds >= 180 -> context.getColor(R.color.status_late)
                else -> context.getColor(R.color.text_primary)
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

        private fun buildDepartureRowView(
            context: Context,
            dep: Departure,
            showDivider: Boolean,
            hasDestination: Boolean,
        ): RemoteViews {
            val row = RemoteViews(context.packageName, R.layout.widget_departure_row)
            row.setViewVisibility(R.id.rowDivider, if (showDivider) View.VISIBLE else View.GONE)

            val bgColor = parseColorSafe(dep.lineColorHex, Color.parseColor("#1E6BB8"))
            val fgColor = parseColorSafe(dep.lineTextColorHex, Color.WHITE)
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
                dep.isCancelled -> context.getColor(R.color.status_cancelled)
                dep.minutesAway <= 2 -> context.getColor(R.color.status_live)
                dep.isLive && dep.delaySeconds >= 180 -> context.getColor(R.color.status_late)
                else -> context.getColor(R.color.text_primary)
            }
            row.setTextColor(R.id.tvMinutesAway, minsColor)

            val statusLabel = when {
                dep.isCancelled -> "Cancelled"
                dep.isLive -> "Live"
                else -> "Sched"
            }
            val statusColor = when {
                dep.isCancelled -> context.getColor(R.color.status_cancelled)
                dep.isLive -> context.getColor(R.color.status_live)
                else -> context.getColor(R.color.text_secondary)
            }
            row.setTextViewText(R.id.tvRowStatus, statusLabel)
            row.setTextColor(R.id.tvRowStatus, statusColor)

            return row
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
