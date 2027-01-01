package app.obsi.core.source

import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * Asks the real Wikiquote with real lines, to see what the finder gets. Network, so it runs only when OBSI_LIVE=1
 * is set; CI and normal runs skip it.
 */
class LiveSourceTest {
    private val lines = listOf(
        "Do you know what everybody says? It's suicide. You've seen him. You know how strong he is. You can't win.",
        "Fredo, you're my older brother and I love you. But don't ever take sides with anyone against the family again.",
        "It is not our abilities that show what we truly are. It is our choices.",
        "One often meets his destiny on the road he takes to avoid it.",
        "My style is impetuous. My defense is impregnable. And I'm just ferocious. I want your heart.",
        "Is it better to be loved or feared? That's a good question. It's nice to be both, but it's very difficult.",
        "We used to look up at the sky and wonder at our place in the stars. Now we just look down and worry about our place in the dirt.",
        "This country, you got to make the money first. Then when you get the money, you get the power.",
        "The secret ingredient is nothing. You just have to believe it's special.",
        "Wake up to reality. Nothing ever goes as planned in this cursed world.",
        "It's so easy to be great nowadays, my friend. Cuz most people are weak.",
        "Rest at the end, not in the middle.",
        "People die when they are killed.",
        "If you don't take risks, you can't create a future.",
        "The only way to do great work is to love what you do.",
        "I'm not a businessman, I'm a business, man.",
    )

    @Test fun whatWikiquoteGives() {
        assumeTrue(System.getenv("OBSI_LIVE") == "1")
        for (q in lines) {
            val src = runCatching { SourceFinder.wikiquote(SourceRules.quoteOf(q), SourceRules.attribution(q), emptySet()) }
            val works = runCatching { SourceFinder.wikiquoteWorks(q) }.getOrNull()
            println("LIVE " + (src.getOrNull()?.let { "${it.name} [${it.kind} ${it.sure}]" } ?: ("nothing" + (src.exceptionOrNull()?.let { " ERR $it" } ?: ""))) +
                " | works=" + works + " <= " + q.take(60))
            Thread.sleep(1500)
        }
    }
}
