package com.mseshank.sem.data.simulated

import com.mseshank.sem.domain.model.*
import com.mseshank.sem.protocol.*
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject
import java.util.UUID

/** Virtual SD log is memory only. Frames/recovery commands are shared with the real transport. */
class SimulatedPeripheral(private val scope: CoroutineScope, private val emit: (ByteArray) -> Unit) {
    private val session = UUID.randomUUID().toString()
    private val logs = linkedMapOf("demo-node-01" to mutableListOf<SensorRecord>(), "demo-node-02" to mutableListOf())
    private val source = SimulatedReadingSource()
    private val sendLock = Mutex()
    private var stream: Job? = null
    private val commands = mutableListOf<Job>()
    private var last: SensorRecord? = null
    var acknowledgements = 0
        private set

    fun start() {
        if (stream?.isActive == true) return
        stream = scope.launch {
            summaries()
            var node = 0
            while (isActive) {
                val record = append(logs.keys.elementAt(node++ % logs.size))
                last = record
                frame(JSONObject(RecordMessageCodec.encode(record)).put("type", "LIVE_RECORD").toString())
                delay(2_000)
            }
        }
    }

    fun stop() { stream?.cancel(); stream = null; commands.forEach { it.cancel() }; commands.clear() }
    fun resendLast() { last?.let { record -> launchCommand { frame(RecordMessageCodec.encode(record)) } } }
    fun incomplete() { launchCommand { frame("{\"protocolVersion\":1,") } }
    fun corrupt() { launchCommand {
        val bytes = WireFrame.encode("{}")
        bytes[5] = if (bytes[5] == '0'.code.toByte()) '1'.code.toByte() else '0'.code.toByte()
        sendLock.withLock { emit(bytes) }
    } }
    fun gap() { launchCommand { repeat(3) { append("demo-node-01") }; summaries() } }
    fun summaries() = launchCommand {
        logs.forEach { (node, rows) ->
            frame(JSONObject().put("protocolVersion", 1).put("type", "SUMMARY")
                .put("nodeId", node).put("logId", "$session-$node")
                .put("firstSequence", rows.firstOrNull()?.id?.sequence ?: 1)
                .put("lastSequence", rows.lastOrNull()?.id?.sequence ?: JSONObject.NULL)
                .put("sdStatus", "ready").put("sensorStatus", "ok").toString())
        }
    }

    fun send(command: String): Boolean {
        launchCommand {
            val json = JSONObject(command)
            when (json.getString("type")) {
                "HELLO" -> summaries()
                "ACK" -> acknowledgements++
                "HISTORY_REQUEST" -> {
                    val rows = logs[json.getString("nodeId")] ?: return@launchCommand
                    val requested = rows.filter { it.id.logId == json.getString("logId") &&
                        it.id.sequence in json.getLong("fromSequence")..json.getLong("toSequence") }.take(100)
                    requested.forEach { frame(JSONObject(RecordMessageCodec.encode(it)).put("type", "HISTORY_RECORD").toString()) }
                    frame(JSONObject().put("protocolVersion", 1).put("type", "HISTORY_END")
                        .put("nodeId", json.getString("nodeId")).put("logId", json.getString("logId"))
                        .put("fromSequence", json.getLong("fromSequence")).put("toSequence", json.getLong("toSequence")).toString())
                }
            }
        }
        return true
    }

    private fun append(node: String): SensorRecord {
        val rows = logs.getValue(node)
        val sequence = (rows.lastOrNull()?.id?.sequence ?: 0) + 1
        val record = source.sample(sequence, session).copy(id = RecordId(node, "$session-$node", sequence))
        rows += record
        if (rows.size > 2_000) rows.removeAt(0)
        return record
    }
    private suspend fun frame(text: String) = sendLock.withLock {
        // 20-byte pieces also split multibyte values safely because the wire payload uses Base64.
        WireFrame.encode(text).toList().chunked(20).forEach { emit(it.toByteArray()); delay(1) }
    }
    private fun launchCommand(block: suspend () -> Unit): Job {
        commands.removeAll { it.isCompleted }
        return scope.launch { block() }.also { commands += it }
    }
}
