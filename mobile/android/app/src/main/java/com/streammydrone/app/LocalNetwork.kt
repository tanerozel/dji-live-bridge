package com.streammydrone.app

import android.content.Context
import android.net.wifi.WifiManager
import java.net.Inet4Address
import java.net.NetworkInterface

enum class LanKind { WIFI, HOTSPOT, WIRED, OTHER }

data class LanAddress(val address: String, val kind: LanKind) {
    /** The address DJI Fly publishes to; the path matches the desktop app. */
    val publishUrl: String
        get() = "rtmp://$address:1935/drone"
}

/** The IPv4 address the RC 2 can reach, preferring Wi-Fi, then the phone's own hotspot. */
fun findLocalLanAddress(): LanAddress? = preferredLanAddress(localIpv4Addresses())

/** Every `(interface name, IPv4 address)` the phone has now. */
internal fun localIpv4Addresses(): List<Pair<String, String>> = runCatching {
    NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
        .filter { network -> network.isUp && !network.isLoopback }
        .flatMap { network ->
            network.inetAddresses.toList()
                .filterIsInstance<Inet4Address>()
                .filter { address -> !address.isLoopbackAddress && !address.isLinkLocalAddress }
                .mapNotNull { address -> address.hostAddress?.let { network.name to it } }
        }
}.getOrDefault(emptyList())

/**
 * Picks the best `(interface name, IPv4 address)` candidate. Mobile data, VPN and 464XLAT
 * interfaces are skipped: the RC 2 can never reach them, so showing one would only mislead.
 */
internal fun preferredLanAddress(candidates: List<Pair<String, String>>): LanAddress? =
    candidates
        .mapNotNull { (name, address) -> lanKind(name)?.let { kind -> LanAddress(address, kind) } }
        .minByOrNull { it.kind.ordinal }

/** The phone's own connection to a Wi-Fi network, for the technical details. */
data class WifiLink(val rssiDbm: Int, val frequencyMhz: Int, val linkSpeedMbps: Int)

/**
 * The phone's Wi-Fi connection, or null without one (the phone may be the hotspot instead).
 * The deprecated call still reports signal, band and speed on every Android version the app
 * supports, and needs no location access for them.
 */
@Suppress("DEPRECATION")
fun currentWifiLink(context: Context): WifiLink? = runCatching {
    context.applicationContext.getSystemService(WifiManager::class.java)?.connectionInfo
        ?.takeIf { info -> info.rssi > NO_SIGNAL_DBM && info.frequency > 0 }
        ?.let { info -> WifiLink(info.rssi, info.frequency, info.linkSpeed) }
}.getOrNull()

/** What Android reports as the signal of a Wi-Fi that is not connected. */
private const val NO_SIGNAL_DBM = -127

/** 2 for 2.4 GHz, 5 for 5 GHz, 6 for 6 GHz. */
internal fun wifiBand(frequencyMhz: Int): Int = when {
    frequencyMhz < 3_000 -> 2
    frequencyMhz < 5_925 -> 5
    else -> 6
}

/**
 * The phone's recent Wi-Fi samples, to name the cause of a freezing picture. A router that
 * gives 2.4 and 5 GHz one name makes the phone switch bands at the edge of 5 GHz coverage, and
 * every switch pauses the picture for a moment (seen on 2026-09-25: 7 switches in 15 minutes).
 */
internal class WifiWatch {
    private val samples = ArrayDeque<Pair<Long, WifiLink>>()

    /** Adds a sample taken at [nowMs] (monotonic). A missing link is skipped: mid-switch, Android reports none. */
    fun add(nowMs: Long, link: WifiLink?) {
        if (link != null) samples.addLast(nowMs to link)
        while (samples.firstOrNull()?.let { nowMs - it.first > ROAMING_WINDOW_MS } == true) samples.removeFirst()
    }

    /** Whether the phone changed bands often enough lately to explain freezes. */
    fun isRoaming(): Boolean =
        samples.zipWithNext().count { (a, b) -> wifiBand(a.second.frequencyMhz) != wifiBand(b.second.frequencyMhz) } >=
            ROAMING_SWITCHES

    /** The current signal in dBm when it stayed weak for the last [WEAK_PERIOD_MS]; otherwise null. */
    fun weakSignalDbm(nowMs: Long): Int? {
        val recent = samples.filter { nowMs - it.first <= WEAK_PERIOD_MS }
        val covered = recent.firstOrNull()?.let { nowMs - it.first >= WEAK_PERIOD_MS * 2 / 3 } == true
        if (!covered || recent.any { it.second.rssiDbm > WEAK_SIGNAL_DBM }) return null
        return recent.last().second.rssiDbm
    }

    private companion object {
        const val ROAMING_WINDOW_MS = 5 * 60_000L
        const val ROAMING_SWITCHES = 2
        const val WEAK_PERIOD_MS = 30_000L
        const val WEAK_SIGNAL_DBM = -70
    }
}

internal fun lanKind(interfaceName: String): LanKind? {
    val name = interfaceName.lowercase()
    return when {
        UNREACHABLE_PREFIXES.any(name::startsWith) -> null
        HOTSPOT_PREFIXES.any(name::startsWith) -> LanKind.HOTSPOT
        name.startsWith("wlan") -> LanKind.WIFI
        WIRED_PREFIXES.any(name::startsWith) -> LanKind.WIRED
        else -> LanKind.OTHER
    }
}

private val UNREACHABLE_PREFIXES = listOf(
    "rmnet", "rev_rmnet", "ccmni", "seth", "wwan", "pdp", "clat", "v4-", "tun", "ppp", "ipsec", "dummy",
)
private val HOTSPOT_PREFIXES = listOf("swlan", "softap", "ap")
private val WIRED_PREFIXES = listOf("eth", "rndis", "usb", "ncm")
