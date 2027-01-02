package com.brisbane.trainwidget.widget

import android.app.Application
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.os.Looper
import android.view.View
import android.widget.TextView
import com.brisbane.trainwidget.R
import com.brisbane.trainwidget.data.FavouriteRoute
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
class WidgetFavouriteTest {
    @Test
    fun emptyStarAddsAndFilledStarRemoves() = checkStar(emptyList(), dark = false, taps = 1)

    @Test
    fun repeatedTapSavesThirdRouteOnceInDarkMode() = checkStar(
        listOf(FavouriteRoute("place_milsta", "place_censta"), FavouriteRoute("place_romsta", "place_censta")),
        dark = true,
        taps = 2,
    )

    @Test
    fun linePageRefreshPreservesFavouritesAndOtherWidgetSettings() {
        val context = RuntimeEnvironment.getApplication()
        val widget = WidgetConfig(1, "A", "B", setOf("CL"), linePage = 2, carMinutes = 8)
        WidgetPrefs.saveWidgetConfig(context, widget)
        WidgetPrefs.loadMoreDepartures(context, 1, 10)
        val saved = widget.toggleFavourite()
        WidgetPrefs.saveWidgetConfig(context, saved)
        WidgetPrefs.saveLinePage(context, 1, 0)

        assertEquals(saved.copy(linePage = 0), WidgetPrefs.getWidgetConfig(context, 1))
        assertEquals(10, WidgetPrefs.extraDepartures(context, 1))
        assertTrue(WidgetPrefs.getWidgetConfig(context, 2).favourites.isEmpty())
    }

    @Test
    fun pageArrowsAndShortcutStillWorkWithThreeFavourites() {
        val context = RuntimeEnvironment.getApplication()
        val manager = AppWidgetManager.getInstance(context)
        val host = shadowOf(manager)
        val id = host.createWidget(AppWidgetProvider::class.java, WidgetTheme(context).layout)
        val from = Station("place_censta", "Central", "Central", 0.0, 0.0)
        val to = Station("place_romsta", "Roma Street", "Roma Street", 0.0, 0.0)
        val board = StationBoard(from, to, 0L, false, null, null, emptyList(), emptyList(), emptyList())
        val routes = listOf(
            FavouriteRoute(from.id, to.id),
            FavouriteRoute(from.id, "place_milsta"),
            FavouriteRoute(to.id, from.id),
        )
        val initial = WidgetConfig(id, from.id, to.id, setOf("CL"), favourites = routes)
        WidgetPrefs.saveWidgetConfig(context, initial)

        fun tap(viewId: Int): WidgetConfig {
            val config = WidgetPrefs.getWidgetConfig(context, id)
            runBlocking { TrainWidgetProvider.renderWidget(context, manager, id, config, board) }
            val button = host.getViewFor(id).findViewById<View>(viewId)
            assertEquals(View.VISIBLE, button.visibility)
            assertTrue(button.performClick())
            shadowOf(Looper.getMainLooper()).idle()
            return WidgetPrefs.getWidgetConfig(context, id)
        }

        assertEquals(1, tap(R.id.btnFavouriteNext).favouritePage)
        assertEquals(initial, tap(R.id.btnFavouritePrev))
        val last = tap(R.id.btnFavouriteNext)
        assertEquals(last.selectFavourite(2), tap(R.id.favouriteFirst))
    }

    private fun checkStar(existing: List<FavouriteRoute>, dark: Boolean, taps: Int) {
        val context = RuntimeEnvironment.getApplication()
        val manager = AppWidgetManager.getInstance(context)
        val host = shadowOf(manager)
        WidgetPrefs.setDarkMode(context, dark)
        val id = host.createWidget(AppWidgetProvider::class.java, WidgetTheme(context).layout)
        val from = Station("place_censta", "Central", "Central", 0.0, 0.0)
        val to = Station("place_romsta", "Roma Street", "Roma Street", 0.0, 0.0)
        val board = StationBoard(from, to, 0L, false, null, null, emptyList(), emptyList(), emptyList())
        val initial = WidgetConfig(id, from.id, to.id, setOf("CL"), favourites = existing, walkMinutes = 5)
        WidgetPrefs.saveWidgetConfig(context, initial)

        val label = context.getString(R.string.favourite_route, from.name, to.name)
        fun awaitStar(symbol: String): TextView = runBlocking {
            withTimeout(10_000) {
                val main = shadowOf(Looper.getMainLooper())
                fun star() = host.getViewFor(id).findViewById<TextView>(R.id.btnFavourite)
                fun shortcutShown(): Boolean {
                    val root = host.getViewFor(id)
                    return root.findViewById<View>(R.id.favouriteBar).visibility == View.VISIBLE &&
                        root.findViewById<TextView>(R.id.favouriteFirst).text.toString() == label
                }
                while (star().text.toString() != symbol || shortcutShown() != (symbol == "★")) {
                    main.idle()
                    delay(20)
                }
                star()
            }
        }

        runBlocking { TrainWidgetProvider.renderWidget(context, manager, id, initial, board) }
        val add = awaitStar("☆")
        assertEquals(View.VISIBLE, add.visibility)
        repeat(taps) { assertTrue(add.performClick()) }
        shadowOf(Looper.getMainLooper()).idle()
        val saved = initial.copy(
            favourites = existing + FavouriteRoute(from.id, to.id),
            favouritePage = existing.size / WidgetConfig.FAVOURITES_PER_PAGE,
        )
        assertEquals(saved, WidgetPrefs.getWidgetConfig(context, id))

        val remove = awaitStar("★")
        val shortcut = host.getViewFor(id).findViewById<TextView>(R.id.favouriteFirst)
        assertEquals(View.VISIBLE, shortcut.visibility)
        assertEquals(label, shortcut.text.toString())
        repeat(taps) { assertTrue(remove.performClick()) }
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(initial, WidgetPrefs.getWidgetConfig(context, id))
        awaitStar("☆")
        val bar = host.getViewFor(id).findViewById<View>(R.id.favouriteBar)
        assertEquals(if (existing.isEmpty()) View.GONE else View.VISIBLE, bar.visibility)
    }
}
