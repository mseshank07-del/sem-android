package com.mseshank.sem.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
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
import java.util.Locale
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.roundToInt

@Composable
fun SemScreen(model: SemSession) {
    val state by model.state.collectAsStateWithLifecycle()
    var tab by rememberSaveable { mutableIntStateOf(0) }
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
                        Text("SEM ${BuildConfig.VERSION_NAME}", style = MaterialTheme.typography.labelSmall, color = Color(0xff243447), modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp))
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
                                Text("SD card readings", style = MaterialTheme.typography.titleLarge)
                                Text("Copies received from the sensor’s microSD card and saved on this phone.")
                                NodeSelector(state, model::selectNode)
                                Text("${state.savedCount} records · page ${state.page + 1} · newest phone saves first")
                                OutlinedButton(onClick = { export.launch("SEM-SD-readings.csv") }, enabled = state.savedCount > 0) { Text("Export CSV") }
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
                                        Text("Sensor readings", style = MaterialTheme.typography.headlineSmall, color = Color.White)
                                        Text("Saved on the sensor’s microSD card before arriving by Bluetooth.", color = Color(0xffD6E6EF))
                                        Button(
                                            onClick = { tab = if (state.ble.ready) 2 else 1 },
                                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xff087F8C), contentColor = Color.White),
                                        ) { Text(if (state.ble.ready) "View SD history" else "Manage devices") }
                                    }
                                }
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                    DashboardMetric("LATEST TEMPERATURE", (state.liveLatest ?: state.latest)?.record?.metrics?.firstOrNull { it.quantity.contains("temperature", true) }?.let { String.format(Locale.getDefault(), "%.1f °C", it.value) } ?: "—", Color(0xfffff0d5), Color(0xffC66A00), Modifier.weight(1f))
                                    DashboardMetric("RELATIVE HUMIDITY", (state.liveLatest ?: state.latest)?.record?.metrics?.firstOrNull { it.quantity.contains("humidity", true) }?.let { String.format(Locale.getDefault(), "%.1f %%", it.value) } ?: "—", Color(0xffdff7f4), Color(0xff087F8C), Modifier.weight(1f))
                                }
                                Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = Color.White)) {
                                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                        Text("Bluetooth status", style = MaterialTheme.typography.titleMedium)
                                        Text("${state.ble.phase} · ${state.ble.detail}", color = MaterialTheme.colorScheme.onSurfaceVariant)
                                        (state.liveLatest ?: state.latest)?.let { reading ->
                                            val label = if (state.liveLatest != null) "Latest live reading saved" else "Showing last saved reading"
                                            Text("$label · ${DateFormat.getTimeInstance().format(Date(reading.savedAtMs))}", style = MaterialTheme.typography.bodySmall)
                                        }
                                        Text("${state.savedCount} records stored on this phone", style = MaterialTheme.typography.titleSmall)
                                        if (state.loading) LinearProgressIndicator(Modifier.fillMaxWidth(), color = Color(0xff20A39E))
                                    }
                                }
                                NodeSelector(state, model::selectNode)
                                (state.liveLatest ?: state.latest)?.let { saved -> saved.record.metrics.take(4).forEach { metric -> Trend(state, saved, metric) } } ?: Text("No saved readings for this node yet.")
                                Text(state.recovery, style = MaterialTheme.typography.bodySmall)
                            }
                            1 -> {
                                Text("Bluetooth devices", style = MaterialTheme.typography.titleLarge)
                                Text("Power the ESP32 nearby and disconnect any other Bluetooth app using it.")
                                Text("SEM can keep saving while you use other apps. Tap Disconnect to stop.", style = MaterialTheme.typography.bodySmall)
                                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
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
                                            Button(onClick = {
                                                if (android.os.Build.VERSION.SDK_INT >= 33 && !notificationPromptShown &&
                                                    context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
                                                ) {
                                                    notificationPromptShown = true
                                                    pendingAddress = device.address
                                                    notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
                                                } else startCollection(device.address)
                                            }, enabled = pendingAddress == null && !state.ble.ready &&
                                                state.ble.phase !in listOf("Connecting", "Preparing", "Reconnecting")) { Text("Connect ${device.name}") }
                                        } }
                                    }
                                    Text(state.message, style = MaterialTheme.typography.bodySmall)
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
                                Text("Recent events · current session", style = MaterialTheme.typography.titleMedium)
                                state.diagnostics.forEach { event -> Text("${DateFormat.getTimeInstance().format(Date(event.atMs))} · ${event.text}", style = MaterialTheme.typography.bodySmall) }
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
            Text("SD readback confirmed by the sensor node", style = MaterialTheme.typography.bodySmall)
            Text("Saved on phone: ${DateFormat.getDateTimeInstance().format(Date(saved.savedAtMs))}", style = MaterialTheme.typography.bodySmall)
            Text("Measurement time: ${record.measuredAtMs?.let { "${DateFormat.getDateTimeInstance().format(Date(it))} · ${record.timeQuality.wireName}" } ?: "unknown"}", style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
private fun Trend(state: SemState, latest: SavedReading, metric: Metric) {
    val record = latest.record
    val samples = remember(state.recent, latest, metric.sensorId, metric.quantity, metric.unit) {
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
    val chartColor = if (metric.quantity == "temperature") Color(0xff9A5300) else MaterialTheme.colorScheme.primary
    val grid = MaterialTheme.colorScheme.outline
    val axis = MaterialTheme.colorScheme.onSurfaceVariant
    val measurer = rememberTextMeasurer()
    val formatter = remember(duration) {
        SimpleDateFormat(if (duration < 86_400_000) "HH:mm:ss" else "dd MMM HH:mm", Locale.getDefault())
    }
    OutlinedCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("$name ($unit)", style = MaterialTheme.typography.titleMedium)
            Text("${record.id.nodeId} · ${points.size} readings", style = MaterialTheme.typography.bodySmall)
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
}
