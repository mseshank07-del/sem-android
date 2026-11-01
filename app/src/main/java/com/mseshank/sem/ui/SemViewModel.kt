package com.mseshank.sem.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mseshank.sem.data.simulated.SimulatedReadingSource
import com.mseshank.sem.data.local.LocalReadingRepository
import com.mseshank.sem.domain.model.SensorRecord
import com.mseshank.sem.domain.repository.ReadingSource
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch

data class SemState(val running: Boolean = false, val latest: SensorRecord? = null, val savedCount: Int = 0)

class SemViewModel(private val localRepository: LocalReadingRepository? = null) : ViewModel() {
    private val source: ReadingSource = SimulatedReadingSource()
    private val mutableState = MutableStateFlow(SemState())
    val state = mutableState.asStateFlow()
    private var job: Job? = null

    init {
        localRepository?.let { repository ->
            viewModelScope.launch {
                repository.count.collect { count -> mutableState.value = mutableState.value.copy(savedCount = count) }
            }
        }
    }

    fun toggleDemo() {
        if (mutableState.value.running) {
            job?.cancel()
            mutableState.value = mutableState.value.copy(running = false)
        } else {
            mutableState.value = mutableState.value.copy(running = true)
            job = viewModelScope.launch {
                source.readings().collect {
                    localRepository?.save(it)
                    mutableState.value = mutableState.value.copy(running = true, latest = it)
                }
            }
        }
    }
}
