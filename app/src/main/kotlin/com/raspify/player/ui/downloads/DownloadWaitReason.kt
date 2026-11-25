@file:OptIn(UnstableApi::class)

package com.raspify.player.ui.downloads

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.scheduler.Requirements

/** Why queued downloads are not running right now ([downloadWaitReason]). */
enum class DownloadWaitReason {
    /** Nothing holds them back. */
    NONE,

    /** No network at all. */
    NETWORK,

    /** "Scarica solo con Wi-Fi" is on and the network is metered (mobile data). */
    WIFI,

    /**
     * A network is connected but Android did not validate its internet access (a Wi-Fi without internet): the
     * download manager waits for a validated network although a LAN server can still be streamed from.
     */
    INTERNET,
}

/**
 * Why downloads wait, from the download manager's unmet requirements ([notMetRequirements], `Requirements` flags) and
 * the app's own view of the network ([online], [metered]) and of "Scarica solo con Wi-Fi" ([wifiOnly]).
 *
 * Media3 reports both network flags as unmet when the default network is not validated, and only the unmetered flag
 * on a validated metered network, so the flags alone cannot tell "mobile data" from "Wi-Fi without internet": the
 * metered state decides between [DownloadWaitReason.WIFI] and [DownloadWaitReason.INTERNET].
 */
fun downloadWaitReason(notMetRequirements: Int, online: Boolean, metered: Boolean, wifiOnly: Boolean): DownloadWaitReason {
    val networkUnmet = (notMetRequirements and (Requirements.NETWORK or Requirements.NETWORK_UNMETERED)) != 0
    return when {
        !online -> DownloadWaitReason.NETWORK
        wifiOnly && metered -> DownloadWaitReason.WIFI
        networkUnmet -> DownloadWaitReason.INTERNET
        else -> DownloadWaitReason.NONE
    }
}
