package com.mseshank.sem.ui

import android.content.Intent
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mseshank.sem.BuildConfig
import com.mseshank.sem.data.ble.BleTransport
import com.mseshank.sem.data.local.SavedReading
import com.mseshank.sem.domain.model.RecordOrigin
import com.mseshank.sem.domain.model.Metric
import java.text.DateFormat
import java.util.Date
import java.util.Locale

@Composable
fun SemScreen(model: SemViewModel) {
    val state by model.state.collectAsStateWithLifecycle()
    var tab by rememberSaveable { mutableIntStateOf(0) }
    val context = LocalContext.current
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { granted ->
        if (BleTransport.permissions().all { granted[it] == true }) model.scan() else model.permissionDenied()
    }
    val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/csv")) { uri -> uri?.let(model::export) }
    val colors = lightColorScheme(
        primary = Color(0xff176B87),
        onPrimary = Color.White,
        primaryContainer = Color(0xffE3F1F4),
        onPrimaryContainer = Color(0xff123B49),
        secondary = Color(0xff2E7D52),
        background = Color(0xffF5F7F9),
        surface = Color.White,
        surfaceVariant = Color(0xffEEF3F6),
        outline = Color(0xffD9E1E7),
        onBackground = Color(0xff1F2933),
        onSurface = Color(0xff1F2933),
        onSurfaceVariant = Color(0xff637381),
    )
    MaterialTheme(
        colorScheme = colors,
        shapes = Shapes(
            extraSmall = androidx.compose.foundation.shape.RoundedCornerShape(6.dp),
            small = androidx.compose.foundation.shape.RoundedCornerShape(8.dp),
            medium = androidx.compose.foundation.shape.RoundedCornerShape(10.dp),
            large = androidx.compose.foundation.shape.RoundedCornerShape(12.dp),
        ),
        typography = Typography(
            titleLarge = androidx.compose.ui.text.TextStyle(fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold),
            titleMedium = androidx.compose.ui.text.TextStyle(fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold),
            headlineSmall = androidx.compose.ui.text.TextStyle(fontWeight = androidx.compose.ui.text.font.FontWeight.Medium),
        ),
    ) {
        Surface(Modifier.fillMaxSize(), color = Color(0xffF4F7FA)) {
            Column(Modifier.safeDrawingPadding().padding(horizontal = 16.dp)) {
                Row(Modifier.fillMaxWidth().background(Color(0xff17324D), MaterialTheme.shapes.medium).padding(horizontal = 16.dp, vertical = 16.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text("SEM", style = MaterialTheme.typography.titleLarge, color = Color.White)
                        Text("Smart Energy Monitor", style = MaterialTheme.typography.labelSmall, color = Color(0xffB8E8E4))
                    }
                    Surface(color = Color(0xffF4B942), shape = MaterialTheme.shapes.small) {
                        Text("${BuildConfig.VERSION_NAME} · ${if (state.origin == RecordOrigin.SIMULATION) "DEMO" else "LIVE"}", style = MaterialTheme.typography.labelSmall, color = Color(0xff243447), modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp))
                    }
                }
                TabRow(selectedTabIndex = tab, containerColor = Color(0xff17324D), contentColor = Color.White) {
                    listOf("Dashboard", "Devices", "History", "Status").forEachIndexed { index, title ->
                        Tab(selected = tab == index, onClick = {
                            tab = index
                            if (index == 0 && state.page != 0) model.nextPage(-state.page)
                        }, text = { Text(title, style = MaterialTheme.typography.labelMedium, maxLines = 1) })
                    }
                }
                if (tab == 2) {
                    LazyColumn(
                        modifier = Modifier.fillMaxWidth().weight(1f),
                        contentPadding = PaddingValues(top = 16.dp, bottom = 32.dp),
                        verticalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        item("history-controls") {
                            Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                                Text("Saved history", style = MaterialTheme.typography.titleLarge)
                                Text("${state.origin.name.lowercase().replaceFirstChar { it.uppercase() }} records · stored on this phone")
                                NodeSelector(state, model::selectNode)
                                Text("${state.savedCount} records · page ${state.page + 1} · newest phone saves first")
                                OutlinedButton(onClick = { export.launch("SEM-${state.origin.name.lowercase()}-history.csv") }, enabled = state.savedCount > 0) { Text("Export CSV") }
                                Text(state.message)
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    OutlinedButton(onClick = { model.nextPage(-1) }, enabled = state.page > 0 && !state.loading) { Text("Previous") }
                                    OutlinedButton(onClick = { model.nextPage(1) }, enabled = (state.page + 1) * 50 < state.savedCount && !state.loading) { Text("Next") }
                                }
                            }
                        }
                        items(state.recent) { saved -> ReadingCard(saved) }
                        if (state.recent.isEmpty()) item { Text("No records on this page.") }
                    }
                } else {
                    val scroll = key(tab) { rememberScrollState() }
                    Column(Modifier.fillMaxWidth().weight(1f).verticalScroll(scroll).padding(vertical = 16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                        when (tab) {
                            0 -> {
                                Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = Color(0xff17324D)), shape = MaterialTheme.shapes.large) {
                                    Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                        Text("SMART ENERGY MONITOR", style = MaterialTheme.typography.labelMedium, color = Color(0xffB8E8E4))
                                        Text("Environmental intelligence for every node.", style = MaterialTheme.typography.headlineSmall, color = Color.White)
                                        Text("Capture • store • recover • understand", color = Color(0xffD6E6EF))
                                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                            Button(onClick = model::toggleDemo, enabled = !state.loading, colors = ButtonDefaults.buttonColors(containerColor = Color(0xff20A39E), contentColor = Color.White)) { Text(if (state.running) "Stop demo" else "Start live demo") }
                                            OutlinedButton(onClick = { tab = 1 }, colors = ButtonDefaults.outlinedButtonColors(contentColor = Color.White)) { Text("View devices") }
                                        }
                                    }
                                }
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                    DashboardMetric("LATEST TEMPERATURE", (state.liveLatest ?: state.latest)?.record?.metrics?.firstOrNull { it.quantity.contains("temperature", true) }?.let { String.format(Locale.getDefault(), "%.1f °C", it.value) } ?: "—", Color(0xfffff0d5), Color(0xffC66A00), Modifier.weight(1f))
                                    DashboardMetric("RELATIVE HUMIDITY", (state.liveLatest ?: state.latest)?.record?.metrics?.firstOrNull { it.quantity.contains("humidity", true) }?.let { String.format(Locale.getDefault(), "%.1f %%", it.value) } ?: "—", Color(0xffdff7f4), Color(0xff087F8C), Modifier.weight(1f))
                                }
                                Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = Color.White)) {
                                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) { Text("System status", style = MaterialTheme.typography.titleMedium); Text(if (state.origin == RecordOrigin.SIMULATION) "DEMO MODE" else "LIVE", color = Color(0xff087F8C), style = MaterialTheme.typography.labelMedium) }
                                        Text(if (state.origin == RecordOrigin.SIMULATION) "Virtual node active · receiver path ready" else "${state.ble.phase} · ${state.ble.detail}", color = MaterialTheme.colorScheme.onSurfaceVariant)
                                        Text("${state.savedCount} records stored on this phone", style = MaterialTheme.typography.titleSmall)
                                        if (state.loading) LinearProgressIndicator(Modifier.fillMaxWidth(), color = Color(0xff20A39E))
                                    }
                                }
                                NodeSelector(state, model::selectNode)
                                (state.liveLatest ?: state.latest)?.let { saved -> saved.record.metrics.take(4).forEach { metric -> Trend(state, saved, metric) } } ?: Text("No saved readings for this source and node yet.")
                                Text(state.recovery, style = MaterialTheme.typography.bodySmall)
                            }
                            1 -> {
                                Text("Data source", style = MaterialTheme.typography.titleLarge)
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    FilterChip(selected = state.origin == RecordOrigin.SIMULATION, onClick = { model.changeMode(RecordOrigin.SIMULATION) }, label = { Text("Simulation") })
                                    FilterChip(selected = state.origin == RecordOrigin.HARDWARE, onClick = { model.changeMode(RecordOrigin.HARDWARE) }, label = { Text("Bluetooth") })
                                }
                                Text(if (state.origin == RecordOrigin.SIMULATION) "Two virtual nodes send framed messages. Use Dashboard to start the demo." else "Power the ESP32 nearby and disconnect any mobile BLE app using it.")
                                if (state.origin == RecordOrigin.HARDWARE) {
                                    Text("${state.ble.phase} · ${state.ble.detail}")
                                    Button(onClick = { permission.launch(BleTransport.permissions()) }, enabled = state.ble.phase != "Scanning") { Text("Scan for SEM nodes") }
                                    OutlinedButton(onClick = model::disconnect) { Text("Disconnect") }
                                    OutlinedButton(onClick = { context.startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS)) }) { Text("Phone Bluetooth settings") }
                                    if (android.os.Build.VERSION.SDK_INT < 31) {
                                        OutlinedButton(onClick = { context.startActivity(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS)) }) { Text("Phone location settings") }
                                    }
                                    OutlinedButton(onClick = { context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, android.net.Uri.parse("package:${context.packageName}"))) }) { Text("App permission settings") }
                                    state.ble.devices.forEach { device ->
                                        OutlinedCard(Modifier.fillMaxWidth()) { Column(Modifier.padding(14.dp)) {
                                            Text(device.name, style = MaterialTheme.typography.titleMedium)
                                            Text("${device.address} · ${device.rssi} dBm")
                                            Button(onClick = { model.connect(device.address) }, enabled = !state.ble.ready && state.ble.phase !in listOf("Connecting", "Preparing", "Reconnecting")) { Text("Connect ${device.name}") }
                                        } }
                                    }
                                    Text("Compatible firmware advertises the SEM/Nordic UART service and sends version 1 SEM frames.")
                                }
                                Text("Saved nodes: ${state.nodes.size}", style = MaterialTheme.typography.titleMedium)
                                state.nodes.forEach { node -> Text(node) }
                            }
                            3 -> {
                                Text("Receiver diagnostics", style = MaterialTheme.typography.titleLarge)
                                Text("This session · duplicates: ${state.duplicates} · rejected: ${state.rejected}")
                                Text("Recovered records: ${state.recovered}")
                                Text(state.message)
                                Text(state.recovery)
                                Button(onClick = model::recover) { Text("Request recovery") }
                                if (state.origin == RecordOrigin.SIMULATION) {
                                    Text("Demo checks", style = MaterialTheme.typography.titleMedium)
                                    OutlinedButton(onClick = model::resendLast, enabled = state.hasDemoMessage && !state.running) { Text("Resend last record") }
                                    OutlinedButton(onClick = model::sendIncomplete) { Text("Test incomplete message") }
                                    OutlinedButton(onClick = model::sendCorrupt) { Text("Test corrupted frame") }
                                    OutlinedButton(onClick = model::simulateGap, enabled = state.hasDemoMessage && !state.running) { Text("Test missing-record recovery") }
                                    Text("Stop the demo before resending or testing a gap so the saved count is easy to compare.")
                                }
                                Text("Recent events · current session", style = MaterialTheme.typography.titleMedium)
                                state.diagnostics.forEach { event -> Text("${DateFormat.getTimeInstance().format(Date(event.atMs))} · ${event.text}", style = MaterialTheme.typography.bodySmall) }
                                Text("Hardware verification pending: SD readback, radio reliability, clock accuracy and end-to-end latency.", style = MaterialTheme.typography.bodySmall)
                            }
                        }
                        Spacer(Modifier.height(16.dp))
                    }
                }
            }
        }
    }
}

@Composable
private fun DashboardMetric(label: String, value: String, background: Color, foreground: Color, modifier: Modifier = Modifier) {
    Card(modifier, colors = CardDefaults.cardColors(containerColor = background), shape = MaterialTheme.shapes.medium) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(label, style = MaterialTheme.typography.labelSmall, color = foreground)
            Text(value, style = MaterialTheme.typography.headlineSmall, color = foreground)
        }
    }
}

@Composable
private fun NodeSelector(state: SemState, onSelect: (String?) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        OutlinedButton(onClick = { expanded = true }) { Text("Node: ${state.selectedNode ?: "All nodes"}") }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            DropdownMenuItem(text = { Text("All nodes") }, onClick = { onSelect(null); expanded = false })
            state.nodes.forEach { node -> DropdownMenuItem(text = { Text(node) }, onClick = { onSelect(node); expanded = false }) }
        }
    }
}

@Composable
private fun ReadingCard(saved: SavedReading) {
    val record = saved.record
    val cardColor = when {
        record.metrics.any { it.quantity.contains("temperature", ignoreCase = true) } -> Color(0xfffff3e0)
        record.metrics.any { it.quantity.contains("humidity", ignoreCase = true) } -> Color(0xffe6f7f5)
        else -> Color(0xffedf2ff)
    }
    Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = cardColor), elevation = CardDefaults.cardElevation(defaultElevation = 2.dp)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Node: ${record.id.nodeId} · Record: ${record.id.sequence}", style = MaterialTheme.typography.titleSmall, color = Color(0xff315A7D))
            record.metrics.forEach { metric ->
                val metricColor = when {
                    metric.quantity.contains("temperature", ignoreCase = true) -> Color(0xffD97706)
                    metric.quantity.contains("humidity", ignoreCase = true) -> Color(0xff087F8C)
                    else -> Color(0xff315A7D)
                }
                Text("${metric.quantity.replace('_', ' ').replaceFirstChar { it.uppercase() }}: ${String.format(Locale.getDefault(), "%.1f", metric.value)} ${metric.unit}", style = MaterialTheme.typography.headlineSmall, color = metricColor)
            }
            Text(if (record.origin == RecordOrigin.SIMULATION) "Sample type: simulated · SD confirmation: unavailable" else "Sample type: hardware · SD confirmation: reported by device", style = MaterialTheme.typography.bodySmall)
            Text("Saved on phone: ${DateFormat.getDateTimeInstance().format(Date(saved.savedAtMs))}", style = MaterialTheme.typography.bodySmall)
            Text("Measurement time: ${record.measuredAtMs?.let { "${DateFormat.getDateTimeInstance().format(Date(it))} · ${record.timeQuality.wireName}" } ?: "unknown"}", style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
private fun Trend(state: SemState, latest: SavedReading, metric: Metric) {
    val record = latest.record
    val points = state.recent.filter { it.record.id.nodeId == record.id.nodeId && it.record.id.logId == record.id.logId }
        .sortedBy { it.record.id.sequence }.mapNotNull { saved ->
            saved.record.metrics.find { it.sensorId == metric.sensorId && it.quantity == metric.quantity && it.unit == metric.unit }
                ?.let { saved.record.id.sequence to it.value }
        }.takeLast(20)
    if (points.size < 2) return
    val color = MaterialTheme.colorScheme.primary
    Text("${metric.quantity.replace('_', ' ')} trend · ${record.id.nodeId}", style = MaterialTheme.typography.titleMedium)
    Text("${points.size} samples by record sequence · ${String.format(Locale.getDefault(), "%.1f–%.1f %s", points.minOf { it.second }, points.maxOf { it.second }, metric.unit)}", style = MaterialTheme.typography.bodySmall)
    Canvas(Modifier.fillMaxWidth().height(100.dp).semantics { contentDescription = "${metric.quantity} trend for ${points.size} saved samples, minimum ${points.minOf { it.second }}, maximum ${points.maxOf { it.second }} ${metric.unit}" }) {
        val min = points.minOf { it.second }; val max = points.maxOf { it.second }
        val span = (max - min).coerceAtLeast(0.01)
        val xSpan = (points.last().first - points.first().first).coerceAtLeast(1).toDouble()
        val path = Path()
        points.forEachIndexed { index, pair ->
            val x = ((pair.first - points.first().first) / xSpan * size.width).toFloat()
            val y = (size.height - 6 - (pair.second - min) / span * (size.height - 12)).toFloat()
            if (index == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        drawPath(path, color, style = Stroke(width = 3.dp.toPx()))
    }
}
