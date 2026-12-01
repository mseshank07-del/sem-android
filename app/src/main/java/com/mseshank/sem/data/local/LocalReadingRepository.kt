package com.mseshank.sem.data.local

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import com.mseshank.sem.domain.model.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.Closeable
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import com.mseshank.sem.protocol.LogSummary
import com.mseshank.sem.protocol.MissingRanges
import com.mseshank.sem.protocol.SequenceRange

data class SavedReading(val record: SensorRecord, val savedAtMs: Long, val estimatedAtMs: Long? = null) {
    val chartAtMs get() = record.measuredAtMs ?: estimatedAtMs ?: savedAtMs
}
data class ReadingSnapshot(val count: Int, val recent: List<SavedReading>)
enum class SaveResult { INSERTED, DUPLICATE, CONFLICT }

/** SQLite work runs off the UI thread. Duplicate identities never overwrite original values. */
class LocalReadingRepository(context: Context, databaseName: String = "sem-local.db") : Closeable {
    private val helper = StoreHelper(context.applicationContext, databaseName)

    suspend fun save(record: SensorRecord): SaveResult = withContext(Dispatchers.IO) {
        val db = helper.writableDatabase
        db.beginTransaction()
        try {
            val existing = db.query(
                "sensor_records", null, "node_id = ? AND log_id = ? AND sequence = ?",
                arrayOf(record.id.nodeId, record.id.logId, record.id.sequence.toString()), null, null, null,
            ).use { if (it.moveToFirst()) it.savedReading().record else null }
            val result = if (existing != null) {
                if (existing == record) SaveResult.DUPLICATE else SaveResult.CONFLICT
            } else {
                db.insertOrThrow("sensor_records", null, record.values())
                SaveResult.INSERTED
            }
            val measured = record.measuredAtMs
            if (result != SaveResult.CONFLICT && measured != null &&
                record.timeQuality == TimeQuality.PHONE_SYNCHRONISED && record.id.logId.startsWith("sd-energy-")) {
                val key = arrayOf(record.id.nodeId, record.id.logId, record.bootId, record.origin.name)
                val sequence = record.id.sequence
                db.execSQL(
                    "INSERT OR IGNORE INTO boot_clock VALUES (?, ?, ?, ?, ?, ?, ?)",
                    arrayOf<Any>(*key, sequence, record.uptimeMs, measured),
                )
                db.execSQL(
                    "UPDATE boot_clock SET sequence = ?, uptime_ms = ?, measured_at_ms = ? " +
                        "WHERE node_id = ? AND log_id = ? AND boot_id = ? AND origin = ? AND sequence > ?",
                    arrayOf<Any>(sequence, record.uptimeMs, measured, *key, sequence),
                )
            }
            db.setTransactionSuccessful()
            result
        } finally {
            db.endTransaction()
        }
    }

    suspend fun snapshot(nodeId: String? = null, origin: RecordOrigin? = null, limit: Int = 20, offset: Int = 0, metric: String? = null): ReadingSnapshot = withContext(Dispatchers.IO) {
        require(limit in 1..200 && offset >= 0)
        val db = helper.readableDatabase
        val (where, args) = selection(nodeId, origin, metric)
        val count = db.rawQuery("SELECT COUNT(*) FROM sensor_records$where", args).use { it.moveToFirst(); it.getInt(0) }
        val recent = db.rawQuery("SELECT * FROM sensor_records$where ORDER BY rowid DESC LIMIT ? OFFSET ?", args + arrayOf(limit.toString(), offset.toString())).use { cursor ->
            buildList { while (cursor.moveToNext()) add(cursor.savedReading()) }
        }
        ReadingSnapshot(count, recent)
    }

    suspend fun nodes(origin: RecordOrigin): List<String> = withContext(Dispatchers.IO) {
        helper.readableDatabase.rawQuery("SELECT DISTINCT node_id FROM sensor_records WHERE origin = ? ORDER BY node_id", arrayOf(origin.name)).use { cursor ->
            buildList { while (cursor.moveToNext()) add(cursor.getString(0)) }
        }
    }

    suspend fun firstSavedAt(nodeId: String?, origin: RecordOrigin): Long? = withContext(Dispatchers.IO) {
        val (where, args) = selection(nodeId, origin)
        helper.readableDatabase.rawQuery(
            "SELECT COALESCE(MIN(CASE WHEN log_id LIKE 'sd-energy-%' THEN COALESCE(measured_at_ms, estimated_at_ms) " +
                "ELSE COALESCE(measured_at_ms, saved_at_ms) END), MIN(saved_at_ms)) FROM ($recordsWithClock)$where",
            args,
        ).use { cursor ->
            if (cursor.moveToFirst() && !cursor.isNull(0)) cursor.getLong(0) else null
        }
    }

    /** Keep the latest sample and measured extrema per electrical metric and interval. */
    suspend fun chartDay(nodeId: String?, origin: RecordOrigin, startMs: Long, endMs: Long): List<SavedReading> = withContext(Dispatchers.IO) {
        val (where, args) = selection(nodeId, origin)
        val legacyTime = "COALESCE(measured_at_ms, saved_at_ms)"
        val bounds = arrayOf(startMs.toString(), endMs.toString())
        val db = helper.readableDatabase
        val legacy = db.rawQuery(
            "SELECT * FROM sensor_records WHERE rowid IN (SELECT MAX(rowid) FROM sensor_records$where " +
                "AND log_id NOT LIKE 'sd-energy-%' AND $legacyTime >= CAST(? AS INTEGER) AND $legacyTime < CAST(? AS INTEGER) " +
                "GROUP BY node_id, log_id, $legacyTime / 900000)",
            args + bounds,
        ).use { cursor -> buildList { while (cursor.moveToNext()) add(cursor.savedReading()) } }
        data class Extremum(val value: Double, val reading: SavedReading)
        data class Bucket(
            var latest: SavedReading,
            val lows: MutableMap<Pair<String, String>, Extremum> = mutableMapOf(),
            val highs: MutableMap<Pair<String, String>, Extremum> = mutableMapOf(),
        )
        val buckets = mutableMapOf<Triple<String, String, Long>, Bucket>()
        val energy = db.rawQuery(
            "SELECT * FROM ($recordsWithClock)$where AND log_id LIKE 'sd-energy-%' " +
                "AND COALESCE(measured_at_ms, estimated_at_ms) >= CAST(? AS INTEGER) " +
                "AND COALESCE(measured_at_ms, estimated_at_ms) < CAST(? AS INTEGER)",
            args + bounds,
        )
        energy.use { cursor ->
            while (cursor.moveToNext()) {
                val row = cursor.savedReading()
                val id = row.record.id
                val bucket = buckets.getOrPut(Triple(id.nodeId, id.logId, row.chartAtMs / 900_000)) { Bucket(row) }
                if (row.chartAtMs >= bucket.latest.chartAtMs) bucket.latest = row
                for (metric in row.record.metrics) {
                    val key = metric.sensorId to metric.quantity
                    if (bucket.lows[key]?.let { metric.value >= it.value } != true) bucket.lows[key] = Extremum(metric.value, row)
                    if (bucket.highs[key]?.let { metric.value <= it.value } != true) bucket.highs[key] = Extremum(metric.value, row)
                }
            }
        }
        (legacy + buckets.values.flatMap { bucket ->
            listOf(bucket.latest) + bucket.lows.values.map { it.reading } + bucket.highs.values.map { it.reading }
        }).distinctBy { it.record.id }.sortedBy { it.chartAtMs }
    }

    // Estimate only before the first synchronised record of the same boot.
    // Persisted sensor measurements and their duplicate checks stay immutable.
    private val recordsWithClock = """
        SELECT r.*, CASE WHEN r.measured_at_ms IS NULL AND r.sequence < b.sequence
            AND b.uptime_ms - r.uptime_ms BETWEEN 0 AND 86400000
            THEN b.measured_at_ms - (b.uptime_ms - r.uptime_ms) END AS estimated_at_ms
        FROM sensor_records r LEFT JOIN boot_clock b ON
          r.node_id = b.node_id AND r.log_id = b.log_id AND r.boot_id = b.boot_id AND r.origin = b.origin
    """.trimIndent()

    suspend fun missing(summary: LogSummary, origin: RecordOrigin, unavailable: Set<Long> = emptySet()): List<SequenceRange> = withContext(Dispatchers.IO) {
        if (summary.lastSequence == null || !summary.historyReadable) return@withContext emptyList()
        helper.readableDatabase.rawQuery(
            "SELECT sequence FROM sensor_records WHERE node_id = ? AND log_id = ? AND origin = ? AND sequence BETWEEN ? AND ? ORDER BY sequence",
            arrayOf(summary.nodeId, summary.logId, origin.name, summary.firstSequence.toString(), summary.lastSequence.toString()),
        ).use { cursor ->
            val skipped = unavailable.sorted().iterator()
            MissingRanges.find(sequence {
                var gap = if (skipped.hasNext()) skipped.next() else null
                while (cursor.moveToNext()) {
                    val saved = cursor.getLong(0)
                    while (gap != null && gap < saved) {
                        yield(gap)
                        gap = if (skipped.hasNext()) skipped.next() else null
                    }
                    yield(saved)
                }
                while (gap != null) {
                    yield(gap)
                    gap = if (skipped.hasNext()) skipped.next() else null
                }
            }, summary.firstSequence, summary.lastSequence)
        }
    }

    private val exportHeaders = listOf("node_id", "log_id", "sequence", "boot_id", "uptime_ms", "origin",
        "sd_status", "sensor_time_ms", "time_quality", "phone_saved_ms", "sensor_id", "quantity", "value", "unit")

    private fun forEachExportRow(nodeId: String?, origin: RecordOrigin, metric: String?, write: (List<Any?>) -> Unit) {
        val (where, args) = selection(nodeId, origin, metric)
        helper.readableDatabase.rawQuery("SELECT * FROM sensor_records$where ORDER BY rowid", args).use { cursor ->
            while (cursor.moveToNext()) {
                val saved = cursor.savedReading()
                val record = saved.record
                for (value in record.metrics) {
                    if (metric != null && !value.quantity.equals(metric, ignoreCase = true)) continue
                    write(listOf(record.id.nodeId, record.id.logId, record.id.sequence, record.bootId, record.uptimeMs,
                        record.origin, record.storageStatus, record.measuredAtMs, record.timeQuality, saved.savedAtMs,
                        value.sensorId, value.quantity, value.value, value.unit))
                }
            }
        }
    }

    suspend fun exportCsv(output: java.io.OutputStream, nodeId: String?, origin: RecordOrigin, metric: String? = null) = withContext(Dispatchers.IO) {
        output.bufferedWriter(Charsets.UTF_8).use { writer ->
            writer.appendLine(exportHeaders.joinToString(","))
            forEachExportRow(nodeId, origin, metric) { fields ->
                writer.appendLine(fields.joinToString(",") { field ->
                    val raw = field?.toString().orEmpty()
                    val text = if (field is String && raw.trimStart().firstOrNull() in listOf('=', '+', '-', '@')) "'$raw" else raw
                    "\"${text.replace("\"", "\"\"")}\""
                })
            }
        }
    }

    internal suspend fun exportXlsx(
        output: java.io.OutputStream, nodeId: String?, origin: RecordOrigin, metric: String? = null,
        sheetRowLimit: Int = 1_048_576,
    ) = withContext(Dispatchers.IO) {
        require(sheetRowLimit in 2..1_048_576)
        ZipOutputStream(output.buffered()).use { zip ->
            val writer = zip.bufferedWriter(Charsets.UTF_8)
            val xml = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>"
            val sheetNs = "http://schemas.openxmlformats.org/spreadsheetml/2006/main"
            val packageRels = "http://schemas.openxmlformats.org/package/2006/relationships"
            val documentRels = "http://schemas.openxmlformats.org/officeDocument/2006/relationships"
            val contentTypes = "http://schemas.openxmlformats.org/package/2006/content-types"
            fun endEntry() { writer.flush(); zip.closeEntry() }
            fun entry(name: String, body: String) {
                zip.putNextEntry(ZipEntry(name))
                writer.write(xml + body)
                endEntry()
            }
            fun cell(value: Any?): String {
                if (value is Number) return "<c t=\"n\"><v>$value</v></c>"
                val text = value?.toString().orEmpty().filter { it >= ' ' || it in listOf('\t', '\n', '\r') }
                    .replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
                return "<c t=\"inlineStr\"><is><t xml:space=\"preserve\">$text</t></is></c>"
            }
            var sheet = 0
            var row = 0
            fun writeRow(fields: List<Any?>) {
                writer.write("<row r=\"${++row}\">")
                for (value in fields) writer.write(cell(value))
                writer.write("</row>")
            }
            fun openSheet() {
                zip.putNextEntry(ZipEntry("xl/worksheets/sheet${++sheet}.xml"))
                row = 0
                writer.write("$xml<worksheet xmlns=\"$sheetNs\"><sheetData>")
                writeRow(exportHeaders)
            }
            fun closeSheet() { writer.write("</sheetData></worksheet>"); endEntry() }
            openSheet()
            forEachExportRow(nodeId, origin, metric) { fields ->
                if (row == sheetRowLimit) { closeSheet(); openSheet() }
                writeRow(fields)
            }
            closeSheet()
            val ids = 1..sheet
            val worksheets = ids.joinToString("") {
                "<Override PartName=\"/xl/worksheets/sheet$it.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml\"/>"
            }
            entry("[Content_Types].xml", "<Types xmlns=\"$contentTypes\"><Default Extension=\"rels\" ContentType=\"application/vnd.openxmlformats-package.relationships+xml\"/><Default Extension=\"xml\" ContentType=\"application/xml\"/><Override PartName=\"/xl/workbook.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml\"/>$worksheets</Types>")
            entry("_rels/.rels", "<Relationships xmlns=\"$packageRels\"><Relationship Id=\"rId1\" Type=\"$documentRels/officeDocument\" Target=\"xl/workbook.xml\"/></Relationships>")
            val links = ids.joinToString("") { "<Relationship Id=\"rId$it\" Type=\"$documentRels/worksheet\" Target=\"worksheets/sheet$it.xml\"/>" }
            entry("xl/_rels/workbook.xml.rels", "<Relationships xmlns=\"$packageRels\">$links</Relationships>")
            val names = ids.joinToString("") { "<sheet name=\"Readings $it\" sheetId=\"$it\" r:id=\"rId$it\"/>" }
            entry("xl/workbook.xml", "<workbook xmlns=\"$sheetNs\" xmlns:r=\"$documentRels\"><sheets>$names</sheets></workbook>")
        }
    }

    private fun selection(nodeId: String?, origin: RecordOrigin?, metric: String? = null): Pair<String, Array<String>> {
        val conditions = mutableListOf<String>()
        val args = mutableListOf<String>()
        if (nodeId != null) { conditions += "node_id = ?"; args += nodeId }
        if (origin != null) { conditions += "origin = ?"; args += origin.name }
        if (metric != null) {
            conditions += "instr(lower(metrics_json), ?) > 0"
            args += "\"quantity\":" + JSONObject.quote(metric.lowercase(java.util.Locale.ROOT))
        }
        return (if (conditions.isEmpty()) "" else " WHERE " + conditions.joinToString(" AND ")) to args.toTypedArray()
    }

    override fun close() = helper.close()

    suspend fun find(id: RecordId): SavedReading? = withContext(Dispatchers.IO) {
        helper.readableDatabase.rawQuery(
            "SELECT * FROM ($recordsWithClock) WHERE node_id = ? AND log_id = ? AND sequence = ?",
            arrayOf(id.nodeId, id.logId, id.sequence.toString()),
        ).use { cursor ->
            if (cursor.moveToFirst()) cursor.savedReading() else null
        }
    }

    private fun SensorRecord.values() = ContentValues().apply {
        put("node_id", id.nodeId); put("log_id", id.logId); put("sequence", id.sequence)
        put("boot_id", bootId); put("uptime_ms", uptimeMs); put("measured_at_ms", measuredAtMs)
        put("origin", origin.name); put("storage_status", storageStatus.name)
        put("time_quality", timeQuality.name); put("saved_at_ms", System.currentTimeMillis())
        put("metrics_json", JSONArray(metrics.map { metric ->
            JSONObject().apply {
                put("sensorId", metric.sensorId); put("quantity", metric.quantity)
                put("value", metric.value); put("unit", metric.unit)
            }
        }).toString())
    }

    private fun Cursor.savedReading(): SavedReading {
        fun text(column: String) = getString(getColumnIndexOrThrow(column))
        fun long(column: String) = getLong(getColumnIndexOrThrow(column))
        val metrics = JSONArray(text("metrics_json"))
        val measuredIndex = getColumnIndexOrThrow("measured_at_ms")
        return SavedReading(SensorRecord(
            RecordId(text("node_id"), text("log_id"), long("sequence")), text("boot_id"), long("uptime_ms"),
            if (isNull(measuredIndex)) null else getLong(measuredIndex),
            (0 until metrics.length()).map { index ->
                val metric = metrics.getJSONObject(index)
                Metric(metric.getString("sensorId"), metric.getString("quantity"), metric.getDouble("value"), metric.getString("unit"))
            },
            RecordOrigin.valueOf(text("origin")), StorageStatus.valueOf(text("storage_status")),
            TimeQuality.valueOf(text("time_quality")),
        ), long("saved_at_ms"), getColumnIndex("estimated_at_ms").let { index ->
            if (index < 0 || isNull(index)) null else getLong(index)
        })
    }

    private class StoreHelper(context: Context, name: String) : SQLiteOpenHelper(context, name, null, 3) {
        override fun onCreate(db: SQLiteDatabase) {
            db.execSQL("""
                CREATE TABLE sensor_records (
                    node_id TEXT NOT NULL, log_id TEXT NOT NULL, sequence INTEGER NOT NULL,
                    boot_id TEXT NOT NULL, uptime_ms INTEGER NOT NULL, measured_at_ms INTEGER,
                    metrics_json TEXT NOT NULL, origin TEXT NOT NULL, storage_status TEXT NOT NULL,
                    saved_at_ms INTEGER NOT NULL, time_quality TEXT NOT NULL DEFAULT 'UNKNOWN',
                    PRIMARY KEY(node_id, log_id, sequence)
                )
            """.trimIndent())
            createBootClock(db)
        }
        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
            if (oldVersion < 2) {
                // Preserve Version 0.2 demo records when adding measurement-time quality.
                db.execSQL("ALTER TABLE sensor_records ADD COLUMN time_quality TEXT NOT NULL DEFAULT 'UNKNOWN'")
            }
            if (oldVersion < 3) {
                createBootClock(db)
                db.execSQL("""
                    INSERT OR IGNORE INTO boot_clock
                    SELECT node_id, log_id, boot_id, origin, sequence, uptime_ms, measured_at_ms
                    FROM sensor_records WHERE time_quality = 'PHONE_SYNCHRONISED'
                      AND measured_at_ms IS NOT NULL AND log_id LIKE 'sd-energy-%'
                    ORDER BY sequence
                """.trimIndent())
            }
        }
        private fun createBootClock(db: SQLiteDatabase) {
            db.execSQL("""
                CREATE TABLE boot_clock (
                    node_id TEXT NOT NULL, log_id TEXT NOT NULL, boot_id TEXT NOT NULL, origin TEXT NOT NULL,
                    sequence INTEGER NOT NULL, uptime_ms INTEGER NOT NULL, measured_at_ms INTEGER NOT NULL,
                    PRIMARY KEY(node_id, log_id, boot_id, origin)
                )
            """.trimIndent())
        }
    }
}
