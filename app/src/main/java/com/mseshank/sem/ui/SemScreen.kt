package com.mseshank.sem.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.Settings
import android.app.DatePickerDialog
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.BackHandler
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mseshank.sem.BuildConfig
import com.mseshank.sem.CollectionService
import com.mseshank.sem.data.ble.BleTransport
import com.mseshank.sem.data.local.SavedReading
import com.mseshank.sem.domain.model.Metric
import java.text.DateFormat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Calendar
import java.util.Locale
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.abs
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Composable
fun SemScreen(model: SemSession) {
    val state by model.state.collectAsStateWithLifecycle()
    var tab by rememberSaveable { mutableIntStateOf(0) }
    var historyMetric by rememberSaveable { mutableStateOf<String?>(null) }
    LaunchedEffect(historyMetric) { model.selectHistoryMetric(historyMetric) }
    val backStack = remember { mutableStateListOf<Pair<Int, String?>>() }
    val pageScrolls = listOf(rememberScrollState(), rememberScrollState(), rememberScrollState(), rememberScrollState())
    val historyListState = rememberLazyListState()
    val context = LocalContext.current
    var pendingAddress by rememberSaveable { mutableStateOf<String?>(null) }
    var notificationPromptShown by rememberSaveable { mutableStateOf(false) }
    fun startCollection(address: String) {
        try {
            CollectionService.start(context, address)
        } catch (_: IllegalStateException) {
            model.connectionStartFailed()
        } catch (_: SecurityException) {
            model.connectionStartFailed()
        }
    }
    val notificationPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        pendingAddress?.let(::startCollection)
        pendingAddress = null
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { granted ->
        if (BleTransport.permissions().all { granted[it] == true }) model.scan() else model.permissionDenied()
    }
    val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/csv")) { uri -> uri?.let(model::export) }
    val exportExcel = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet")) { uri -> uri?.let(model::exportExcel) }
    fun scan() = permission.launch(BleTransport.permissions())
    fun selectTab(index: Int, metric: String? = null, addToHistory: Boolean = true) {
        if (index == tab && metric == historyMetric) return
        if (addToHistory) backStack += tab to historyMetric
        tab = index
        historyMetric = if (index == 2) metric else null
        model.selectHistoryMetric(historyMetric)
    }
    BackHandler(enabled = backStack.isNotEmpty()) {
        val destination = backStack.removeAt(backStack.lastIndex)
        selectTab(destination.first, destination.second, addToHistory = false)
    }
    val pageSwipe = Modifier.pointerInput(tab) {
        var distance = 0f
        detectHorizontalDragGestures(
            onDragStart = { distance = 0f },
            onHorizontalDrag = { change, amount -> if (!change.isConsumed) distance += amount },
            onDragEnd = {
                if (abs(distance) > 110f) {
                    val target = when {
                        tab == 0 -> 1
                        distance < 0 && tab < 3 -> tab + 1
                        distance > 0 && tab > 0 -> tab - 1
                        else -> tab
                    }
                    if (target != tab) selectTab(target)
                }
            },
        )
    }
    MaterialTheme(
        colorScheme = lightColorScheme(
            primary = Blue, onPrimary = Paper,
            background = Paper, surface = Paper, onSurface = Ink, onSurfaceVariant = Muted,
            outline = Border, surfaceVariant = Grouped,
        ),
    ) {
        Surface(Modifier.fillMaxSize(), color = Paper) {
            Column(Modifier.safeDrawingPadding().fillMaxSize()) {
                val pageModifier = Modifier.fillMaxWidth().weight(1f).then(pageSwipe)
                if (tab == 2) {
                    HistoryPage(state, model::selectNode, model::nextPage, pageModifier, historyListState, metricFilter = historyMetric, export = {
                        export.launch("SEM-SD-readings.csv")
                    }, onExportExcel = { exportExcel.launch("SEM-SD-readings.xlsx") })
                } else {
                    Column(
                        pageModifier.verticalScroll(pageScrolls[tab]).padding(horizontal = 16.dp, vertical = 18.dp),
                        verticalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        when (tab) {
                            0 -> DashboardPage(state, model::selectNode, ::scan, ::selectTab, model::selectChartDay,
                                { model.switchRelay(it) }, { model.switchRelay(false, auto = true) }, model::refreshRelay)
                            1 -> DevicesPage(
                                state, pendingAddress == null, ::scan, model::disconnect,
                                openSettings = { action ->
                                    val intent = Intent(action)
                                    if (action == Settings.ACTION_APPLICATION_DETAILS_SETTINGS) {
                                        intent.data = android.net.Uri.parse("package:${context.packageName}")
                                    }
                                    context.startActivity(intent)
                                },
                                connect = { address ->
                                    if (android.os.Build.VERSION.SDK_INT >= 33 && !notificationPromptShown &&
                                        context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
                                    ) {
                                        notificationPromptShown = true
                                        pendingAddress = address
                                        notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
                                    } else startCollection(address)
                                },
                            )
                            3 -> StatusPage(state, model::recover)
                        }
                    }
                }
                BottomTabs(tab) { index -> selectTab(index) }
            }
        }
    }
}

private val Paper = Color.White
private val Grouped = Color(0xffF2F2F7)
private val Ink = Color(0xff1C1C1E)
private val Muted = Color(0xff636368)
private val Blue = Color(0xff006BD6)
private val PaleBlue = Color(0xffEAF2FF)
private val Border = Color(0xffDEDEE5)
private val Amber = Color(0xffB76A00)
private val Green = Color(0xff248044)
private val PanelShape = RoundedCornerShape(12.dp)
private val PillShape = RoundedCornerShape(50)

@Composable
private fun PageHeading(title: String, subtitle: String? = null) {
    Text(title, fontWeight = FontWeight.Bold, fontSize = 28.sp, lineHeight = 34.sp, color = Ink)
    subtitle?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = Muted) }
}

@Composable
private fun PaperPanel(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Surface(modifier, shape = PanelShape, color = Grouped, contentColor = Ink) {
        Column(content = content)
    }
}

@Composable
private fun MainAction(label: String, enabled: Boolean = true, onClick: () -> Unit) {
    Button(
        onClick = onClick, enabled = enabled, shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
        colors = ButtonDefaults.buttonColors(containerColor = Blue, contentColor = Paper),
    ) { Text(label, fontWeight = FontWeight.SemiBold) }
}

private fun SavedReading.metric(quantity: String): Metric? =
    record.metrics.firstOrNull { it.quantity.equals(quantity, ignoreCase = true) }

private fun Metric.display(): String {
    return when (quantity) {
        "temperature" -> String.format(Locale.getDefault(), "%.1f%s", value, if (unit == "C") "°C" else unit)
        "current", "energy_total" -> String.format(Locale.getDefault(), "%.3f %s", value, unit)
        "power_factor" -> String.format(Locale.getDefault(), "%.2f", value)
        else -> String.format(Locale.getDefault(), "%.1f %s", value, unit)
    }
}

private val electricalMetrics = linkedMapOf(
    "voltage" to "Voltage", "current" to "Current", "frequency" to "Frequency",
    "active_power" to "Active power", "energy_total" to "Total energy", "power_factor" to "Power factor",
)
private fun timeLabel(value: Long): String = DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(value))

@Composable
private fun DashboardPage(
    state: SemState, onNode: (String?) -> Unit, scan: () -> Unit, onTab: (Int) -> Unit,
    onChartDay: (Long) -> Unit, onRelay: (Boolean) -> Unit, onAuto: () -> Unit, refreshRelay: () -> Unit,
) {
    val reading = state.liveLatest ?: state.latest
    val busy = state.ble.phase in listOf("Scanning", "Connecting", "Preparing", "Reconnecting")
    val electrical = state.summaries.values.firstOrNull {
        (it.profile == "energy" || it.logId.startsWith("sd-energy-")) &&
            (state.selectedNode == null || it.nodeId == state.selectedNode)
    }
    val energyReading = listOfNotNull(reading, state.latestEnergy).firstOrNull { row ->
        (electrical == null || row.record.id.nodeId == electrical.nodeId) &&
            row.record.metrics.any { it.quantity in electricalMetrics }
    }
    val context = LocalContext.current
    val dayStart = state.chartDayStartMs
    val dayLabel = dayStart?.let { SimpleDateFormat("dd MMM yyyy", Locale.getDefault()).format(Date(it)) } ?: "Choose date"
    fun openCalendar() {
        val selected = Calendar.getInstance().apply { timeInMillis = dayStart ?: System.currentTimeMillis() }
        DatePickerDialog(context, { _, year, month, day ->
            val chosen = Calendar.getInstance().apply { set(year, month, day, 0, 0, 0); set(Calendar.MILLISECOND, 0) }.timeInMillis
            onChartDay(chosen)
        }, selected.get(Calendar.YEAR), selected.get(Calendar.MONTH), selected.get(Calendar.DAY_OF_MONTH)).apply {
            datePicker.minDate = state.firstReadingAtMs ?: 0L
            datePicker.maxDate = System.currentTimeMillis()
        }.show()
    }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Dashboard", Modifier.weight(1f), fontSize = 28.sp, lineHeight = 34.sp, fontWeight = FontWeight.Bold)
            TextButton(onClick = ::openCalendar, enabled = state.firstReadingAtMs != null) { Text("Calendar") }
            ConnectionBadge(if (state.ble.ready) "Connected" else if (busy) state.ble.phase else "Offline", state.ble.ready)
        }
        Text("${reading?.record?.id?.nodeId ?: "SEM"} · $dayLabel · v${BuildConfig.VERSION_NAME}", color = Muted, style = MaterialTheme.typography.bodySmall)
    }
    val relay = state.relay?.takeIf { state.selectedNode == null || state.selectedNode == it.nodeId }
    val controlsReady = state.ble.ready && relay != null && !relay.pending
    var confirmRelayOn by remember(relay?.nodeId, controlsReady, relay?.applied) { mutableStateOf(false) }
    if (relay != null || electrical != null || energyReading != null) {
        PaperPanel(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Bulb relay", fontWeight = FontWeight.SemiBold)
                Text(when {
                    !state.ble.ready -> "Connect to an energy node to control the relay"
                    relay == null -> "Relay control unavailable on this connection"
                    relay.pending -> "Waiting for device confirmation"
                    relay.applied == true -> "Relay output ON"
                    relay.applied == false -> "Relay output OFF"
                    else -> "Relay output unknown"
                })
                if (relay != null && state.ble.ready) {
                    Text(when (relay.loadDetected) {
                        true -> "Measured load detected"
                        false -> "No measurable load"
                        null -> "Measured load unknown"
                    }, color = Muted, style = MaterialTheme.typography.bodySmall)
                    relay.detail?.let { Text(it, color = Muted, style = MaterialTheme.typography.bodySmall) }
                    relay.safetyLimits?.let { Text(it, color = Muted, style = MaterialTheme.typography.bodySmall) }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { confirmRelayOn = true }, enabled = controlsReady && relay?.applied == false) { Text("Turn on") }
                    OutlinedButton(onClick = { onRelay(false) }, enabled = controlsReady && (relay?.applied != false || relay.autoActive)) { Text("Turn off") }
                    OutlinedButton(onClick = onAuto, enabled = controlsReady && relay?.autoSupported == true && !relay.autoActive) {
                        Text(if (relay?.autoActive == true) "Auto on" else "Auto")
                    }
                }
                if (controlsReady && relay?.applied == null) {
                    TextButton(onClick = refreshRelay) { Text("Check relay") }
                }
            }
        }
    }
    if (confirmRelayOn) {
        AlertDialog(
            onDismissRequest = { confirmRelayOn = false },
            title = { Text("Turn on bulb?") },
            text = { Text("SEM will energize the relay output. Keep the supervised fixture enclosed. The ESP32 will switch OFF automatically if the meter fails or an electrical safety limit is crossed.") },
            confirmButton = { Button(onClick = { confirmRelayOn = false; onRelay(true) }) { Text("Turn on") } },
            dismissButton = { TextButton(onClick = { confirmRelayOn = false }) { Text("Cancel") } },
        )
    }
    if (electrical != null || energyReading != null) {
    }
    val meterNode = state.selectedNode ?: electrical?.nodeId ?: energyReading?.record?.id?.nodeId
    val liveMeter = state.liveLatest?.takeIf {
        state.ble.ready && state.liveFresh && it.record.id.nodeId == meterNode && it.metric("voltage") != null
    }
    val savedCounters = state.chartReadings
        .filter { it.record.id.nodeId == meterNode }
        .mapNotNull { row -> row.metric("energy_total")?.let { row.record.id to it.value } }
        .groupBy { it.first.logId }
        .values.singleOrNull()?.sortedBy { it.first.sequence }.orEmpty()
    val historyEnergy = if (savedCounters.size >= 2 &&
        savedCounters.zipWithNext().all { (first, next) -> next.second >= first.second }
    ) savedCounters.last().second - savedCounters.first().second else null
    val exampleRate = 8.0
    PaperPanel(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Live meter", fontWeight = FontWeight.SemiBold)
            if (liveMeter == null) Text("Waiting for live meter readings", color = Muted)
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                MeterGauge("Voltage", liveMeter?.metric("voltage"), 260.0, Modifier.weight(1f))
                MeterGauge("Current", liveMeter?.metric("current"), 1.0, Modifier.weight(1f))
            }
            Text("Total active power  ${liveMeter?.metric("active_power")?.display() ?: "—"}")
            HorizontalDivider(color = Border)
            Text("Estimated cost · $dayLabel", fontWeight = FontWeight.SemiBold)
            Text(if (state.chartLoading) "Loading meter history…"
                else if (historyEnergy == null) "Need two saved energy readings from the same meter log."
                else String.format(Locale.getDefault(), "%.3f kWh · ₹%.2f", historyEnergy, historyEnergy * exampleRate))
            Text("Example rate ₹8/kWh · covers recorded intervals and all loads measured by this meter.",
                color = Muted, style = MaterialTheme.typography.bodySmall)
        }
    }
    if (state.loading && reading == null) LinearProgressIndicator(Modifier.fillMaxWidth())
    PaperPanel(Modifier.fillMaxWidth()) {
        DashboardRow("Devices", "${state.nodes.size} saved") { onTab(1) }
    }
    MainAction(if (state.ble.ready) "View SD history" else "Scan for sensor", enabled = !busy) {
        if (state.ble.ready) onTab(2) else {
            onTab(1)
            scan()
        }
    }
    if (state.nodes.size > 1 || state.selectedNode != null) NodeSelector(state, onNode)
}

@Composable
private fun MeterGauge(label: String, metric: Metric?, maximum: Double, modifier: Modifier) {
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        Canvas(Modifier.fillMaxWidth().height(60.dp)) {
            val diameter = minOf(size.width, size.height * 2) - 8.dp.toPx()
            if (diameter <= 0) return@Canvas
            val origin = Offset((size.width - diameter) / 2, 4.dp.toPx())
            val arcSize = androidx.compose.ui.geometry.Size(diameter, diameter)
            val stroke = Stroke(6.dp.toPx())
            drawArc(Border, 180f, 180f, false, origin, arcSize, style = stroke)
            if (metric != null) {
                val sweep = (metric.value / maximum).coerceIn(0.0, 1.0).toFloat() * 180f
                drawArc(Blue, 180f, sweep, false, origin, arcSize, style = stroke)
            }
        }
        Text(metric?.display() ?: "—", fontWeight = FontWeight.SemiBold)
        Text(label, color = Muted)
    }
}

@Composable
private fun DemoBulbReport() {
    var expanded by remember { mutableStateOf(false) }
    PaperPanel(Modifier.fillMaxWidth()) {
        DashboardRow("48-hour bulb demo", if (expanded) "Hide" else "View") { expanded = !expanded }
        if (expanded) {
            val end = Calendar.getInstance().apply {
                set(Calendar.MINUTE, 0)
                set(Calendar.SECOND, 0)
                set(Calendar.MILLISECOND, 0)
            }.timeInMillis
            val hourMs = 3_600_000L
            val start = end - 48 * hourMs
            val sampleTimes = (0 until 48).map { start + it * hourMs }
            val voltage = List(48) { 226.0 + (it * 7 % 13) }
            val current = sampleTimes.map { time ->
                val hour = Calendar.getInstance().apply { timeInMillis = time }.get(Calendar.HOUR_OF_DAY)
                if (hour >= 18 || hour < 6) 0.045 else 0.0
            }
            val powerFactor = 0.90
            val watts = voltage.zip(current) { v, a -> v * a * powerFactor }
            val energyKWh = watts.sum() / 1000.0
            val rate = 8.0
            val period = SimpleDateFormat("dd MMM HH:mm", Locale.getDefault())
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Simulated readings · illustrative values", fontWeight = FontWeight.SemiBold)
                Text("${period.format(Date(start))} – ${period.format(Date(end))} · hourly")
                Text("Voltage · V")
                DemoHourlyChart(voltage, "Voltage", 224.0, 240.0)
                Text("Current · A")
                DemoHourlyChart(current, "Current", 0.0, 0.05)
                Text("Left: start · Middle: 24 hours · Right: end", style = MaterialTheme.typography.bodySmall)
                Text(String.format(Locale.getDefault(), "Average power while on: %.2f W", watts.sum() / current.count { it > 0.0 }))
                Text(String.format(Locale.getDefault(), "Energy: %.3f kWh (units) · Estimated cost: ₹%.2f", energyKWh, energyKWh * rate))
                Text("Uses V × A × 0.90 assumed power factor and ₹8/kWh example rate. Energy sums 48 one-hour intervals.",
                    style = MaterialTheme.typography.bodySmall, color = Muted)
            }
        }
    }
}

@Composable
private fun DemoHourlyChart(values: List<Double>, label: String, minimum: Double, maximum: Double) {
    Text("$maximum / $minimum", style = MaterialTheme.typography.bodySmall, color = Muted)
    Canvas(Modifier.fillMaxWidth().height(72.dp).semantics { contentDescription = "$label over 48 hours" }) {
        val path = Path()
        val step = size.width / values.size
        values.forEachIndexed { index, value ->
            val x = index * step
            val y = size.height - ((value - minimum) / (maximum - minimum)).toFloat() * size.height
            if (index == 0) path.moveTo(x, y) else path.lineTo(x, y)
            path.lineTo(x + step, y)
        }
        drawPath(path, Blue, style = Stroke(2.dp.toPx()))
    }
}

@Composable
private fun DashboardRow(label: String, value: String, onClick: () -> Unit) {
    Surface(onClick = onClick, color = Grouped, contentColor = Ink, modifier = Modifier.fillMaxWidth()) {
        Row(
            Modifier.heightIn(min = 50.dp).padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
            if (value.isNotEmpty()) Text(value, color = Muted, style = MaterialTheme.typography.bodyMedium)
            Text("›", fontSize = 20.sp, color = Muted)
        }
    }
}

@Composable
private fun ConnectionBadge(label: String, online: Boolean) {
    Surface(color = Grouped, shape = PillShape) {
        Row(Modifier.padding(horizontal = 10.dp, vertical = 5.dp), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            StatusDot(if (online) Green else Amber)
            Text(label, color = Muted, style = MaterialTheme.typography.labelMedium)
        }
    }
}

@Composable
private fun DevicesPage(
    state: SemState, canConnect: Boolean, scan: () -> Unit, disconnect: () -> Unit,
    openSettings: (String) -> Unit, connect: (String) -> Unit,
) {
    val busy = state.ble.phase in listOf("Connecting", "Preparing", "Reconnecting")
    val scanning = state.ble.phase == "Scanning"
    var scanSeconds by remember { mutableIntStateOf(10) }
    LaunchedEffect(scanning) {
        if (scanning) {
            scanSeconds = 10
            while (scanSeconds > 0) { delay(1_000); scanSeconds-- }
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        PageHeading("Devices", "Power your ESP32 nearby and close any other Bluetooth app using it.")
    }
    Surface(color = Grouped, contentColor = Ink, shape = PanelShape, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(18.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
            val ripple = rememberInfiniteTransition(label = "scan-ripple")
            val rippleProgress by ripple.animateFloat(0f, 1f, infiniteRepeatable(tween(1800, easing = LinearEasing)), label = "ripple-progress")
            Canvas(Modifier.size(88.dp).padding(4.dp)) {
                val ring = size.minDimension / 2
                if (scanning) {
                    listOf(0f, .33f, .66f).forEach { phase ->
                        val progress = (rippleProgress + phase).let { if (it > 1f) it - 1f else it }
                        drawCircle(Color(0xffB8B8C4).copy(alpha = (1f - progress) * .9f), ring * (.28f + .72f * progress), style = Stroke(1.5.dp.toPx()))
                    }
                } else listOf(.34f, .65f, .98f).forEach { drawCircle(Color(0xffB8B8C4), ring * it, style = Stroke(1.dp.toPx())) }
                drawCircle(if (state.ble.ready) Green else Blue, radius = 5.dp.toPx())
            }
            Text(
                when {
                    state.ble.ready -> "Sensor connected"
                    busy || scanning || state.ble.phase in listOf("Bluetooth off", "Permission needed", "Location off") -> state.ble.phase
                    else -> "No sensor connected"
                },
                fontWeight = FontWeight.SemiBold, fontSize = 17.sp,
            )
            Text(
                if (scanning) "Searching for $scanSeconds seconds…"
                else state.ble.detail,
                color = Muted, style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.Center,
            )
        }
    }
    MainAction("Scan for SEM nodes", enabled = !busy && !scanning && !state.ble.ready, onClick = scan)
    TextButton(onClick = disconnect, enabled = busy || scanning || state.ble.ready, modifier = Modifier.fillMaxWidth()) {
        Text("Disconnect")
    }
    PaperPanel(Modifier.fillMaxWidth()) {
        DashboardRow("Phone Bluetooth", "") { openSettings(Settings.ACTION_BLUETOOTH_SETTINGS) }
        HorizontalDivider(color = Border)
        DashboardRow("App permissions", "") { openSettings(Settings.ACTION_APPLICATION_DETAILS_SETTINGS) }
        if (android.os.Build.VERSION.SDK_INT < 31) {
            HorizontalDivider(color = Border)
            DashboardRow("Phone location", "") { openSettings(Settings.ACTION_LOCATION_SOURCE_SETTINGS) }
        }
    }
    if (state.ble.devices.isNotEmpty()) {
        SectionLabel("NEARBY SENSORS")
        PaperPanel(Modifier.fillMaxWidth()) {
            state.ble.devices.forEachIndexed { index, device ->
                if (index > 0) HorizontalDivider(color = Border)
                Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(device.name, fontWeight = FontWeight.SemiBold)
                        Text("${device.address} · ${device.rssi} dBm", color = Muted, style = MaterialTheme.typography.bodySmall)
                    }
                    TextButton(onClick = { connect(device.address) }, enabled = canConnect && !busy && !state.ble.ready) {
                        Text("Connect", Modifier.semantics { contentDescription = "Connect ${device.name}" })
                    }
                }
            }
        }
    }
    SectionLabel("SAVED NODES · ${state.nodes.size}")
    PaperPanel(Modifier.fillMaxWidth()) {
        if (state.nodes.isEmpty()) Text("No saved nodes yet.", Modifier.padding(16.dp), color = Muted)
        state.nodes.forEachIndexed { index, node ->
            if (index > 0) HorizontalDivider(color = Border)
            Row(Modifier.fillMaxWidth().padding(14.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                val connectedNodes = state.summaries.keys.map { it.first }.toSet()
                val live = state.ble.ready && (node in connectedNodes || state.liveLatest?.record?.id?.nodeId == node || (state.nodes.size == 1 && connectedNodes.isEmpty()))

                Text(node, Modifier.weight(1f), fontWeight = FontWeight.SemiBold)
                ConnectionBadge(if (live) "Live" else "Offline", live)
            }
        }
    }
    if (state.message.startsWith("Could not") || state.message.startsWith("Allow")) {
        Text(state.message, style = MaterialTheme.typography.bodySmall, color = Muted)
    }
}

@Composable
private fun HistoryPage(state: SemState, onNode: (String?) -> Unit, onPage: (Int) -> Unit, modifier: Modifier, listState: androidx.compose.foundation.lazy.LazyListState, metricFilter: String?, export: () -> Unit, onExportExcel: () -> Unit) {
    val scope = rememberCoroutineScope()
    LazyColumn(modifier, state = listState, contentPadding = PaddingValues(horizontal = 16.dp, vertical = 18.dp)) {
        if (metricFilter == null) item("energy-demo") { DemoBulbReport() }
        item("controls") {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    val label = electricalMetrics[metricFilter] ?: metricFilter?.replaceFirstChar { it.uppercase() }
                    PageHeading("History", if (label == null) "${state.savedCount} readings copied from the sensor’s SD card" else "$label readings copied from the sensor’s SD card")
                }
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    NodeSelector(state, onNode)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = export, enabled = state.savedCount > 0, shape = RoundedCornerShape(10.dp), modifier = Modifier.weight(1f)) { Text("Export CSV") }
                        Button(onClick = onExportExcel, enabled = state.savedCount > 0, shape = RoundedCornerShape(10.dp), modifier = Modifier.weight(1f)) { Text("Export Excel") }
                    }
                }
                if (state.message in listOf("CSV exported", "Excel exported") || state.message.startsWith("Export failed")) {
                    Text(state.message, style = MaterialTheme.typography.bodySmall, color = Muted)
                }
            }
        }
        val visible = if (state.historyMetric == metricFilter) state.recent else emptyList()
        items(visible, key = { "${it.record.id.nodeId.length}:${it.record.id.nodeId}${it.record.id.logId}:${it.record.id.sequence}" }) { saved ->
            HistoryRow(saved, metricFilter)
        }
        if (visible.isEmpty()) item("empty") {
            Text(if (state.loading) "Loading saved readings…" else "No readings saved yet.", Modifier.fillMaxWidth().clip(PanelShape).background(Grouped).padding(16.dp), color = Muted)
        }
        item("pagination") {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 12.dp)) {
                if (state.savedCount > 0) Text("SD readback confirmed by the sensor · Page ${state.page + 1}", color = Muted, style = MaterialTheme.typography.bodySmall)
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedButton(onClick = { onPage(-1); scope.launch { listState.scrollToItem(0) } }, enabled = state.page > 0 && !state.loading, modifier = Modifier.weight(1f)) { Text("Previous") }
                    OutlinedButton(onClick = { onPage(1); scope.launch { listState.scrollToItem(0) } }, enabled = (state.page + 1) * 50 < state.savedCount && !state.loading, modifier = Modifier.weight(1f)) { Text("Next") }
                }
            }
        }
    }
}

@Composable
private fun HistoryRow(saved: SavedReading, metricFilter: String? = null) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    val record = saved.record
    Surface(color = Grouped, contentColor = Ink, modifier = Modifier.fillMaxWidth(), onClick = { expanded = !expanded }) {
        Column(Modifier.padding(horizontal = 14.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("#${record.id.sequence}", fontWeight = FontWeight.SemiBold)
                    val time = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.MEDIUM)
                        .format(Date(record.measuredAtMs ?: saved.savedAtMs))
                    Text(if (record.measuredAtMs == null) "Saved $time" else "Measured $time",
                        style = MaterialTheme.typography.bodySmall, color = Muted)
                }
                Column(horizontalAlignment = Alignment.End) {
                    val metrics = if (metricFilter == null) record.metrics else listOfNotNull(saved.metric(metricFilter))
                    metrics.take(3).forEach { metric ->
                        val label = electricalMetrics[metric.quantity]
                        Text(if (label == null) metric.display() else "$label ${metric.display()}", style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
            if (expanded) {
                Text(record.id.nodeId, style = MaterialTheme.typography.bodySmall, color = Muted)
                record.metrics.filter { metricFilter == null || it.quantity.equals(metricFilter, true) }.forEach { Text("${it.quantity.replace('_', ' ')} · ${it.display()}", style = MaterialTheme.typography.bodySmall) }
                val measuredAt = record.measuredAtMs?.let { DateFormat.getDateTimeInstance().format(Date(it)) }
                Text(if (measuredAt == null) "Measurement time unavailable" else "Measured $measuredAt", style = MaterialTheme.typography.bodySmall, color = Muted)
            }
        }
    }
    HorizontalDivider(color = Border)
}

@Composable
private fun StatusPage(state: SemState, recover: () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) { PageHeading("Status", "Receiver health for this session") }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        listOf("Duplicates" to state.duplicates, "Rejected" to state.rejected, "Recovered" to state.recovered).forEach { (label, count) ->
            PaperPanel(Modifier.weight(1f)) {
                Column(Modifier.fillMaxWidth().padding(horizontal = 9.dp, vertical = 12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("$count", fontSize = 26.sp, fontWeight = FontWeight.Bold)
                    Text(label, style = MaterialTheme.typography.labelSmall, color = Muted)
                }
            }
        }
    }
    Surface(color = PaleBlue, contentColor = Ink, shape = PanelShape, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(17.dp), verticalArrangement = Arrangement.spacedBy(9.dp)) {
            Text("Missed some readings?", fontWeight = FontWeight.SemiBold, fontSize = 17.sp)
            Text(if (state.ble.ready) state.recovery else "Connect to a sensor, then ask it to resend records from its SD card.", color = Muted, style = MaterialTheme.typography.bodySmall)
            MainAction("Request recovery", enabled = state.ble.ready, onClick = recover)
        }
    }
    SectionLabel("RECENT EVENTS · THIS SESSION")
    PaperPanel(Modifier.fillMaxWidth()) {
        if (state.diagnostics.isEmpty()) Text("No events yet.", Modifier.padding(16.dp), color = Muted)
        state.diagnostics.forEachIndexed { index, event ->
            if (index > 0) HorizontalDivider(color = Border)
            Row(Modifier.padding(12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Box(Modifier.padding(top = 6.dp)) { StatusDot(if (event.text.contains("fail", true) || event.text.contains("disconnected", true)) Amber else Green) }
                Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text(event.text, style = MaterialTheme.typography.bodyMedium)
                    Text(DateFormat.getTimeInstance().format(Date(event.atMs)), style = MaterialTheme.typography.bodySmall, color = Muted)
                }
            }
        }
    }
}

@Composable private fun SectionLabel(label: String) {
    Text(label, fontSize = 10.sp, letterSpacing = 0.6.sp, fontWeight = FontWeight.SemiBold, color = Muted)
}

@Composable private fun StatusDot(color: Color) {
    Box(Modifier.size(7.dp).background(color, CircleShape))
}

@Composable
private fun NodeSelector(state: SemState, onSelect: (String?) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        OutlinedButton(
            onClick = { expanded = true }, shape = RoundedCornerShape(10.dp), border = BorderStroke(1.dp, Border),
            colors = ButtonDefaults.outlinedButtonColors(containerColor = Grouped, contentColor = Ink),
        ) { Text("${state.selectedNode ?: "All nodes"}  ⌄", maxLines = 1, overflow = TextOverflow.Ellipsis) }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            DropdownMenuItem(text = { Text("All nodes") }, onClick = { onSelect(null); expanded = false })
            state.nodes.forEach { node -> DropdownMenuItem(text = { Text(node) }, onClick = { onSelect(node); expanded = false }) }
        }
    }
}

@Composable
private fun BottomTabs(selected: Int, onSelect: (Int) -> Unit) {
    Surface(color = Paper) {
        Column {
            HorizontalDivider(color = Border)
            Row(Modifier.fillMaxWidth().selectableGroup().padding(horizontal = 8.dp, vertical = 6.dp)) {
                listOf("Dashboard", "Devices", "History", "Status").forEachIndexed { index, label ->
                    val active = selected == index
                    Column(
                        Modifier.weight(1f).padding(horizontal = 3.dp).clip(RoundedCornerShape(14.dp))
                            .selectable(selected = active, role = Role.Tab, onClick = { onSelect(index) })
                            .testTag("sem-tab-$index")
                            .heightIn(min = 48.dp).padding(vertical = 5.dp),
                        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center,
                    ) {
                        Text(label, style = MaterialTheme.typography.labelSmall, color = if (active) Blue else Muted, textAlign = TextAlign.Center)
                    }
                }
            }
        }
    }
}

@Composable
private fun Sparkline(samples: List<Pair<SavedReading, Double>>, name: String) {
    if (samples.isEmpty()) return
    val lo = samples.minOf { it.second }
    val hi = samples.maxOf { it.second }
    Canvas(Modifier.fillMaxWidth().height(48.dp).semantics { contentDescription = "$name trend, ${samples.size} readings" }) {
        val inset = 4.dp.toPx()
        val span = (hi - lo).coerceAtLeast(.1)
        val points = samples.mapIndexed { index, (_, value) ->
            Offset(inset + (size.width - 2 * inset) * index / (samples.size - 1).coerceAtLeast(1),
                size.height - inset - ((value - lo) / span * (size.height - 2 * inset)).toFloat())
        }
        points.zipWithNext().forEach { (a, b) -> drawLine(Blue, a, b, 1.8.dp.toPx()) }
        drawCircle(Blue, 2.5.dp.toPx(), points.last())
    }
}

@Composable
private fun trendSamples(state: SemState, latest: SavedReading, metric: Metric): List<Pair<SavedReading, Double>> {
    val record = latest.record
    return remember(state.recent, latest, metric.sensorId, metric.quantity, metric.unit) {
        (state.recent + latest)
            .filter { it.record.id.nodeId == record.id.nodeId && it.record.id.logId == record.id.logId }
            .distinctBy { it.record.id }
            .sortedBy { it.record.id.sequence }
            .mapNotNull { saved ->
                saved.record.metrics.find {
                    it.sensorId == metric.sensorId && it.quantity == metric.quantity && it.unit == metric.unit
                }?.let { saved to it.value }
            }.takeLast(20)
    }
}

@Composable
private fun dayTrendSamples(state: SemState, metric: Metric): List<Pair<SavedReading, Double>> =
    remember(state.chartReadings, metric.quantity, metric.unit) {
        state.chartReadings.mapNotNull { saved ->
            saved.record.metrics.firstOrNull { it.quantity.equals(metric.quantity, true) && it.unit == metric.unit }?.let { saved to it.value }
        }
    }

@Composable
private fun NoReadingsForDay(day: String) {
    Surface(color = Color(0xffFFF4E5), shape = RoundedCornerShape(10.dp), modifier = Modifier.fillMaxWidth()) {
        Text("No readings were recorded on $day.", Modifier.padding(12.dp), color = Amber, style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun DayTrend(metric: Metric, samples: List<Pair<SavedReading, Double>>, dayStart: Long) {
    val unit = if (metric.quantity.equals("temperature", true) && metric.unit == "C") "°C" else metric.unit
    val name = metric.quantity.replace('_', ' ').replaceFirstChar { it.uppercase() }
    val min = samples.minOf { it.second }
    val max = samples.maxOf { it.second }
    val padding = ((max - min) * .15).coerceAtLeast(if (metric.quantity.equals("humidity", true)) 1.0 else .2)
    val low = min - padding
    val high = max + padding
    val scroll = rememberScrollState()
    val measurer = rememberTextMeasurer()
    val grid = MaterialTheme.colorScheme.outline
    val axis = MaterialTheme.colorScheme.onSurfaceVariant
    val chartWidth = (96 * 18).dp
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text("$name ($unit) · 15-minute intervals", style = MaterialTheme.typography.labelMedium)
        if (samples.any { it.first.estimatedAtMs != null }) {
            Text("Includes times estimated from the node’s clock sync.", color = axis, style = MaterialTheme.typography.bodySmall)
        }
        Box(Modifier.fillMaxWidth().horizontalScroll(scroll)) {
            Canvas(Modifier.width(chartWidth).height(170.dp).semantics {
                contentDescription = "$name full-day chart, ${samples.size} recorded intervals"
            }) {
                val left = 42.dp.toPx(); val right = size.width - 12.dp.toPx(); val top = 8.dp.toPx(); val bottom = size.height - 24.dp.toPx()
                val tickStyle = TextStyle(color = axis, fontSize = 9.sp)
                for (index in 0..96) {
                    val x = left + (right - left) * index / 96f
                    drawLine(grid.copy(alpha = if (index % 4 == 0) .9f else .35f), Offset(x, top), Offset(x, bottom), if (index % 4 == 0) 1.dp.toPx() else .5.dp.toPx())
                    if (index % 8 == 0 && index < 96) {
                        val label = measurer.measure(String.format(Locale.getDefault(), "%02d:00", index / 4), tickStyle)
                        drawText(label, topLeft = Offset(x - label.size.width / 2f, bottom + 4.dp.toPx()))
                    }
                }
                for (index in 0..4) {
                    val y = top + (bottom - top) * index / 4f
                    val value = high - (high - low) * index / 4.0
                    drawLine(grid, Offset(left, y), Offset(right, y), 1.dp.toPx())
                    val label = measurer.measure(String.format(Locale.getDefault(), "%.1f", value), tickStyle)
                    drawText(label, topLeft = Offset(left - label.size.width - 4.dp.toPx(), y - label.size.height / 2f))
                }
                val path = Path()
                samples.sortedBy { it.first.chartAtMs }.forEachIndexed { index, (saved, value) ->
                    val fraction = ((saved.chartAtMs - dayStart).toDouble() / 86_400_000.0).coerceIn(0.0, 1.0)
                    val x = left + (right - left) * fraction.toFloat()
                    val y = bottom - ((value - low) / (high - low) * (bottom - top)).toFloat()
                    if (index == 0) path.moveTo(x, y) else path.lineTo(x, y)
                    drawCircle(Blue, 2.dp.toPx(), Offset(x, y))
                }
                drawPath(path, Blue, style = Stroke(2.dp.toPx()))
            }
        }
        Text("Drag the graph horizontally to inspect the whole day.", style = MaterialTheme.typography.labelSmall, color = axis)
    }
}

@Composable
private fun Trend(metric: Metric, samples: List<Pair<SavedReading, Double>>) {
    val unit = if (metric.quantity == "temperature" && metric.unit == "C") "°C" else metric.unit
    val name = metric.quantity.replace('_', ' ').replaceFirstChar { it.uppercase() }
    val measurementTimes = samples.all { it.first.record.measuredAtMs != null }
    val timeLabel = if (measurementTimes) "Measurement time" else "Time saved on phone"
    val points = samples.map { (saved, value) ->
        (if (measurementTimes) requireNotNull(saved.record.measuredAtMs) else saved.savedAtMs) to value
    }.sortedBy { it.first }
    val min = points.minOfOrNull { it.second } ?: return
    val max = points.maxOf { it.second }
    val firstTime = points.first().first
    val duration = (points.last().first - firstTime).coerceAtLeast(2000)
    // Leave space for a flat line and avoid implying a large change for tiny variations.
    val padding = ((max - min) * 0.15).coerceAtLeast(0.2)
    val approximateStep = ((max - min) + 2 * padding) / 4
    val magnitude = 10.0.pow(floor(log10(approximateStep)))
    val step = listOf(1, 2, 5, 10).first { it * magnitude >= approximateStep } * magnitude
    val low = floor((min - padding) / step) * step
    val high = ceil((max + padding) / step) * step
    val tickCount = ((high - low) / step).roundToInt().coerceAtLeast(1)
    val decimals = (-floor(log10(step))).toInt().coerceIn(0, 4)
    val chartColor = Blue
    val grid = MaterialTheme.colorScheme.outline
    val axis = MaterialTheme.colorScheme.onSurfaceVariant
    val measurer = rememberTextMeasurer()
    val formatter = remember(duration) {
        SimpleDateFormat(if (duration < 86_400_000) "HH:mm:ss" else "dd MMM HH:mm", Locale.getDefault())
    }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("$name ($unit)", style = MaterialTheme.typography.labelMedium)
            Canvas(Modifier.fillMaxWidth().height(145.dp).semantics {
                contentDescription = "$name, $timeLabel, ${points.size} readings, minimum $min and maximum $max $unit"
            }) {
                val tickStyle = TextStyle(color = axis, fontSize = 10.sp)
                val values = (0..tickCount).map { index ->
                    val value = high - step * index
                    measurer.measure(String.format(Locale.getDefault(), "%.${decimals}f", value), tickStyle)
                }
                val times = (0..2).map { index ->
                    measurer.measure(formatter.format(Date(firstTime + duration * index / 2)), tickStyle)
                }
                val left = maxOf(values.maxOf { it.size.width } + 6.dp.toPx(), times.first().size.width / 2f)
                val right = size.width - maxOf(4.dp.toPx(), times.last().size.width / 2f)
                val top = 9.dp.toPx()
                val bottom = size.height - times.first().size.height - 6.dp.toPx()
                if (right <= left || bottom <= top) return@Canvas
                values.forEachIndexed { index, label ->
                    val y = top + (bottom - top) * index / tickCount
                    drawLine(grid, Offset(left, y), Offset(right, y), 1.dp.toPx())
                    drawText(label, topLeft = Offset(left - label.size.width - 4.dp.toPx(), (y - label.size.height / 2f).coerceAtLeast(0f)))
                }
                times.forEachIndexed { index, label ->
                    val x = left + (right - left) * index / 2
                    drawLine(grid, Offset(x, top), Offset(x, bottom), 1.dp.toPx())
                    drawText(label, topLeft = Offset(x - label.size.width / 2f, bottom + 4.dp.toPx()))
                }
                val path = Path()
                points.forEachIndexed { index, (time, value) ->
                    val x = left + ((time - firstTime).toDouble() / duration * (right - left)).toFloat()
                    val y = bottom - ((value - low) / (high - low) * (bottom - top)).toFloat()
                    if (index == 0) path.moveTo(x, y) else path.lineTo(x, y)
                    drawCircle(chartColor, radius = 2.dp.toPx(), center = Offset(x, y))
                }
                drawPath(path, chartColor, style = Stroke(width = 2.dp.toPx()))
            }
            Text(timeLabel, style = MaterialTheme.typography.labelSmall, color = axis)
    }
}
