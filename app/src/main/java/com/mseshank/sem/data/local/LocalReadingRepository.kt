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
import com.mseshank.sem.protocol.LogSummary
import com.mseshank.sem.protocol.MissingRanges
import com.mseshank.sem.protocol.SequenceRange

data class SavedReading(val record: SensorRecord, val savedAtMs: Long)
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
            db.setTransactionSuccessful()
            result
        } finally {
            db.endTransaction()
        }
    }

    suspend fun snapshot(nodeId: String? = null, origin: RecordOrigin? = null, limit: Int = 20, offset: Int = 0): ReadingSnapshot = withContext(Dispatchers.IO) {
        require(limit in 1..200 && offset >= 0)
        val db = helper.readableDatabase
        val (where, args) = selection(nodeId, origin)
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

    suspend fun missing(summary: LogSummary, origin: RecordOrigin): List<SequenceRange> = withContext(Dispatchers.IO) {
        if (summary.lastSequence == null || summary.sdStatus != "ready") return@withContext emptyList()
        helper.readableDatabase.rawQuery(
            "SELECT sequence FROM sensor_records WHERE node_id = ? AND log_id = ? AND origin = ? AND sequence BETWEEN ? AND ? ORDER BY sequence",
            arrayOf(summary.nodeId, summary.logId, origin.name, summary.firstSequence.toString(), summary.lastSequence.toString()),
        ).use { cursor ->
            MissingRanges.find(sequence { while (cursor.moveToNext()) yield(cursor.getLong(0)) }, summary.firstSequence, summary.lastSequence)
        }
    }

    /** Streaming export avoids loading a long-running logger's whole history into memory. */
    suspend fun exportCsv(output: java.io.OutputStream, nodeId: String?, origin: RecordOrigin) = withContext(Dispatchers.IO) {
        output.bufferedWriter(Charsets.UTF_8).use { writer ->
            writer.appendLine("node_id,log_id,sequence,boot_id,uptime_ms,origin,sd_status,sensor_time_ms,time_quality,phone_saved_ms,sensor_id,quantity,value,unit")
            val (where, args) = selection(nodeId, origin)
            helper.readableDatabase.rawQuery("SELECT * FROM sensor_records$where ORDER BY rowid", args).use { cursor ->
                while (cursor.moveToNext()) {
                    val saved = cursor.savedReading()
                    val r = saved.record
                    r.metrics.forEach { metric ->
                        val fields = listOf(r.id.nodeId, r.id.logId, r.id.sequence, r.bootId, r.uptimeMs, r.origin, r.storageStatus,
                            r.measuredAtMs ?: "", r.timeQuality, saved.savedAtMs, metric.sensorId, metric.quantity, metric.value, metric.unit)
                        // Quote every field and neutralise spreadsheet formula prefixes in textual values.
                        writer.appendLine(fields.joinToString(",") { field ->
                            val text = field.toString().let { if (field is String && it.trimStart().firstOrNull() in listOf('=', '+', '-', '@')) "'$it" else it }
                            "\"${text.replace("\"", "\"\"")}\""
                        })
                    }
                }
            }
        }
    }

    private fun selection(nodeId: String?, origin: RecordOrigin?): Pair<String, Array<String>> {
        val conditions = mutableListOf<String>()
        val args = mutableListOf<String>()
        if (nodeId != null) { conditions += "node_id = ?"; args += nodeId }
        if (origin != null) { conditions += "origin = ?"; args += origin.name }
        return (if (conditions.isEmpty()) "" else " WHERE " + conditions.joinToString(" AND ")) to args.toTypedArray()
    }

    override fun close() = helper.close()

    suspend fun find(id: RecordId): SavedReading? = withContext(Dispatchers.IO) {
        helper.readableDatabase.query("sensor_records", null, "node_id = ? AND log_id = ? AND sequence = ?",
            arrayOf(id.nodeId, id.logId, id.sequence.toString()), null, null, null).use { cursor ->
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
        ), long("saved_at_ms"))
    }

    private class StoreHelper(context: Context, name: String) : SQLiteOpenHelper(context, name, null, 2) {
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
        }
        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
            if (oldVersion < 2) {
                // Preserve Version 0.2 demo records when adding measurement-time quality.
                db.execSQL("ALTER TABLE sensor_records ADD COLUMN time_quality TEXT NOT NULL DEFAULT 'UNKNOWN'")
            }
        }
    }
}
