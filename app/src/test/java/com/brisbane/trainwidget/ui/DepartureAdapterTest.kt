package com.brisbane.trainwidget.ui

import com.brisbane.trainwidget.data.Departure
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DepartureAdapterTest {
    @Test
    fun previousPagesPrependFourAtATimeWithoutChangingTheForwardPage() {
        val rows = DeparturePage()
        val trains = List(23) { Departure("trip$it", "", "", "", "", "", "", "", 0, 0, 0, it, false) }
        rows.previous = trains.take(8)
        rows.items = trains.drop(8)
        assertEquals(4, rows.limit)
        assertFalse(rows.isExpanded)
        assertTrue(rows.isHeader(0))
        assertEquals("trip8", rows.departureAt(1)?.tripId)
        assertTrue(rows.isFooter(5))

        rows.loadPrevious()
        assertTrue(rows.isHeader(0))
        assertEquals(trains.subList(4, 12), (1..8).map { rows.departureAt(it) })
        assertTrue(rows.isFooter(9))
        rows.loadMore()
        assertTrue(rows.isFooter(19))
        rows.loadPrevious()
        assertFalse(rows.isHeader(0))
        assertEquals(trains.take(22), (0..21).map { rows.departureAt(it) })
        assertTrue(rows.isFooter(22))
        assertEquals(23, rows.rowCount)

        assertTrue(rows.isExpanded)
        rows.reset()
        assertFalse(rows.isExpanded)
        assertTrue(rows.isHeader(0))
        assertEquals(trains.subList(8, 12), (1..4).map { rows.departureAt(it) })
        assertTrue(rows.isFooter(5))

        rows.loadPrevious()
        rows.items = emptyList()
        rows.previous = trains.take(2)
        assertEquals(2, rows.rowCount)
        assertEquals(trains.first(), rows.departureAt(0))
        assertFalse(rows.isFooter(1))
    }

    @Test
    fun widgetFooterFollowsTheLastVisibleTrainAndDisappearsOnTheLastPage() {
        val rows = DeparturePage()
        rows.limit = 4
        rows.items = List(16) { Departure("trip$it", "", "", "", "", "", "", "", 0, 0, 0, it, false) }
        assertEquals(5, rows.rowCount)
        assertTrue(rows.isFooter(4))

        rows.loadMore()
        assertFalse(rows.isFooter(4))
        assertEquals(15, rows.rowCount)
        assertTrue(rows.isFooter(14))

        rows.loadMore()
        assertEquals(16, rows.rowCount)
        assertFalse(rows.isFooter(15))
    }

    @Test
    fun loadMoreReplacesFooterWithTrainsAndKeepsLimitOnRefresh() {
        val rows = DeparturePage()
        val page = DepartureAdapter.PAGE_SIZE
        rows.limit = page
        val trains = List(page * 2 + 3) {
            Departure("trip$it", "", "", "", "", "", "", "", 0, 0, 0, it, false)
        }
        assertEquals(0, rows.rowCount)
        rows.items = trains.take(page)
        assertEquals(page, rows.rowCount)
        rows.items = trains
        assertEquals(page + 1, rows.rowCount)
        assertTrue(rows.isFooter(page))

        rows.loadMore()
        rows.items = trains
        assertEquals(page * 2 + 1, rows.rowCount)
        assertFalse(rows.isFooter(page))
        rows.loadMore()
        assertEquals(trains.size, rows.rowCount)
        assertFalse(rows.isFooter(trains.lastIndex))
    }
}
