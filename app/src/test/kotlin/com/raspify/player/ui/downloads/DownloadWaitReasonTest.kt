package com.raspify.player.ui.downloads

import org.junit.Assert.assertEquals
import org.junit.Test

class DownloadWaitReasonTest {

    // Requirements.NETWORK = 1, Requirements.NETWORK_UNMETERED = 2, Requirements.DEVICE_STORAGE_NOT_LOW = 16.
    private val network = 1
    private val unmetered = 2

    @Test
    fun noNetworkWaitsForNetwork() {
        assertEquals(DownloadWaitReason.NETWORK, downloadWaitReason(network, online = false, metered = false, wifiOnly = false))
    }

    @Test
    fun meteredWithWifiOnlyWaitsForWifi() {
        assertEquals(DownloadWaitReason.WIFI, downloadWaitReason(unmetered, online = true, metered = true, wifiOnly = true))
    }

    @Test
    fun unvalidatedWifiWaitsForInternet() {
        // Media3 reports the requested network flags as unmet when the default network is not validated.
        assertEquals(DownloadWaitReason.INTERNET, downloadWaitReason(unmetered, online = true, metered = false, wifiOnly = true))
        assertEquals(DownloadWaitReason.INTERNET, downloadWaitReason(network, online = true, metered = false, wifiOnly = false))
        assertEquals(DownloadWaitReason.INTERNET, downloadWaitReason(network, online = true, metered = true, wifiOnly = false))
    }

    @Test
    fun metRequirementsStartNow() {
        assertEquals(DownloadWaitReason.NONE, downloadWaitReason(0, online = true, metered = false, wifiOnly = true))
        assertEquals(DownloadWaitReason.NONE, downloadWaitReason(0, online = true, metered = true, wifiOnly = false))
        // Only a non-network requirement unmet (storage): not a network wait.
        assertEquals(DownloadWaitReason.NONE, downloadWaitReason(16, online = true, metered = false, wifiOnly = false))
    }
}
