package app.tether.cts

import app.tether.ble.ByteReader

/** Current Time characteristic (0x2A2B): Exact Time 256 + Adjust Reason, 10 bytes. Year 0 means unknown. */
data class CurrentTime(
    val year: Int,
    val month: Int,
    val day: Int,
    val hours: Int,
    val minutes: Int,
    val seconds: Int,
    /** 1 = Monday … 7 = Sunday, 0 = unknown. */
    val dayOfWeek: Int,
    val fractions256: Int,
    val adjustReason: Int,
) {
    val manuallyAdjusted: Boolean get() = adjustReason and ADJUST_MANUAL != 0
    val timeZoneChanged: Boolean get() = adjustReason and ADJUST_TIME_ZONE != 0

    override fun toString() =
        "${year.pad(4)}-${month.pad()}-${day.pad()} ${hours.pad()}:${minutes.pad()}:${seconds.pad()} " +
            "dow=$dayOfWeek frac=$fractions256/256 adjust=0x${adjustReason.toString(16).padStart(2, '0')}"

    companion object {
        const val ADJUST_MANUAL = 1 shl 0
        const val ADJUST_EXTERNAL_REFERENCE = 1 shl 1
        const val ADJUST_TIME_ZONE = 1 shl 2
        const val ADJUST_DST = 1 shl 3

        fun decode(b: ByteArray): CurrentTime {
            val r = ByteReader(b)
            return CurrentTime(r.u16(), r.u8(), r.u8(), r.u8(), r.u8(), r.u8(), r.u8(), r.u8(), r.u8())
        }
    }
}

/** Local Time Information (0x2A0F): time zone in 15-minute steps and the DST offset now in effect. */
data class LocalTimeInfo(
    /** Quarter hours from UTC (−48…+56), null when iOS reports it unknown (−128). */
    val timeZoneQuarterHours: Int?,
    /** DST offset in minutes (0, 30, 60, 120), null when unknown (255) or a reserved value. */
    val dstOffsetMinutes: Int?,
) {
    /** Total offset from UTC in minutes, when both parts are known. */
    val utcOffsetMinutes: Int?
        get() = if (timeZoneQuarterHours != null && dstOffsetMinutes != null) timeZoneQuarterHours * 15 + dstOffsetMinutes else null

    companion object {
        fun decode(b: ByteArray): LocalTimeInfo {
            val r = ByteReader(b)
            val tz = r.s8()
            val dst = when (r.u8()) {
                0 -> 0
                2 -> 30
                4 -> 60
                8 -> 120
                else -> null
            }
            return LocalTimeInfo(tz.takeIf { it != -128 }, dst)
        }
    }
}

private fun Int.pad(width: Int = 2) = toString().padStart(width, '0')
