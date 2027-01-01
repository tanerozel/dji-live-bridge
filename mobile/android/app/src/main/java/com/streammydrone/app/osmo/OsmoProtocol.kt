package com.streammydrone.app.osmo

/*
 * What a DJI Osmo camera is told over Bluetooth to join a Wi-Fi network and send its picture to an
 * RTMP address, as DJI Mimo does. DJI does not publish this; the messages are based on Moblin
 * (https://github.com/eerimoq/moblin), Copyright (c) 2023 Erik Moqvist, MIT License (see
 * assets/licenses/Moblin-LICENSE.txt). The iPhone app's OsmoProtocol.swift is the same code.
 */

internal enum class OsmoModel(val displayName: String?) {
    ACTION_2("DJI Action 2"),
    ACTION_3("Osmo Action 3"),
    ACTION_4("Osmo Action 4"),
    ACTION_5_PRO("Osmo Action 5 Pro"),
    ACTION_6("Osmo Action 6"),
    POCKET_3("Osmo Pocket 3"),
    POCKET_4("Osmo Pocket 4"),
    POCKET_4_PRO("Osmo Pocket 4P"),
    OSMO_360("Osmo 360"),
    UNKNOWN(null),
    ;

    /** These take the stabilization with the start; the others keep their own setting. */
    val takesStabilization: Boolean get() = this in setOf(ACTION_4, ACTION_5_PRO, ACTION_6, OSMO_360)

    /** These take the start as JSON, which also names the codec. */
    val takesJsonStart: Boolean get() = this in setOf(ACTION_6, POCKET_4, POCKET_4_PRO)

    /** These start only after a second, confirming message. */
    val needsStartConfirmation: Boolean get() = this in setOf(ACTION_5_PRO, ACTION_6, POCKET_4, POCKET_4_PRO, OSMO_360)

    companion object {
        /** Bluetooth's company numbers of DJI, and of Xtra, the name the same cameras are sold under in the US. */
        val COMPANIES = listOf(0x08AA, 0xF7AA)

        /** Reads the manufacturer data of a Bluetooth advertisement, without its company number. */
        fun fromAdvertisement(data: ByteArray): OsmoModel? {
            if (data.size < 2) return null
            return when (data.uint16(0)) {
                0x0010 -> ACTION_2
                0x0012 -> ACTION_3
                0x0014 -> ACTION_4
                0x0015 -> ACTION_5_PRO
                0x0017 -> OSMO_360
                0x0018, 0x0118 -> ACTION_6
                0x0020 -> POCKET_3
                0x0021 -> POCKET_4
                // Newer cameras leave the model empty and name the product further on.
                0x0000 -> if (data.size >= 12 && data.uint16(10) == 0x00DA) POCKET_4_PRO else UNKNOWN
                else -> UNKNOWN
            }
        }
    }
}

internal enum class OsmoQuality(val label: String, val bitrateKbps: Int, val code: Int) {
    FULL_HD("1080p · 6 Mbps", 6_000, 0x0A),
    HD("720p · 4 Mbps", 4_000, 0x04),
}

/** [displayName]: DJI's own names, the same in every language; null for off. */
internal enum class OsmoStabilization(val displayName: String?, val code: Int) {
    OFF(null, 0),
    ROCK_STEADY("RockSteady", 1),
    ROCK_STEADY_PLUS("RockSteady+", 3),
    HORIZON_BALANCING("HorizonBalancing", 4),
    HORIZON_STEADY("HorizonSteady", 2),
}

/**
 * One message to or from the camera: a checked header, who it is for, its number and a body.
 * An answer carries the number of the message it answers.
 */
internal class OsmoMessage(val target: Int, val id: Int, val type: Int, val payload: ByteArray) {
    fun encoded(): ByteArray {
        val length = OVERHEAD + payload.size
        val start = bytes(0x55, length, 0x04 or (length shr 8 and 0x03))
        val body = start + bytes(osmoCrc8(start)) + le16(target) + le16(id) + bytes(type, type shr 8, type shr 16) + payload
        return body + le16(osmoCrc16(body))
    }

    /** What the camera said, for the log: short answers hold a result code; of a long one only the length is kept. */
    override fun toString(): String {
        val body = if (payload.size <= 8) payload.joinToString("") { "%02x".format(it) } else "${payload.size} bytes"
        return "type %06x id %04x [%s]".format(type, id, body)
    }

    override fun equals(other: Any?) = other is OsmoMessage && target == other.target && id == other.id &&
        type == other.type && payload.contentEquals(other.payload)

    override fun hashCode() = id * 31 + type

    companion object {
        const val OVERHEAD = 13

        /** Null when a checksum is wrong. */
        fun decode(frame: ByteArray): OsmoMessage? {
            val end = frame.size - 2
            if (frame.size < OVERHEAD || osmoCrc16(frame.copyOf(end)) != frame.uint16(end)) return null
            return OsmoMessage(
                target = frame.uint16(4),
                id = frame.uint16(6),
                type = frame.uint16(8) or (frame.uint8(10) shl 16),
                payload = frame.copyOfRange(11, end),
            )
        }
    }
}

/** Puts messages together from what Bluetooth delivers, which may hold a part of one or several. */
internal class OsmoFrameReader {
    private var buffer = ByteArray(0)

    fun read(data: ByteArray): List<OsmoMessage> {
        buffer += data
        val messages = mutableListOf<OsmoMessage>()
        while (true) {
            val start = buffer.indexOf(0x55)
            if (start < 0) {
                buffer = ByteArray(0)
                break
            }
            drop(start)
            if (buffer.size < 4) break
            val length = buffer.uint8(1) or (buffer.uint8(2) and 0x03 shl 8)
            if (osmoCrc8(buffer.copyOf(3)) != buffer.uint8(3) || length < OsmoMessage.OVERHEAD) {
                // Not a header after all: look for the next one.
                drop(1)
                continue
            }
            if (buffer.size < length) break
            OsmoMessage.decode(buffer.copyOf(length))?.let(messages::add)
            drop(length)
        }
        return messages
    }

    private fun drop(count: Int) {
        buffer = buffer.copyOfRange(count, buffer.size)
    }
}

internal fun osmoCrc8(data: ByteArray): Int = crc(data, 0x77, 0x8C)

internal fun osmoCrc16(data: ByteArray): Int = crc(data, 0x3692, 0x8408)

private fun crc(data: ByteArray, initial: Int, polynomial: Int): Int = data.fold(initial) { crc, byte ->
    (0 until 8).fold(crc xor (byte.toInt() and 0xFF)) { value, _ ->
        if (value and 1 == 1) value shr 1 xor polynomial else value shr 1
    }
}

private fun bytes(vararg values: Int) = ByteArray(values.size) { values[it].toByte() }
private fun le16(value: Int) = bytes(value, value shr 8)
private fun ByteArray.uint8(index: Int) = this[index].toInt() and 0xFF
private fun ByteArray.uint16(index: Int) = uint8(index) or (uint8(index + 1) shl 8)

/** What the camera is asked to do. Holds the network's password: never log it. */
internal class OsmoRequest(
    val model: OsmoModel,
    val ssid: String,
    val password: String,
    val url: String,
    val quality: OsmoQuality,
    val stabilization: OsmoStabilization = OsmoStabilization.OFF,
)

/**
 * The conversation that starts the camera's stream, without Bluetooth itself: each answer leads to
 * the next message. Pair (the camera may ask its user), end a stream left over, prepare, Wi-Fi,
 * stabilization where the model takes it, start.
 */
internal class OsmoSession(
    private val request: OsmoRequest,
    /** The longest message Bluetooth takes at once. */
    private val maxMessage: Int = 512,
) {
    enum class Stage {
        NEW, CHECKING_PAIRING, WAITING_FOR_APPROVAL, ENDING_OLD_STREAM, PREPARING, JOINING_WIFI, WIFI_REJECTED,
        CONFIGURING, STARTING, STARTED, STOPPING, STOPPED,
    }

    var stage = Stage.NEW
        private set

    /** The first message, once Bluetooth is ready for it. */
    fun begin(): List<OsmoMessage> {
        stage = Stage.CHECKING_PAIRING
        // The identity Moblin introduces itself with, then the name the camera remembers the app by.
        val identity = packed("284ae5b8d76b3375a04a6417ad71bea3")
        return listOf(OsmoMessage(0x0702, PAIR, 0x450740, identity + packed("smd1")))
    }

    /** The messages that follow from what the camera said; none when it only told its status. */
    fun received(message: OsmoMessage): List<OsmoMessage> = when {
        stage == Stage.CHECKING_PAIRING && message.id == PAIR ->
            // Anything but "already paired" means the camera now asks its user.
            if (message.payload.contentEquals(bytes(0x00, 0x01))) {
                endOldStream()
            } else {
                stage = Stage.WAITING_FOR_APPROVAL
                emptyList()
            }
        // Which message reports the approval is not known; going on with the first is what is known to work.
        stage == Stage.WAITING_FOR_APPROVAL -> endOldStream()
        stage == Stage.ENDING_OLD_STREAM && message.id == STOP -> {
            stage = Stage.PREPARING
            listOf(OsmoMessage(0x0802, PREPARE, 0xE10240, bytes(0x1A)))
        }
        stage == Stage.PREPARING && message.id == PREPARE -> {
            stage = Stage.JOINING_WIFI
            listOf(OsmoMessage(0x0702, WIFI, 0x470740, packed(request.ssid) + packed(request.password)))
        }
        stage == Stage.JOINING_WIFI && message.id == WIFI -> when {
            !message.payload.contentEquals(bytes(0x00, 0x00)) -> {
                stage = Stage.WIFI_REJECTED
                emptyList()
            }
            request.model.takesStabilization -> {
                stage = Stage.CONFIGURING
                // The Action 4 and 6 share one code here, the Action 5 Pro and Osmo 360 another.
                val family = if (request.model == OsmoModel.ACTION_4 || request.model == OsmoModel.ACTION_6) 0x08 else 0x1A
                listOf(OsmoMessage(0x0102, CONFIGURE, 0x8E0240, bytes(0x01, 0x01, family, 0x00, 0x01, request.stabilization.code)))
            }
            else -> start()
        }
        stage == Stage.CONFIGURING && message.id == CONFIGURE -> start()
        stage == Stage.STARTING && message.id == START -> {
            stage = Stage.STARTED
            emptyList()
        }
        stage == Stage.STOPPING && message.id == STOP -> {
            stage = Stage.STOPPED
            emptyList()
        }
        else -> emptyList()
    }

    fun stop(): List<OsmoMessage> {
        stage = Stage.STOPPING
        return listOf(streamSwitch(on = false))
    }

    private fun endOldStream(): List<OsmoMessage> {
        stage = Stage.ENDING_OLD_STREAM
        return listOf(streamSwitch(on = false))
    }

    private fun start(): List<OsmoMessage> {
        stage = Stage.STARTING
        fun message(plainSlashes: Boolean) = OsmoMessage(0x0802, START, 0x780840, osmoStartPayload(request, plainSlashes))
        val start = message(plainSlashes = false).takeIf { it.encoded().size <= maxMessage } ?: message(plainSlashes = true)
        return listOfNotNull(start, streamSwitch(on = true).takeIf { request.model.needsStartConfirmation })
    }

    private fun streamSwitch(on: Boolean) =
        OsmoMessage(0x0802, STOP, 0x8E0240, bytes(0x01, 0x01, 0x1A, 0x00, 0x01, if (on) 0x01 else 0x02))

    private fun packed(text: String): ByteArray = text.toByteArray().let { bytes(it.size) + it }

    private companion object {
        const val PAIR = 0x8092
        const val STOP = 0xEAC8
        const val PREPARE = 0x8C12
        const val WIFI = 0x8C19
        const val START = 0x8C2C
        const val CONFIGURE = 0x8C2D
    }
}

/**
 * The address the camera streams to and how, as the start message holds it. The JSON some models
 * take always asks for H.264: the preview and Facebook take nothing else. Moblin's cameras are
 * known to take escaped slashes; [plainSlashes] only saves room.
 */
internal fun osmoStartPayload(request: OsmoRequest, plainSlashes: Boolean = false): ByteArray {
    val json = request.model.takesJsonStart
    val url = if (json && !plainSlashes) request.url.replace("/", "\\/") else request.url
    // Written by hand to keep the order; the address is the app's own and holds nothing to escape.
    val address = if (json) {
        """{"EnhancedRTMP":false,"codec":"AVC","orientation":"landscape","rtmpAddress":"$url","supportStopLive":false,"watermark":0}"""
    } else {
        url
    }.toByteArray()
    val middle = when (request.model) {
        OsmoModel.ACTION_6 -> bytes(0xFE, 0x00)
        OsmoModel.POCKET_4, OsmoModel.POCKET_4_PRO -> bytes(0x02, 0x01)
        else -> bytes(0x02, 0x00)
    }
    val thirtyFps = 3
    val body = bytes(request.quality.code) + le16(request.quality.bitrateKbps) + middle + bytes(thirtyFps, 0, 0, 0) +
        le16(address.size) + address
    return bytes(if (json) 0x01 else 0x00) + le16(body.size) + body
}
