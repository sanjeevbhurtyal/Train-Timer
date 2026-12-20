package com.brisbane.trainwidget.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.view.View
import android.widget.RemoteViews
import com.brisbane.trainwidget.R
import com.brisbane.trainwidget.data.Departure
import com.brisbane.trainwidget.data.GtfsScheduleEngine
import com.brisbane.trainwidget.data.LineNextSummary
import com.brisbane.trainwidget.data.RailRepository
import com.brisbane.trainwidget.data.StationBoard
import com.brisbane.trainwidget.data.WidgetConfig
import com.brisbane.trainwidget.data.WidgetPrefs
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
        TrainRefreshWorker.schedulePeriodic(context)
        val pendingResult = goAsync()
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                val repo = RailRepository.getInstance(context)
                for ((idx, id) in appWidgetIds.withIndex()) {
                    val config = WidgetPrefs.getWidgetConfig(context, id)
                    // Render offline schedule immediately so widget is never blank while loading
                    val offlineBoard = repo.getStationBoard(
                        stationId = config.stationId,
                        selectedLineCodes = config.selectedLineCodes,
                        allowNetwork = false,
                    )
                    renderWidget(context, appWidgetManager, id, config, offlineBoard, isLoading = true)

                    // Attempt live GTFS-RT update inside the broadcast window
                    val liveBoard = repo.getStationBoard(
                        stationId = config.stationId,
                        selectedLineCodes = config.selectedLineCodes,
                        forceRefreshRt = idx == 0,
                        allowNetwork = true,
                    )
                    renderWidget(context, appWidgetManager, id, config, liveBoard, isLoading = false)
                }
            } catch (_: Exception) {
                // Fall back to WorkManager retry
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
        if (intent.action == ACTION_REFRESH) {
            val widgetId = intent.getIntExtra(
                AppWidgetManager.EXTRA_APPWIDGET_ID,
                AppWidgetManager.INVALID_APPWIDGET_ID,
            )
            val manager = AppWidgetManager.getInstance(context)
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
                        val config = WidgetPrefs.getWidgetConfig(context, id)
                        val cached = repo.getStationBoard(
                            stationId = config.stationId,
                            selectedLineCodes = config.selectedLineCodes,
                            allowNetwork = false,
                        )
                        renderWidget(context, manager, id, config, cached, isLoading = true)

                        val live = repo.getStationBoard(
                            stationId = config.stationId,
                            selectedLineCodes = config.selectedLineCodes,
                            forceRefreshRt = idx == 0,
                            allowNetwork = true,
                        )
                        renderWidget(context, manager, id, config, live, isLoading = false)
                    }
                } catch (_: Exception) {
                    TrainRefreshWorker.enqueueImmediate(context, widgetId, forceRefresh = true)
                } finally {
                    pendingResult.finish()
                }
            }
        }
    }

    override fun onDeleted(context: Context, appWidgetIds: IntArray) {
        for (id in appWidgetIds) {
            WidgetPrefs.deleteWidgetConfig(context, id)
        }
    }

    override fun onEnabled(context: Context) {
        TrainRefreshWorker.schedulePeriodic(context)
    }

    override fun onDisabled(context: Context) {
        TrainRefreshWorker.cancelPeriodic(context)
    }

    companion object {
        const val ACTION_REFRESH = "com.brisbane.trainwidget.ACTION_REFRESH"

        fun updateSingleWidget(context: Context, appWidgetId: Int, forceRefresh: Boolean = false) {
            val manager = AppWidgetManager.getInstance(context)
            CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
                val config = WidgetPrefs.getWidgetConfig(context, appWidgetId)
                val board = RailRepository.getInstance(context).getStationBoard(
                    stationId = config.stationId,
                    selectedLineCodes = config.selectedLineCodes,
                    forceRefreshRt = forceRefresh,
                    allowNetwork = true,
                )
                renderWidget(context, manager, appWidgetId, config, board)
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
                        selectedLineCodes = config.selectedLineCodes,
                        forceRefreshRt = forceRefresh && idx == 0,
                        allowNetwork = true,
                    )
                    renderWidget(context, manager, id, config, board)
                }
            }
        }

        fun renderWidget(
            context: Context,
            appWidgetManager: AppWidgetManager,
            appWidgetId: Int,
            config: WidgetConfig,
            board: StationBoard,
            isLoading: Boolean = false,
        ) {
            val options = appWidgetManager.getAppWidgetOptions(appWidgetId)
            val minHeightDp = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 180)
            val minWidthDp = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 280)

            val showSummarySection = config.showLineSummary && board.lineSummaries.isNotEmpty()
            val maxLineChips = when {
                !showSummarySection -> 0
                minHeightDp >= 240 -> 6
                minHeightDp >= 160 -> 4
                else -> 2
            }
            val chipsPerRow = if (minWidthDp >= 240) 2 else 1
            val maxDepartures = when {
                minHeightDp >= 300 -> 6
                minHeightDp >= 230 -> 4
                minHeightDp >= 170 -> 3
                else -> 2
            }

            val views = RemoteViews(context.packageName, R.layout.widget_train_schedule)

            // Header
            views.setTextViewText(R.id.tvStationName, board.station.name)
            val filterLabel = when {
                config.selectedLineCodes.isEmpty() -> "Brisbane Rail"
                config.selectedLineCodes.size == 1 -> {
                    val code = config.selectedLineCodes.first()
                    board.availableLines.firstOrNull { it.lineCode == code }?.lineName ?: code
                }
                else -> "${config.selectedLineCodes.size} lines"
            }
            views.setTextViewText(R.id.tvSubtitle, filterLabel)

            // Live/Sched badge & timestamp
            val timeStr = GtfsScheduleEngine.formatTime24(board.generatedEpochSec)
            when {
                isLoading -> {
                    views.setTextViewText(R.id.tvStatusBadge, "SYNC")
                    views.setTextColor(R.id.tvStatusBadge, Color.parseColor("#93C5FD"))
                    views.setTextViewText(R.id.tvUpdatedAt, timeStr)
                }
                board.isLiveFeed -> {
                    views.setTextViewText(R.id.tvStatusBadge, "LIVE")
                    views.setTextColor(R.id.tvStatusBadge, Color.parseColor("#4ADE80"))
                    views.setTextViewText(R.id.tvUpdatedAt, timeStr)
                }
                else -> {
                    views.setTextViewText(R.id.tvStatusBadge, "SCHED")
                    views.setTextColor(R.id.tvStatusBadge, Color.parseColor("#FBBF24"))
                    views.setTextViewText(R.id.tvUpdatedAt, timeStr)
                }
            }

            // Click handlers
            val openAppIntent = Intent(context, MainActivity::class.java).apply {
                putExtra(MainActivity.EXTRA_STATION_ID, board.station.id)
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            }
            val openAppPending = PendingIntent.getActivity(
                context,
                appWidgetId * 10 + 1,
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
                appWidgetId * 10 + 2,
                configIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            views.setOnClickPendingIntent(R.id.btnConfig, configPending)

            val refreshIntent = Intent(context, TrainWidgetProvider::class.java).apply {
                action = ACTION_REFRESH
                putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId)
            }
            val refreshPending = PendingIntent.getBroadcast(
                context,
                appWidgetId * 10 + 3,
                refreshIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            views.setOnClickPendingIntent(R.id.btnRefresh, refreshPending)

            // Populate "Next by line" summary section
            views.removeAllViews(R.id.lineSummaryContainer)
            if (maxLineChips > 0 && board.lineSummaries.isNotEmpty()) {
                views.setViewVisibility(R.id.lineSummarySection, View.VISIBLE)
                val items = board.lineSummaries.take(maxLineChips)
                var index = 0
                while (index < items.size) {
                    val rowView = RemoteViews(context.packageName, R.layout.widget_line_pair_row)
                    val first = items[index]
                    rowView.addView(R.id.pairContainer, buildLineChipView(context, first))
                    if (chipsPerRow == 2 && index + 1 < items.size) {
                        rowView.addView(R.id.pairContainer, buildLineChipView(context, items[index + 1]))
                        index += 2
                    } else {
                        index += 1
                    }
                    views.addView(R.id.lineSummaryContainer, rowView)
                }
            } else {
                views.setViewVisibility(R.id.lineSummarySection, View.GONE)
            }

            // Populate upcoming departures schedule rows
            views.removeAllViews(R.id.departuresContainer)
            val upcoming = board.departures.take(maxDepartures)
            if (upcoming.isEmpty()) {
                views.setViewVisibility(R.id.tvEmptyState, View.VISIBLE)
                views.setViewVisibility(R.id.departuresContainer, View.GONE)
            } else {
                views.setViewVisibility(R.id.tvEmptyState, View.GONE)
                views.setViewVisibility(R.id.departuresContainer, View.VISIBLE)
                for ((i, dep) in upcoming.withIndex()) {
                    views.addView(
                        R.id.departuresContainer,
                        buildDepartureRowView(context, dep, showDivider = i > 0),
                    )
                }
            }

            appWidgetManager.updateAppWidget(appWidgetId, views)
        }

        private fun buildLineChipView(
            context: Context,
            summary: LineNextSummary,
        ): RemoteViews {
            val chip = RemoteViews(context.packageName, R.layout.widget_line_chip)
            val bgColor = parseColorSafe(summary.colorHex, Color.parseColor("#1E6BB8"))
            val fgColor = parseColorSafe(summary.textColorHex, Color.WHITE)
            chip.setInt(R.id.ivChipDot, "setColorFilter", bgColor)
            chip.setTextViewText(R.id.tvChipCode, summary.lineCode)
            chip.setTextColor(R.id.tvChipCode, fgColor)
            chip.setTextViewText(R.id.tvChipLineName, summary.lineName)
            chip.setTextViewText(R.id.tvChipMinutes, summary.nextDeparture.compactMinutesLabel())
            val minsColor = when {
                summary.nextDeparture.minutesAway <= 2 -> Color.parseColor("#4ADE80")
                summary.nextDeparture.delaySeconds >= 180 -> Color.parseColor("#FB923C")
                else -> Color.parseColor("#F8FAFC")
            }
            chip.setTextColor(R.id.tvChipMinutes, minsColor)
            return chip
        }

        private fun buildDepartureRowView(
            context: Context,
            dep: Departure,
            showDivider: Boolean,
        ): RemoteViews {
            val row = RemoteViews(context.packageName, R.layout.widget_departure_row)
            row.setViewVisibility(R.id.rowDivider, if (showDivider) View.VISIBLE else View.GONE)

            val bgColor = parseColorSafe(dep.lineColorHex, Color.parseColor("#1E6BB8"))
            val fgColor = parseColorSafe(dep.lineTextColorHex, Color.WHITE)
            row.setInt(R.id.ivLineBadgeBg, "setColorFilter", bgColor)
            row.setTextViewText(R.id.tvLineBadgeCode, dep.lineCode)
            row.setTextColor(R.id.tvLineBadgeCode, fgColor)

            val destText = if (dep.headsign.equals(dep.lineName, ignoreCase = true)) {
                dep.lineName
            } else {
                "${dep.headsign}"
            }
            row.setTextViewText(R.id.tvDestination, destText)

            val metaParts = mutableListOf<String>()
            if (dep.platform.isNotEmpty()) metaParts.add("Plat ${dep.platform}")
            metaParts.add(dep.routeShort)
            metaParts.add(GtfsScheduleEngine.formatTime(dep.predictedEpochSec))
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
                dep.isCancelled -> Color.parseColor("#F87171")
                dep.minutesAway <= 2 -> Color.parseColor("#4ADE80")
                dep.isLive && dep.delaySeconds >= 180 -> Color.parseColor("#FB923C")
                else -> Color.parseColor("#F8FAFC")
            }
            row.setTextColor(R.id.tvMinutesAway, minsColor)

            val statusLabel = when {
                dep.isCancelled -> "CANCELLED"
                dep.isLive -> "LIVE"
                else -> "SCHED"
            }
            val statusColor = when {
                dep.isCancelled -> Color.parseColor("#F87171")
                dep.isLive -> Color.parseColor("#4ADE80")
                else -> Color.parseColor("#94A3B8")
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
