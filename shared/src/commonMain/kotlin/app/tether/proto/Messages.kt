package app.tether.proto

import app.tether.ble.ByteReader
import app.tether.ble.ByteWriter

/** Tether Fitness Sync protocol, PLAN.md §4. All integers little-endian. */
object TetherProto {
    const val PROTO_VERSION = 1
    const val MIN_COMPAT_VERSION = 1

    const val CAP_HR = 1 shl 0
    const val CAP_STEPS = 1 shl 1
    const val CAP_HR_EXERCISE = 1 shl 2
}

/** Info characteristic (read, 16 bytes). */
data class Info(
    val protoVersion: Int,
    val minCompatVersion: Int,
    val capabilities: Int,
    /** Random, generated on first launch: the namespace for HealthKit sync identifiers. */
    val watchId: Long,
    /** Low 32 bits of the watch's epoch milliseconds when read (drift estimate). */
    val watchClockMs: Long,
) {
    fun encode(): ByteArray =
        ByteWriter(SIZE).u8(protoVersion).u8(minCompatVersion).u16(capabilities).u64(watchId).u32(watchClockMs)
            .toByteArray()

    companion object {
        const val SIZE = 16

        fun decode(b: ByteArray): Info {
            val r = ByteReader(b)
            return Info(r.u8(), r.u8(), r.u16(), r.u64(), r.u32())
        }

        fun watchClockOf(epochMs: Long): Long = epochMs and 0xFFFF_FFFFL
    }
}

/** Control Point writes, phone → watch. */
sealed interface ControlCommand {
    fun encode(): ByteArray

    data class Hello(val protoVersion: Int, val maxPayload: Int) : ControlCommand {
        override fun encode() = ByteWriter().u8(OP_HELLO).u8(protoVersion).u16(maxPayload).toByteArray()
    }

    /** [afterSeq] = last seq the phone durably stored (0 = everything). */
    data class SyncRequest(val afterSeq: Long, val maxRecords: Int) : ControlCommand {
        override fun encode() = ByteWriter().u8(OP_SYNC_REQUEST).u64(afterSeq).u16(maxRecords).toByteArray()
    }

    data class Ack(val upToSeq: Long) : ControlCommand {
        override fun encode() = ByteWriter().u8(OP_ACK).u64(upToSeq).toByteArray()
    }

    data object Abort : ControlCommand {
        override fun encode() = byteArrayOf(OP_ABORT.toByte())
    }

    companion object {
        const val OP_HELLO = 0x01
        const val OP_SYNC_REQUEST = 0x02
        const val OP_ACK = 0x03
        const val OP_ABORT = 0x04

        fun decode(b: ByteArray): ControlCommand {
            val r = ByteReader(b)
            return when (val op = r.u8()) {
                OP_HELLO -> Hello(r.u8(), r.u16())
                OP_SYNC_REQUEST -> SyncRequest(r.u64(), r.u16())
                OP_ACK -> Ack(r.u64())
                OP_ABORT -> Abort
                else -> throw IllegalArgumentException("unknown control op 0x${op.toString(16)}")
            }
        }
    }
}

/** Control Point indications, watch → phone. */
sealed interface ControlIndication {
    fun encode(): ByteArray

    data class HelloRsp(val status: Int, val protoVersion: Int) : ControlIndication {
        override fun encode() = ByteWriter().u8(OP_HELLO_RSP).u8(status).u8(protoVersion).toByteArray()
    }

    data class BatchBegin(val batchId: Int, val firstSeq: Long, val recordCount: Int, val frameCount: Int) :
        ControlIndication {
        override fun encode() =
            ByteWriter().u8(OP_BATCH_BEGIN).u16(batchId).u64(firstSeq).u16(recordCount).u16(frameCount).toByteArray()
    }

    /** [crc32] covers the encoded Data frames of the batch, concatenated in frame order. */
    data class BatchEnd(val batchId: Int, val lastSeq: Long, val crc32: Long) : ControlIndication {
        override fun encode() = ByteWriter().u8(OP_BATCH_END).u16(batchId).u64(lastSeq).u32(crc32).toByteArray()
    }

    data class NothingPending(val newestSeq: Long) : ControlIndication {
        override fun encode() = ByteWriter().u8(OP_NOTHING_PENDING).u64(newestSeq).toByteArray()
    }

    data class Error(val code: Int) : ControlIndication {
        override fun encode() = ByteWriter().u8(OP_ERROR).u8(code).toByteArray()
    }

    companion object {
        const val OP_HELLO_RSP = 0x81
        const val OP_BATCH_BEGIN = 0x82
        const val OP_BATCH_END = 0x83
        const val OP_NOTHING_PENDING = 0x84
        const val OP_ERROR = 0x8F

        const val ERROR_BAD_VERSION = 1
        const val ERROR_BAD_STATE = 2
        const val ERROR_STORAGE = 3

        fun decode(b: ByteArray): ControlIndication {
            val r = ByteReader(b)
            return when (val op = r.u8()) {
                OP_HELLO_RSP -> HelloRsp(r.u8(), r.u8())
                OP_BATCH_BEGIN -> BatchBegin(r.u16(), r.u64(), r.u16(), r.u16())
                OP_BATCH_END -> BatchEnd(r.u16(), r.u64(), r.u32())
                OP_NOTHING_PENDING -> NothingPending(r.u64())
                OP_ERROR -> Error(r.u8())
                else -> throw IllegalArgumentException("unknown indication op 0x${op.toString(16)}")
            }
        }
    }
}
