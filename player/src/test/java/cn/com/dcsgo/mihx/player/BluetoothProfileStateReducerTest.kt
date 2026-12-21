package cn.com.dcsgo.mihx.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BluetoothProfileStateReducerTest {

    @Test
    fun unrelatedAclDisconnectKeepsActualAudioProfiles() {
        val result = reduceBluetoothProfileState(
            currentDeviceName = "headphones",
            currentA2dpConnected = true,
            currentHfpConnected = true,
            a2dpDeviceNames = listOf("headphones"),
            hfpDeviceNames = listOf("headphones"),
        )

        assertTrue(result.isA2dpConnected)
        assertTrue(result.isHfpConnected)
        assertEquals("headphones", result.connectedDeviceName)
    }

    @Test
    fun remainingA2dpDeviceKeepsConnectionAndBecomesDisplayedDevice() {
        val result = reduceBluetoothProfileState(
            currentDeviceName = "disconnected-headphones",
            currentA2dpConnected = true,
            currentHfpConnected = false,
            a2dpDeviceNames = listOf("remaining-headphones"),
            hfpDeviceNames = emptyList(),
        )

        assertTrue(result.isA2dpConnected)
        assertEquals("remaining-headphones", result.connectedDeviceName)
    }

    @Test
    fun lastA2dpDisconnectDoesNotClearHfp() {
        val result = reduceBluetoothProfileState(
            currentDeviceName = "headphones",
            currentA2dpConnected = true,
            currentHfpConnected = true,
            a2dpDeviceNames = emptyList(),
            hfpDeviceNames = listOf("car-kit"),
        )

        assertFalse(result.isA2dpConnected)
        assertTrue(result.isHfpConnected)
        assertEquals("car-kit", result.connectedDeviceName)
    }

    @Test
    fun unavailableProfilesPreservePreviousState() {
        val result = reduceBluetoothProfileState(
            currentDeviceName = "headphones",
            currentA2dpConnected = true,
            currentHfpConnected = true,
            a2dpDeviceNames = null,
            hfpDeviceNames = null,
        )

        assertTrue(result.isA2dpConnected)
        assertTrue(result.isHfpConnected)
        assertEquals("headphones", result.connectedDeviceName)
    }

    @Test
    fun finalAudioProfileDisconnectClearsBothProfiles() {
        val result = reduceBluetoothProfileState(
            currentDeviceName = "headphones",
            currentA2dpConnected = true,
            currentHfpConnected = true,
            a2dpDeviceNames = emptyList(),
            hfpDeviceNames = emptyList(),
        )

        assertFalse(result.isA2dpConnected)
        assertFalse(result.isHfpConnected)
        assertEquals(null, result.connectedDeviceName)
    }
}
