package com.streammydrone.app.osmo

/**
 * A camera made of code, because the emulator reaches no real one. In a debug build, started with
 * `am start ... --es osmo_demo yes`, the app finds it and it answers like a camera; `wifi` refuses
 * the network, `approve` waits to be accepted. It sends no picture; publish one to the relay with
 * FFmpeg. The release build leaves it out.
 */
internal class OsmoDemoBluetooth(private val clock: OsmoClock) : OsmoBluetooth {
    override var onEvent: (OsmoBluetoothEvent) -> Unit = {}
    override val maxMessage = 182
    var refusesWifi = false
    var asksForApproval = false
    val sent = mutableListOf<OsmoMessage>()
    private var run = 0

    override fun scan() = emit(OsmoBluetoothEvent.Found(CAMERA))
    override fun stopScan() = Unit
    override fun connect(camera: OsmoFound) = emit(OsmoBluetoothEvent.Ready)

    override fun disconnect() {
        run++
    }

    override fun send(message: OsmoMessage) {
        sent += message
        // A start is followed by its confirmation, which answers like a stop and means nothing.
        val answer = when (message.type) {
            0x450740 -> byteArrayOf(0, if (asksForApproval) 2 else 1)
            0x470740 -> byteArrayOf(0, if (refusesWifi) 1 else 0)
            else -> byteArrayOf(0)
        }
        emit(OsmoBluetoothEvent.Received(OsmoMessage(message.target, message.id, message.type, answer)))
        if (message.type == 0x450740 && asksForApproval) {
            emit(OsmoBluetoothEvent.Received(OsmoMessage(message.target, 1, 0x460740, byteArrayOf(1))), DELAY_MS * 4)
        }
    }

    private fun emit(event: OsmoBluetoothEvent, delay: Long = DELAY_MS) {
        val current = run
        clock.after(delay) { if (run == current) onEvent(event) }
    }

    companion object {
        const val DELAY_MS = 700L
        val CAMERA = OsmoFound("D0:D0:D0:00:00:01", "OsmoPocket4P-DEMO", OsmoModel.POCKET_4_PRO)

        /** The demo asked for at the app's start, if any. */
        var mode: String? = null

        fun create(clock: OsmoClock): OsmoDemoBluetooth? = mode?.let { mode ->
            OsmoDemoBluetooth(clock).apply {
                refusesWifi = mode == "wifi"
                asksForApproval = mode == "approve"
            }
        }
    }
}
