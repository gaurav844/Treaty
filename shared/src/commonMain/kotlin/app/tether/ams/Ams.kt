package app.tether.ams

import app.tether.ble.ByteReader
import app.tether.ble.ByteWriter

/** Apple Media Service (Apple AMS specification). */
enum class AmsRemoteCommand(val id: Int) {
    Play(0), Pause(1), TogglePlayPause(2), NextTrack(3), PreviousTrack(4), VolumeUp(5), VolumeDown(6),
    AdvanceRepeatMode(7), AdvanceShuffleMode(8), SkipForward(9), SkipBackward(10),
    LikeTrack(11), DislikeTrack(12), BookmarkTrack(13);

    companion object {
        fun fromId(id: Int): AmsRemoteCommand? = entries.firstOrNull { it.id == id }
    }
}

enum class AmsEntity(val id: Int) {
    Player(0), Queue(1), Track(2);

    companion object {
        fun fromId(id: Int): AmsEntity? = entries.firstOrNull { it.id == id }
    }
}

/** Attribute ids; their meaning depends on the entity. */
object AmsAttr {
    const val PLAYER_NAME = 0
    const val PLAYER_PLAYBACK_INFO = 1
    const val PLAYER_VOLUME = 2

    const val QUEUE_INDEX = 0
    const val QUEUE_COUNT = 1
    const val QUEUE_SHUFFLE_MODE = 2
    const val QUEUE_REPEAT_MODE = 3

    const val TRACK_ARTIST = 0
    const val TRACK_ALBUM = 1
    const val TRACK_TITLE = 2
    const val TRACK_DURATION = 3

    const val ERROR_INVALID_STATE = 0xA0
    const val ERROR_INVALID_COMMAND = 0xA1
    const val ERROR_ABSENT_ATTRIBUTE = 0xA2
}

object AmsCommands {
    fun remoteCommand(cmd: AmsRemoteCommand): ByteArray = ByteWriter().u8(cmd.id).toByteArray()

    /** Entity Update write: register for these attributes of [entity] (replaces an earlier registration). */
    fun registerForUpdates(entity: AmsEntity, attrIds: List<Int>): ByteArray {
        require(attrIds.isNotEmpty()) { "register at least one attribute" }
        return ByteWriter().u8(entity.id).apply { attrIds.forEach { u8(it) } }.toByteArray()
    }

    /** Entity Attribute write: selects the attribute whose full (untruncated) value the next read returns. */
    fun selectEntityAttribute(entity: AmsEntity, attrId: Int): ByteArray =
        ByteWriter().u8(entity.id).u8(attrId).toByteArray()

    /** Remote Command notification: the list of commands currently supported by the active player. */
    fun decodeSupportedCommands(b: ByteArray): Set<AmsRemoteCommand> =
        b.asList().mapNotNullTo(LinkedHashSet()) { AmsRemoteCommand.fromId(it.toInt() and 0xFF) }
}

/** Entity Update notification. [value] may be cut to fit the MTU: then [truncated] is set (read the full value). */
data class EntityUpdate(val entityId: Int, val attributeId: Int, val flags: Int, val value: String) {
    val entity: AmsEntity? get() = AmsEntity.fromId(entityId)
    val truncated: Boolean get() = flags and FLAG_TRUNCATED != 0

    companion object {
        const val FLAG_TRUNCATED = 1

        fun decode(b: ByteArray): EntityUpdate {
            val r = ByteReader(b)
            val entity = r.u8()
            val attr = r.u8()
            val flags = r.u8()
            // A truncated value can end mid-codepoint; decodeToString replaces the broken tail with U+FFFD.
            return EntityUpdate(entity, attr, flags, r.utf8(r.remaining))
        }
    }
}

enum class PlaybackState(val id: Int) {
    Paused(0), Playing(1), Rewinding(2), FastForwarding(3);

    companion object {
        fun fromId(id: Int): PlaybackState? = entries.firstOrNull { it.id == id }
    }
}

/** Player PlaybackInfo: "state,rate,elapsed" (e.g. "1,1.0,12.345"). Any field may be empty when unknown. */
data class PlaybackInfo(val state: PlaybackState?, val rate: Double?, val elapsedSeconds: Double?) {
    companion object {
        fun parse(value: String): PlaybackInfo {
            val p = value.split(',')
            return PlaybackInfo(
                state = p.getOrNull(0)?.trim()?.toIntOrNull()?.let(PlaybackState::fromId),
                rate = p.getOrNull(1)?.trim()?.toDoubleOrNull(),
                elapsedSeconds = p.getOrNull(2)?.trim()?.toDoubleOrNull(),
            )
        }
    }
}
