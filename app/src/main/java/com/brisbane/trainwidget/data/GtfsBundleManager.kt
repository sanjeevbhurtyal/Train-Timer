package com.brisbane.trainwidget.data

import android.content.Context
import org.json.JSONObject
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.net.URI
import java.security.DigestInputStream
import java.security.MessageDigest
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.format.DateTimeFormatter
import java.util.zip.ZipFile

private const val SCHEMA_VERSION = 1
private val HASH = Regex("[0-9a-f]{64}")
private val SCHEDULE = Regex("""schedules/[A-Za-z0-9_-]+\.bin""")

internal class GtfsManifest(json: JSONObject) {
    val schemaVersion = json.get("schemaVersion") as? Int ?: throw IllegalArgumentException("Expected integer GTFS schemaVersion")
    val sha256 = json.getString("sha256")
    val sizeBytes = json.getLong("sizeBytes")
    val minDate = json.getString("minDate")
    val maxDate = json.getString("maxDate")
    val bundleUrl = json.getString("bundleUrl")

    init {
        require(schemaVersion == SCHEMA_VERSION) { "Unsupported GTFS schema $schemaVersion" }
        require(HASH.matches(sha256) && sizeBytes in 1..16_777_216L)
        require(json.get("sizeBytes") is Int || json.get("sizeBytes") is Long)
        OffsetDateTime.parse(json.getString("generatedAt"))
        val format = DateTimeFormatter.BASIC_ISO_DATE
        require(minDate.length == 8 && maxDate.length == 8)
        require(LocalDate.parse(minDate, format) <= LocalDate.parse(maxDate, format))
        val uri = URI(bundleUrl)
        require(uri.scheme == "https" && uri.host != null)
    }
}

internal class GtfsBundleManager(
    private val root: File,
    initialSha: String?,
    private val save: (GtfsManifest?) -> Unit,
    private val openApk: (String) -> InputStream,
) {
    private var active = initialSha?.takeIf(HASH::matches)?.let { File(root, it) }

    fun openAsset(path: String): InputStream =
        active?.let { File(it, path).inputStream() } ?: openApk(path)

    fun fallBackToApk(): Boolean {
        if (active == null) return false
        active = null
        return true
    }

    fun isCurrent(manifest: GtfsManifest): Boolean {
        val dir = active ?: return false
        if (dir.name != manifest.sha256 || !File(dir, "rail_meta.json").isFile ||
            !File(dir, "rail_trips.tsv").isFile || !File(dir, "schedules").isDirectory
        ) return false
        save(null) // Only advance lastCheckedEpochSec.
        return true
    }

    fun prepare(manifest: GtfsManifest, download: () -> InputStream) {
        root.mkdirs()
        val archive = File(root, "download.zip")
        val staging = File(root, "staging")
        try {
            val digest = MessageDigest.getInstance("SHA-256")
            DigestInputStream(download(), digest).use { input ->
                val size = archive.outputStream().use { input.copyLimited(it, manifest.sizeBytes) }
                require(size == manifest.sizeBytes) { "Incomplete GTFS bundle" }
            }
            val hash = digest.digest().joinToString("") { "%02x".format(it) }
            require(hash == manifest.sha256) { "GTFS bundle SHA-256 mismatch" }

            staging.deleteRecursively()
            check(staging.mkdir())
            extract(archive, staging)
            val meta = RailAssets.readMetadata(File(staging, "rail_meta.json").inputStream())
            require(meta.minDate == manifest.minDate && meta.maxDate == manifest.maxDate)
            require(meta.stations.isNotEmpty() && meta.routes.isNotEmpty() && meta.services.isNotEmpty())
            val (trips, index) = RailAssets.readTrips(File(staging, "rail_trips.tsv").inputStream())
            require(trips.size in 1..65535 && index.size == trips.size)
            require(trips.all { it.routeIndex in meta.routes.indices && it.serviceIndex in meta.services.indices })
            for (station in meta.stations) {
                val path = "schedules/${station.id}.bin"
                require(SCHEDULE.matches(path))
                val stops = RailAssets.readStops(File(staging, path).inputStream())
                require(stops.all { it.tripIndex in trips.indices && it.platformIndex in meta.platformCodes.indices })
            }
        } catch (e: Exception) {
            staging.deleteRecursively()
            throw e
        } finally {
            archive.delete()
        }
    }

    // Called with the repository's load mutex held, after prepare has fully validated staging.
    fun activate(manifest: GtfsManifest) {
        val target = File(root, manifest.sha256)
        if (target.exists()) check(target.deleteRecursively())
        check(File(root, "staging").renameTo(target))
        try {
            save(manifest)
            active = target
        } catch (e: Exception) {
            target.deleteRecursively()
            throw e
        }
    }

    fun cleanUp(activeSha: String) {
        root.listFiles()?.filter { HASH.matches(it.name) && it.name != activeSha }?.forEach { it.deleteRecursively() }
    }

    private fun extract(archive: File, staging: File) {
        var remaining = 64L * 1024 * 1024
        ZipFile(archive).use { zip ->
            for (entry in zip.entries()) {
                val name = entry.name
                if (name == "schedules/") continue
                require(name == "rail_meta.json" || name == "rail_trips.tsv" || SCHEDULE.matches(name)) {
                    "Invalid GTFS entry $name"
                }
                val file = File(staging, name)
                file.parentFile!!.mkdirs()
                require(file.createNewFile()) { "Duplicate GTFS entry $name" }
                zip.getInputStream(entry).use { input ->
                    remaining -= file.outputStream().use { input.copyLimited(it, remaining) }
                }
            }
        }
    }

    private fun InputStream.copyLimited(out: OutputStream, limit: Long): Long {
        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
        var total = 0L
        while (true) {
            val count = read(buffer)
            if (count < 0) return total
            total += count
            require(total <= limit) { "GTFS bundle exceeds size limit" }
            out.write(buffer, 0, count)
        }
    }

    companion object {
        fun from(context: Context): GtfsBundleManager {
            val prefs = context.getSharedPreferences("gtfs", Context.MODE_PRIVATE)
            val sha = prefs.getString("sha256", null)?.takeIf {
                prefs.getInt("schemaVersion", 0) == SCHEMA_VERSION
            }
            return GtfsBundleManager(File(context.filesDir, "gtfs"), sha, { manifest ->
                val edit = prefs.edit().putLong("lastCheckedEpochSec", System.currentTimeMillis() / 1000L)
                if (manifest != null) {
                    edit.putString("sha256", manifest.sha256)
                        .putInt("schemaVersion", manifest.schemaVersion)
                        .putString("minDate", manifest.minDate)
                        .putString("maxDate", manifest.maxDate)
                }
                check(edit.commit()) { "Could not store GTFS preferences" }
            }, context.assets::open)
        }
    }
}
