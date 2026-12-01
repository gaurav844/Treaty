package app.tether.ancs

import app.tether.bytes
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AncsCodecTest {

    @Test
    fun decodesNotificationSource() {
        // Added, flags Positive|Negative, Social, count 1, uid 0x01020305 (little-endian)
        val ev = NotificationSourceEvent.decode(bytes(0x00, 0x18, 0x04, 0x01, 0x05, 0x03, 0x02, 0x01))
        assertEquals(Ancs.EVENT_ADDED, ev.eventId)
        assertEquals("Positive|Negative", Ancs.flagsString(ev.flags))
        assertEquals(AncsCategory.Social, ev.category)
        assertTrue(ev.hasPositiveAction && ev.hasNegativeAction && !ev.isPreExisting)
        assertEquals(1, ev.categoryCount)
        assertEquals(0x01020305L, ev.uid)
    }

    @Test
    fun uidAboveIntMaxStaysPositive() {
        val ev = NotificationSourceEvent.decode(bytes(2, 0, 0, 0, 0xFF, 0xFF, 0xFF, 0xFF))
        assertEquals(0xFFFF_FFFFL, ev.uid)
    }

    @Test
    fun keepsCategoriesOutsideTheSpec() {
        // iOS 27 sends category 12 for an active WhatsApp call (Phase 0).
        val ev = NotificationSourceEvent.decode(bytes(0, 0, 12, 1, 1, 0, 0, 0))
        assertEquals(12, ev.categoryId)
        assertNull(ev.category)
        assertEquals("Unknown(12)", AncsCategory.name(12))
    }

    @Test
    fun rejectsShortNotificationSource() {
        assertFailsWith<IllegalArgumentException> { NotificationSourceEvent.decode(bytes(0, 0, 0, 0, 1, 0, 0)) }
    }

    @Test
    fun buildsGetNotificationAttributes() {
        val cmd = AncsCommands.getNotificationAttributes(
            5,
            listOf(
                AttrRequest(Ancs.ATTR_APP_IDENTIFIER),
                AttrRequest(Ancs.ATTR_TITLE, 64),
                AttrRequest(Ancs.ATTR_MESSAGE, 300),
            ),
        )
        assertContentEquals(bytes(0, 5, 0, 0, 0, 0, 1, 64, 0, 3, 0x2C, 0x01), cmd)
    }

    @Test
    fun buildsGetAppAttributesAndAction() {
        assertContentEquals(bytes(1, 'a'.code, 'b'.code, 0, 0), AncsCommands.getAppAttributes("ab", listOf(0)))
        assertContentEquals(bytes(2, 7, 0, 0, 0, 1), AncsCommands.performNotificationAction(7, Ancs.ACTION_NEGATIVE))
    }

    @Test
    fun reassemblesResponseSplitAcrossThreeFragments() {
        val appId = "com.x.app".encodeToByteArray()
        val title = "Hi".encodeToByteArray()
        val msg = "नमस्ते 👋".encodeToByteArray()
        val full = bytes(0, 5, 0, 0, 0) +
            bytes(0, appId.size, 0) + appId +
            bytes(1, title.size, 0) + title +
            bytes(3, msg.size, 0) + msg

        val r = DataSourceReassembler().apply { expect(3) }
        assertNull(r.feed(full.copyOfRange(0, 7)))             // splits inside the first attribute header
        assertNull(r.feed(full.copyOfRange(7, full.size - 3))) // splits inside a 4-byte emoji
        val res = r.feed(full.copyOfRange(full.size - 3, full.size))

        assertIs<AncsResponse.NotificationAttributes>(res)
        assertEquals(5L, res.uid)
        assertEquals("com.x.app", res.attrs[Ancs.ATTR_APP_IDENTIFIER])
        assertEquals("Hi", res.attrs[Ancs.ATTR_TITLE])
        assertEquals("नमस्ते 👋", res.attrs[Ancs.ATTR_MESSAGE])
    }

    @Test
    fun splitInsideTheUidWaitsForMore() {
        val r = DataSourceReassembler().apply { expect(1) }
        assertNull(r.feed(bytes(0, 5, 0)))
        val res = r.feed(bytes(0, 0, 1, 1, 0, 'x'.code))
        assertIs<AncsResponse.NotificationAttributes>(res)
        assertEquals(5L, res.uid)
    }

    @Test
    fun emptyAttributeValuesAreAllowed() {
        val r = DataSourceReassembler().apply { expect(2) }
        val res = r.feed(bytes(0, 9, 0, 0, 0, 6, 0, 0, 7, 0, 0))
        assertIs<AncsResponse.NotificationAttributes>(res)
        assertEquals(mapOf(6 to "", 7 to ""), res.attrs)
    }

    @Test
    fun reassemblesAppAttributes() {
        val r = DataSourceReassembler().apply { expect(1) }
        assertNull(r.feed(bytes(1) + "net.whats".encodeToByteArray()))
        val res = r.feed("app.WhatsApp".encodeToByteArray() + bytes(0, 0, 8, 0) + "WhatsApp".encodeToByteArray())
        assertIs<AncsResponse.AppAttributes>(res)
        assertEquals("net.whatsapp.WhatsApp", res.appId)
        assertEquals("WhatsApp", res.attrs[Ancs.APP_ATTR_DISPLAY_NAME])
    }

    @Test
    fun reassemblerIsReusableAfterCompletion() {
        val r = DataSourceReassembler()
        r.expect(1)
        r.feed(bytes(0, 1, 0, 0, 0, 1, 1, 0, 'a'.code))
        r.expect(1)
        val res = r.feed(bytes(0, 2, 0, 0, 0, 1, 1, 0, 'b'.code))
        assertIs<AncsResponse.NotificationAttributes>(res)
        assertEquals(2L, res.uid)
        assertEquals("b", res.attrs[1])
    }

    @Test
    fun rejectsUnknownCommand() {
        val r = DataSourceReassembler().apply { expect(1) }
        assertFailsWith<IllegalStateException> { r.feed(bytes(9, 0, 0)) }
    }

    @Test
    fun namesControlPointErrors() {
        assertEquals("UnknownCommand(0xA0)", Ancs.errorName(0xA0))
        assertEquals("ActionFailed(0xA3)", Ancs.errorName(0xA3))
        assertEquals("GattStatus(5)", Ancs.errorName(5))
    }
}
