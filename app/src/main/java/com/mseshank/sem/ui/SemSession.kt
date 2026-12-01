package com.mseshank.sem.ui

import android.app.Application
import android.net.Uri
import android.os.SystemClock
import com.mseshank.sem.data.ble.BleState
import com.mseshank.sem.data.ble.BleTransport
import com.mseshank.sem.data.local.LocalReadingRepository
import com.mseshank.sem.data.local.SavedReading
import com.mseshank.sem.domain.model.*
import com.mseshank.sem.domain.repository.*
import com.mseshank.sem.protocol.*
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.*
import org.json.JSONObject
import java.util.Calendar

data class Diagnostic(val atMs: Long, val text: String)
data class SemState(
    val loading: Boolean = true,
    val nodes: List<String> = emptyList(), val selectedNode: String? = null,
    val recent: List<SavedReading> = emptyList(), val savedCount: Int = 0,
    val liveLatest: SavedReading? = null, val latest: SavedReading? = null,
    val page: Int = 0, val duplicates: Int = 0, val rejected: Int = 0,
    val recovered: Int = 0,
    val message: String = "Loading saved readings…",
    val recovery: String = "Waiting for a log summary",
    val summaries: Map<Pair<String, String>, LogSummary> = emptyMap(),
    val chartDayStartMs: Long? = null, val firstReadingAtMs: Long? = null,
    val chartReadings: List<SavedReading> = emptyList(), val chartLoading: Boolean = false,
    val ble: BleState = BleState(), val diagnostics: List<Diagnostic> = emptyList(),
)

/** Bluetooth session and locally saved hardware readings. */
class SemSession(private val application: Application) {
    private val sessionScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val repository = LocalReadingRepository(application)
    private val receiver = RecordReceiver(repository)
    private val mutableState = MutableStateFlow(SemState())
    val state = mutableState.asStateFlow()
    private val ble = BleTransport(application)
    val connectionState get() = ble.state
    private val assembler = FrameAssembler()
    private var generation = 0L
    private data class Incoming(val generation: Long, val text: String)
    private val incoming = Channel<Incoming>(128)
    private var pending: Pair<LogSummary, SequenceRange>? = null
    private val attempts = mutableMapOf<Triple<String, String, SequenceRange>, Int>()
    private val blocked = mutableSetOf<Pair<String, String>>()
    private var recoveryTimer: Job? = null
    private var refreshToken = 0L
    private var frameTicker: Job? = null
    private val liveByNode = mutableMapOf<String, SavedReading>()

    init {
        ble.onBytes = ::acceptBytes
        ble.onReset = ::resetSession
        ble.onReady = { send(RecoveryProtocol.hello()); note("Connected; requested SD log summary") }
        sessionScope.launch { ble.state.collect { info ->
            val old = state.value.ble
            mutableState.update { it.copy(ble = info) }
            if (info.ready) startFrameTicker() else frameTicker?.cancel()
            if (old.phase != info.phase) note("${info.phase}: ${info.detail}")
        } }
        sessionScope.launch { for (message in incoming) {
            if (message.generation != generation) continue
            try { receive(message) }
            catch (error: CancellationException) { throw error }
            catch (error: Exception) { reject("Invalid message: ${error.message?.take(120) ?: "unknown fields"}") }
        } }
        refresh("Saved readings restored from this phone")
    }

    fun selectNode(nodeId: String?) {
        mutableState.update { it.copy(selectedNode = nodeId, page = 0, chartDayStartMs = null, chartReadings = emptyList(), liveLatest = if (nodeId == null) liveByNode.values.maxByOrNull { row -> row.savedAtMs } else liveByNode[nodeId]) }
        refresh()
    }
    fun selectChartDay(dayStartMs: Long) {
        mutableState.update { it.copy(chartDayStartMs = dayStartMs, chartLoading = true) }
        refreshChartDay()
    }
    fun nextPage(delta: Int) { mutableState.update { it.copy(page = (it.page + delta).coerceAtLeast(0)) }; refresh() }
    fun scan() { ble.scan() }
    fun connect(address: String) { ble.connect(address) }
    fun disconnect() { ble.disconnect() }
    fun connectionStartFailed() {
        val message = "Could not start background collection. Open SEM and try connecting again."
        note(message)
        mutableState.update { it.copy(message = message) }
    }
    fun permissionDenied() {
        val message = "Allow Nearby devices in app settings to scan for a sensor."
        note(message)
        mutableState.update { it.copy(message = message) }
    }
    fun recover() {
        attempts.clear(); blocked.clear(); pending = null; recoveryTimer?.cancel()
        if (!send(RecoveryProtocol.hello())) mutableState.update { it.copy(recovery = "Connect to a node first") }
    }

    fun export(uri: Uri) {
        val snapshot = state.value
        sessionScope.launch {
            try {
                val output = application.contentResolver.openOutputStream(uri, "wt") ?: error("No document output")
                repository.exportCsv(output, snapshot.selectedNode, RecordOrigin.HARDWARE)
                mutableState.update { it.copy(message = "CSV exported") }; note("CSV exported for selected node filter")
            } catch (error: CancellationException) { throw error }
            catch (error: Exception) { mutableState.update { it.copy(message = "Export failed. Choose a writable document location and retry.") }; note("Export failed") }
        }
    }

    fun exportExcel(uri: Uri) {
        val snapshot = state.value
        sessionScope.launch {
            try {
                val output = application.contentResolver.openOutputStream(uri, "wt") ?: error("No document output")
                repository.exportXlsx(output, snapshot.selectedNode, RecordOrigin.HARDWARE)
                mutableState.update { it.copy(message = "Excel exported") }; note("Excel workbook exported for selected node filter")
            } catch (error: CancellationException) { throw error }
            catch (_: Exception) { mutableState.update { it.copy(message = "Export failed. Choose a writable document location and retry.") }; note("Excel export failed") }
        }
    }

    private fun acceptBytes(bytes: ByteArray) {
        assembler.feed(bytes, SystemClock.elapsedRealtime()).forEach { event ->
            when (event) {
                is FrameEvent.Rejected -> reject(event.reason)
                is FrameEvent.Message -> if (incoming.trySend(Incoming(generation, event.text)).isFailure) {
                    reject("Receiver queue full. Reconnect or request recovery; this record was not acknowledged.")
                }
            }
        }
    }
    private fun startFrameTicker() {
        if (frameTicker?.isActive == true) return
        frameTicker = sessionScope.launch { while (isActive) {
            delay(1_000); assembler.expire(SystemClock.elapsedRealtime())?.let { reject(it.reason) }
        } }
    }

    private suspend fun receive(input: Incoming) {
        val json = JSONObject(input.text)
        when (val type = json.optString("type", "LIVE_RECORD")) {
            "SUMMARY" -> {
                val summary = RecoveryProtocol.summary(json)
                if (input.generation != generation) return
                mutableState.update { it.copy(summaries = it.summaries + ((summary.nodeId to summary.logId) to summary)) }
                if (summary.sdStatus != "ready" && pending?.first?.let { it.nodeId == summary.nodeId && it.logId == summary.logId } == true) {
                    pending = null; recoveryTimer?.cancel()
                }
                note("${summary.nodeId}: SD ${summary.sdStatus}, sensor ${summary.sensorStatus} (device report)")
                recoverNext()
            }
            "HISTORY_END" -> {
                require(json.getInt("protocolVersion") == 1)
                val current = pending ?: return
                if (json.getString("nodeId") == current.first.nodeId && json.getString("logId") == current.first.logId &&
                    json.getLong("fromSequence") == current.second.first && json.getLong("toSequence") == current.second.last) {
                    pending = null; recoveryTimer?.cancel(); recoverNext()
                }
            }
            "LIVE_RECORD", "HISTORY_RECORD" -> {
                val record = RecordMessageCodec.decode(input.text, RecordOrigin.HARDWARE)
                val result = receiver.receive(input.text, RecordOrigin.HARDWARE)
                if (input.generation != generation) return // Saved during a disconnect; later replay will deduplicate.
                when (result) {
                    ReceiveResult.Saved -> {
                        if (type == "LIVE_RECORD") updateLive(record.id, input.generation)
                        if (input.generation != generation) return
                        if (type == "HISTORY_RECORD") mutableState.update { it.copy(recovered = it.recovered + 1) }
                        mutableState.update { it.copy(message = "Sensor record saved on this phone") }
                        refresh()
                        send(RecoveryProtocol.ack(record.id))
                        if (type == "HISTORY_RECORD") historyProgress(record.id)
                        if (type == "LIVE_RECORD") advanceSummary(record.id)
                    }
                    ReceiveResult.Duplicate -> {
                        if (type == "LIVE_RECORD") updateLive(record.id, input.generation)
                        if (input.generation != generation) return
                        mutableState.update { it.copy(duplicates = it.duplicates + 1, message = "Duplicate ignored — saved count unchanged") }
                        send(RecoveryProtocol.ack(record.id))
                        if (type == "HISTORY_RECORD") historyProgress(record.id)
                        if (type == "LIVE_RECORD") advanceSummary(record.id)
                    }
                    is ReceiveResult.Rejected -> reject(result.reason)
                    ReceiveResult.StorageFailed -> { note("Phone storage failed; no ACK sent"); mutableState.update { it.copy(message = "Phone storage failed — record was not saved") } }
                }
            }
            else -> reject("Unsupported message type: ${type.take(40)}")
        }
    }

    private suspend fun recoverNext() {
        if (pending != null || !state.value.ble.ready) return
        val epoch = generation
        for (summary in state.value.summaries.values) {
            if (summary.sdStatus != "ready" || summary.lastSequence == null) continue
            val logKey = summary.nodeId to summary.logId
            if (logKey in blocked) continue
            val range = repository.missing(summary, RecordOrigin.HARDWARE).firstOrNull() ?: continue
            if (epoch != generation) return
            val requestKey = Triple(summary.nodeId, summary.logId, range)
            val count = (attempts[requestKey] ?: 0) + 1
            if (count > 3) { blocked += logKey; note("Recovery stopped after 3 attempts for ${summary.nodeId}. Request recovery to retry."); continue }
            attempts[requestKey] = count
            pending = summary to range
            mutableState.update { it.copy(recovery = "Recovering ${summary.nodeId} records ${range.first}–${range.last}") }
            if (!send(RecoveryProtocol.request(summary, range))) { pending = null; mutableState.update { it.copy(recovery = "Disconnected; recovery will resume after connection") }; return }
            armRecoveryTimeout(epoch)
            return
        }
        if (epoch == generation) mutableState.update { it.copy(recovery = when {
            blocked.isNotEmpty() -> "Some history is missing. Tap Request recovery to retry."
            it.summaries.values.any { summary -> summary.sdStatus != "ready" } -> "SD unavailable on a node; recovery is paused for that log"
            else -> "Available SD history is up to date"
        }) }
    }

    private fun historyProgress(id: RecordId) {
        val request = pending ?: return
        if (request.first.nodeId == id.nodeId && request.first.logId == id.logId && id.sequence in request.second.first..request.second.last) armRecoveryTimeout(generation)
    }
    private fun armRecoveryTimeout(epoch: Long) {
        recoveryTimer?.cancel()
        recoveryTimer = sessionScope.launch {
            delay(12_000)
            if (epoch == generation) { pending = null; note("History request timed out; retrying missing records"); recoverNext() }
        }
    }

    private fun send(message: String): Boolean = ble.send(message)
    private suspend fun advanceSummary(id: RecordId) {
        val summary = state.value.summaries[id.nodeId to id.logId] ?: return
        val advanced = summary.copy(lastSequence = maxOf(summary.lastSequence ?: id.sequence, id.sequence))
        mutableState.update { it.copy(summaries = it.summaries + ((id.nodeId to id.logId) to advanced)) }
        recoverNext()
    }
    private suspend fun updateLive(id: RecordId, epoch: Long) {
        val saved = repository.find(id) ?: return
        if (epoch != generation) return
        val old = liveByNode[id.nodeId]
        if (old == null || old.record.id.logId != id.logId || old.record.id.sequence <= id.sequence) {
            liveByNode[id.nodeId] = saved
            if (state.value.selectedNode == null || state.value.selectedNode == id.nodeId) mutableState.update { it.copy(liveLatest = saved) }
        }
    }
    private fun resetSession() {
        generation++; assembler.reset(); recoveryTimer?.cancel(); pending = null; attempts.clear(); blocked.clear()
        liveByNode.clear()
        mutableState.update { it.copy(summaries = emptyMap(), liveLatest = null, recovery = "Waiting for a log summary") }
    }
    private fun reject(reason: String) {
        mutableState.update { it.copy(rejected = it.rejected + 1, message = "Message rejected — incomplete or invalid data") }
        note(reason)
    }
    private fun note(text: String) { mutableState.update { it.copy(diagnostics = (listOf(Diagnostic(System.currentTimeMillis(), text)) + it.diagnostics).take(100)) } }
    private fun refresh(message: String? = null) {
        val token = ++refreshToken
        val before = state.value
        sessionScope.launch {
            try {
                val snapshot = repository.snapshot(before.selectedNode, RecordOrigin.HARDWARE, 50, before.page * 50)
                val nodes = repository.nodes(RecordOrigin.HARDWARE)
                val first = repository.firstSavedAt(before.selectedNode, RecordOrigin.HARDWARE)
                val dayStart = before.chartDayStartMs ?: first?.let(::startOfDay)
                val chart = if (dayStart == null) emptyList() else repository.chartDay(before.selectedNode, RecordOrigin.HARDWARE, dayStart, dayStart + 86_400_000)
                if (token != refreshToken || before.selectedNode != state.value.selectedNode) return@launch
                mutableState.update { it.copy(loading = false, recent = snapshot.recent, savedCount = snapshot.count, nodes = nodes,
                    latest = if (before.page == 0) snapshot.recent.firstOrNull() else it.latest, message = message ?: it.message,
                    firstReadingAtMs = first, chartDayStartMs = dayStart, chartReadings = chart, chartLoading = false) }
            } catch (error: CancellationException) { throw error }
            catch (error: Exception) { mutableState.update { it.copy(loading = false, message = "Could not load phone storage. Close and reopen SEM to retry.") }; note("Storage read failed") }
        }
    }

    private fun refreshChartDay() {
        val token = ++refreshToken
        val before = state.value
        val dayStart = before.chartDayStartMs ?: return
        sessionScope.launch {
            try {
                val chart = repository.chartDay(before.selectedNode, RecordOrigin.HARDWARE, dayStart, dayStart + 86_400_000)
                if (token == refreshToken && before.selectedNode == state.value.selectedNode && dayStart == state.value.chartDayStartMs) {
                    mutableState.update { it.copy(chartReadings = chart, chartLoading = false) }
                }
            } catch (error: CancellationException) { throw error }
            catch (_: Exception) { mutableState.update { it.copy(chartReadings = emptyList(), chartLoading = false) } }
        }
    }

    private fun startOfDay(value: Long): Long = Calendar.getInstance().apply {
        timeInMillis = value; set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
    }.timeInMillis

}
