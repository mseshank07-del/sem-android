package com.mseshank.sem.protocol

import com.mseshank.sem.domain.model.RecordId
import org.json.JSONObject

data class SequenceRange(val first: Long, val last: Long)
data class LogSummary(
    val nodeId: String, val logId: String, val firstSequence: Long,
    val lastSequence: Long?, val sdStatus: String, val sensorStatus: String,
    val profile: String? = null,
    val historyReadable: Boolean = sdStatus == "ready",
)

/** Finds holes, not just 'highest sequence + 1'; bounded requests prevent starving live data. */
object MissingRanges {
    fun find(present: Sequence<Long>, first: Long, last: Long, budget: Int = 50): List<SequenceRange> {
        require(first >= 0 && last >= first && budget in 1..100)
        var next = first
        var remaining = budget.toLong()
        var complete = false
        val ranges = mutableListOf<SequenceRange>()
        fun gap(end: Long) {
            val span = minOf(end - next, remaining - 1)
            val stop = next + span
            ranges += SequenceRange(next, stop)
            remaining -= span + 1
            if (stop == Long.MAX_VALUE) complete = true else next = stop + 1
        }
        for (sequence in present) {
            if (sequence < next) continue
            if (sequence > last || remaining == 0L || complete) break
            if (sequence > next) gap(sequence - 1)
            if (remaining == 0L) break
            if (sequence == Long.MAX_VALUE) { complete = true; break }
            next = sequence + 1
        }
        if (!complete && remaining > 0 && next <= last) gap(last)
        return ranges
    }
}

object RecoveryProtocol {
    fun summary(json: JSONObject): LogSummary {
        require(json.get("protocolVersion") == 1 && json.getString("type") == "SUMMARY")
        fun text(key: String): String = (json.get(key) as? String ?: error("$key must be text")).also {
            require(it.isNotBlank() && it.length <= 128)
        }
        fun number(key: String): Long {
            val value = json.get(key)
            require(value is Int || value is Long)
            return (value as Number).toLong().also { require(it >= 0) }
        }
        val first = number("firstSequence")
        require(json.has("lastSequence"))
        val last = if (json.isNull("lastSequence")) null else number("lastSequence")
        require(last == null || last >= first)
        val sd = text("sdStatus").also { require(it in listOf("ready", "missing", "error")) }
        val sensor = text("sensorStatus").also { require(it in listOf("ok", "error", "unknown")) }
        val profile = if (json.has("profile")) text("profile") else null
        val readable = if (json.has("historyReadable"))
            json.get("historyReadable") as? Boolean ?: error("historyReadable must be a boolean")
        else sd == "ready"
        return LogSummary(text("nodeId"), text("logId"), first, last, sd, sensor, profile, readable)
    }

    fun hello(): String = base("HELLO").put("phoneTimeMs", System.currentTimeMillis()).toString()
    fun relayQuery(node: String): String = base("GET_RELAY_STATE").put("nodeId", node).toString()
    fun relaySet(node: String, session: String, id: Long, on: Boolean, auto: Boolean = false): String =
        base("SET_RELAY").put("nodeId", node).put("session", session)
            .put("commandId", id).put("desired", on).apply { if (auto) put("auto", true) }.toString()
    fun request(summary: LogSummary, range: SequenceRange): String = base("HISTORY_REQUEST").apply {
        put("nodeId", summary.nodeId); put("logId", summary.logId)
        put("fromSequence", range.first); put("toSequence", range.last)
    }.toString()
    fun ack(id: RecordId): String = base("ACK").apply {
        put("nodeId", id.nodeId); put("logId", id.logId); put("sequence", id.sequence)
    }.toString()
    private fun base(type: String) = JSONObject().put("protocolVersion", 1).put("type", type)
}
