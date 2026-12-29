package com.brisbane.trainwidget.widget

import android.content.Context
import android.util.Log
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.brisbane.trainwidget.data.GtfsManifest
import com.brisbane.trainwidget.data.RailRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.TimeUnit

class GtfsUpdateWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        try {
            val manifest = download(MANIFEST_URL).bufferedReader().use { reader ->
                val text = StringBuilder()
                val buffer = CharArray(1024)
                while (true) {
                    val count = reader.read(buffer)
                    if (count < 0) break
                    require(text.length + count <= 16384)
                    text.append(buffer, 0, count)
                }
                GtfsManifest(JSONObject(text.toString()))
            }
            val repo = RailRepository.getInstance(applicationContext)
            if (repo.updateStaticSchedule(manifest) { download(manifest.bundleUrl) }) {
                TrainRefreshWorker.enqueueImmediate(applicationContext)
            }
            Result.success()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w("GtfsUpdateWorker", "Schedule check failed", e)
            if (e is IOException && runAttemptCount < 2) Result.retry() else Result.failure()
        }
    }

    private fun download(url: String): InputStream {
        val connection = URL(url).openConnection() as HttpURLConnection
        connection.connectTimeout = 15000
        connection.readTimeout = 30000
        connection.useCaches = false
        try {
            val code = connection.responseCode
            if (code != HttpURLConnection.HTTP_OK) throw IOException("GTFS HTTP $code")
            return connection.inputStream
        } catch (e: Exception) {
            connection.disconnect()
            throw e
        }
    }

    companion object {
        private const val MANIFEST_URL =
            "https://github.com/sanjeevbhurtyal/Train-Timer/releases/download/gtfs-latest/manifest.json"

        fun schedulePeriodic(context: Context) {
            val request = PeriodicWorkRequestBuilder<GtfsUpdateWorker>(24, TimeUnit.HOURS)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .build()
            WorkManager.getInstance(context.applicationContext).enqueueUniquePeriodicWork(
                "brisbane_train_gtfs_update",
                ExistingPeriodicWorkPolicy.KEEP,
                request,
            )
        }
    }
}
