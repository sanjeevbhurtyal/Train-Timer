package com.brisbane.trainwidget.data

import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class GtfsBundleManagerTest {
    @get:Rule val temp = TemporaryFolder()

    private val apk = assets("apk", 0)
    private var saved: GtfsManifest? = null

    private fun repository(): RailRepository = RailRepository(
        GtfsBundleManager(temp.root, saved?.sha256, { if (it != null) saved = it }) {
            apk.getValue(it).inputStream()
        }
    )

    @Test
    fun manifestRequiresSupportedSchemaHashDatesAndHttps() {
        val json = manifest(byteArrayOf(1))
        val parsed = GtfsManifest(JSONObject(json.toString()))
        assertEquals(1, parsed.schemaVersion)
        assertEquals(1L, parsed.sizeBytes)
        assertEquals("20261230", parsed.minDate)
        for ((key, value) in listOf(
            "schemaVersion" to 2, "schemaVersion" to "1", "sha256" to "../escape",
            "sizeBytes" to -1, "maxDate" to "20260101", "bundleUrl" to "http://example.org/zip",
        )) {
            assertThrows(IllegalArgumentException::class.java) {
                GtfsManifest(JSONObject(json.toString()).put(key, value))
            }
        }
    }

    @Test
    fun activationReplacesCachedBoardAndSurvivesRestart() = runBlocking {
        val repo = repository()
        assertBoard(repo, "apk", "1")
        val first = zip(assets("first", 1))
        assertTrue(repo.install(first))
        assertBoard(repo, "first", "2")
        assertBoard(repository(), "first", "2")
        val old = checkNotNull(saved)
        assertFalse(repo.updateStaticSchedule(old) { error("Unchanged bundle downloaded") })

        assertTrue(repo.install(zip(assets("next", 0))))
        assertBoard(repo, "next", "1")
        assertEquals(listOf(saved!!.sha256), temp.root.list()!!.toList())
        assertFalse(File(temp.root, old.sha256).exists())
    }

    @Test
    fun missingStationFileFallsBackToOneConsistentApkBoard() = runBlocking {
        val repo = repository()
        repo.install(zip(assets("new", 1)))
        assertBoard(repo, "new", "2")
        assertTrue(File(temp.root, saved!!.sha256 + "/schedules/central.bin").delete())
        repo.reloadStaticSchedule()
        assertBoard(repo, "apk", "1")
    }

    @Test
    fun badHashTruncationAndInvalidAssetsKeepPreviousSchedule() {
        val repo = repository()
        runBlocking { repo.install(zip(assets("good", 1))) }
        val previous = saved!!.sha256
        val files = assets("bad", 0)
        val bytes = zip(files)
        val expected = GtfsManifest(manifest(bytes))
        for (bad in listOf(bytes.copyOf(bytes.size - 1), bytes.copyOf().apply { this[0] = 0 })) {
            assertThrows(IllegalArgumentException::class.java) {
                runBlocking { repo.updateStaticSchedule(expected) { bad.inputStream() } }
            }
        }
        assertThrows(IOException::class.java) {
            runBlocking { repo.updateStaticSchedule(expected) { throw IOException("Interrupted") } }
        }
        for (broken in listOf(
            files - "rail_trips.tsv",
            files - "schedules/central.bin",
            files + ("rail_meta.json" to "{}".toByteArray()),
            files + ("rail_trips.tsv" to "invalid".toByteArray()),
            files + ("schedules/central.bin" to byteArrayOf(1, 0, 0, 0)),
        )) {
            assertThrows(Exception::class.java) { runBlocking { repo.install(zip(broken)) } }
            assertEquals(listOf(previous), temp.root.list()!!.toList())
            runBlocking { assertBoard(repository(), "good", "2") }
        }
    }

    @Test
    fun failedPointerCommitLeavesPreviousBundleReadable() {
        val previous = runBlocking {
            val repo = repository()
            repo.install(zip(assets("previous", 1)))
            saved!!.sha256
        }
        val failing = RailRepository(
            GtfsBundleManager(temp.root, previous, { throw IOException("Persistence failed") }) {
                apk.getValue(it).inputStream()
            }
        )
        assertThrows(IOException::class.java) {
            runBlocking { failing.install(zip(assets("next", 0))) }
        }
        assertEquals(listOf(previous), temp.root.list()!!.toList())
        runBlocking { assertBoard(failing, "previous", "2") }
    }

    @Test
    fun traversalRejectedBeforeActivation() {
        val repo = repository()
        for (path in listOf("../escape", "schedules/../../escape", "..\\escape", "/absolute.bin")) {
            val bytes = zip(assets("bad", 1) + (path to byteArrayOf(1)))
            assertThrows(IllegalArgumentException::class.java) { runBlocking { repo.install(bytes) } }
            assertTrue(temp.root.list()!!.isEmpty())
            runBlocking { assertBoard(repo, "apk", "1") }
        }
    }

    private suspend fun assertBoard(repo: RailRepository, version: String, platform: String) {
        val board = repo.getStationBoard("central", allowNetwork = false)
        assertEquals(version, board.station.name)
        assertEquals(version, board.departures.first().tripId)
        assertEquals(platform, board.departures.first().platform)
    }

    private suspend fun RailRepository.install(bytes: ByteArray) =
        updateStaticSchedule(GtfsManifest(manifest(bytes))) { bytes.inputStream() }

    private fun manifest(bytes: ByteArray) = JSONObject()
        .put("schemaVersion", 1)
        .put("sha256", MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) })
        .put("sizeBytes", bytes.size)
        .put("generatedAt", "2026-12-30T10:00:00+10:00")
        .put("minDate", "20261230")
        .put("maxDate", "20270228")
        .put("bundleUrl", "https://example.org/rail_bundle.zip")

    private fun assets(version: String, platform: Int): Map<String, ByteArray> {
        val meta = """
            {
              "minDate":"20261230","maxDate":"20270228",
              "stations":[{"id":"central","name":"$version","fullName":"Central","lat":0,"lon":0}],
              "platforms":{},"platformCodes":["1","2"],
              "routes":[{"id":"$version","short":"BR","lineCode":"BR","lineName":"City",
                         "longName":"City","color":"#000000","textColor":"#FFFFFF"}],
              "services":[{"id":"daily","mask":127,"start":"20000101","end":"20991231","added":[],"removed":[]}],
              "fallbackTemplates":{}
            }
        """.trimIndent()
        val stops = ByteBuffer.allocate(4 + 24 * 7).order(ByteOrder.LITTLE_ENDIAN).putInt(24)
        repeat(24) { stops.putInt(it * 3600).putShort(0).put(platform.toByte()) }
        return mapOf(
            "rail_meta.json" to meta.toByteArray(),
            "rail_trips.tsv" to "$version\t0\t0\t0\tCity\n".toByteArray(),
            "schedules/central.bin" to stops.array(),
        )
    }

    private fun zip(files: Map<String, ByteArray>): ByteArray {
        val bytes = ByteArrayOutputStream()
        ZipOutputStream(bytes).use { archive ->
            for ((name, content) in files) {
                archive.putNextEntry(ZipEntry(name))
                archive.write(content)
                archive.closeEntry()
            }
        }
        return bytes.toByteArray()
    }
}
