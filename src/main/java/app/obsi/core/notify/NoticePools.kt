package app.obsi.core.notify

/**
 * The words of the reminders the Obsi apps post, as pools for [ObsiWords]: the first phrase of each pool is the
 * plain one (Settings › Notifications › Wording › Plain shows only that), the rest say the same thing another way
 * so a daily notice does not read the same every day. Real values only ({title}, {cards}, {show}): a phrase whose
 * value is missing is never used. No Android here, so the tests check every phrase.
 *
 * Rules every phrase keeps (pinned by the tests): short titles, no exclamation marks, no em dashes, and nothing in a
 * title that a locked phone must not show (the lock screen gets the plain title in [lockTitle]-style words anyway).
 */
object NoticePools {
    /** Kinds, the keys under which recent picks are remembered. */
    const val REVIEW = "review"
    const val LESSON_DONE = "lesson-done"
    const val READ_DONE = "read-done"
    const val EPISODES = "episodes"
    const val SAVE_ASK = "save-ask"

    /** Review is ready. {cards}: "1 card", "12 cards". {part}: morning, afternoon, evening, night. Titles only: the card is the text. */
    val review = listOf(
        Phrase("{cards} to review"),
        Phrase("{cards} ready for you"),
        Phrase("Your review is waiting: {cards}"),
        Phrase("{cards} to look at today"),
        Phrase("A few minutes: {cards}"),
        Phrase("Time to review {cards}"),
        Phrase("{cards} due this {part}"),
        Phrase("Keep them fresh: {cards}"),
        Phrase("Remember these? {cards} waiting"),
        Phrase("Review is ready, {cards}"),
        Phrase("{cards} for a second look"),
    )

    /** A lesson ended with you away (ObsiLearn). {title}: the lesson, cut short for a title; {full}: the lesson in the text. {next}: the next lesson, when there is one. */
    val lessonDone = listOf(
        Phrase("Lesson done", "{full}"),
        Phrase("Lesson finished", "{full}"),
        Phrase("One more lesson done", "{full}"),
        Phrase("{title} is done", "What stuck? Add a note while it is fresh."),
        Phrase("Lesson complete", "{full}. Next up: {next}"),
        Phrase("You finished {title}", "Next: {next}"),
        Phrase("Nice work on {title}", "Write down one thing to remember."),
        Phrase("End of the lesson", "{full}"),
        Phrase("Lesson wrapped up", "{full}"),
        Phrase("Done: {title}", "Next up: {next}"),
    )

    /** Read aloud reached the end of an article with you away (ObsiRead). {title}: the article, short; {full}: the article in the text. {next}: Up next. */
    val readDone = listOf(
        Phrase("Finished", "{full}"),
        Phrase("Finished reading", "{full}"),
        Phrase("You read to the end", "{full}"),
        Phrase("{title}: done", "Add a thought while it is fresh."),
        Phrase("All read", "{full}"),
        Phrase("End of the article", "{full}. Up next: {next}"),
        Phrase("That was the last word", "{full}"),
        Phrase("You finished {title}", "What stayed with you?"),
        Phrase("Read aloud is done", "{full}"),
        Phrase("Finished {title}", "Up next: {next}"),
    )

    /**
     * New podcast episodes, once a day (ObsiLearn). {eps}: "3 new episodes". {count}: "3". {shows}: "From Hard Fork
     * and 2 more". {show}: the first show. {part}: the part of the day.
     */
    val episodes = listOf(
        Phrase("{eps}", "{shows}"),
        Phrase("{eps} to listen to", "{shows}"),
        Phrase("New from {show}", "{eps} in all"),
        Phrase("Fresh episodes: {count}", "{shows}"),
        Phrase("Your shows posted {eps}", "{shows}"),
        Phrase("Something new from {show}", "{eps} waiting"),
        Phrase("Ready to play: {eps}", "{shows}"),
        Phrase("{show} has a new one", "{eps} in all"),
        Phrase("New listening this {part}", "{eps}. {shows}"),
        Phrase("{eps} came out", "{shows}"),
    )

    /** A lesson saved in the background still needs its fields (ObsiLearn). {title}: the lesson, short; {full}: the lesson in the text. */
    val saveAsk = listOf(
        Phrase("Finish your note", "Add your details to save {full}."),
        Phrase("A note is waiting for you", "Fill in the details for {full}."),
        Phrase("Almost saved", "{full} needs a few details."),
        Phrase("One step left", "Add your details to save {full}."),
        Phrase("Your note needs details", "{full}"),
        Phrase("Finish saving {title}", "A few fields are still empty."),
        Phrase("Details needed", "Tap to finish the note for {full}."),
        Phrase("{title} is almost saved", "Add the last details."),
        Phrase("Fill in your note", "{full} waits for its fields."),
    )

    /** Every pool by kind, for the tests. */
    val ALL: Map<String, List<Phrase>> = mapOf(
        REVIEW to review, LESSON_DONE to lessonDone, READ_DONE to readDone, EPISODES to episodes, SAVE_ASK to saveAsk,
    )

    /** The summary over two or more reminders of one app. */
    fun stackTitle(n: Int): String = "$n reminders"

    /** "1 card", "12 cards". */
    fun cards(n: Int): String = if (n == 1) "1 card" else "$n cards"

    /** "1 new episode", "3 new episodes". */
    fun episodes(n: Int): String = if (n == 1) "1 new episode" else "$n new episodes"

    /** A name cut to fit in a title: at most [max] characters, with "…" when cut. */
    fun name(s: String, max: Int = 26): String {
        val t = s.trim().replace(Regex("""\s+"""), " ")
        return if (t.length <= max) t else t.take(max - 1).trimEnd() + "…"
    }

    /** The values of a notice about one item: its name short for a title, whole (one line) for the text, and what is next. */
    fun item(title: String, full: String, next: String? = null): Map<String, String> =
        mapOf("title" to name(title), "full" to full) + (next?.takeIf { it.isNotBlank() }?.let { mapOf("next" to name(it)) } ?: emptyMap())

    /** The part of the day for an hour 0..23. */
    fun partOf(hour: Int): String = when (hour) {
        in 5..11 -> "morning"
        in 12..16 -> "afternoon"
        in 17..21 -> "evening"
        else -> "night"
    }
}
