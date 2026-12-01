package app.tether.ancs

import app.tether.ble.ByteReader
import app.tether.ble.ByteWriter

/** Apple Notification Center Service constants (Apple ANCS specification). */
object Ancs {
    const val EVENT_ADDED = 0
    const val EVENT_MODIFIED = 1
    const val EVENT_REMOVED = 2

    const val FLAG_SILENT = 1 shl 0
    const val FLAG_IMPORTANT = 1 shl 1
    const val FLAG_PRE_EXISTING = 1 shl 2
    const val FLAG_POSITIVE_ACTION = 1 shl 3
    const val FLAG_NEGATIVE_ACTION = 1 shl 4

    const val CMD_GET_NOTIFICATION_ATTRIBUTES = 0
    const val CMD_GET_APP_ATTRIBUTES = 1
    const val CMD_PERFORM_NOTIFICATION_ACTION = 2

    const val ATTR_APP_IDENTIFIER = 0
    const val ATTR_TITLE = 1
    const val ATTR_SUBTITLE = 2
    const val ATTR_MESSAGE = 3
    const val ATTR_MESSAGE_SIZE = 4
    const val ATTR_DATE = 5
    const val ATTR_POSITIVE_ACTION_LABEL = 6
    const val ATTR_NEGATIVE_ACTION_LABEL = 7

    const val APP_ATTR_DISPLAY_NAME = 0

    const val ACTION_POSITIVE = 0
    const val ACTION_NEGATIVE = 1

    /** Control Point write errors (ATT error codes). */
    const val ERROR_UNKNOWN_COMMAND = 0xA0
    const val ERROR_INVALID_COMMAND = 0xA1
    const val ERROR_INVALID_PARAMETER = 0xA2
    const val ERROR_ACTION_FAILED = 0xA3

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

    fun errorName(status: Int): String = when (status) {
        ERROR_UNKNOWN_COMMAND -> "UnknownCommand(0xA0)"
        ERROR_INVALID_COMMAND -> "InvalidCommand(0xA1)"
        ERROR_INVALID_PARAMETER -> "InvalidParameter(0xA2)"
        ERROR_ACTION_FAILED -> "ActionFailed(0xA3)"
        else -> "GattStatus($status)"
    }
}

/**
 * Notification categories. iOS 27 also sends ids outside the spec (12 for a WhatsApp active call, Phase 0),
 * so decoding keeps the raw id and [fromId] returns null for those instead of failing.
 */
enum class AncsCategory(val id: Int) {
    Other(0), IncomingCall(1), MissedCall(2), Voicemail(3), Social(4), Schedule(5),
    Email(6), News(7), HealthAndFitness(8), BusinessAndFinance(9), Location(10), Entertainment(11);

    companion object {
        fun fromId(id: Int): AncsCategory? = entries.firstOrNull { it.id == id }

        fun name(id: Int): String = fromId(id)?.name ?: "Unknown($id)"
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
    val category: AncsCategory? get() = AncsCategory.fromId(categoryId)
    val isSilent: Boolean get() = flags and Ancs.FLAG_SILENT != 0
    val isImportant: Boolean get() = flags and Ancs.FLAG_IMPORTANT != 0
    val isPreExisting: Boolean get() = flags and Ancs.FLAG_PRE_EXISTING != 0
    val hasPositiveAction: Boolean get() = flags and Ancs.FLAG_POSITIVE_ACTION != 0
    val hasNegativeAction: Boolean get() = flags and Ancs.FLAG_NEGATIVE_ACTION != 0

    override fun toString() =
        "${Ancs.eventName(eventId)} uid=$uid cat=${AncsCategory.name(categoryId)} " +
            "flags=${Ancs.flagsString(flags)} count=$categoryCount"

    companion object {
        fun decode(b: ByteArray): NotificationSourceEvent {
            val r = ByteReader(b)
            return NotificationSourceEvent(r.u8(), r.u8(), r.u8(), r.u8(), r.u32())
        }
    }
}

/** An attribute to request; [maxLength] is mandatory for Title/Subtitle/Message and must be absent otherwise. */
data class AttrRequest(val id: Int, val maxLength: Int? = null)

object AncsCommands {
    fun getNotificationAttributes(uid: Long, attrs: List<AttrRequest>): ByteArray =
        ByteWriter().u8(Ancs.CMD_GET_NOTIFICATION_ATTRIBUTES).u32(uid).apply {
            for (a in attrs) {
                u8(a.id)
                a.maxLength?.let { u16(it) }
            }
        }.toByteArray()

    fun getAppAttributes(appId: String, attrIds: List<Int>): ByteArray =
        ByteWriter().u8(Ancs.CMD_GET_APP_ATTRIBUTES).utf8(appId).u8(0).apply { attrIds.forEach { u8(it) } }
            .toByteArray()

    fun performNotificationAction(uid: Long, actionId: Int): ByteArray =
        ByteWriter().u8(Ancs.CMD_PERFORM_NOTIFICATION_ACTION).u32(uid).u8(actionId).toByteArray()
}

sealed interface AncsResponse {
    data class NotificationAttributes(val uid: Long, val attrs: Map<Int, String>) : AncsResponse
    data class AppAttributes(val appId: String, val attrs: Map<Int, String>) : AncsResponse
}

/**
 * Reassembles a Data Source response that iOS may split across several GATT notifications.
 * The response carries no total length, so completion = "all [expect]ed attributes parsed".
 * Exactly one request may be outstanding at a time (the caller enforces this).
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
        val r = ByteReader(buf)
        val build: (Map<Int, String>) -> AncsResponse
        when (val cmd = r.u8()) {
            Ancs.CMD_GET_NOTIFICATION_ATTRIBUTES -> {
                if (r.remaining < 4) return null
                val uid = r.u32()
                build = { AncsResponse.NotificationAttributes(uid, it) }
            }
            Ancs.CMD_GET_APP_ATTRIBUTES -> {
                val appId = r.nulTerminatedUtf8OrNull() ?: return null
                build = { AncsResponse.AppAttributes(appId, it) }
            }
            else -> {
                reset()
                throw IllegalStateException("Unexpected Data Source command id $cmd")
            }
        }
        val attrs = LinkedHashMap<Int, String>()
        while (attrs.size < expected) {
            if (r.remaining < 3) return null
            val id = r.u8()
            val len = r.u16()
            if (r.remaining < len) return null
            // Decoded only once the whole value is present, so UTF-8 split across fragments is safe.
            attrs[id] = r.utf8(len)
        }
        return build(attrs)
    }
}
