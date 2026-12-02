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

private fun Double.clean(): String = if (this == toLong().toDouble()) toLong().toString() else toString()

data class Diagnostic(val atMs: Long, val text: String)
data class RelayStatus(
    val nodeId: String, val applied: Boolean?, val pending: Boolean = false,
    val loadDetected: Boolean? = null, val detail: String? = null,
    val safetyLimits: String? = null,
    val autoSupported: Boolean = false, val autoActive: Boolean = false,
)
data class SemState(
    val loading: Boolean = true,
    val nodes: List<String> = emptyList(), val selectedNode: String? = null,
    val recent: List<SavedReading> = emptyList(), val savedCount: Int = 0,
    val liveLatest: SavedReading? = null, val latest: SavedReading? = null,
    val latestEnergy: SavedReading? = null,
    val liveFresh: Boolean = false, val historyMetric: String? = null,
    val page: Int = 0, val duplicates: Int = 0, val rejected: Int = 0,
    val recovered: Int = 0,
    val message: String = "Loading saved readings…",
    val recovery: String = "Waiting for a log summary",
    val summaries: Map<Pair<String, String>, LogSummary> = emptyMap(),
    val chartDayStartMs: Long? = null, val firstReadingAtMs: Long? = null,
    val chartReadings: List<SavedReading> = emptyList(), val chartLoading: Boolean = false,
    val relay: RelayStatus? = null,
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
    private val historyGaps = mutableMapOf<Pair<String, String>, MutableSet<Long>>()
    private var recoveryTimer: Job? = null
    private val refreshRequests = Channel<Unit>(Channel.CONFLATED)
    private var refreshRevision = 0L
    private var chartRefreshedAt = -10_000L
    private var chartDirty = false
    private var deferredChartRefresh: Job? = null
    private var liveAt = -10_000L
    private var frameTicker: Job? = null
    private val liveByNode = mutableMapOf<String, SavedReading>()
    private var relaySession: String? = null
    private var relayCommand = 0L
    private var relayTimeout: Job? = null
    private var relayQueryPending = false
    private data class LoadCheck(
        val logId: String, val offWatts: Double, val onWatts: Double,
        var lastSequence: Long, var previous: Boolean? = null,
    )
    private var loadCheck: LoadCheck? = null
    private var loadExpiry: Job? = null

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
        sessionScope.launch {
            for (request in refreshRequests) {
                refreshFromStorage()
                delay(500)
            }
        }
        refresh()
    }

    fun selectNode(nodeId: String?) {
        refreshRevision++
        chartRefreshedAt = -10_000L
        val live = if (nodeId == null) liveByNode.values.maxByOrNull { row -> row.savedAtMs } else liveByNode[nodeId]
        mutableState.update { it.copy(selectedNode = nodeId, page = 0, latest = null, chartDayStartMs = null,
            chartReadings = emptyList(), liveLatest = live, liveFresh = live != null && SystemClock.elapsedRealtime() - liveAt < 5000) }
        refresh()
    }
    fun selectChartDay(dayStartMs: Long) {
        refreshRevision++
        chartRefreshedAt = -10_000L
        mutableState.update { it.copy(chartDayStartMs = dayStartMs, chartLoading = true) }
        refresh()
    }

    fun selectHistoryMetric(metric: String?) {
        if (state.value.historyMetric == metric && state.value.page == 0) return
        refreshRevision++
        mutableState.update { it.copy(historyMetric = metric, page = 0, recent = emptyList(), savedCount = 0, loading = true) }
        refresh()
    }

    fun switchRelay(on: Boolean, auto: Boolean = false) {
        val before = state.value
        val relay = before.relay ?: return
        val session = relaySession ?: return
        if (!before.ble.ready || relay.pending || (on && relay.applied != false) || (auto && !relay.autoSupported) ||
            (before.selectedNode != null && relay.nodeId != before.selectedNode)) return
        val id = ++relayCommand
        val epoch = generation
        clearLoad()
        mutableState.update { it.copy(relay = relay.copy(pending = true, loadDetected = null, detail = null)) }
        relayTimeout?.cancel()
        val sent = ble.send(RecoveryProtocol.relaySet(relay.nodeId, session, id, on, auto), requireIdle = true) {
            // The end of the frame has reached GATT. Start waiting for the
            // application reply only now, and never send the command again.
            if (generation == epoch && relayCommand == id && state.value.relay?.pending == true) {
                relayTimeout = sessionScope.launch {
                    delay(5_000)
                    mutableState.update { it.copy(relay = relay.copy(applied = null, loadDetected = null)) }
                    refreshRelay()
                }
            }
        }
        if (!sent && generation == epoch) {
            mutableState.update { it.copy(relay = relay.copy(loadDetected = null, detail = "Bluetooth is busy. Tap again in a moment.")) }
        }
    }

    fun refreshRelay() {
        val relay = state.value.relay ?: return
        if (!state.value.ble.ready || relay.pending) return
        relayQueryPending = send(RecoveryProtocol.relayQuery(relay.nodeId))
    }

    private fun clearLoad() {
        loadExpiry?.cancel()
        loadCheck?.previous = null
        mutableState.update { it.copy(relay = it.relay?.copy(loadDetected = null)) }
    }

    private fun checkLiveLoad(record: SensorRecord) {
        val relay = state.value.relay ?: return
        val check = loadCheck ?: return
        if (relay.pending || relay.applied == null || record.id.nodeId != relay.nodeId ||
            record.id.logId != check.logId || record.id.sequence <= check.lastSequence) return
        val consecutive = record.id.sequence == check.lastSequence + 1
        check.lastSequence = record.id.sequence
        val watts = record.metrics.firstOrNull { it.quantity == "active_power" && it.unit == "W" }?.value
        val detected = when {
            watts == null -> null
            watts >= check.onWatts -> true
            watts <= check.offWatts -> false
            else -> null
        }
        val confirmed = detected.takeIf { consecutive && it == check.previous }
        check.previous = detected
        mutableState.update { it.copy(relay = relay.copy(loadDetected = confirmed)) }
        loadExpiry?.cancel()
        loadExpiry = sessionScope.launch {
            delay(4_000)
            clearLoad()
        }
    }
    fun nextPage(delta: Int) {
        refreshRevision++
        mutableState.update { it.copy(page = (it.page + delta).coerceAtLeast(0), loading = true) }
        refresh()
    }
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
        attempts.clear(); blocked.clear(); historyGaps.clear(); pending = null; recoveryTimer?.cancel()
        if (!send(RecoveryProtocol.hello())) mutableState.update { it.copy(recovery = "Connect to a node first") }
    }

    fun export(uri: Uri) {
        val snapshot = state.value
        sessionScope.launch {
            try {
                val output = application.contentResolver.openOutputStream(uri, "wt") ?: error("No document output")
                repository.exportCsv(output, snapshot.selectedNode, RecordOrigin.HARDWARE, snapshot.historyMetric)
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
                repository.exportXlsx(output, snapshot.selectedNode, RecordOrigin.HARDWARE, snapshot.historyMetric)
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
            if (state.value.liveFresh && SystemClock.elapsedRealtime() - liveAt >= 5000)
                mutableState.update { it.copy(liveFresh = false) }
        } }
    }

    private suspend fun receive(input: Incoming) {
        val json = JSONObject(input.text)
        when (val type = json.optString("type", "LIVE_RECORD")) {
            "RELAY_STATE" -> {
                if (input.generation != generation) return
                require(json.get("protocolVersion") == 1)
                val node = json.getString("nodeId")
                val session = json.getString("session")
                val id = json.getLong("commandId")
                val applied = json.get("applied") as? Boolean ?: error("Invalid relay state")
                val trip = json.optString("safetyTrip").takeIf { it.isNotBlank() }
                val limits = if (json.has("safeMinVoltage")) {
                    "Safety: ${json.getDouble("safeMinVoltage").clean()}–${json.getDouble("safeMaxVoltage").clean()} V · " +
                        "${json.getDouble("safeMinFrequency").clean()}–${json.getDouble("safeMaxFrequency").clean()} Hz · " +
                        "≤${json.getDouble("safeMaxCurrent").clean()} A · ≤${json.getDouble("safeMaxPower").clean()} W"
                } else null
                require(node.isNotBlank() && node.length <= 128 && session.matches(Regex("[0-9a-f]{16}")))
                val relay = state.value.relay
                if (relaySession != null && (relaySession != session || relay?.nodeId != node)) return
                val automaticOff = !applied && trip != null
                if (id == 0L && relay != null && (relay.pending ||
                    (!relayQueryPending && !automaticOff && !relay.autoActive))) return
                if (id != 0L && (relay?.pending != true || id != relayCommand)) return
                relayTimeout?.cancel()
                clearLoad()
                relayQueryPending = false
                relaySession = session
                val off = json.optDouble("loadOffWatts")
                val on = json.optDouble("loadOnWatts")
                val afterSequence = json.optLong("afterSequence", -1)
                loadCheck = if (off.isFinite() && on.isFinite() && off >= 0 && on > off && afterSequence >= 0)
                    LoadCheck(json.getString("logId"), off, on, afterSequence) else null
                mutableState.update { it.copy(relay = RelayStatus(node, applied,
                    autoSupported = json.optBoolean("autoSupported"), autoActive = json.optBoolean("autoActive"),
                    detail = trip?.let { reason -> "Safety trip: ${reason.replace('-', ' ')}" }, safetyLimits = limits)) }
            }
            "SUMMARY" -> {
                val summary = RecoveryProtocol.summary(json)
                if (input.generation != generation) return
                if ((summary.sdStatus != "ready" || summary.sensorStatus == "error") &&
                    summary.logId == loadCheck?.logId) clearLoad()
                mutableState.update {
                    val preceding = if (summary.profile == "energy" && summary.logId != "sd-unavailable")
                        it.summaries - (summary.nodeId to "sd-unavailable") else it.summaries
                    it.copy(summaries = preceding + ((summary.nodeId to summary.logId) to summary))
                }
                if (!summary.historyReadable && pending?.first?.let { it.nodeId == summary.nodeId && it.logId == summary.logId } == true) {
                    pending = null; recoveryTimer?.cancel()
                }
                note("${summary.nodeId}: SD ${summary.sdStatus}, sensor ${summary.sensorStatus} (device report)")
                recoverNext()
            }
            "HISTORY_GAP" -> {
                require(json.getInt("protocolVersion") == 1)
                val current = pending ?: return
                val key = json.getString("nodeId") to json.getString("logId")
                val sequence = json.getLong("sequence")
                if (key == (current.first.nodeId to current.first.logId) && sequence in current.second.first..current.second.last) {
                    historyGaps.getOrPut(key, ::mutableSetOf).add(sequence)
                    note("SD record $sequence could not be read. Recovering the remaining records.")
                    armRecoveryTimeout(generation)
                }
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
                        if (type == "LIVE_RECORD") {
                            checkLiveLoad(record)
                            updateLive(record.id, input.generation)
                        }
                        if (input.generation != generation) return
                        if (type == "HISTORY_RECORD") mutableState.update { it.copy(recovered = it.recovered + 1) }
                        mutableState.update { it.copy(message = "Sensor record saved on this phone") }
                        chartDirty = true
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
            if (!summary.historyReadable || summary.lastSequence == null) continue
            val logKey = summary.nodeId to summary.logId
            if (logKey in blocked) continue
            val range = repository.missing(summary, RecordOrigin.HARDWARE, historyGaps[logKey]?.toSet().orEmpty()).firstOrNull() ?: continue
            if (epoch != generation || pending != null) return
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
            historyGaps.isNotEmpty() -> "${historyGaps.values.sumOf { gaps -> gaps.size }} SD records could not be read. Remaining available history recovered."
            it.summaries.values.any { summary -> summary.sdStatus != "ready" } -> "SD fault reported. Recovery checked available records."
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
        val advanced = summary.copy(lastSequence = maxOf(summary.lastSequence ?: id.sequence, id.sequence), historyReadable = true)
        mutableState.update { it.copy(summaries = it.summaries + ((id.nodeId to id.logId) to advanced)) }
        recoverNext()
    }
    private suspend fun updateLive(id: RecordId, epoch: Long) {
        val saved = repository.find(id) ?: return
        if (epoch != generation) return
        val old = liveByNode[id.nodeId]
        if (old == null || old.record.id.logId != id.logId || old.record.id.sequence <= id.sequence) {
            liveByNode[id.nodeId] = saved
            liveAt = SystemClock.elapsedRealtime()
            if (state.value.selectedNode == null || state.value.selectedNode == id.nodeId)
                mutableState.update { it.copy(liveLatest = saved, liveFresh = true) }
        }
    }
    private fun resetSession() {
        generation++; assembler.reset(); recoveryTimer?.cancel(); pending = null; attempts.clear(); blocked.clear(); historyGaps.clear()
        liveByNode.clear()
        relayTimeout?.cancel()
        loadExpiry?.cancel()
        loadCheck = null
        relaySession = null
        relayCommand = 0
        relayQueryPending = false
        mutableState.update { it.copy(summaries = emptyMap(), liveLatest = null, liveFresh = false, relay = null, recovery = "Waiting for a log summary") }
    }
    private fun reject(reason: String) {
        mutableState.update { it.copy(rejected = it.rejected + 1, message = "Message rejected — incomplete or invalid data") }
        note(reason)
    }
    private fun note(text: String) { mutableState.update { it.copy(diagnostics = (listOf(Diagnostic(System.currentTimeMillis(), text)) + it.diagnostics).take(100)) } }
    private fun refresh() { refreshRequests.trySend(Unit) }

    private suspend fun refreshFromStorage() {
        val revision = refreshRevision
        val before = state.value
        try {
                val origin = RecordOrigin.HARDWARE
                val snapshot = repository.snapshot(before.selectedNode, origin, 50, before.page * 50, before.historyMetric)
                val latest = if (before.historyMetric == null && before.page == 0) snapshot.recent.firstOrNull()
                    else repository.snapshot(before.selectedNode, origin, 1).recent.firstOrNull()
                val energy = repository.snapshot(before.selectedNode, origin, 1, 0, "voltage").recent.firstOrNull()
                val now = SystemClock.elapsedRealtime()
                val shouldRefreshChart = now - chartRefreshedAt >= 10_000
                val nodes = if (shouldRefreshChart) repository.nodes(origin) else before.nodes
                val first = if (shouldRefreshChart) repository.firstSavedAt(before.selectedNode, origin) else before.firstReadingAtMs
                val dayStart = before.chartDayStartMs ?: startOfDay(System.currentTimeMillis())
                if (revision != refreshRevision) return
                mutableState.update { it.copy(loading = false, recent = snapshot.recent, savedCount = snapshot.count,
                    nodes = nodes, latest = latest, latestEnergy = energy,
                    firstReadingAtMs = first, chartDayStartMs = dayStart) }
                if (shouldRefreshChart) {
                    deferredChartRefresh?.cancel()
                    chartDirty = false
                    val end = Calendar.getInstance().apply { timeInMillis = dayStart; add(Calendar.DATE, 1) }.timeInMillis
                    val chart = repository.chartDay(before.selectedNode, origin, dayStart, end)
                    if (revision == refreshRevision) {
                        chartRefreshedAt = now
                        mutableState.update { it.copy(chartReadings = chart, chartLoading = false) }
                    }
                } else if (chartDirty && deferredChartRefresh?.isActive != true) {
                    // Replay can finish before the next refresh interval. Publish
                    // its final chart even if no new live messages arrive.
                    deferredChartRefresh = sessionScope.launch {
                        delay((chartRefreshedAt + 10_000 - SystemClock.elapsedRealtime()).coerceAtLeast(0))
                        refresh()
                    }
                }
        } catch (error: CancellationException) { throw error }
        catch (_: Exception) {
            if (revision == refreshRevision) {
                mutableState.update { it.copy(loading = false, chartLoading = false, message = "Could not load phone storage. Close and reopen SEM to retry.") }
                note("Storage read failed")
            }
        }
    }

    private fun startOfDay(value: Long): Long = Calendar.getInstance().apply {
        timeInMillis = value; set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
    }.timeInMillis

}
