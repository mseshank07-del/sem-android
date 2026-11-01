package com.mseshank.sem.protocol

import com.mseshank.sem.domain.model.*
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener

/** Complete-message boundary: BLE fragments must be reassembled before calling decode. */
object RecordMessageCodec {
    const val MAX_MESSAGE_BYTES = 16_384

    fun decode(message: String, origin: RecordOrigin): SensorRecord {
        require(message.toByteArray(Charsets.UTF_8).size <= MAX_MESSAGE_BYTES) { "Message is too large" }
        val tokens = JSONTokener(message)
        val json = tokens.nextValue() as? JSONObject ?: error("Expected a record object")
        require(tokens.nextClean() == '\u0000') { "Extra content after record" }
        require(json.whole("protocolVersion") == 1L) { "Unsupported protocol version" }
        val storage = json.text("storageStatus")
        require(storage == "simulated" || storage == "sd-confirmed") { "Record has no confirmed storage state" }
        require(origin == RecordOrigin.SIMULATION || storage == "sd-confirmed") { "Hardware record is not SD-confirmed" }
        val quality = TimeQuality.entries.singleOrNull { it.wireName == json.text("timeQuality") }
            ?: error("Unknown time quality")
        require(json.has("measuredAtMs")) { "Missing measurement time field" }
        val measured = if (json.isNull("measuredAtMs")) null else json.whole("measuredAtMs")
        val metrics = json.getJSONArray("metrics")
        require(metrics.length() in 1..32) { "Expected between 1 and 32 metrics" }
        val decoded = (0 until metrics.length()).map { index ->
            val metric = metrics.getJSONObject(index)
            require(metric.text("quality") == "valid") { "Metric quality is not valid" }
            val value = metric.get("value") as? Number ?: error("Metric value must be numeric")
            Metric(metric.text("sensorId"), metric.text("key"), value.toDouble(), metric.text("unit"))
        }
        require(decoded.map { it.sensorId to it.quantity }.distinct().size == decoded.size) { "Duplicate metric key" }
        return SensorRecord(
            RecordId(json.text("nodeId"), json.text("logId"), json.whole("sequence")),
            json.text("bootId"), json.whole("uptimeMs"), measured, decoded, origin,
            // Provenance comes from the transport, never from a claim inside an incoming message.
            if (origin == RecordOrigin.SIMULATION) StorageStatus.SIMULATED else StorageStatus.SD_CONFIRMED,
            quality,
        )
    }

    fun encode(record: SensorRecord): String = JSONObject().apply {
        put("protocolVersion", 1)
        put("nodeId", record.id.nodeId); put("logId", record.id.logId); put("sequence", record.id.sequence)
        put("bootId", record.bootId); put("uptimeMs", record.uptimeMs)
        put("measuredAtMs", record.measuredAtMs ?: JSONObject.NULL)
        put("timeQuality", record.timeQuality.wireName)
        put("storageStatus", if (record.storageStatus == StorageStatus.SD_CONFIRMED) "sd-confirmed" else "simulated")
        put("metrics", JSONArray(record.metrics.map { metric ->
            JSONObject().apply {
                put("sensorId", metric.sensorId); put("key", metric.quantity)
                put("value", metric.value); put("unit", metric.unit); put("quality", "valid")
            }
        }))
    }.toString()

    private fun JSONObject.text(key: String): String {
        val value = get(key) as? String ?: error("$key must be text")
        require(value.isNotBlank() && value.length <= 128) { "$key is empty or too long" }
        return value
    }

    private fun JSONObject.whole(key: String): Long {
        val value = get(key)
        require(value is Int || value is Long) { "$key must be an integer" }
        return (value as Number).toLong().also { require(it >= 0) { "$key must be nonnegative" } }
    }
}
