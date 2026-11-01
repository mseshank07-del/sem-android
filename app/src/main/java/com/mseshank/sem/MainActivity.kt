package com.mseshank.sem

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.mseshank.sem.domain.model.RecordOrigin
import com.mseshank.sem.ui.SemViewModel
import java.util.Locale
import java.text.DateFormat
import java.util.Date

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme {
                val model: SemViewModel = viewModel()
                val state by model.state.collectAsStateWithLifecycle()
                Surface(Modifier.fillMaxSize()) {
                    Column(
                        Modifier.safeDrawingPadding().verticalScroll(rememberScrollState()).padding(24.dp),
                        verticalArrangement = Arrangement.spacedBy(16.dp),
                    ) {
                        Text("SEM", style = MaterialTheme.typography.headlineLarge)
                        Text("Version 0.2.1 · Receiver practice")
                        Text("Simulation only — no hardware connected", style = MaterialTheme.typography.titleMedium)
                        Text("These are generated readings. No SD card has been read or written.")
                        Button(onClick = model::toggleDemo, enabled = !state.loading) {
                            Text(if (state.running) "Stop demo" else "Start demo")
                        }
                        Text(if (state.running) "Demo running · every 2 seconds" else "Demo stopped")
                        Text("Phone records saved: ${state.savedCount}")
                        Text(state.message)
                        Text("This session · duplicates: ${state.duplicates} · rejected: ${state.rejected}")
                        OutlinedButton(onClick = model::resendLast, enabled = !state.loading && state.hasDemoMessage && !state.running) {
                            Text("Resend last record")
                        }
                        OutlinedButton(onClick = model::sendIncomplete, enabled = !state.loading) {
                            Text("Test incomplete message")
                        }
                        state.latest?.let { saved ->
                            val record = saved.record
                            Text("Most recently saved on phone", style = MaterialTheme.typography.titleMedium)
                            Text("Node: ${record.id.nodeId} · Record: ${record.id.sequence}")
                            record.metrics.forEach { metric ->
                                Text("${metric.quantity.replaceFirstChar { it.uppercase() }}: ${String.format(Locale.getDefault(), "%.1f", metric.value)} ${metric.unit}",
                                    style = MaterialTheme.typography.headlineSmall)
                            }
                            Text(if (record.origin == RecordOrigin.SIMULATION)
                                "Sample type: simulated · SD confirmation: unavailable"
                            else "Sample type: hardware · SD confirmation: reported by device")
                            Text("Saved on phone: ${DateFormat.getDateTimeInstance().format(Date(saved.savedAtMs))}")
                            Text("Measurement time: ${record.measuredAtMs?.let { DateFormat.getDateTimeInstance().format(Date(it)) } ?: "unknown"}")
                        } ?: Text("Press Start demo to test the app.")
                        Text("Saved locally on this phone. Later, BLE records will use the same storage path.")
                        if (state.recent.isNotEmpty()) {
                            HorizontalDivider()
                            Text("Recent history · up to 20 records", style = MaterialTheme.typography.titleMedium)
                            state.recent.forEach { saved ->
                                val record = saved.record
                                Text("${record.id.nodeId} #${record.id.sequence} · ${if (record.origin == RecordOrigin.SIMULATION) "SIMULATION" else "HARDWARE"}\n" +
                                    record.metrics.joinToString(" · ") { "${it.quantity}: ${String.format(Locale.getDefault(), "%.1f", it.value)} ${it.unit}" })
                            }
                        }
                    }
                }
            }
        }
    }
}
