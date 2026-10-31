package com.mseshank.sem

import com.mseshank.sem.data.simulated.SimulatedReadingSource
import com.mseshank.sem.domain.model.*
import org.junit.Assert.*
import org.junit.Test

class SensorRecordTest {
    @Test fun simulationCannotClaimSdConfirmation() {
        val record = SimulatedReadingSource().sample(1, "session")
        assertEquals(RecordOrigin.SIMULATION, record.origin)
        assertNull(record.measuredAtMs)
        assertThrows(IllegalArgumentException::class.java) {
            record.copy(storageStatus = StorageStatus.SD_CONFIRMED)
        }
    }

    @Test fun newNodeAndMetricNeedNoTemperatureSpecificModel() {
        val record = SimulatedReadingSource().sample(1, "session").copy(
            id = RecordId("soil-node", "soil-log", 1),
            metrics = listOf(Metric("soil-01", "soil_moisture", 42.0, "%")),
        )
        assertEquals("soil_moisture", record.metrics.single().quantity)
    }

    @Test fun identitySeparatesNodesLogsAndSequences() {
        val first = RecordId("node-a", "log-a", 1)
        assertNotEquals(first, first.copy(nodeId = "node-b"))
        assertNotEquals(first, first.copy(logId = "log-b"))
        assertNotEquals(first, first.copy(sequence = 2))
    }

    @Test fun invalidMetricAndIdentityAreRejected() {
        assertThrows(IllegalArgumentException::class.java) { Metric("sensor", "temperature", Double.NaN, "C") }
        assertThrows(IllegalArgumentException::class.java) { RecordId("", "log", 1) }
        assertThrows(IllegalArgumentException::class.java) { RecordId("node", "log", -1) }
    }
}
