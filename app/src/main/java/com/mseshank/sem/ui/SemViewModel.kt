package com.mseshank.sem.ui

import android.app.Application
import android.net.Uri
import android.os.SystemClock
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.mseshank.sem.data.ble.BleState
import com.mseshank.sem.data.ble.BleTransport
import com.mseshank.sem.data.local.LocalReadingRepository
import com.mseshank.sem.data.local.SavedReading
import com.mseshank.sem.data.simulated.SimulatedPeripheral
import com.mseshank.sem.domain.model.*
import com.mseshank.sem.domain.repository.*
import com.mseshank.sem.protocol.*
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.*
import org.json.JSONObject

data class Diagnostic(val atMs: Long, val text: String)
data class SemState(
    val running: Boolean = false, val loading: Boolean = true,
    val origin: RecordOrigin = RecordOrigin.SIMULATION,
    val nodes: List<String> = emptyList(), val selectedNode: String? = null,
    val recent: List<SavedReading> = emptyList(), val savedCount: Int = 0,
    val liveLatest: SavedReading? = null, val latest: SavedReading? = null,
    val page: Int = 0, val duplicates: Int = 0, val rejected: Int = 0,
    val recovered: Int = 0, val hasDemoMessage: Boolean = false,
    val message: String = "Loading saved readings…",
    val recovery: String = "Waiting for a log summary",
    val summaries: Map<Pair<String, String>, LogSummary> = emptyMap(),
    val ble: BleState = BleState(), val diagnostics: List<Diagnostic> = emptyList(),
)

/** UI state orchestrates replaceable transports; all accepted records share one receiver/store. */
class SemViewModel(application: Application) : AndroidViewModel(application) {
    private val repository = LocalReadingRepository(application)
    private val receiver = RecordReceiver(repository)
    private val mutableState = MutableStateFlow(SemState())
    val state = mutableState.asStateFlow()
    private val ble = BleTransport(application)
    private val assembler = FrameAssembler()
    private var generation = 0L
    private data class Incoming(val generation: Long, val origin: RecordOrigin, val text: String)
    private val incoming = Channel<Incoming>(128)
    private val simulator = SimulatedPeripheral(viewModelScope) { bytes -> if (state.value.origin == RecordOrigin.SIMULATION) acceptBytes(bytes) }
    private var pending: Pair<LogSummary, SequenceRange>? = null
    private val attempts = mutableMapOf<Triple<String, String, SequenceRange>, Int>()
    private val blocked = mutableSetOf<Pair<String, String>>()
    private var recoveryTimer: Job? = null
    private var refreshToken = 0L
    private var isForeground = true
    private var frameTicker: Job? = null
    private val liveByNode = mutableMapOf<String, SavedReading>()

    init {
        ble.onBytes = { if (state.value.origin == RecordOrigin.HARDWARE) acceptBytes(it) }
        ble.onReset = { if (state.value.origin == RecordOrigin.HARDWARE) resetSession() }
        ble.onReady = { send(RecoveryProtocol.hello()); note("Connected; requested SD log summary") }
        viewModelScope.launch { ble.state.collect { info ->
            val old = state.value.ble
            mutableState.update { it.copy(ble = info) }
            if (old.phase != info.phase && state.value.origin == RecordOrigin.HARDWARE) note("${info.phase}: ${info.detail}")
        } }
        viewModelScope.launch { for (message in incoming) {
            if (message.generation != generation || message.origin != state.value.origin) continue
            try { receive(message) }
            catch (error: CancellationException) { throw error }
            catch (error: Exception) { reject("Invalid message: ${error.message?.take(120) ?: "unknown fields"}") }
        } }
        startFrameTicker()
        refresh("Saved readings restored from this phone")
    }

    fun changeMode(origin: RecordOrigin) {
        if (state.value.origin == origin) return
        simulator.stop(); ble.disconnect(); resetSession(); liveByNode.clear()
        mutableState.update { it.copy(origin = origin, running = false, selectedNode = null, page = 0,
            recent = emptyList(), savedCount = 0, liveLatest = null, latest = null, hasDemoMessage = false, summaries = emptyMap(),
            message = if (origin == RecordOrigin.SIMULATION) "Simulation selected" else "Choose Scan to find a SEM node") }
        refresh(); note("Data source changed to ${origin.name.lowercase()}")
    }
    fun selectNode(nodeId: String?) {
        mutableState.update { it.copy(selectedNode = nodeId, page = 0, liveLatest = if (nodeId == null) liveByNode.values.maxByOrNull { row -> row.savedAtMs } else liveByNode[nodeId]) }
        refresh()
    }
    fun nextPage(delta: Int) { mutableState.update { it.copy(page = (it.page + delta).coerceAtLeast(0)) }; refresh() }
    fun scan() { if (state.value.origin == RecordOrigin.HARDWARE) ble.scan() }
    fun connect(address: String) { if (state.value.origin == RecordOrigin.HARDWARE) ble.connect(address) }
    fun disconnect() { ble.disconnect() }
    fun permissionDenied() { note("Bluetooth access was denied. Use phone app settings to grant access if needed."); mutableState.update { it.copy(message = "Bluetooth permission is needed to scan. Demo and saved history still work.") } }

    fun toggleDemo() {
        if (state.value.origin != RecordOrigin.SIMULATION) return
        if (state.value.running) { simulator.stop(); assembler.reset(); mutableState.update { it.copy(running = false) } }
        else { mutableState.update { it.copy(running = true, hasDemoMessage = true) }; simulator.start() }
    }
    fun resendLast() { simulator.resendLast() }
    fun sendIncomplete() { simulator.incomplete() }
    fun sendCorrupt() { simulator.corrupt() }
    fun simulateGap() { simulator.gap(); note("Simulated 3 missed samples; asking virtual log to recover them") }
    fun recover() {
        attempts.clear(); blocked.clear(); pending = null; recoveryTimer?.cancel()
        if (!send(RecoveryProtocol.hello())) mutableState.update { it.copy(recovery = "Connect to a node first") }
    }

    fun foreground(value: Boolean) {
        isForeground = value
        if (!value) {
            simulator.stop(); frameTicker?.cancel(); mutableState.update { it.copy(running = false) }; resetSession()
        } else startFrameTicker()
        ble.setForeground(value)
    }

    fun export(uri: Uri) {
        val snapshot = state.value
        viewModelScope.launch {
            try {
                val output = getApplication<Application>().contentResolver.openOutputStream(uri, "wt") ?: error("No document output")
                repository.exportCsv(output, snapshot.selectedNode, snapshot.origin)
                mutableState.update { it.copy(message = "CSV exported") }; note("CSV exported for selected source/node")
            } catch (error: CancellationException) { throw error }
            catch (error: Exception) { mutableState.update { it.copy(message = "Export failed. Choose a writable document location and retry.") }; note("Export failed") }
        }
    }

    private fun acceptBytes(bytes: ByteArray) {
        assembler.feed(bytes, SystemClock.elapsedRealtime()).forEach { event ->
            when (event) {
                is FrameEvent.Rejected -> reject(event.reason)
                is FrameEvent.Message -> if (incoming.trySend(Incoming(generation, state.value.origin, event.text)).isFailure) {
                    reject("Receiver queue full. Reconnect or request recovery; this record was not acknowledged.")
                }
            }
        }
    }
    private fun startFrameTicker() {
        if (frameTicker?.isActive == true) return
        frameTicker = viewModelScope.launch { while (isActive) {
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
                note("${summary.nodeId}: SD ${summary.sdStatus}, sensor ${summary.sensorStatus}${if (input.origin == RecordOrigin.SIMULATION) " (simulated)" else " (device report)"}")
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
                val record = RecordMessageCodec.decode(input.text, input.origin)
                val result = receiver.receive(input.text, input.origin)
                if (input.generation != generation) return // Saved during a disconnect; later replay will deduplicate.
                when (result) {
                    ReceiveResult.Saved -> {
                        if (type == "LIVE_RECORD") updateLive(record.id, input.generation)
                        if (input.generation != generation) return
                        if (type == "HISTORY_RECORD") mutableState.update { it.copy(recovered = it.recovered + 1) }
                        mutableState.update { it.copy(message = "${if (input.origin == RecordOrigin.SIMULATION) "Simulated" else "Hardware"} record received and saved") }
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
        if (pending != null || !isForeground) return
        val epoch = generation
        for (summary in state.value.summaries.values) {
            if (summary.sdStatus != "ready" || summary.lastSequence == null) continue
            val logKey = summary.nodeId to summary.logId
            if (logKey in blocked) continue
            val range = repository.missing(summary, state.value.origin).firstOrNull() ?: continue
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
        recoveryTimer = viewModelScope.launch {
            delay(12_000)
            if (epoch == generation) { pending = null; note("History request timed out; retrying missing records"); recoverNext() }
        }
    }

    private fun send(message: String): Boolean = if (state.value.origin == RecordOrigin.SIMULATION) simulator.send(message) else ble.send(message)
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
        viewModelScope.launch {
            try {
                val snapshot = repository.snapshot(before.selectedNode, before.origin, 50, before.page * 50)
                val nodes = repository.nodes(before.origin)
                if (token != refreshToken || before.origin != state.value.origin || before.selectedNode != state.value.selectedNode) return@launch
                mutableState.update { it.copy(loading = false, recent = snapshot.recent, savedCount = snapshot.count, nodes = nodes,
                    latest = if (before.page == 0) snapshot.recent.firstOrNull() else it.latest, message = message ?: it.message) }
            } catch (error: CancellationException) { throw error }
            catch (error: Exception) { mutableState.update { it.copy(loading = false, message = "Could not load phone storage. Close and reopen SEM to retry.") }; note("Storage read failed") }
        }
    }
    override fun onCleared() {
        viewModelScope.cancel()
        simulator.stop(); ble.close(); incoming.close()
        // Closing waits for active database work; all data access uses this ViewModel's single store.
        repository.close(); super.onCleared()
    }
}
