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
import androidx.lifecycle.ViewModelProvider
import com.mseshank.sem.data.local.LocalReadingRepository
import com.mseshank.sem.ui.SemViewModel
import java.util.Locale

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme {
                val localRepository = androidx.compose.runtime.remember { LocalReadingRepository(applicationContext) }
                val model: SemViewModel = viewModel(factory = object : ViewModelProvider.Factory {
                    override fun <T : androidx.lifecycle.ViewModel> create(modelClass: Class<T>): T =
                        SemViewModel(localRepository) as T
                })
                val state by model.state.collectAsStateWithLifecycle()
                Surface(Modifier.fillMaxSize()) {
                    Column(
                        Modifier.safeDrawingPadding().verticalScroll(rememberScrollState()).padding(24.dp),
                        verticalArrangement = Arrangement.spacedBy(16.dp),
                    ) {
                        Text("SEM", style = MaterialTheme.typography.headlineLarge)
                        Text("Version 0.1 · Skeleton")
                        Text("Simulation only — no hardware connected", style = MaterialTheme.typography.titleMedium)
                        Text("These are generated readings. No SD card has been read or written.")
                        Button(onClick = model::toggleDemo) {
                            Text(if (state.running) "Stop demo" else "Start demo")
                        }
                        Text(if (state.running) "Demo running · every 2 seconds" else "Demo stopped")
                        Text("Phone records saved: ${state.savedCount}")
                        state.latest?.let { record ->
                            Text("Node: ${record.id.nodeId} · Record: ${record.id.sequence}")
                            record.metrics.forEach { metric ->
                                Text("${metric.quantity.replaceFirstChar { it.uppercase() }}: ${String.format(Locale.getDefault(), "%.1f", metric.value)} ${metric.unit}",
                                    style = MaterialTheme.typography.headlineSmall)
                            }
                            Text("Sample type: simulated · SD confirmation: unavailable")
                        } ?: Text("Press Start demo to test the app.")
                        Text("Saved locally on this phone. Later, BLE records will use the same storage path.")
                    }
                }
            }
        }
    }
}
