package com.brisbane.trainwidget.data

import org.junit.Assert.assertEquals
import org.junit.Test

class WidgetConfigTest {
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
        assertEquals(saved.favourites, saved.copy(destinationStationId = "C").toggleFavourite().favourites)
        assertEquals(saved.favourites, saved.copy(destinationStationId = null).toggleFavourite().favourites)
    }
}
