package com.brisbane.trainwidget.ui

import com.brisbane.trainwidget.data.Departure
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DepartureAdapterTest {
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
