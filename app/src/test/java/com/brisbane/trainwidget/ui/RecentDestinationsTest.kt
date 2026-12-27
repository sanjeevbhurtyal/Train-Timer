package com.brisbane.trainwidget.ui

import com.brisbane.trainwidget.data.Station
import com.brisbane.trainwidget.data.WidgetPrefs
import org.junit.Assert.assertEquals
import org.junit.Test

class RecentDestinationsTest {

    private val stations = listOf("Central", "Roma Street", "Bowen Hills", "Milton", "Albion")
        .map { Station(it, it, it, 0.0, 0.0) }

    @Test
    fun keepsLastThreeDistinctSelectionsNewestFirst() {
        var recent = emptyList<String>()
        for (id in listOf("Central", "Milton", "Albion", "Milton", "Roma Street")) {
            recent = WidgetPrefs.updatedRecentDestinations(recent, id)
        }
        assertEquals(listOf("Roma Street", "Milton", "Albion"), recent)
    }

    @Test
    fun promotesOnlyAvailableDestinationsAndPreservesRemainingOrder() {
        val recent = listOf("Albion", "Excluded", "Roma Street")
        val ordered = stations.withRecentDestinationsFirst(recent)
        assertEquals(
            listOf("Albion", "Roma Street", "Central", "Bowen Hills", "Milton"),
            ordered.map { it.id },
        )
        assertEquals(stations, stations.withRecentDestinationsFirst(emptyList()))
    }
}
