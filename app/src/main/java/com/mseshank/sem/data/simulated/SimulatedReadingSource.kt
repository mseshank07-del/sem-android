package com.mseshank.sem.data.simulated

import com.mseshank.sem.domain.model.*

/** Deterministic demonstration data, explicitly separate from hardware and SD confirmation. */
class SimulatedReadingSource {
    internal fun sample(sequence: Long, session: String) = SensorRecord(
        id = RecordId("demo-node-01", session, sequence),
        bootId = session,
        uptimeMs = (sequence - 1) * 2_000,
        measuredAtMs = null, // No real sensor clock exists during this demonstration.
        metrics = listOf(
            Metric("environment-01", "temperature", 25.0 + (sequence % 10) / 10.0, "°C"),
            Metric("environment-01", "humidity", 55.0 + sequence % 5, "%"),
        ),
        origin = RecordOrigin.SIMULATION,
        storageStatus = StorageStatus.SIMULATED,
    )
}
