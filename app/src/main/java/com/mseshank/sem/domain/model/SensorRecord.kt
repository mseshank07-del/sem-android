package com.mseshank.sem.domain.model

/** Record identity survives replay. Individual metrics allow future sensors on any node. */
data class RecordId(val nodeId: String, val logId: String, val sequence: Long) {
    init {
        require(nodeId.isNotBlank() && logId.isNotBlank())
        require(sequence >= 0)
    }
}

data class Metric(val sensorId: String, val quantity: String, val value: Double, val unit: String) {
    init {
        require(sensorId.isNotBlank() && quantity.isNotBlank() && unit.isNotBlank())
        require(value.isFinite())
    }
}

enum class RecordOrigin { SIMULATION, HARDWARE }
enum class StorageStatus { SIMULATED, SD_CONFIRMED }
enum class TimeQuality(val wireName: String) {
    UNKNOWN("unknown"), PHONE_SYNCHRONISED("phone-synchronised"), TRUSTED("trusted"), ESTIMATED("estimated")
}

data class SensorRecord(
    val id: RecordId,
    val bootId: String,
    val uptimeMs: Long,
    val measuredAtMs: Long?,
    val metrics: List<Metric>,
    val origin: RecordOrigin,
    val storageStatus: StorageStatus,
    val timeQuality: TimeQuality = TimeQuality.UNKNOWN,
) {
    init {
        require(bootId.isNotBlank() && uptimeMs >= 0 && metrics.isNotEmpty())
        // Simulation must never be mistaken for evidence that a real SD write succeeded.
        require(origin != RecordOrigin.SIMULATION || storageStatus == StorageStatus.SIMULATED)
        require(measuredAtMs == null || measuredAtMs >= 0)
        require(timeQuality == TimeQuality.UNKNOWN || measuredAtMs != null)
    }
}
