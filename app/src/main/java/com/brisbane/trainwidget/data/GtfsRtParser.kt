package com.brisbane.trainwidget.data

import java.nio.charset.StandardCharsets

/**
 * Pure-Kotlin minimal Protocol Buffers wire-format decoder for Translink SEQ GTFS-Realtime
 * TripUpdates feeds. Avoids heavy generated protobuf dependencies and gracefully skips
 * unknown fields and non-rail entities for fast, low-memory execution inside AppWidgets.
 */
object GtfsRtParser {

    // GTFS-RT TripDescriptor.ScheduleRelationship
    const val TRIP_SR_SCHEDULED = 0
    const val TRIP_SR_ADDED = 1
    const val TRIP_SR_UNSCHEDULED = 2
    const val TRIP_SR_CANCELED = 3
    const val TRIP_SR_DUPLICATED = 6
    const val TRIP_SR_DELETED = 7

    // GTFS-RT StopTimeUpdate.ScheduleRelationship
    const val STOP_SR_SCHEDULED = 0
    const val STOP_SR_SKIPPED = 1
    const val STOP_SR_NO_DATA = 2

    fun parseRailFeed(
        bytes: ByteArray,
        knownRailRouteIds: Set<String>,
        knownRailStopIds: Set<String>,
    ): RtFeed {
        var feedTimestamp = 0L
        val railUpdates = mutableListOf<RtTripUpdate>()

        val reader = ProtoReader(bytes, 0, bytes.size)
        while (reader.hasRemaining()) {
            val tag = reader.readVarint()
            val fieldNum = (tag ushr 3).toInt()
            val wireType = (tag and 0x7L).toInt()
            when (fieldNum) {
                1 -> if (wireType == 2) {
                    val end = reader.pushLengthDelimited()
                    feedTimestamp = parseHeaderTimestamp(reader, end)
                    reader.pos = end
                } else reader.skipField(wireType)

                2 -> if (wireType == 2) {
                    val end = reader.pushLengthDelimited()
                    val tripUpdate = parseEntityTripUpdate(reader, end, knownRailRouteIds, knownRailStopIds)
                    if (tripUpdate != null) {
                        railUpdates.add(tripUpdate)
                    }
                    reader.pos = end
                } else reader.skipField(wireType)

                else -> reader.skipField(wireType)
            }
        }

        return RtFeed(timestampEpochSec = feedTimestamp, railTripUpdates = railUpdates)
    }

    private fun parseHeaderTimestamp(reader: ProtoReader, end: Int): Long {
        var ts = 0L
        while (reader.pos < end) {
            val tag = reader.readVarint()
            val fieldNum = (tag ushr 3).toInt()
            val wireType = (tag and 0x7L).toInt()
            if (fieldNum == 3 && wireType == 0) {
                ts = reader.readVarint()
            } else {
                reader.skipField(wireType)
            }
        }
        return ts
    }

    private fun parseEntityTripUpdate(
        reader: ProtoReader,
        end: Int,
        knownRailRouteIds: Set<String>,
        knownRailStopIds: Set<String>,
    ): RtTripUpdate? {
        while (reader.pos < end) {
            val tag = reader.readVarint()
            val fieldNum = (tag ushr 3).toInt()
            val wireType = (tag and 0x7L).toInt()
            if (fieldNum == 3 && wireType == 2) {
                val tuEnd = reader.pushLengthDelimited()
                val parsed = parseTripUpdate(reader, tuEnd, knownRailRouteIds, knownRailStopIds)
                reader.pos = tuEnd
                return parsed
            } else {
                reader.skipField(wireType)
            }
        }
        return null
    }

    private fun parseTripUpdate(
        reader: ProtoReader,
        end: Int,
        knownRailRouteIds: Set<String>,
        knownRailStopIds: Set<String>,
    ): RtTripUpdate? {
        var tripId = ""
        var routeId = ""
        var startDate = ""
        var scheduleRelationship = TRIP_SR_SCHEDULED
        var isRail = false
        val stopUpdates = mutableListOf<RtStopTimeUpdate>()

        // Remember stop_time_update ranges if trip descriptor hasn't been seen yet
        var deferredStopRanges: MutableList<IntRange>? = null

        while (reader.pos < end) {
            val tag = reader.readVarint()
            val fieldNum = (tag ushr 3).toInt()
            val wireType = (tag and 0x7L).toInt()
            when (fieldNum) {
                1 -> if (wireType == 2) {
                    val tdEnd = reader.pushLengthDelimited()
                    while (reader.pos < tdEnd) {
                        val tTag = reader.readVarint()
                        val tf = (tTag ushr 3).toInt()
                        val tw = (tTag and 0x7L).toInt()
                        when (tf) {
                            1 -> if (tw == 2) tripId = reader.readString() else reader.skipField(tw)
                            3 -> if (tw == 2) startDate = reader.readString() else reader.skipField(tw)
                            4 -> if (tw == 0) scheduleRelationship = reader.readVarint().toInt() else reader.skipField(tw)
                            5 -> if (tw == 2) routeId = reader.readString() else reader.skipField(tw)
                            else -> reader.skipField(tw)
                        }
                    }
                    reader.pos = tdEnd
                    isRail = routeId in knownRailRouteIds
                } else reader.skipField(wireType)

                2 -> if (wireType == 2) {
                    val stuEnd = reader.pushLengthDelimited()
                    val stuStart = reader.pos
                    if (isRail) {
                        val stu = parseStopTimeUpdate(reader, stuEnd)
                        if (stu != null) stopUpdates.add(stu)
                    } else {
                        // In case TripDescriptor appears after StopTimeUpdate (rare in protobuf)
                        val list = deferredStopRanges ?: mutableListOf<IntRange>().also { deferredStopRanges = it }
                        list.add(stuStart until stuEnd)
                    }
                    reader.pos = stuEnd
                } else reader.skipField(wireType)

                else -> reader.skipField(wireType)
            }
        }

        if (!isRail && deferredStopRanges != null) {
            // Check whether any stop belongs to a rail platform only if routeId was blank
            if (routeId.isEmpty()) {
                val saved = reader.pos
                for (range in deferredStopRanges!!) {
                    reader.pos = range.first
                    val stu = parseStopTimeUpdate(reader, range.last + 1)
                    if (stu != null && stu.stopId in knownRailStopIds) {
                        isRail = true
                        stopUpdates.add(stu)
                    }
                }
                reader.pos = saved
            }
        } else if (isRail && deferredStopRanges != null) {
            val saved = reader.pos
            for (range in deferredStopRanges!!) {
                reader.pos = range.first
                val stu = parseStopTimeUpdate(reader, range.last + 1)
                if (stu != null) stopUpdates.add(stu)
            }
            reader.pos = saved
        }

        if (!isRail) return null

        return RtTripUpdate(
            tripId = tripId,
            routeId = routeId,
            startDate = startDate,
            scheduleRelationship = scheduleRelationship,
            stopTimeUpdates = stopUpdates,
        )
    }

    private fun parseStopTimeUpdate(reader: ProtoReader, end: Int): RtStopTimeUpdate? {
        var seq: Int? = null
        var stopId = ""
        var arrival: RtStopTimeEvent? = null
        var departure: RtStopTimeEvent? = null
        var sr = STOP_SR_SCHEDULED

        while (reader.pos < end) {
            val tag = reader.readVarint()
            val fieldNum = (tag ushr 3).toInt()
            val wireType = (tag and 0x7L).toInt()
            when (fieldNum) {
                1 -> if (wireType == 0) seq = reader.readVarint().toInt() else reader.skipField(wireType)
                2 -> if (wireType == 2) {
                    val evEnd = reader.pushLengthDelimited()
                    arrival = parseStopTimeEvent(reader, evEnd)
                    reader.pos = evEnd
                } else reader.skipField(wireType)
                3 -> if (wireType == 2) {
                    val evEnd = reader.pushLengthDelimited()
                    departure = parseStopTimeEvent(reader, evEnd)
                    reader.pos = evEnd
                } else reader.skipField(wireType)
                4 -> if (wireType == 2) stopId = reader.readString() else reader.skipField(wireType)
                5 -> if (wireType == 0) sr = reader.readVarint().toInt() else reader.skipField(wireType)
                else -> reader.skipField(wireType)
            }
        }

        if (stopId.isEmpty() && seq == null) return null
        return RtStopTimeUpdate(
            stopSequence = seq,
            stopId = stopId,
            arrival = arrival,
            departure = departure,
            scheduleRelationship = sr,
        )
    }

    private fun parseStopTimeEvent(reader: ProtoReader, end: Int): RtStopTimeEvent {
        var delay: Int? = null
        var time: Long? = null
        while (reader.pos < end) {
            val tag = reader.readVarint()
            val fieldNum = (tag ushr 3).toInt()
            val wireType = (tag and 0x7L).toInt()
            when (fieldNum) {
                1 -> if (wireType == 0) delay = reader.readVarint().toInt() else reader.skipField(wireType)
                2 -> if (wireType == 0) time = reader.readVarint() else reader.skipField(wireType)
                else -> reader.skipField(wireType)
            }
        }
        return RtStopTimeEvent(delaySeconds = delay, timeEpochSec = time)
    }

    private class ProtoReader(
        private val buf: ByteArray,
        var pos: Int,
        private val limit: Int,
    ) {
        fun hasRemaining(): Boolean = pos < limit

        fun readVarint(): Long {
            var result = 0L
            var shift = 0
            while (shift < 64 && pos < limit) {
                val b = buf[pos++].toInt() and 0xFF
                result = result or ((b and 0x7F).toLong() shl shift)
                if ((b and 0x80) == 0) return result
                shift += 7
            }
            return result
        }

        fun pushLengthDelimited(): Int {
            val len = readVarint().toInt().coerceAtLeast(0)
            return (pos + len).coerceAtMost(limit)
        }

        fun readString(): String {
            val len = readVarint().toInt().coerceAtLeast(0)
            val safeLen = len.coerceAtMost(limit - pos)
            val s = String(buf, pos, safeLen, StandardCharsets.UTF_8)
            pos += safeLen
            return s
        }

        fun skipField(wireType: Int) {
            when (wireType) {
                0 -> readVarint()
                1 -> pos = (pos + 8).coerceAtMost(limit)
                2 -> {
                    val len = readVarint().toInt().coerceAtLeast(0)
                    pos = (pos + len).coerceAtMost(limit)
                }
                5 -> pos = (pos + 4).coerceAtMost(limit)
                else -> pos = limit // unexpected wire type; bail cleanly
            }
        }
    }
}
