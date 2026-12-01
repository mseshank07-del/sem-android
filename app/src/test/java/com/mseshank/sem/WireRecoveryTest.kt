package com.mseshank.sem

import com.mseshank.sem.protocol.*
import org.junit.Assert.*
import org.junit.Test

class WireRecoveryTest {
    @Test fun sixMetricEnergyRecordFitsFirmwareBufferAndReassemblesAtDefaultMtu() {
        val values = listOf("voltage" to "V", "current" to "A", "frequency" to "Hz",
            "active_power" to "W", "energy_total" to "kWh", "power_factor" to "1")
        val metrics = values.joinToString(",") { (key, unit) ->
            """{"sensorId":"pzem-01","key":"$key","value":12345.67890123456,"unit":"$unit","quality":"valid"}"""
        }
        val text = """{"type":"HISTORY_RECORD","protocolVersion":1,"nodeId":"sem-001122334455","logId":"sd-energy-0123456789abcdef","bootId":"12345678","sequence":89478484,"uptimeMs":4294967295,"measuredAtMs":1796124960000,"timeQuality":"phone-synchronised","storageStatus":"sd-confirmed","metrics":[$metrics]}"""
        val frame = WireFrame.encode(text)
        assertTrue(frame.size < 1536)
        val assembler = FrameAssembler()
        val messages = frame.asList().chunked(20).flatMapIndexed { index, bytes ->
            assembler.feed(bytes.toByteArray(), index * 5L)
        }
        assertEquals(listOf(FrameEvent.Message(text)), messages)
    }
    @Test fun utf8RecordReassemblesAtEveryPossibleNotificationBoundary() {
        val text = "{\"unit\":\"°C\",\"node\":\"ગુજરાત\"}"
        val frame = WireFrame.encode(text)
        for (split in 1 until frame.size) {
            val assembler = FrameAssembler()
            assertTrue(assembler.feed(frame.copyOfRange(0, split), 0).isEmpty())
            assertEquals(listOf(FrameEvent.Message(text)), assembler.feed(frame.copyOfRange(split, frame.size), 1))
        }
    }
    @Test fun corruptOversizeAndExpiredFramesRecoverForTheNextRecord() {
        val good = WireFrame.encode("{}")
        val bad = good.copyOf().apply { this[5] = if (this[5] == '0'.code.toByte()) '1'.code.toByte() else '0'.code.toByte() }
        val assembler = FrameAssembler()
        assertTrue(assembler.feed(bad, 0).single() is FrameEvent.Rejected)
        assertTrue(assembler.feed(ByteArray(WireFrame.MAX_LINE + 1) { 'x'.code.toByte() }, 1).single() is FrameEvent.Rejected)
        assertEquals(listOf(FrameEvent.Message("{}")), assembler.feed(byteArrayOf(10) + good, 2))
        assembler.feed(good.copyOfRange(0, 4), 3)
        assertNotNull(assembler.expire(5_004))
        assertEquals(listOf(FrameEvent.Message("{}")), assembler.feed(good, 5_005))
    }
    @Test fun disconnectResetAndCoalescedFramesWork() {
        val a = FrameAssembler()
        a.feed(WireFrame.encode("old").copyOfRange(0, 6), 1)
        a.reset()
        assertEquals(listOf(FrameEvent.Message("new"), FrameEvent.Message("second")), a.feed(WireFrame.encode("new") + WireFrame.encode("second"), 2))
    }
    @Test fun missingRangesFindHolesAndStayWithinRequestBudget() {
        assertEquals(listOf(SequenceRange(2, 2), SequenceRange(4, 5)), MissingRanges.find(sequenceOf(1, 3, 6), 1, 6))
        assertEquals(listOf(SequenceRange(1, 50)), MissingRanges.find(emptySequence(), 1, 1_000_000))
        assertTrue(MissingRanges.find(sequenceOf(1, 2, 3), 1, 3).isEmpty())
        assertEquals(listOf(SequenceRange(Long.MAX_VALUE, Long.MAX_VALUE)), MissingRanges.find(emptySequence(), Long.MAX_VALUE, Long.MAX_VALUE))
        assertTrue(MissingRanges.find(sequenceOf(Long.MAX_VALUE), Long.MAX_VALUE, Long.MAX_VALUE).isEmpty())
    }
}
