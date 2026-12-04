package app.obsi.core.data

/**
 * Saved words in Review. Saving a word picks it: every word you are still learning is a card. Known and
 * removed words do not come up. The schedule is kept on the word itself ([VocabWord.card]).
 */
object VocabReview {
    const val PREFIX = "vocab:"

    fun id(w: VocabWord) = PREFIX + w.key
    fun isWord(id: String) = id.startsWith(PREFIX)

    /** The words that come up in Review. */
    fun studying(words: List<VocabWord>): List<VocabWord> = words.filter { !it.gone && !it.known }

    /** Their cards, ready for [ReviewQueue.build]. A word with no card yet is new. */
    fun cards(words: List<VocabWord>): Map<String, ReviewCard> = studying(words).associate { w ->
        val id = id(w)
        id to (w.card?.copy(id = id, chosen = true, dropped = false) ?: ReviewCard(id, chosen = true))
    }

    /** The words as queue items. */
    fun <T> items(words: List<VocabWord>, value: (VocabWord) -> T): List<ReviewQueue.Item<T>> =
        studying(words).map { ReviewQueue.Item(id(it), it.addedAt, value(it)) }
}
