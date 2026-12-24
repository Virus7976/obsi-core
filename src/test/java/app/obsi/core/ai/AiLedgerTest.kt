package app.obsi.core.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AiLedgerTest {
    @Test fun openRouterCostWins() {
        val (usd, from) = AiLedger.costOf("OpenRouter", "deepseek/deepseek-chat", Ai.Usage(1000, 0, 100, cost = 0.0123))
        assertEquals(0.0123, usd, 1e-9)
        assertEquals("service", from)
    }

    @Test fun tablePricesCountCachedTokensCheaper() {
        val all = AiLedger.costOf("DeepSeek", "deepseek-chat", Ai.Usage(1_000_000, 0, 0)).first
        val cached = AiLedger.costOf("DeepSeek", "deepseek-chat", Ai.Usage(1_000_000, 1_000_000, 0)).first
        assertTrue(all > 0)
        assertTrue(cached < all)
    }

    @Test fun onThePhoneIsFreeAndUnknownIsUnknown() {
        assertEquals(0.0, AiLedger.costOf("On the phone", "gemma", Ai.Usage(500, 0, 50)).first, 0.0)
        assertEquals(-1.0, AiLedger.costOf("Somewhere", "mystery-model-9", Ai.Usage(500, 0, 50)).first, 0.0)
    }

    @Test fun entriesJoinIntoJobs() {
        val es = listOf(
            AiLedger.Entry("a", 10, kind = "deep", itemKey = "read:1", input = 100, output = 10, usd = 0.01, job = "j1"),
            AiLedger.Entry("b", 20, kind = "deep", itemKey = "read:1", input = 200, output = 20, usd = 0.02, job = "j1", made = "Planned 3 notes", undo = "run:r1"),
            AiLedger.Entry("c", 30, kind = "tags", itemKey = "read:2", input = 5, output = 1),
        )
        val jobs = AiLedger.jobs(es)
        assertEquals(2, jobs.size)
        assertEquals("c", jobs[0].id) // newest first
        val deep = jobs[1]
        assertEquals(300, deep.input)
        assertEquals(0.03, deep.usd, 1e-9)
        assertEquals(2, deep.calls)
        assertEquals("run:r1", deep.undo)
        assertEquals(-1.0, jobs[0].usd, 0.0)
    }

    @Test fun estimateSaysTheModelAndTokens() {
        val s = AiCost.said(Analysis.Estimate(40_000, 4, 6, 120), Analysis.Mode.Deep, "DeepSeek deepseek-chat")
        assertTrue(s, s.startsWith("Runs on DeepSeek deepseek-chat"))
        assertTrue(s, s.contains("tokens"))
        assertEquals("2 parts reused", AiCost.after(Ai.Usage(), 2))
    }
}
