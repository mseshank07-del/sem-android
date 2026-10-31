package com.mseshank.sem.domain.repository

import com.mseshank.sem.domain.model.SensorRecord
import kotlinx.coroutines.flow.Flow

/** BLE will implement this same boundary later; screens never manage a radio directly. */
interface ReadingSource {
    fun readings(): Flow<SensorRecord>
}
