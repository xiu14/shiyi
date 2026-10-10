package party.biatch.shiyi.data

import org.junit.Assert.*
import org.junit.Test
import party.biatch.shiyi.domain.*

class MessageMetaCodecTest {
    @Test fun fullMetadataRoundTrip() {
        val meta = MessageMeta(
            remembered = listOf(RememberedItem(7, "周六开会", MemoryCategory.EVENT,
                replacedMemoryId = 6, eventId = 10, eventStartAt = 1000, eventLocation = "台北",
                remindAt = listOf(60), warning = "日期提示")),
            citations = listOf(Citation(1, 7, "开会", 100)),
            noRecord = true, undone = true, model = "model", error = "失败",
        )
        assertEquals(meta, MessageMetaCodec.decode(MessageMetaCodec.encode(meta)))
    }

    @Test fun defaultValuesAreOmittedAndUnknownFieldsIgnored() {
        assertEquals("{}", MessageMetaCodec.encode(MessageMeta()))
        assertEquals(MessageMeta(), MessageMetaCodec.decode("""{"future":42}"""))
        assertEquals(MessageMeta(undone = true), MessageMetaCodec.decode("""{"undone":true,"extra":{}}"""))
    }
}
