package com.example.treaty.wear.spike

import java.io.ByteArrayOutputStream

/*
 * Pure-Kotlin ANCS / CTS codecs for the Phase 0 spike.
 * No Android imports so it is unit-testable on the JVM; moves to shared/commonMain (ancs/, cts/) in M1.
 * All multi-byte integers are little-endian per the Apple ANCS spec and Bluetooth convention.
 */

object Ancs {
    // EventID
    const val EVENT_ADDED = 0
    const val EVENT_MODIFIED = 1
    const val EVENT_REMOVED = 2

    // EventFlags
    const val FLAG_SILENT = 1 shl 0
    const val FLAG_IMPORTANT = 1 shl 1
    const val FLAG_PRE_EXISTING = 1 shl 2
    const val FLAG_POSITIVE_ACTION = 1 shl 3
    const val FLAG_NEGATIVE_ACTION = 1 shl 4

    // CommandID
    const val CMD_GET_NOTIFICATION_ATTRIBUTES = 0
    const val CMD_GET_APP_ATTRIBUTES = 1
    const val CMD_PERFORM_NOTIFICATION_ACTION = 2

    // NotificationAttributeID
    const val ATTR_APP_IDENTIFIER = 0
    const val ATTR_TITLE = 1
    const val ATTR_SUBTITLE = 2
    const val ATTR_MESSAGE = 3
    const val ATTR_MESSAGE_SIZE = 4
    const val ATTR_DATE = 5
    const val ATTR_POSITIVE_ACTION_LABEL = 6
    const val ATTR_NEGATIVE_ACTION_LABEL = 7

    // AppAttributeID
    const val APP_ATTR_DISPLAY_NAME = 0

    // ActionID
    const val ACTION_POSITIVE = 0
    const val ACTION_NEGATIVE = 1

    private val CATEGORIES = listOf(
        "Other", "IncomingCall", "MissedCall", "Voicemail", "Social", "Schedule",
        "Email", "News", "HealthAndFitness", "BusinessAndFinance", "Location", "Entertainment",
    )

    fun categoryName(id: Int): String = CATEGORIES.getOrElse(id) { "Unknown($id)" }

    fun eventName(id: Int): String = when (id) {
        EVENT_ADDED -> "ADDED"
        EVENT_MODIFIED -> "MODIFIED"
        EVENT_REMOVED -> "REMOVED"
        else -> "EVENT($id)"
    }

    fun flagsString(flags: Int): String = buildList {
        if (flags and FLAG_SILENT != 0) add("Silent")
        if (flags and FLAG_IMPORTANT != 0) add("Important")
        if (flags and FLAG_PRE_EXISTING != 0) add("PreExisting")
        if (flags and FLAG_POSITIVE_ACTION != 0) add("Positive")
        if (flags and FLAG_NEGATIVE_ACTION != 0) add("Negative")
    }.joinToString("|").ifEmpty { "-" }

    /** ATT error codes returned by the Control Point. */
    fun errorName(status: Int): String = when (status) {
        0xA0 -> "UnknownCommand(0xA0)"
        0xA1 -> "InvalidCommand(0xA1)"
        0xA2 -> "InvalidParameter(0xA2)"
        0xA3 -> "ActionFailed(0xA3)"
        else -> "GattStatus($status)"
    }
}

/** One 8-byte Notification Source packet. */
data class NotificationSourceEvent(
    val eventId: Int,
    val flags: Int,
    val categoryId: Int,
    val categoryCount: Int,
    val uid: Long,
) {
    val isPreExisting get() = flags and Ancs.FLAG_PRE_EXISTING != 0

    override fun toString() =
        "${Ancs.eventName(eventId)} uid=$uid cat=${Ancs.categoryName(categoryId)} " +
            "flags=${Ancs.flagsString(flags)} count=$categoryCount"

    companion object {
        fun decode(b: ByteArray): NotificationSourceEvent {
            require(b.size >= 8) { "Notification Source packet too short: ${b.size}" }
            return NotificationSourceEvent(
                eventId = b.u8(0),
                flags = b.u8(1),
                categoryId = b.u8(2),
                categoryCount = b.u8(3),
                uid = b.u32(4),
            )
        }
    }
}

/** An attribute to request; [maxLength] is mandatory for Title/Subtitle/Message and must be absent otherwise. */
data class AttrRequest(val id: Int, val maxLength: Int? = null)

object AncsCommands {
    fun getNotificationAttributes(uid: Long, attrs: List<AttrRequest>): ByteArray =
        ByteArrayOutputStream().apply {
            write(Ancs.CMD_GET_NOTIFICATION_ATTRIBUTES)
            writeU32(uid)
            for (a in attrs) {
                write(a.id)
                a.maxLength?.let { writeU16(it) }
            }
        }.toByteArray()

    fun getAppAttributes(appId: String, attrIds: List<Int>): ByteArray =
        ByteArrayOutputStream().apply {
            write(Ancs.CMD_GET_APP_ATTRIBUTES)
            write(appId.encodeToByteArray())
            write(0)
            attrIds.forEach { write(it) }
        }.toByteArray()

    fun performNotificationAction(uid: Long, actionId: Int): ByteArray =
        ByteArrayOutputStream().apply {
            write(Ancs.CMD_PERFORM_NOTIFICATION_ACTION)
            writeU32(uid)
            write(actionId)
        }.toByteArray()
}

sealed interface AncsResponse {
    data class NotificationAttributes(val uid: Long, val attrs: Map<Int, String>) : AncsResponse
    data class AppAttributes(val appId: String, val attrs: Map<Int, String>) : AncsResponse
}

/**
 * Reassembles a Data Source response that iOS may split across several GATT notifications.
 * The response carries no total length, so completion = "all [expect]ed attributes parsed".
 * Exactly one request may be outstanding at a time (the client enforces this).
 */
class DataSourceReassembler {
    private var buf = ByteArray(0)
    private var expected = 0

    fun expect(attrCount: Int) {
        buf = ByteArray(0)
        expected = attrCount
    }

    fun reset() = expect(0)

    /** Returns the parsed response once complete, null while more fragments are needed. */
    fun feed(chunk: ByteArray): AncsResponse? {
        buf += chunk
        val parsed = tryParse() ?: return null
        reset()
        return parsed
    }

    private fun tryParse(): AncsResponse? {
        if (buf.isEmpty()) return null
        var i: Int
        val header: (Map<Int, String>) -> AncsResponse
        when (val cmd = buf.u8(0)) {
            Ancs.CMD_GET_NOTIFICATION_ATTRIBUTES -> {
                if (buf.size < 5) return null
                val uid = buf.u32(1)
                i = 5
                header = { AncsResponse.NotificationAttributes(uid, it) }
            }
            Ancs.CMD_GET_APP_ATTRIBUTES -> {
                val nul = (1 until buf.size).firstOrNull { buf[it] == 0.toByte() } ?: return null
                val appId = buf.decodeToString(1, nul)
                i = nul + 1
                header = { AncsResponse.AppAttributes(appId, it) }
            }
            else -> {
                reset()
                throw IllegalStateException("Unexpected Data Source command id $cmd")
            }
        }
        val attrs = LinkedHashMap<Int, String>()
        while (attrs.size < expected) {
            if (buf.size < i + 3) return null
            val id = buf.u8(i)
            val len = buf.u16(i + 1)
            if (buf.size < i + 3 + len) return null
            // Decode only once the whole value is present, so UTF-8 split across fragments is safe.
            attrs[id] = buf.decodeToString(i + 3, i + 3 + len)
            i += 3 + len
        }
        return header(attrs)
    }
}

/** CTS Current Time characteristic (0x2A2B), 10 bytes. */
data class CurrentTime(
    val year: Int, val month: Int, val day: Int,
    val hours: Int, val minutes: Int, val seconds: Int,
    val dayOfWeek: Int, val fractions256: Int, val adjustReason: Int,
) {
    override fun toString() =
        "%04d-%02d-%02d %02d:%02d:%02d dow=%d frac=%d/256 adjust=0x%02x"
            .format(year, month, day, hours, minutes, seconds, dayOfWeek, fractions256, adjustReason)

    companion object {
        fun decode(b: ByteArray): CurrentTime {
            require(b.size >= 10) { "Current Time too short: ${b.size}" }
            return CurrentTime(
                b.u16(0), b.u8(2), b.u8(3), b.u8(4), b.u8(5), b.u8(6), b.u8(7), b.u8(8), b.u8(9),
            )
        }
    }
}

fun ByteArray.toHex(): String = joinToString(" ") { "%02x".format(it) }

private fun ByteArray.u8(i: Int) = this[i].toInt() and 0xFF
private fun ByteArray.u16(i: Int) = u8(i) or (u8(i + 1) shl 8)
private fun ByteArray.u32(i: Int): Long =
    (u8(i).toLong()) or (u8(i + 1).toLong() shl 8) or (u8(i + 2).toLong() shl 16) or (u8(i + 3).toLong() shl 24)

private fun ByteArrayOutputStream.writeU16(v: Int) {
    write(v and 0xFF); write((v shr 8) and 0xFF)
}

private fun ByteArrayOutputStream.writeU32(v: Long) {
    for (s in 0 until 4) write(((v shr (8 * s)) and 0xFF).toInt())
}
