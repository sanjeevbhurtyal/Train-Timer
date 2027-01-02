package com.brisbane.trainwidget.widget

import android.app.Application
import android.appwidget.AppWidgetHostView
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.Intent
import android.os.Looper
import android.view.View
import android.widget.ListView
import android.widget.TextView
import com.brisbane.trainwidget.R
import com.brisbane.trainwidget.data.Departure
import com.brisbane.trainwidget.data.Station
import com.brisbane.trainwidget.data.StationBoard
import com.brisbane.trainwidget.data.WidgetConfig
import com.brisbane.trainwidget.data.WidgetPrefs
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class WidgetActionTest {
    @Test
    fun resetClearsBothPagingDirectionsOnlyForTheTappedWidget() {
        val context = RuntimeEnvironment.getApplication()
        val manager = AppWidgetManager.getInstance(context)
        val host = shadowOf(manager)
        val id = host.createWidget(AppWidgetProvider::class.java, WidgetTheme(context).layout)
        AppWidgetHostView(context).addView(host.getViewFor(id))
        val from = Station("place_censta", "Central", "Central", 0.0, 0.0)
        val config = WidgetConfig(id, from.id, "place_romsta", setOf("CL"))
        WidgetPrefs.saveWidgetConfig(context, config)
        WidgetPrefs.loadPreviousDepartures(context, id, 4)
        WidgetPrefs.loadMoreDepartures(context, id, 10)
        WidgetPrefs.loadPreviousDepartures(context, id + 1, 8)
        val board = StationBoard(from, null, 0L, false, null, null, emptyList(), emptyList(), emptyList())
        runBlocking { TrainWidgetProvider.renderWidget(context, manager, id, config, board) }

        fun reset() = host.getViewFor(id).findViewById<View>(R.id.btnResetDepartures)
        assertEquals(View.VISIBLE, reset().visibility)
        assertTrue(reset().performClick())
        val main = shadowOf(Looper.getMainLooper())
        runBlocking {
            withTimeout(10_000) {
                while (reset().visibility != View.GONE) {
                    main.idle()
                    delay(20)
                }
            }
        }
        assertEquals(0, WidgetPrefs.previousDepartures(context, id))
        assertEquals(0, WidgetPrefs.extraDepartures(context, id))
        assertEquals(8, WidgetPrefs.previousDepartures(context, id + 1))
        assertEquals(config, WidgetPrefs.getWidgetConfig(context, id))
    }

    @Test
    fun clearDestinationUpdatesTheDisplayedRouteOnOneTapDuringRefresh() {
        val context = RuntimeEnvironment.getApplication()
        val manager = AppWidgetManager.getInstance(context)
        val host = shadowOf(manager)
        val id = host.createWidget(AppWidgetProvider::class.java, WidgetTheme(context).layout)
        // RemoteViews applies collection adapters only when the parent is a widget host.
        AppWidgetHostView(context).addView(host.getViewFor(id))
        val from = Station("place_censta", "Central", "Central", 0.0, 0.0)
        val to = Station("place_romsta", "Roma Street", "Roma Street", 0.0, 0.0)
        val departure = Departure(
            "trip", "CL", "CL", "Cleveland", "#123456", "#ffffff", "Cleveland", "1", 0L, 0L, 0, 1, false,
        )
        val board = StationBoard(from, to, 0L, false, null, null, emptyList(), listOf(departure), emptyList())
        val initial = WidgetConfig(id, from.id, to.id, emptySet())
        WidgetPrefs.saveWidgetConfig(context, initial)
        runBlocking { TrainWidgetProvider.renderWidget(context, manager, id, initial, board, isLoading = true) }

        val list = host.getViewFor(id).findViewById<ListView>(R.id.departuresContainer)
        assertEquals(1, list.count)
        val row = list.adapter.getView(0, null, list)
        assertEquals(departure.headsign, row.findViewById<TextView>(R.id.tvDestination).text.toString())

        assertTrue(host.getViewFor(id).findViewById<View>(R.id.btnClearDestination).performClick())
        val main = shadowOf(Looper.getMainLooper())
        main.idle()
        val tap = shadowOf(context).broadcastIntents.last { it.action == TrainWidgetProvider.ACTION_CLEAR_DESTINATION }
        assertTrue(tap.flags and Intent.FLAG_RECEIVER_FOREGROUND != 0)

        fun destination() = host.getViewFor(id).findViewById<TextView>(R.id.tvDestinationStation).text.toString()
        runBlocking {
            withTimeout(10_000) {
                while (destination() != context.getString(R.string.select_destination)) {
                    main.idle()
                    delay(20)
                }
            }
            // A late result for the old route must not undo the tap.
            TrainWidgetProvider.renderWidget(context, manager, id, initial, board)
        }
        assertEquals(context.getString(R.string.select_destination), destination())
        assertEquals(initial.copy(destinationStationId = null), WidgetPrefs.getWidgetConfig(context, id))
    }
}
