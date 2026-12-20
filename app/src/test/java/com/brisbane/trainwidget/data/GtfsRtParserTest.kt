package com.brisbane.trainwidget.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets

class GtfsRtParserTest {

    @Test
    fun parsesRailTripUpdateWithNegativeDelayAndActiveSr5() {
        val header = buildMessage {
            writeString(1, "2.0")
            writeVarint(2, 0L)
            writeVarint(3, 1797726000L)
        }
        val td = buildMessage {
            writeString(1, "40277763-QR 26_27-45064-D113")
            writeString(2, "08:54:00")
            writeString(3, "20261220")
            writeVarint(4, 5L) // Translink SEQ sends 5 for active services
            writeString(5, "SPCA-5")
        }
        val depEvent = buildMessage {
            writeVarint(1, (-41L)) // negative int32 two's complement varint (10 bytes)
            writeVarint(2, 1797726139L)
        }
        val stu = buildMessage {
            writeVarint(1, 3L)
            writeMessage(3, depEvent)
            writeString(4, "600326")
            writeVarint(5, 0L)
        }
        val railTu = buildMessage {
            writeMessage(1, td)
            writeMessage(2, stu)
        }
        val railEntity = buildMessage {
            writeString(1, "TU-1")
            writeMessage(3, railTu)
        }

        // Non-rail bus entity that should be filtered out
        val busTd = buildMessage {
            writeString(1, "BUS-123")
            writeString(5, "199-456")
        }
        val busEntity = buildMessage {
            writeString(1, "TU-BUS")
            writeMessage(3, buildMessage { writeMessage(1, busTd) })
        }

        val feedBytes = buildMessage {
            writeMessage(1, header)
            writeMessage(2, busEntity)
            writeMessage(2, railEntity)
        }

        val parsed = GtfsRtParser.parseRailFeed(
            bytes = feedBytes,
            knownRailRouteIds = setOf("SPCA-5", "BRCL-5"),
            knownRailStopIds = setOf("600326", "600018"),
        )

        assertEquals(1797726000L, parsed.timestampEpochSec)
        assertEquals(1, parsed.railTripUpdates.size)
        val tu = parsed.railTripUpdates.first()
        assertEquals("40277763-QR 26_27-45064-D113", tu.tripId)
        assertEquals("SPCA-5", tu.routeId)
        assertEquals(5, tu.scheduleRelationship)
        assertEquals(1, tu.stopTimeUpdates.size)
        val s = tu.stopTimeUpdates.first()
        assertEquals("600326", s.stopId)
        assertNotNull(s.departure)
        assertEquals(-41, s.departure!!.delaySeconds)
        assertEquals(1797726139L, s.departure!!.timeEpochSec)
    }

    @Test
    fun parsesEmptyFeedCleanly() {
        val parsed = GtfsRtParser.parseRailFeed(ByteArray(0), emptySet(), emptySet())
        assertEquals(0L, parsed.timestampEpochSec)
        assertTrue(parsed.railTripUpdates.isEmpty())
    }

    private fun buildMessage(block: ProtoWriter.() -> Unit): ByteArray {
        val w = ProtoWriter()
        w.block()
        return w.toByteArray()
    }

    private class ProtoWriter {
        private val out = ByteArrayOutputStream()

        fun writeVarint(field: Int, value: Long) {
            writeRawVarint(((field shl 3) or 0).toLong())
            writeRawVarint(value)
        }

        fun writeString(field: Int, value: String) {
            val bytes = value.toByteArray(StandardCharsets.UTF_8)
            writeRawVarint(((field shl 3) or 2).toLong())
            writeRawVarint(bytes.size.toLong())
            out.write(bytes)
        }

        fun writeMessage(field: Int, bytes: ByteArray) {
            writeRawVarint(((field shl 3) or 2).toLong())
            writeRawVarint(bytes.size.toLong())
            out.write(bytes)
        }

        private fun writeRawVarint(v: Long) {
            var x = v
            while (true) {
                if ((x and 0x7FL.inv()) == 0L) {
                    out.write(x.toInt())
                    return
                }
                out.write(((x.toInt() and 0x7F) or 0x80))
                x = x ushr 7
            }
        }

        fun toByteArray(): ByteArray = out.toByteArray()
    }
}
