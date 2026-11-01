package com.mseshank.sem.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.mseshank.sem.data.simulated.SimulatedMessageSource
import com.mseshank.sem.data.local.LocalReadingRepository
import com.mseshank.sem.data.local.SavedReading
import com.mseshank.sem.domain.model.RecordOrigin
import com.mseshank.sem.domain.repository.RecordReceiver
import com.mseshank.sem.domain.repository.ReceiveResult
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

data class SemState(
    val running: Boolean = false,
    val loading: Boolean = true,
    val hasDemoMessage: Boolean = false,
    val recent: List<SavedReading> = emptyList(),
    val savedCount: Int = 0,
    val duplicates: Int = 0,
    val rejected: Int = 0,
    val message: String = "Loading saved readings…",
) {
    val latest get() = recent.firstOrNull()
}

class SemViewModel(application: Application) : AndroidViewModel(application) {
    private val localRepository = LocalReadingRepository(application)
    private val receiver = RecordReceiver(localRepository)
    private val source = SimulatedMessageSource()
    private val mutableState = MutableStateFlow(SemState())
    val state = mutableState.asStateFlow()
    private var job: Job? = null
    private var lastMessage: String? = null
    private val receiveLock = Mutex()

    init {
        viewModelScope.launch {
            receiveLock.withLock {
                try {
                    val snapshot = localRepository.snapshot()
                    mutableState.update { it.copy(
                        loading = false, recent = snapshot.recent, savedCount = snapshot.count,
                        message = if (snapshot.count == 0) "Ready for simulated messages" else "Saved readings restored from this phone",
                    ) }
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Exception) {
                    mutableState.update { it.copy(loading = false, message = "Could not load phone storage. Close and reopen SEM to retry.") }
                }
            }
        }
    }

    fun toggleDemo() {
        if (mutableState.value.running) {
            job?.cancel()
            mutableState.update { it.copy(running = false) }
        } else {
            mutableState.update { it.copy(running = true) }
            job = viewModelScope.launch {
                source.messages().collect { message ->
                    lastMessage = message
                    mutableState.update { it.copy(hasDemoMessage = true) }
                    receive(message)
                }
            }
        }
    }

    fun resendLast() {
        lastMessage?.let { message -> viewModelScope.launch { receive(message) } }
    }

    fun sendIncomplete() {
        viewModelScope.launch { receive("{\"protocolVersion\":1,") }
    }

    private suspend fun receive(message: String) = receiveLock.withLock {
        when (val result = receiver.receive(message, RecordOrigin.SIMULATION)) {
            ReceiveResult.Saved -> {
                try {
                    val snapshot = localRepository.snapshot()
                    mutableState.update { it.copy(recent = snapshot.recent, savedCount = snapshot.count, message = "Simulated record received and saved") }
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Exception) {
                    mutableState.update { it.copy(message = "Record saved, but history could not refresh. Reopen SEM to retry.") }
                }
            }
            ReceiveResult.Duplicate -> mutableState.update { it.copy(duplicates = it.duplicates + 1, message = "Duplicate ignored — saved count unchanged") }
            is ReceiveResult.Rejected -> mutableState.update { it.copy(rejected = it.rejected + 1, message = "Message rejected — incomplete or invalid data") }
            ReceiveResult.StorageFailed -> mutableState.update { it.copy(message = "Phone storage failed — record was not saved") }
        }
    }

    override fun onCleared() {
        job?.cancel()
        localRepository.close()
        super.onCleared()
    }
}
