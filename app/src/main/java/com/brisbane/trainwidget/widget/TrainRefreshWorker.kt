package com.brisbane.trainwidget.widget

import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.brisbane.trainwidget.data.RailRepository
import com.brisbane.trainwidget.data.WidgetPrefs
import java.util.concurrent.TimeUnit

class TrainRefreshWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val manager = AppWidgetManager.getInstance(applicationContext)
        val singleId = inputData.getInt(KEY_WIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID)
        val forceRt = inputData.getBoolean(KEY_FORCE_REFRESH, false)

        val widgetIds = if (singleId != AppWidgetManager.INVALID_APPWIDGET_ID) {
            intArrayOf(singleId)
        } else {
            manager.getAppWidgetIds(ComponentName(applicationContext, TrainWidgetProvider::class.java))
        }

        if (widgetIds.isEmpty()) return Result.success()

        val repo = RailRepository.getInstance(applicationContext)
        var anyError = false
        for ((idx, id) in widgetIds.withIndex()) {
            try {
                val config = WidgetPrefs.getWidgetConfig(applicationContext, id)
                val board = repo.getStationBoard(
                    stationId = config.stationId,
                    destinationStationId = config.destinationStationId,
                    selectedLineCodes = config.selectedLineCodes,
                    forceRefreshRt = forceRt && idx == 0,
                    allowNetwork = true,
                )
                TrainWidgetProvider.renderWidget(applicationContext, manager, id, config, board)
            } catch (_: Exception) {
                anyError = true
            }
        }

        return if (anyError) Result.retry() else Result.success()
    }

    companion object {
        private const val PERIODIC_WORK_NAME = "brisbane_train_widget_periodic"
        private const val KEY_WIDGET_ID = "widget_id"
        private const val KEY_FORCE_REFRESH = "force_refresh"

        fun schedulePeriodic(context: Context) {
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .build()
            val request = PeriodicWorkRequestBuilder<TrainRefreshWorker>(15, TimeUnit.MINUTES)
                .setConstraints(constraints)
                .build()
            WorkManager.getInstance(context.applicationContext).enqueueUniquePeriodicWork(
                PERIODIC_WORK_NAME,
                ExistingPeriodicWorkPolicy.KEEP,
                request,
            )
        }

        fun cancelPeriodic(context: Context) {
            WorkManager.getInstance(context.applicationContext).cancelUniqueWork(PERIODIC_WORK_NAME)
        }

        fun enqueueImmediate(
            context: Context,
            appWidgetId: Int = AppWidgetManager.INVALID_APPWIDGET_ID,
            forceRefresh: Boolean = true,
        ) {
            val workName = if (appWidgetId != AppWidgetManager.INVALID_APPWIDGET_ID) {
                "brisbane_train_widget_refresh_$appWidgetId"
            } else {
                "brisbane_train_widget_refresh_all"
            }
            val request = OneTimeWorkRequestBuilder<TrainRefreshWorker>()
                .setInputData(
                    workDataOf(
                        KEY_WIDGET_ID to appWidgetId,
                        KEY_FORCE_REFRESH to forceRefresh,
                    )
                )
                .build()
            WorkManager.getInstance(context.applicationContext).enqueueUniqueWork(
                workName,
                ExistingWorkPolicy.REPLACE,
                request,
            )
        }
    }
}
