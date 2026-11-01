package com.mseshank.sem.data.local

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import com.mseshank.sem.domain.model.Metric
import com.mseshank.sem.domain.model.RecordId
import com.mseshank.sem.domain.model.RecordOrigin
import com.mseshank.sem.domain.model.SensorRecord
import com.mseshank.sem.domain.model.StorageStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/** Small, dependency-free local store. The primary key makes replayed BLE records idempotent. */
class LocalReadingRepository(context: Context) {
    private val helper = StoreHelper(context.applicationContext)
    private val countState = MutableStateFlow(readCount())
    val count: Flow<Int> = countState

    suspend fun save(record: SensorRecord): Boolean = withContext(Dispatchers.IO) {
        val values = android.content.ContentValues().apply {
            put("node_id", record.id.nodeId); put("log_id", record.id.logId); put("sequence", record.id.sequence)
            put("boot_id", record.bootId); put("uptime_ms", record.uptimeMs); put("measured_at_ms", record.measuredAtMs)
            put("metrics_json", metricsJson(record.metrics)); put("origin", record.origin.name)
            put("storage_status", record.storageStatus.name); put("saved_at_ms", System.currentTimeMillis())
        }
        val inserted = helper.writableDatabase.insertWithOnConflict("sensor_records", null, values, SQLiteDatabase.CONFLICT_IGNORE) != -1L
        if (inserted) countState.value = readCount()
        inserted
    }

    private fun readCount(): Int = helper.readableDatabase.rawQuery("SELECT COUNT(*) FROM sensor_records", null).use { cursor ->
        cursor.moveToFirst(); cursor.getInt(0)
    }

    private fun metricsJson(metrics: List<Metric>) = JSONArray(metrics.map { metric ->
        JSONObject().apply { put("sensorId", metric.sensorId); put("quantity", metric.quantity); put("value", metric.value); put("unit", metric.unit) }
    }).toString()

    private class StoreHelper(context: Context) : SQLiteOpenHelper(context, "sem-local.db", null, 1) {
        override fun onCreate(db: SQLiteDatabase) {
            db.execSQL("CREATE TABLE sensor_records (node_id TEXT NOT NULL, log_id TEXT NOT NULL, sequence INTEGER NOT NULL, boot_id TEXT NOT NULL, uptime_ms INTEGER NOT NULL, measured_at_ms INTEGER, metrics_json TEXT NOT NULL, origin TEXT NOT NULL, storage_status TEXT NOT NULL, saved_at_ms INTEGER NOT NULL, PRIMARY KEY(node_id, log_id, sequence))")
        }
        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
    }
}
