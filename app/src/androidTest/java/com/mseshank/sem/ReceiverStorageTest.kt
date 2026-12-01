package com.mseshank.sem

import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase
import androidx.test.platform.app.InstrumentationRegistry
import com.mseshank.sem.data.local.LocalReadingRepository
import com.mseshank.sem.data.simulated.SimulatedReadingSource
import com.mseshank.sem.domain.model.*
import com.mseshank.sem.domain.repository.ReceiveResult
import com.mseshank.sem.domain.repository.RecordReceiver
import com.mseshank.sem.protocol.RecordMessageCodec
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.util.UUID

/** Exercise real Android JSON and SQLite, rather than mocked implementations. */
class ReceiverStorageTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private fun record() = SimulatedReadingSource().sample(1, "test-session")

    @Test fun recoveredEnergyIsChartedByMeasurementTimeOnly() = runBlocking {
        val name = "energy-chart-${UUID.randomUUID()}.db"
        try {
            LocalReadingRepository(context, name).use { store ->
                val measured = 1_796_100_000_000L
                val base = record()
                val energy = base.copy(
                    id = base.id.copy(logId = "sd-energy-chart"),
                    metrics = listOf(Metric("pzem-01", "active_power", 40.0, "W")),
                    measuredAtMs = measured, timeQuality = TimeQuality.PHONE_SYNCHRONISED,
                )
                store.save(energy)
                store.save(energy.copy(id = energy.id.copy(sequence = 2), measuredAtMs = null, timeQuality = TimeQuality.UNKNOWN))
                val results = store.chartDay(null, RecordOrigin.SIMULATION, measured - 1, measured + 1)
                assertEquals(listOf(energy.id), results.map { it.record.id })
                val latestSave = store.snapshot().recent.first().savedAtMs
                if (latestSave != measured) {
                    assertTrue(store.chartDay(null, RecordOrigin.SIMULATION, latestSave, latestSave + 1).isEmpty())
                }
            }
        } finally { context.deleteDatabase(name) }
    }

    @Test fun chartDayUsesFirstDateAndBoundsDenseReadingsToFifteenMinuteBuckets() = runBlocking {
        val name = "chart-${UUID.randomUUID()}.db"
        try {
            LocalReadingRepository(context, name).use { store ->
                store.save(record())
                store.save(record().copy(id = record().id.copy(sequence = 2)))
                val first = checkNotNull(store.firstSavedAt("demo-node-01", RecordOrigin.SIMULATION))
                val day = store.chartDay("demo-node-01", RecordOrigin.SIMULATION, first - 1_000, first + 900_000)
                assertEquals(1, day.size)
                assertEquals(2, day.single().record.id.sequence)
            }
        } finally { context.deleteDatabase(name) }
    }

    @Test fun recoveryFindsPersistedHolesAndFilteredCsvEscapesText() = runBlocking {
        val name = "export-${UUID.randomUUID()}.db"
        try {
            LocalReadingRepository(context, name).use { store ->
                store.save(record())
                store.save(record().copy(id = record().id.copy(sequence = 3)))
                store.save(record().copy(id = record().id.copy(nodeId = "other"),
                    metrics = listOf(Metric("=formula", "humidity", 55.5, "%"))))
                val summary = com.mseshank.sem.protocol.LogSummary("demo-node-01", "test-session", 1, 5, "ready", "ok")
                assertEquals(listOf(com.mseshank.sem.protocol.SequenceRange(2, 2), com.mseshank.sem.protocol.SequenceRange(4, 5)), store.missing(summary, RecordOrigin.SIMULATION))
                assertEquals(1, store.snapshot("other", RecordOrigin.SIMULATION).count)
                val output = java.io.ByteArrayOutputStream()
                store.exportCsv(output, "other", RecordOrigin.SIMULATION)
                val csv = output.toString("UTF-8")
                assertTrue(csv.contains("\"other\""))
                assertTrue(csv.contains("\"'=formula\""))
                assertFalse(csv.contains("demo-node-01"))
                assertEquals(2, csv.lines().filter { it.isNotBlank() }.size)
            }
        } finally { context.deleteDatabase(name) }
    }

    @Test fun storageFailureIsNeverAcknowledgedAsSavedOrDuplicate() = runBlocking {
        val name = "failure-${UUID.randomUUID()}.db"
        try {
            LocalReadingRepository(context, name).use { store ->
                store.snapshot()
                SQLiteDatabase.openDatabase(context.getDatabasePath(name).path, null, SQLiteDatabase.OPEN_READWRITE).use { db ->
                    db.execSQL("CREATE TRIGGER fail_insert BEFORE INSERT ON sensor_records BEGIN SELECT RAISE(ABORT, 'test disk failure'); END")
                }
                assertEquals(ReceiveResult.StorageFailed, RecordReceiver(store).receive(RecordMessageCodec.encode(record()), RecordOrigin.SIMULATION))
                assertEquals(0, store.snapshot().count)
            }
        } finally { context.deleteDatabase(name) }
    }

    @Test fun recordsSurviveReopeningAndDuplicateOrConflictingDataNeverOverwrite() = runBlocking {
        val name = "receiver-${UUID.randomUUID()}.db"
        try {
            val original = record()
            LocalReadingRepository(context, name).use { store ->
                val receiver = RecordReceiver(store)
                val message = RecordMessageCodec.encode(original)
                assertEquals(ReceiveResult.Saved, receiver.receive(message, RecordOrigin.SIMULATION))
                assertEquals(ReceiveResult.Duplicate, receiver.receive(message, RecordOrigin.SIMULATION))
                val changed = original.copy(metrics = listOf(Metric("environment-01", "temperature", 99.0, "°C")))
                assertTrue(receiver.receive(RecordMessageCodec.encode(changed), RecordOrigin.SIMULATION) is ReceiveResult.Rejected)
                assertEquals(1, store.snapshot().count)
            }
            LocalReadingRepository(context, name).use { reopened ->
                val snapshot = reopened.snapshot()
                assertEquals(1, snapshot.count)
                assertEquals(original, snapshot.recent.single().record)
                assertTrue(snapshot.recent.single().savedAtMs > 0)
                assertEquals(ReceiveResult.Duplicate, RecordReceiver(reopened).receive(RecordMessageCodec.encode(original), RecordOrigin.SIMULATION))
            }
        } finally { context.deleteDatabase(name) }
    }

    @Test fun invalidMessagesDoNotReachStorageAndValidMessageStillWorksAfterwards() = runBlocking {
        val name = "invalid-${UUID.randomUUID()}.db"
        try {
            LocalReadingRepository(context, name).use { store ->
                val receiver = RecordReceiver(store)
                val valid = RecordMessageCodec.encode(record())
                val variants = listOf(
                    "{\"protocolVersion\":1,", "[]", valid + "garbage",
                    JSONObject(valid).put("protocolVersion", 99).toString(),
                    JSONObject(valid).put("sequence", "1").toString(),
                    JSONObject(valid).put("sequence", 1.5).toString(),
                    JSONObject(valid).put("sequence", -1).toString(),
                    JSONObject(valid).put("metrics", JSONArray()).toString(),
                    JSONObject(valid).put("nodeId", "").toString(),
                    JSONObject(valid).apply { remove("measuredAtMs") }.toString(),
                    JSONObject(valid).put("timeQuality", "trusted").toString(),
                    JSONObject(valid).apply { getJSONArray("metrics").getJSONObject(0).put("value", "25.0") }.toString(),
                    JSONObject(valid).apply { getJSONArray("metrics").getJSONObject(0).put("quality", "invalid") }.toString(),
                    JSONObject(valid).apply { val m = getJSONArray("metrics"); m.put(m.getJSONObject(0)) }.toString(),
                    " ".repeat(RecordMessageCodec.MAX_MESSAGE_BYTES + 1),
                )
                variants.forEach { message ->
                    assertTrue("Invalid message accepted: ${message.take(100)}", receiver.receive(message, RecordOrigin.SIMULATION) is ReceiveResult.Rejected)
                }
                assertEquals(0, store.snapshot().count)
                assertEquals(ReceiveResult.Saved, receiver.receive(valid, RecordOrigin.SIMULATION))
            }
        } finally { context.deleteDatabase(name) }
    }

    @Test fun simulatorCannotClaimRealSdConfirmationAndHardwareRequiresIt() {
        val json = JSONObject(RecordMessageCodec.encode(record())).put("storageStatus", "sd-confirmed")
        val simulated = RecordMessageCodec.decode(json.toString(), RecordOrigin.SIMULATION)
        assertEquals(StorageStatus.SIMULATED, simulated.storageStatus)
        assertEquals(RecordOrigin.SIMULATION, simulated.origin)
        val hardware = RecordMessageCodec.decode(json.toString(), RecordOrigin.HARDWARE)
        assertEquals(StorageStatus.SD_CONFIRMED, hardware.storageStatus)
        assertThrows(IllegalArgumentException::class.java) {
            RecordMessageCodec.decode(json.put("storageStatus", "simulated").toString(), RecordOrigin.HARDWARE)
        }
    }

    @Test fun newNodesAndSensorsKeepTheirValuesAndMeasurementTime() = runBlocking {
        val name = "nodes-${UUID.randomUUID()}.db"
        try {
            LocalReadingRepository(context, name).use { store ->
                val receiver = RecordReceiver(store)
                val soil = record().copy(
                    id = RecordId("soil-node", "log", 1), measuredAtMs = 1_700_000_000_000,
                    timeQuality = TimeQuality.ESTIMATED,
                    metrics = listOf(Metric("soil-01", "soil_moisture", 42.25, "%")),
                )
                listOf(record(), soil, soil.copy(id = soil.id.copy(logId = "second-log"))).forEach {
                    assertEquals(ReceiveResult.Saved, receiver.receive(RecordMessageCodec.encode(it), RecordOrigin.SIMULATION))
                }
                assertEquals(3, store.snapshot().count)
                assertEquals(soil, store.snapshot().recent[1].record)
            }
        } finally { context.deleteDatabase(name) }
    }

    @Test fun databaseUpgradePreservesExistingVersionOneRecords() = runBlocking {
        val name = "upgrade-${UUID.randomUUID()}.db"
        try {
            // Recreate the actual old schema so this tests an in-place upgrade, not a new DB.
            SQLiteDatabase.openOrCreateDatabase(context.getDatabasePath(name), null).use { old ->
                old.execSQL("CREATE TABLE sensor_records (node_id TEXT NOT NULL, log_id TEXT NOT NULL, sequence INTEGER NOT NULL, boot_id TEXT NOT NULL, uptime_ms INTEGER NOT NULL, measured_at_ms INTEGER, metrics_json TEXT NOT NULL, origin TEXT NOT NULL, storage_status TEXT NOT NULL, saved_at_ms INTEGER NOT NULL, PRIMARY KEY(node_id, log_id, sequence))")
                old.insertOrThrow("sensor_records", null, ContentValues().apply {
                    put("node_id", "old-node"); put("log_id", "old-log"); put("sequence", 1)
                    put("boot_id", "old-boot"); put("uptime_ms", 0); putNull("measured_at_ms")
                    put("metrics_json", "[{\"sensorId\":\"s\",\"quantity\":\"temperature\",\"value\":25.0,\"unit\":\"C\"}]")
                    put("origin", "SIMULATION"); put("storage_status", "SIMULATED"); put("saved_at_ms", 123)
                })
                old.version = 1
            }
            LocalReadingRepository(context, name).use { upgraded ->
                val restored = upgraded.snapshot()
                assertEquals(1, restored.count)
                assertEquals("old-node", restored.recent.single().record.id.nodeId)
                assertEquals(TimeQuality.UNKNOWN, restored.recent.single().record.timeQuality)
            }
        } finally { context.deleteDatabase(name) }
    }
}
