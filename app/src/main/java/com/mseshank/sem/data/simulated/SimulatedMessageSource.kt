package com.mseshank.sem.data.simulated

import com.mseshank.sem.protocol.RecordMessageCodec
import kotlinx.coroutines.flow.map

/** Sends text through the same decoder/store path planned for complete BLE records. */
class SimulatedMessageSource {
    fun messages() = SimulatedReadingSource().readings().map(RecordMessageCodec::encode)
}
