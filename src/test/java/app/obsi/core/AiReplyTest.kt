package app.obsi.core

import app.obsi.core.ai.Ai
import org.junit.Assert.assertEquals
import org.junit.Test

class AiReplyTest {
    @Test fun anEmptyAnswerAndACutAnswerAreTold() {
        val ok = Ai.reply("""{"choices":[{"message":{"content":"{\"a\":1}"},"finish_reason":"stop"}]}""")
        assertEquals("{\"a\":1}", ok.text); assertEquals(false, ok.cut)
        // DeepSeek's JSON mode can send nothing.
        val empty = Ai.reply("""{"choices":[{"message":{"content":""},"finish_reason":"stop"}]}""")
        assertEquals("", empty.text); assertEquals(false, empty.cut)
        // A thinking model spent the whole budget thinking.
        val cut = Ai.reply("""{"choices":[{"message":{"content":null,"reasoning_content":"Let me think..."},"finish_reason":"length"}]}""")
        assertEquals("", cut.text); assertEquals(true, cut.cut); assertEquals(true, cut.thought)
        assertEquals(false, empty.thought)
        assertEquals("", Ai.reply("""{"choices":[]}""").text)
        assertEquals("", Ai.reply("not json").text)
    }
}
