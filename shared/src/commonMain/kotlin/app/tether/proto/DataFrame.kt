package app.tether.proto

import app.tether.ble.ByteReader
import app.tether.ble.ByteWriter

/** A fitness record. Its seq isn't on the wire: record i of a batch is `firstSeq + i`, across frames in order. */
sealed interface Record {
    /** Epoch seconds the record starts at (frame offsets are taken from this). */
    val startEpochSeconds: Long
    val encodedSize: Int

    /** [accuracy] is the Health Services HrAccuracy value. */
    data class HeartRate(override val startEpochSeconds: Long, val bpm: Int, val accuracy: Int) : Record {
        override val encodedSize get() = 5
    }

    data class Steps(override val startEpochSeconds: Long, val durationSeconds: Int, val count: Int) : Record {
        override val encodedSize get() = 7
    }

    companion object {
        const val TYPE_HR = 0x01
        const val TYPE_STEPS = 0x02
    }
}

/** Data characteristic notification: header (9 bytes) + packed records, times as u16 offsets from [baseTime]. */
data class DataFrame(val batchId: Int, val frameIndex: Int, val baseTime: Long, val records: List<Record>) {
    val encodedSize: Int get() = HEADER_SIZE + records.sumOf { it.encodedSize }

    fun encode(): ByteArray {
        require(records.size <= MAX_RECORDS) { "too many records in one frame: ${records.size}" }
        val w = ByteWriter(encodedSize).u16(batchId).u16(frameIndex).u32(baseTime).u8(records.size)
        for (rec in records) {
            val dt = rec.startEpochSeconds - baseTime
            require(dt in 0..0xFFFF) { "record time $dt s from baseTime does not fit u16" }
            when (rec) {
                is Record.HeartRate -> w.u8(Record.TYPE_HR).u16(dt.toInt()).u8(rec.bpm).u8(rec.accuracy)
                is Record.Steps -> w.u8(Record.TYPE_STEPS).u16(dt.toInt()).u16(rec.durationSeconds).u16(rec.count)
            }
        }
        return w.toByteArray()
    }

    companion object {
        const val HEADER_SIZE = 9
        const val MAX_RECORDS = 0xFF

        fun decode(b: ByteArray): DataFrame {
            val r = ByteReader(b)
            val batchId = r.u16()
            val frameIndex = r.u16()
            val base = r.u32()
            val records = List(r.u8()) {
                when (val type = r.u8()) {
                    Record.TYPE_HR -> Record.HeartRate(base + r.u16(), bpm = r.u8(), accuracy = r.u8())
                    Record.TYPE_STEPS -> Record.Steps(base + r.u16(), durationSeconds = r.u16(), count = r.u16())
                    else -> throw IllegalArgumentException("unknown record type 0x${type.toString(16)}")
                }
            }
            require(r.remaining == 0) { "${r.remaining} trailing bytes after ${records.size} records" }
            return DataFrame(batchId, frameIndex, base, records)
        }
    }
}

object FramePacker {
    /**
     * Splits [records] (in seq order) into frames of at most [maxPayload] bytes. A new frame starts when the next
     * record doesn't fit, is earlier than the frame's baseTime, is more than 65535 s after it, or the frame already
     * holds 255 records. Each frame's baseTime is its first record's time.
     */
    fun pack(batchId: Int, records: List<Record>, maxPayload: Int): List<DataFrame> {
        require(maxPayload >= HEADER_PLUS_LARGEST) { "maxPayload $maxPayload can't hold one record" }
        val frames = ArrayList<DataFrame>()
        var current = ArrayList<Record>()
        var base = 0L
        var size = 0
        fun flush() {
            if (current.isEmpty()) return
            frames += DataFrame(batchId, frames.size, base, current)
            current = ArrayList()
        }
        for (rec in records) {
            val dt = rec.startEpochSeconds - base
            val fits = current.isNotEmpty() && dt in 0..0xFFFF && size + rec.encodedSize <= maxPayload &&
                current.size < DataFrame.MAX_RECORDS
            if (!fits) {
                flush()
                base = rec.startEpochSeconds
                size = DataFrame.HEADER_SIZE
            }
            current += rec
            size += rec.encodedSize
        }
        flush()
        return frames
    }

    private const val HEADER_PLUS_LARGEST = DataFrame.HEADER_SIZE + 7
}
