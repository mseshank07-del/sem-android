package com.mseshank.sem.domain.repository

import com.mseshank.sem.data.local.LocalReadingRepository
import com.mseshank.sem.data.local.SaveResult
import com.mseshank.sem.domain.model.RecordOrigin
import com.mseshank.sem.protocol.RecordMessageCodec
import kotlinx.coroutines.CancellationException

sealed interface ReceiveResult {
    data object Saved : ReceiveResult
    data object Duplicate : ReceiveResult
    data class Rejected(val reason: String) : ReceiveResult
    data object StorageFailed : ReceiveResult
}

/** No UI or radio dependency; future BLE supplies fully assembled messages here. */
class RecordReceiver(private val store: LocalReadingRepository) {
    suspend fun receive(message: String, origin: RecordOrigin): ReceiveResult {
        val record = try {
            RecordMessageCodec.decode(message, origin)
        } catch (error: Exception) {
            return ReceiveResult.Rejected(error.message ?: "Invalid or incomplete message")
        }
        return try {
            when (store.save(record)) {
                SaveResult.INSERTED -> ReceiveResult.Saved
                SaveResult.DUPLICATE -> ReceiveResult.Duplicate
                SaveResult.CONFLICT -> ReceiveResult.Rejected("Record identity already exists with different values")
            }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            ReceiveResult.StorageFailed
        }
    }
}
