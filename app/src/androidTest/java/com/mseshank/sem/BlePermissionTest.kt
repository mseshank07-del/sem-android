package com.mseshank.sem

import android.content.Context
import android.content.ContextWrapper
import android.content.pm.PackageManager
import androidx.test.platform.app.InstrumentationRegistry
import com.mseshank.sem.data.ble.BleTransport
import org.junit.Assert.*
import org.junit.Test

class BlePermissionTest {
    @Test fun deniedPermissionStopsBeforeAnyRadioOperationAndDisconnectIsSafe() {
        val denied = object : ContextWrapper(InstrumentationRegistry.getInstrumentation().targetContext) {
            override fun checkSelfPermission(permission: String): Int = PackageManager.PERMISSION_DENIED
        }
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            BleTransport(denied).use { transport ->
                transport.scan()
                assertEquals("Permission needed", transport.state.value.phase)
                assertFalse(transport.state.value.ready)
                transport.connect("00:00:00:00:00:00")
                assertEquals("Permission needed", transport.state.value.phase)
                assertFalse(transport.send("{}"))
                transport.disconnect()
                assertEquals("Disconnected", transport.state.value.phase)
            }
        }
    }
}
