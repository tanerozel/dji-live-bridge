package com.streammydrone.app.osmo

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private fun bytes(vararg values: Int) = ByteArray(values.size) { values[it].toByte() }
private fun hex(data: ByteArray) = data.joinToString("") { "%02x".format(it) }

private fun request(model: OsmoModel, url: String = "rtmp://192.168.1.59/live/1") =
    OsmoRequest(model, "Home", "secret123", url, OsmoQuality.FULL_HD)

private fun answer(id: Int, vararg payload: Int) = OsmoMessage(0, id, 0, bytes(*payload))

/**
 * The expected bytes of the start and the advertisements come from Moblin's own tests, which hold
 * what real cameras took and sent. The iPhone app's OsmoTests.swift checks the same ones.
 */
class OsmoProtocolTest {
    @Test
    fun `the header checksum is DJI's`() {
        // The start of DJI's well-known 13-byte messages.
        assertEquals(0x33, osmoCrc8(bytes(0x55, 0x0D, 0x04)))
    }

    @Test
    fun `messages survive splitting, joining and noise`() {
        val first = OsmoMessage(0x0702, 0x8092, 0x450740, bytes(0, 1))
        val second = OsmoMessage(0x0802, 0xEAC8, 0x8E0240, ByteArray(300) { 0x55 })
        val broken = first.encoded().also { it[11] = (it[11].toInt() xor 0xFF).toByte() }
        val all = bytes(0x01, 0x55, 0x00) + first.encoded() + broken + second.encoded()
        assertEquals(listOf(first, second), OsmoFrameReader().read(all))
        val split = OsmoFrameReader()
        assertEquals(listOf(first, second), all.flatMap { split.read(byteArrayOf(it)) })
    }

    @Test
    fun `an Action 4 starts with the known bytes`() {
        assertEquals(
            "0031000a7017020003000000260072746d703a2f2f3131302e3134342e392e3234303a313933352f7075626c6973682f6c697665",
            hex(osmoStartPayload(request(OsmoModel.ACTION_4, "rtmp://110.144.9.240:1935/publish/live"))),
        )
    }

    @Test
    fun `a Pocket 4P gets H264 as JSON`() {
        val payload = osmoStartPayload(request(OsmoModel.POCKET_4_PRO))
        // Moblin's start with "HEVC" and true is 161 bytes: "AVC" is one shorter, false one longer.
        assertEquals(161, payload.size)
        assertEquals("019e00" + "0a7017020103000000" + "9300", hex(payload.copyOf(14)))
        val text = String(payload.copyOfRange(14, payload.size))
        assertTrue(text, "rtmp:\\/\\/192.168.1.59\\/live\\/1" in text)
        val json = JSONObject(text)
        assertEquals("AVC", json.getString("codec"))
        assertEquals("rtmp://192.168.1.59/live/1", json.getString("rtmpAddress"))
        assertEquals("landscape", json.getString("orientation"))
        assertFalse(json.getBoolean("EnhancedRTMP"))
        assertFalse(json.getBoolean("supportStopLive"))
        assertEquals(0, json.getInt("watermark"))
    }

    @Test
    fun `models are known by their advertisement`() {
        // Android hands the company number over apart from the rest.
        assertEquals(
            OsmoModel.ACTION_6,
            OsmoModel.fromAdvertisement(bytes(0x18, 0x00, 0xFA, 0x0C, 0x9A, 0xE6, 0xA0, 0x97, 0x56, 0x00)),
        )
        assertEquals(
            OsmoModel.POCKET_4_PRO,
            OsmoModel.fromAdvertisement(bytes(0x00, 0x00, 0x00, 0xCF, 0x00, 0x04, 0x76, 0xEA, 0x8B, 0x20, 0xDA, 0x00, 0x00, 0x10)),
        )
        assertEquals(OsmoModel.UNKNOWN, OsmoModel.fromAdvertisement(bytes(0x00, 0x00)))
        assertNull(OsmoModel.fromAdvertisement(bytes(0x00)))
    }

    @Test
    fun `the longest address still fits one iPhone-sized write`() {
        val session = OsmoSession(request(OsmoModel.POCKET_4_PRO, "rtmp://192.168.100.100:1935/drone/1"), maxMessage = 182)
        session.begin()
        session.received(answer(0x8092, 0, 1))
        session.received(answer(0xEAC8, 0))
        session.received(answer(0x8C12, 0))
        val last = session.received(answer(0x8C19, 0, 0))
        assertEquals(OsmoSession.Stage.STARTING, session.stage)
        assertEquals("the start and its confirmation", 2, last.size)
        assertTrue(last[0].encoded().size <= 182)
    }

    @Test
    fun `stabilization is sent before the start, with the model's own code`() {
        for ((model, family) in listOf(OsmoModel.ACTION_4 to 0x08, OsmoModel.OSMO_360 to 0x1A)) {
            val session = OsmoSession(request(model))
            session.begin()
            session.received(answer(0x8092, 0, 1))
            session.received(answer(0xEAC8, 0))
            session.received(answer(0x8C12, 0))
            val configure = session.received(answer(0x8C19, 0, 0)).single()
            assertEquals(OsmoSession.Stage.CONFIGURING, session.stage)
            assertEquals(hex(bytes(1, 1, family, 0, 1, 0)), hex(configure.payload))
            session.received(answer(0x8C2D, 0))
            assertEquals(OsmoSession.Stage.STARTING, session.stage)
        }
    }

    @Test
    fun `a refused network ends the conversation`() {
        val session = OsmoSession(request(OsmoModel.POCKET_3))
        session.begin()
        for (id in listOf(0x8092, 0xEAC8, 0x8C12)) session.received(answer(id, 0, 1))
        assertEquals(OsmoSession.Stage.JOINING_WIFI, session.stage)
        assertTrue(session.received(answer(0x8C19, 0, 1)).isEmpty())
        assertEquals(OsmoSession.Stage.WIFI_REJECTED, session.stage)
    }
}

class OsmoSettingsTest {
    @Test
    fun `the address follows the chosen network`() {
        val samsung = listOf("rmnet0" to "10.1.2.3", "wlan0" to "192.168.1.20", "swlan0" to "192.168.43.1")
        assertEquals("192.168.1.20", osmoHost(OsmoNetwork.WIFI, samsung, setOf("wlan0")))
        assertEquals("192.168.43.1", osmoHost(OsmoNetwork.HOTSPOT, samsung, setOf("wlan0")))
        // A Pixel names its hotspot like a second Wi-Fi.
        val pixel = listOf("wlan1" to "10.20.30.1")
        assertEquals("10.20.30.1", osmoHost(OsmoNetwork.HOTSPOT, pixel, emptySet()))
        assertNull(osmoHost(OsmoNetwork.WIFI, pixel, emptySet()))
        val pixelWithWifi = listOf("wlan0" to "192.168.1.20", "wlan1" to "10.20.30.1")
        assertEquals("192.168.1.20", osmoHost(OsmoNetwork.WIFI, pixelWithWifi, setOf("wlan0")))
        assertEquals("10.20.30.1", osmoHost(OsmoNetwork.HOTSPOT, pixelWithWifi, setOf("wlan0")))
        // The hotspot is off.
        assertNull(osmoHost(OsmoNetwork.HOTSPOT, listOf("wlan0" to "192.168.1.20"), setOf("wlan0")))
        // Android did not say which is which: only a certain hotspot counts as one.
        assertNull(osmoHost(OsmoNetwork.HOTSPOT, pixel, null))
        assertEquals("192.168.1.20", osmoHost(OsmoNetwork.WIFI, pixelWithWifi, null))
        assertEquals("rtmp://192.168.43.1:1935/drone/1", osmoPublishUrl("192.168.43.1"))
    }

    @Test
    fun `networks follow Wi-Fi's own limits`() {
        assertTrue(osmoNetworkValid("Home", ""))
        assertTrue(osmoNetworkValid("Ev", "12345678"))
        assertFalse(osmoNetworkValid("Ev", "1234567"))
        assertFalse(osmoNetworkValid("", "12345678"))
        assertFalse(osmoNetworkValid("ş".repeat(17), ""))
    }

    @Test
    fun `settings survive being saved, broken ones are set up again`() {
        val settings = OsmoSettings(OsmoDemoBluetooth.CAMERA, OsmoNetwork.HOTSPOT, quality = OsmoQuality.HD)
            .withSsid("Taner's phone")
            .copy(network = OsmoNetwork.WIFI, stabilization = OsmoStabilization.ROCK_STEADY)
            .withSsid("Ev \"5G\"")
        assertEquals(settings, OsmoSettings.fromJson(settings.toJson()))
        assertEquals("Taner's phone", settings.copy(network = OsmoNetwork.HOTSPOT).ssid)
        assertNull(OsmoSettings.fromJson("""{"id":"x"}"""))
        assertNull(OsmoSettings.fromJson(settings.toJson().replace("POCKET_4_PRO", "POCKET_9")))
    }
}

/** Time that passes only when told to. */
private class FakeClock : OsmoClock {
    private class Timer(val at: Long, val action: () -> Unit)

    private val timers = mutableListOf<Timer>()
    private var now = 0L

    override fun after(ms: Long, action: () -> Unit): () -> Unit {
        val timer = Timer(now + ms, action)
        timers += timer
        return { timers -= timer }
    }

    fun pass(ms: Long) {
        val end = now + ms
        while (true) {
            val next = timers.filter { it.at <= end }.minByOrNull { it.at } ?: break
            timers -= next
            now = next.at
            next.action()
        }
        now = end
    }
}

private class MemoryStore : OsmoStore {
    override var settings: OsmoSettings? = null
    override var selected = false
    val passwords = mutableMapOf<OsmoNetwork, String>()

    override fun save(settings: OsmoSettings, password: String) {
        this.settings = settings
        passwords[settings.network] = password
    }

    override fun password(network: OsmoNetwork) = passwords[network]
    override fun forget() {
        settings = null
        selected = false
        passwords.clear()
    }
}

class OsmoCameraTest {
    private val clock = FakeClock()
    private val bluetooth = OsmoDemoBluetooth(clock)
    private val store = MemoryStore()
    private val log = mutableListOf<String>()
    private var hosts = mapOf(OsmoNetwork.HOTSPOT to "192.168.43.1")

    private fun camera(network: OsmoNetwork = OsmoNetwork.HOTSPOT): OsmoCamera {
        val camera = OsmoCamera(bluetooth, store, clock, { hosts[it] }, { log += it })
        camera.save(OsmoSettings(OsmoDemoBluetooth.CAMERA, network).withSsid("Taner's phone"), "secret123")
        return camera
    }

    /** Long enough for the whole conversation, too short for any limit. */
    private fun talk() = clock.pass(10_000)

    private fun OsmoCamera.streaming(): OsmoCamera {
        start()
        talk()
        assertEquals(OsmoState.Starting(OsmoStep.PICTURE), state)
        relayChanged("publishing", true)
        assertEquals(OsmoState.Streaming, state)
        return this
    }

    @Test
    fun `it starts, streams and stops`() {
        val camera = camera().streaming()
        assertTrue(bluetooth.sent.any { "192.168.43.1:1935" in String(it.payload) })
        camera.stop()
        assertEquals(OsmoState.Stopping, camera.state)
        talk()
        assertEquals(OsmoState.Off, camera.state)
        val sent = bluetooth.sent.size
        camera.relayChanged("listening", false)
        clock.pass(120_000)
        assertEquals("a stopped camera is not started again", OsmoState.Off, camera.state)
        assertEquals(sent, bluetooth.sent.size)
    }

    @Test
    fun `the log holds no name, password or address`() {
        camera().streaming()
        assertTrue(log.isNotEmpty())
        for (secret in listOf("secret123", "Taner", "192.168")) assertFalse(secret, secret in log.joinToString())
    }

    @Test
    fun `a refused network says so`() {
        bluetooth.refusesWifi = true
        val camera = camera()
        camera.start()
        talk()
        assertEquals(OsmoState.Failed(OsmoFailure.WIFI), camera.state)
        assertFalse(camera.isRunning)
    }

    @Test
    fun `it asks for the approval on the camera`() {
        bluetooth.asksForApproval = true
        val camera = camera()
        camera.start()
        clock.pass(OsmoDemoBluetooth.DELAY_MS * 2)
        assertTrue(camera.needsApproval)
        talk()
        assertEquals(OsmoState.Starting(OsmoStep.PICTURE), camera.state)
        assertFalse(camera.needsApproval)
    }

    @Test
    fun `each network says what is missing`() {
        hosts = emptyMap()
        val onWifi = camera(OsmoNetwork.WIFI)
        onWifi.start()
        assertEquals(OsmoState.Failed(OsmoFailure.PHONE_NETWORK), onWifi.state)
        val onHotspot = camera(OsmoNetwork.HOTSPOT)
        onHotspot.start()
        assertEquals(OsmoState.Failed(OsmoFailure.HOTSPOT_OFF), onHotspot.state)
        store.passwords.clear()
        onHotspot.start()
        assertEquals(OsmoState.Failed(OsmoFailure.PASSWORD), onHotspot.state)
    }

    @Test
    fun `a picture that never comes fails`() {
        val camera = camera()
        camera.start()
        talk()
        clock.pass(OsmoCamera.PICTURE_MS)
        assertEquals(OsmoState.Failed(OsmoFailure.NO_PICTURE), camera.state)
    }

    @Test
    fun `a lost picture starts the camera again, but not for ever`() {
        val camera = camera().streaming()
        camera.relayChanged("listening", false)
        assertEquals("a short gap changes nothing", OsmoState.Streaming, camera.state)
        clock.pass(OsmoCamera.RESTART_MS)
        assertEquals(OsmoState.Starting(OsmoStep.CAMERA), camera.state)
        talk()
        camera.relayChanged("publishing", true)
        assertEquals(OsmoState.Streaming, camera.state)

        bluetooth.refusesWifi = true
        camera.relayChanged("listening", false)
        clock.pass(600_000)
        assertEquals(OsmoState.Failed(OsmoFailure.WIFI), camera.state)
        assertEquals(1 + OsmoCamera.MAX_RESTARTS, log.count { it.startsWith("restart ") })
    }

    @Test
    fun `a picture that comes back by itself needs no restart`() {
        val camera = camera().streaming()
        camera.relayChanged("listening", false)
        clock.pass(OsmoCamera.RESTART_MS - 1)
        camera.relayChanged("publishing", true)
        clock.pass(60_000)
        assertEquals(OsmoState.Streaming, camera.state)
        assertFalse(log.any { it.startsWith("restart ") })
    }

    @Test
    fun `closing the receiver stops the camera`() {
        val camera = camera().streaming()
        camera.relayClosed()
        assertEquals(OsmoState.Stopping, camera.state)
        talk()
        assertEquals(OsmoState.Off, camera.state)
    }

    @Test
    fun `losing Bluetooth matters only until the camera was told to start`() {
        val camera = camera()
        camera.start()
        clock.pass(OsmoDemoBluetooth.DELAY_MS * 2)
        bluetooth.onEvent(OsmoBluetoothEvent.Disconnected)
        assertEquals(OsmoState.Failed(OsmoFailure.DISCONNECTED), camera.state)

        camera.start()
        talk()
        bluetooth.onEvent(OsmoBluetoothEvent.Disconnected)
        camera.relayChanged("publishing", true)
        bluetooth.onEvent(OsmoBluetoothEvent.Unavailable(OsmoFailure.BLUETOOTH_OFF))
        assertEquals(OsmoState.Streaming, camera.state)
    }

    @Test
    fun `forgetting removes the camera and its passwords`() {
        val camera = camera()
        assertTrue(camera.selected)
        camera.forget()
        assertFalse(camera.selected)
        assertNull(camera.settings)
        assertTrue(store.passwords.isEmpty())
    }
}
