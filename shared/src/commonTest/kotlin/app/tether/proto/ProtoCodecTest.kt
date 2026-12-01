package app.tether.proto

import app.tether.bytes
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class ProtoCodecTest {

    @Test
    fun crc32MatchesTheStandardCheckValue() {
        assertEquals(0xCBF43926L, Crc32.of("123456789".encodeToByteArray()))
        assertEquals(0L, Crc32.of(ByteArray(0)))
        // Chunked input gives the same result as one buffer.
        assertEquals(0xCBF43926L, Crc32.of("1234".encodeToByteArray(), "56789".encodeToByteArray()))
    }

    @Test
    fun infoGoldenBytes() {
        val info = Info(1, 1, TetherProto.CAP_HR or TetherProto.CAP_STEPS, 0x0102030405060708L, 0xAABBCCDDL)
        val golden = bytes(1, 1, 3, 0, 8, 7, 6, 5, 4, 3, 2, 1, 0xDD, 0xCC, 0xBB, 0xAA)
        assertContentEquals(golden, info.encode())
        assertEquals(info, Info.decode(golden))
        assertEquals(Info.SIZE, golden.size)
    }

    @Test
    fun infoKeepsAWatchIdWithTheTopBitSet() {
        val info = Info(1, 1, 0, -2L, Info.watchClockOf(0x1_2345_6789L))
        assertEquals(0x2345_6789L, info.watchClockMs)
        assertEquals(info, Info.decode(info.encode()))
    }

    @Test
    fun controlCommandGoldenBytes() {
        assertContentEquals(bytes(0x01, 1, 0xB6, 0x00), ControlCommand.Hello(1, 182).encode())
        assertContentEquals(
            bytes(0x02, 0x02, 0x01, 0, 0, 0, 0, 0, 0, 0xD0, 0x07),
            ControlCommand.SyncRequest(afterSeq = 0x0102, maxRecords = 2000).encode(),
        )
        assertContentEquals(bytes(0x03, 9, 0, 0, 0, 0, 0, 0, 0), ControlCommand.Ack(9).encode())
        assertContentEquals(bytes(0x04), ControlCommand.Abort.encode())
    }

    @Test
    fun controlCommandsRoundTrip() {
        listOf(ControlCommand.Hello(1, 512), ControlCommand.SyncRequest(0, 2000), ControlCommand.Ack(1L shl 40), ControlCommand.Abort)
            .forEach { assertEquals(it, ControlCommand.decode(it.encode())) }
        assertFailsWith<IllegalArgumentException> { ControlCommand.decode(bytes(0x7F)) }
        assertFailsWith<IllegalArgumentException> { ControlCommand.decode(bytes(0x03, 1, 2)) }
    }

    @Test
    fun indicationGoldenBytesAndRoundTrip() {
        assertContentEquals(
            bytes(0x83, 0x07, 0x00, 0x2A, 0, 0, 0, 0, 0, 0, 0, 0x26, 0x39, 0xF4, 0xCB),
            ControlIndication.BatchEnd(batchId = 7, lastSeq = 42, crc32 = 0xCBF43926L).encode(),
        )
        listOf(
            ControlIndication.HelloRsp(0, 1),
            ControlIndication.BatchBegin(7, 1001, 120, 4),
            ControlIndication.BatchEnd(7, 1120, 0xFFFF_FFFFL),
            ControlIndication.NothingPending(1120),
            ControlIndication.Error(ControlIndication.ERROR_BAD_STATE),
        ).forEach { assertEquals(it, ControlIndication.decode(it.encode())) }
    }

    @Test
    fun dataFrameGoldenBytes() {
        val frame = DataFrame(
            batchId = 1,
            frameIndex = 0,
            baseTime = 1_796_000_000L,
            records = listOf(
                Record.HeartRate(1_796_000_000L, bpm = 72, accuracy = 3),
                Record.Steps(1_796_000_060L, durationSeconds = 60, count = 300),
            ),
        )
        val golden = bytes(
            1, 0, 0, 0, 0x00, 0xC9, 0x0C, 0x6B, 2, // header: batch 1, frame 0, base 1796000000, 2 records
            0x01, 0, 0, 72, 3,                      // HR dt 0
            0x02, 60, 0, 60, 0, 0x2C, 0x01,         // STEPS dt 60, 60 s, 300 steps
        )
        assertContentEquals(golden, frame.encode())
        assertEquals(frame, DataFrame.decode(golden))
        assertEquals(golden.size, frame.encodedSize)
    }

    @Test
    fun dataFrameRejectsBadInput() {
        assertFailsWith<IllegalArgumentException> { DataFrame.decode(bytes(1, 0, 0, 0, 0, 0, 0, 0, 1, 0x09)) }
        assertFailsWith<IllegalArgumentException> { DataFrame.decode(bytes(1, 0, 0, 0, 0, 0, 0, 0, 0, 0xFF)) }
        val tooFar = DataFrame(1, 0, 0, listOf(Record.HeartRate(70_000, 60, 1)))
        assertFailsWith<IllegalArgumentException> { tooFar.encode() }
    }

    @Test
    fun packerRespectsMaxPayloadAndKeepsOrder() {
        val records = List(100) { Record.HeartRate(1_000L + it, 60 + it % 40, 1) }
        val frames = FramePacker.pack(batchId = 3, records = records, maxPayload = 182) // MTU 185
        frames.forEach { assertTrue(it.encode().size <= 182) }
        assertEquals((182 - DataFrame.HEADER_SIZE) / 5, frames[0].records.size) // 34 HR records fit
        assertEquals(records, frames.flatMap { it.records })
        assertEquals(frames.indices.toList(), frames.map { it.frameIndex })
        frames.forEach { assertEquals(it, DataFrame.decode(it.encode())) }
    }

    @Test
    fun packerStartsANewFrameWhenTimeJumpsTooFarOrGoesBack() {
        val records = listOf(
            Record.HeartRate(1_000, 60, 1),
            Record.HeartRate(1_000 + 0xFFFF, 61, 1), // still fits u16
            Record.HeartRate(1_000 + 0x10000, 62, 1), // one second too far
            Record.Steps(500, 60, 10),                // earlier than the frame's baseTime
        )
        val frames = FramePacker.pack(1, records, 512)
        assertEquals(listOf(2, 1, 1), frames.map { it.records.size })
        assertEquals(listOf(1_000L, 1_000L + 0x10000, 500L), frames.map { it.baseTime })
    }

    @Test
    fun packerCapsRecordsPerFrame() {
        val records = List(300) { Record.HeartRate(it.toLong(), 60, 1) }
        val frames = FramePacker.pack(1, records, maxPayload = 4096)
        assertEquals(listOf(255, 45), frames.map { it.records.size })
    }

    @Test
    fun batchCrcCoversConcatenatedFrames() {
        val frames = FramePacker.pack(2, List(50) { Record.Steps(it * 60L, 60, it) }, 182).map { it.encode() }
        assertEquals(Crc32.of(frames.reduce { a, b -> a + b }), Crc32.of(frames))
    }
}
