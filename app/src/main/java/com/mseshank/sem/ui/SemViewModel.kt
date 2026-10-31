package com.mseshank.sem.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mseshank.sem.data.simulated.SimulatedReadingSource
import com.mseshank.sem.domain.model.SensorRecord
import com.mseshank.sem.domain.repository.ReadingSource
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

data class SemState(val running: Boolean = false, val latest: SensorRecord? = null)

class SemViewModel : ViewModel() {
    private val source: ReadingSource = SimulatedReadingSource()
    private val mutableState = MutableStateFlow(SemState())
    val state = mutableState.asStateFlow()
    private var job: Job? = null

    fun toggleDemo() {
        if (mutableState.value.running) {
            job?.cancel()
            mutableState.value = mutableState.value.copy(running = false)
        } else {
            mutableState.value = mutableState.value.copy(running = true)
            job = viewModelScope.launch {
                source.readings().collect { mutableState.value = SemState(true, it) }
            }
        }
    }
}
