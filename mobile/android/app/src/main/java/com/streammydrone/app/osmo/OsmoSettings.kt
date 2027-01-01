package com.streammydrone.app.osmo

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.util.Base64
import androidx.core.content.edit
import com.streammydrone.app.AndroidKeystoreProfileCipher
import com.streammydrone.app.EncryptedSecret
import com.streammydrone.app.LanKind
import com.streammydrone.app.lanKind
import com.streammydrone.app.localIpv4Addresses
import org.json.JSONObject

/** The network the camera joins to reach this phone. */
internal enum class OsmoNetwork {
    /** A Wi-Fi network both are on. */
    WIFI,

    /** This phone's own hotspot, for places without Wi-Fi. */
    HOTSPOT,
}

internal data class OsmoFound(
    /** The camera's Bluetooth address. */
    val id: String,
    val name: String,
    val model: OsmoModel,
)

/** The saved camera and how it streams. The passwords are not here; [OsmoStore] keeps them encrypted. */
internal data class OsmoSettings(
    val camera: OsmoFound,
    val network: OsmoNetwork,
    /** The name of each network, so switching between home and the field asks for nothing again. */
    val networkNames: Map<OsmoNetwork, String> = emptyMap(),
    val quality: OsmoQuality = OsmoQuality.FULL_HD,
    val stabilization: OsmoStabilization = OsmoStabilization.OFF,
) {
    val ssid: String get() = networkNames[network].orEmpty()
    val displayName: String get() = camera.model.displayName ?: camera.name.ifEmpty { "DJI" }

    fun withSsid(name: String) = copy(networkNames = networkNames + (network to name))

    fun toJson(): String = JSONObject()
        .put("id", camera.id)
        .put("name", camera.name)
        .put("model", camera.model.name)
        .put("network", network.name)
        .put("networkNames", JSONObject().apply { networkNames.forEach { (network, name) -> put(network.name, name) } })
        .put("quality", quality.name)
        .put("stabilization", stabilization.name)
        .toString()

    companion object {
        /** Null when it cannot be read: the camera is then set up again. */
        fun fromJson(raw: String): OsmoSettings? = runCatching {
            val json = JSONObject(raw)
            val names = json.getJSONObject("networkNames")
            OsmoSettings(
                camera = OsmoFound(json.getString("id"), json.getString("name"), enumValueOf(json.getString("model"))),
                network = enumValueOf(json.getString("network")),
                networkNames = OsmoNetwork.entries.filter { names.has(it.name) }.associateWith { names.getString(it.name) },
                quality = enumValueOf(json.getString("quality")),
                stabilization = enumValueOf(json.getString("stabilization")),
            )
        }.getOrNull()
    }
}

/** What Wi-Fi itself allows: a name of up to 32 bytes, and no password or one of 8 to 63 characters. */
internal fun osmoNetworkValid(ssid: String, password: String): Boolean =
    ssid.toByteArray().size in 1..32 && osmoPasswordValid(password)

internal fun osmoPasswordValid(password: String): Boolean = password.isEmpty() || password.toByteArray().size in 8..63

/**
 * This phone's address on the network the camera joins, or null when it is not on it.
 *
 * Some phones name the hotspot's interface like a second Wi-Fi (wlan1), so [wifiInterfaces], the
 * ones Android itself uses to join a Wi-Fi, tell them apart; null when Android does not say.
 */
internal fun osmoHost(network: OsmoNetwork, addresses: List<Pair<String, String>>, wifiInterfaces: Set<String>?): String? {
    val wlan = addresses.filter { (name, _) -> lanKind(name) == LanKind.WIFI }
    return when (network) {
        OsmoNetwork.WIFI -> wlan.firstOrNull { (name, _) -> wifiInterfaces == null || name in wifiInterfaces }
        OsmoNetwork.HOTSPOT -> addresses.firstOrNull { (name, _) -> lanKind(name) == LanKind.HOTSPOT }
            ?: wlan.firstOrNull { (name, _) -> wifiInterfaces != null && name !in wifiInterfaces }
    }?.second
}

/** Two parts after the port, `drone/1`: the relay takes both this and DJI Fly's `drone`. */
internal fun osmoPublishUrl(host: String): String = "rtmp://$host:1935/drone/1"

internal fun findOsmoHost(context: Context, network: OsmoNetwork): String? =
    osmoHost(network, localIpv4Addresses(), wifiInterfaces(context))

@Suppress("DEPRECATION") // The replacement reports the networks later, one by one; this answers now.
private fun wifiInterfaces(context: Context): Set<String>? = runCatching {
    val manager = context.getSystemService(ConnectivityManager::class.java)
    manager.allNetworks
        .filter { manager.getNetworkCapabilities(it)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true }
        .mapNotNull { manager.getLinkProperties(it)?.interfaceName }
        .toSet()
}.getOrNull()

/** Keeps the camera, its networks and their passwords. */
internal interface OsmoStore {
    val settings: OsmoSettings?

    /** Whether the main screen offers the camera rather than a drone. */
    var selected: Boolean

    /** Throws when the password cannot be encrypted. */
    fun save(settings: OsmoSettings, password: String)

    /** Null when it cannot be read, which is not the same as a network without a password. */
    fun password(network: OsmoNetwork): String?

    fun forget()
}

/** The passwords are encrypted with a key held by the Android Keystore, like the stream keys. */
internal class OsmoPreferencesStore(context: Context) : OsmoStore {
    private val preferences = context.getSharedPreferences("osmo_camera", Context.MODE_PRIVATE)
    private val cipher = AndroidKeystoreProfileCipher("stream-my-drone-osmo-wifi-v1", "stream-my-drone-osmo-wifi")

    override val settings: OsmoSettings?
        get() = preferences.getString(KEY_SETTINGS, null)?.let(OsmoSettings::fromJson)

    override var selected: Boolean
        get() = preferences.getBoolean(KEY_SELECTED, false)
        set(value) = preferences.edit { putBoolean(KEY_SELECTED, value) }

    override fun save(settings: OsmoSettings, password: String) {
        val secret = cipher.encrypt(settings.network.name, password)
        preferences.edit {
            putString(KEY_SETTINGS, settings.toJson())
            putString(secretKey(settings.network), "${encode(secret.iv)}:${encode(secret.ciphertext)}")
        }
    }

    override fun password(network: OsmoNetwork): String? = runCatching {
        val (iv, ciphertext) = preferences.getString(secretKey(network), null)!!.split(':').map { Base64.decode(it, Base64.NO_WRAP) }
        cipher.decrypt(network.name, EncryptedSecret(iv, ciphertext))
    }.getOrNull()

    override fun forget() {
        preferences.edit { clear() }
        runCatching { cipher.deleteKey() }
    }

    private fun secretKey(network: OsmoNetwork) = "password_${network.name}"
    private fun encode(bytes: ByteArray) = Base64.encodeToString(bytes, Base64.NO_WRAP)

    private companion object {
        const val KEY_SETTINGS = "settings"
        const val KEY_SELECTED = "selected"
    }
}
