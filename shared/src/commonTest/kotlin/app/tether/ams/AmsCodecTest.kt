package app.tether.ams

import app.tether.bytes
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AmsCodecTest {

    @Test
    fun encodesCommands() {
        assertContentEquals(bytes(3), AmsCommands.remoteCommand(AmsRemoteCommand.NextTrack))
        assertContentEquals(
            bytes(2, 0, 2, 3),
            AmsCommands.registerForUpdates(AmsEntity.Track, listOf(AmsAttr.TRACK_ARTIST, AmsAttr.TRACK_TITLE, AmsAttr.TRACK_DURATION)),
        )
        assertContentEquals(bytes(2, 2), AmsCommands.selectEntityAttribute(AmsEntity.Track, AmsAttr.TRACK_TITLE))
        assertFailsWith<IllegalArgumentException> { AmsCommands.registerForUpdates(AmsEntity.Player, emptyList()) }
    }

    @Test
    fun decodesSupportedCommandsIgnoringUnknownIds() {
        assertEquals(
            setOf(AmsRemoteCommand.Play, AmsRemoteCommand.Pause, AmsRemoteCommand.BookmarkTrack),
            AmsCommands.decodeSupportedCommands(bytes(0, 1, 13, 42)),
        )
    }

    @Test
    fun decodesEntityUpdate() {
        val u = EntityUpdate.decode(bytes(2, 2, 0) + "Kesariya".encodeToByteArray())
        assertEquals(AmsEntity.Track, u.entity)
        assertEquals(AmsAttr.TRACK_TITLE, u.attributeId)
        assertFalse(u.truncated)
        assertEquals("Kesariya", u.value)
    }

    @Test
    fun decodesTruncatedAndEmptyValues() {
        assertTrue(EntityUpdate.decode(bytes(2, 0, 1) + "Arij".encodeToByteArray()).truncated)
        assertEquals("", EntityUpdate.decode(bytes(0, 0, 0)).value)
        assertFailsWith<IllegalArgumentException> { EntityUpdate.decode(bytes(0, 0)) }
    }

    @Test
    fun parsesPlaybackInfo() {
        assertEquals(PlaybackInfo(PlaybackState.Playing, 1.0, 12.345), PlaybackInfo.parse("1,1.0,12.345"))
        assertEquals(PlaybackInfo(PlaybackState.Paused, 0.0, null), PlaybackInfo.parse("0,0.0,"))
        assertEquals(PlaybackInfo(null, null, null), PlaybackInfo.parse(""))
    }
}
