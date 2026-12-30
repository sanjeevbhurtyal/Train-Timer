package com.brisbane.trainwidget.data

import org.junit.Assert.assertEquals
import org.junit.Test

class WidgetConfigTest {
    @Test
    fun arrowsShowTheMatchingShortcutsInBothDirections() {
        val routes = List(5) { FavouriteRoute("A", "B$it") }
        var widget = WidgetConfig(1, "A", "X", emptySet(), favourites = routes)
        fun visible() = widget.visibleFavouriteIndices.map { widget.selectFavourite(it).destinationStationId }

        assertEquals(listOf("B0", "B1"), visible())
        widget = widget.moveFavouritePage(1)
        assertEquals(listOf("B2", "B3"), visible())
        widget = widget.moveFavouritePage(1)
        assertEquals(listOf("B4"), visible())
        widget = widget.moveFavouritePage(-1)
        assertEquals(listOf("B2", "B3"), visible())
        widget = widget.moveFavouritePage(-1)
        assertEquals(listOf("B0", "B1"), visible())
        assertEquals("X", widget.destinationStationId)
    }

    @Test
    fun favouritePagesStopAtBothEndsAndKeepTheRoute() {
        val routes = List(5) { FavouriteRoute("A", "B$it") }
        val config = WidgetConfig(1, "A", "X", emptySet(), favourites = routes)
        assertEquals(config, config.moveFavouritePage(-1))
        val last = config.moveFavouritePage(1).moveFavouritePage(1)
        assertEquals(2, last.favouritePage)
        assertEquals(last, last.moveFavouritePage(1))
        assertEquals(config.copy(favouritePage = 1), last.moveFavouritePage(-1))
        assertEquals("B4", last.selectFavourite(4).destinationStationId)
    }

    @Test
    fun favouritesKeepDirectionAndResetFiltersWhenSwitching() {
        val outbound = WidgetConfig(1, "A", "B", setOf("CL"), linePage = 2)
        val saved = outbound.toggleFavourite()
            .copy(stationId = "B", destinationStationId = "A").toggleFavourite()
        assertEquals(listOf(FavouriteRoute("A", "B"), FavouriteRoute("B", "A")), saved.favourites)

        val selected = saved.selectFavourite(0)
        assertEquals("A", selected.stationId)
        assertEquals("B", selected.destinationStationId)
        assertEquals(emptySet<String>(), selected.selectedLineCodes)
        assertEquals(0, selected.linePage)
        assertEquals(listOf(FavouriteRoute("B", "A")), selected.toggleFavourite().favourites)
        val third = saved.copy(destinationStationId = "C").toggleFavourite()
        assertEquals(saved.favourites + FavouriteRoute("B", "C"), third.favourites)
        assertEquals(1, third.favouritePage)
        assertEquals("C", third.selectFavourite(2).destinationStationId)
        assertEquals(saved, third.toggleFavourite().copy(destinationStationId = "A"))
        assertEquals(saved.favourites, saved.copy(destinationStationId = null).toggleFavourite().favourites)
    }
}
