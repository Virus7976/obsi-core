package app.obsi.core.nfc

/*
 * Starter tags: ready recipes (Desk, Bed, Car…) made only from actions this phone has. Each one is a tap to make and
 * then edits like any tag. A starter asks at most one thing (the ObsiTime path for Desk); every other setting gets a
 * good guess from what you use (your paths, your last course, the playlist you played last).
 *
 * No Android in this file, so all of it is unit tested.
 */

/**
 * One action a starter step can use: [action] of [app] (an [app.obsi.core.ObsiApp] name, blank for any app). [ask]
 * names the setting filled from your own things (a path, a playlist); [words] are what a good choice is called, for
 * the guess ("work", "office"). Empty [words]: the first choice, which each app lists most recent first. [probe]
 * names a setting that is left empty but must have choices: with none (no podcasts followed), the step uses its
 * next action instead, as it does when [ask] has nothing to pick from.
 */
data class StarterAct(
    val app: String,
    val action: String,
    val args: Map<String, String> = emptyMap(),
    val ask: String = "",
    val words: List<String> = emptyList(),
    val probe: String = "",
) {
    val key: String get() = "$app:$action"
}

/** One step: the first of [any] this phone has. [optional]: left out when none is here, the starter still works. */
data class StarterStep(
    val any: List<StarterAct>,
    val optional: Boolean = false,
    val conditions: List<NfcCondition> = emptyList(),
)

data class StarterRecipe(val steps: List<StarterStep>, val conditions: List<NfcCondition> = emptyList())

data class NfcStarter(
    val id: String,
    val name: String,
    val icon: String,
    /** What it does, in a few words, for its row. */
    val about: String,
    val recipes: List<StarterRecipe>,
    val mode: TagMode = TagMode.First,
    val quiet: Boolean = false,
)

/** A step of a starter with the action this phone runs it with. */
data class StarterPicked(val act: StarterAct, val conditions: List<NfcCondition>)

/** A starter made for this phone: each recipe's steps, with the actions found here. */
data class StarterPlan(val starter: NfcStarter, val recipes: List<Pair<StarterRecipe, List<StarterPicked>>>) {
    /** Every setting to fill from your own things, in order. The first is the one question the starter asks. */
    val asks: List<StarterAct> get() = recipes.flatMap { (_, s) -> s.map { it.act } }.filter { it.ask.isNotBlank() }.distinctBy { it.key + "\u001f" + it.ask }

    /** The one question, or null when the starter needs none. */
    val question: StarterAct? get() = asks.firstOrNull()
}

/** The value picked for one ask: by its action key and setting. */
data class StarterAnswer(val key: String, val ask: String, val id: String, val title: String)

object NfcStarters {
    private const val TIME = "Time"
    private const val TUBE = "Tube"
    private const val READ = "Read"
    private const val LEARN = "Learn"

    /** 20:00 to 5:00. */
    private val night = NfcCondition(CondKind.Time, from = 20 * 60, to = 5 * 60)

    val work = listOf("work", "job", "office", "desk", "deep work", "focus")
    val study = listOf("study", "school", "homework", "learn", "class", "revision", "uni")
    val gym = listOf("gym", "workout", "exercise", "fitness", "training", "lift", "run", "sport")
    private val gymMusic = listOf("gym", "workout", "training", "pump", "run", "lift", "energy", "music")

    private fun step(vararg any: StarterAct, optional: Boolean = false, conditions: List<NfcCondition> = emptyList()) =
        StarterStep(any.toList(), optional, conditions)

    private fun start(words: List<String>) = StarterAct(TIME, "start", ask = "path", words = words)
    private fun timeStop() = StarterAct(TIME, "stop")
    private fun runs(on: Boolean) = NfcCondition(CondKind.Timer, on = on)

    /** Every starter, in the order shown. */
    val all: List<NfcStarter> = listOf(
        NfcStarter(
            "desk", "Desk", "desk", "Tap to start work, tap again to stop",
            listOf(
                StarterRecipe(listOf(step(start(work))), listOf(runs(false))),
                StarterRecipe(listOf(step(timeStop())), listOf(runs(true))),
            ),
            mode = TagMode.Turns,
        ),
        NfcStarter(
            "bed", "Bed", "bed", "At night: play, then pause after 30 min",
            listOf(StarterRecipe(listOf(step(StarterAct(TUBE, "sleep", mapOf("minutes" to "30")), StarterAct(LEARN, "sleep", mapOf("minutes" to "30")))), listOf(night))),
        ),
        NfcStarter(
            "car", "Car", "car", "Plays your queue, or your next lesson",
            listOf(StarterRecipe(listOf(step(StarterAct(TUBE, "queue"), StarterAct(LEARN, "nextlesson"), StarterAct(LEARN, "queue"))))),
        ),
        NfcStarter(
            "gym", "Gym", "gym", "Starts your gym time and a playlist; tap again to stop both",
            listOf(
                StarterRecipe(
                    listOf(step(start(gym)), step(StarterAct(TUBE, "playlist", ask = "playlist", words = gymMusic), StarterAct(TUBE, "queue"), optional = true)),
                    listOf(runs(false)),
                ),
                StarterRecipe(listOf(step(timeStop()), step(StarterAct(TUBE, "pause"), optional = true)), listOf(runs(true))),
            ),
            mode = TagMode.Turns,
        ),
        NfcStarter(
            "study", "Study", "school", "Starts study time and opens your course, quietly",
            listOf(
                StarterRecipe(listOf(step(start(study)), step(StarterAct(LEARN, "course", ask = "course"), optional = true)), listOf(runs(false))),
                StarterRecipe(listOf(step(timeStop())), listOf(runs(true))),
            ),
            mode = TagMode.Turns,
            quiet = true,
        ),
        NfcStarter(
            "book", "Book", "book", "Opens what you were reading and reads it aloud",
            listOf(StarterRecipe(listOf(step(StarterAct(READ, "continue")), step(StarterAct(READ, "listen"), optional = true)))),
        ),
        NfcStarter(
            "kitchen", "Kitchen", "kitchen", "Plays your newest podcast episode",
            listOf(StarterRecipe(listOf(step(StarterAct(LEARN, "podcast", probe = "show"), StarterAct(READ, "upnext", mapOf("how" to "listen")), StarterAct(TUBE, "queue"))))),
        ),
        NfcStarter(
            "morning", "Morning", "coffee", "First tap of the day: today's note and something to play",
            listOf(
                StarterRecipe(
                    listOf(step(StarterAct("", "daily")), step(StarterAct(TUBE, "play"), StarterAct(LEARN, "play"), StarterAct(READ, "play"), optional = true)),
                    listOf(NfcCondition(CondKind.FirstToday, on = true)),
                ),
                StarterRecipe(listOf(step(StarterAct(TUBE, "playpause"), StarterAct(LEARN, "playpause"), StarterAct(READ, "playpause"), optional = true))),
            ),
        ),
    )

    /**
     * [starter] with the actions found in [have] (action keys, "Time:start"). A recipe left with no steps (all of
     * them optional and missing) is left out. Null when a needed step cannot run here, or nothing is left.
     */
    fun plan(starter: NfcStarter, have: Set<String>): StarterPlan? {
        val recipes = starter.recipes.mapNotNull { r ->
            val picked = r.steps.mapNotNull { s ->
                val act = s.any.firstOrNull { it.key in have }
                if (act == null && !s.optional) return null
                act?.let { StarterPicked(it, s.conditions) }
            }
            if (picked.isEmpty()) null else r to picked
        }
        return if (recipes.isEmpty()) null else StarterPlan(starter, recipes)
    }

    /** The starters this phone can run, made for it. */
    fun available(have: Set<String>): List<StarterPlan> = all.mapNotNull { plan(it, have) }

    /** The actions of [plan] whose choices must be looked at before the tag is made ([StarterAct.ask], [StarterAct.probe]). */
    fun needsChoices(plan: StarterPlan): List<StarterAct> =
        plan.recipes.flatMap { (_, s) -> s.map { it.act } }.filter { it.ask.isNotBlank() || it.probe.isNotBlank() }.distinctBy { it.key + "\u001f" + it.ask + "\u001f" + it.probe }

    /**
     * [made] made again without the actions in [empty] (ones with nothing to pick, like Play a playlist with no
     * playlists), so their step uses its next action or, when optional, is left out. An action that a needed step
     * cannot do without stays (the editor asks for it later), and no recipe is lost, so turns keep their order.
     */
    fun without(made: StarterPlan, have: Set<String>, empty: Set<String>): StarterPlan {
        if (empty.isEmpty()) return made
        var now = have
        for (k in empty) {
            val p = plan(made.starter, now - k) ?: continue
            if (p.recipes.size == made.recipes.size) now = now - k
        }
        return plan(made.starter, now) ?: made
    }

    // ------------------------------------------------------------------ guessing a choice

    private fun norm(s: String) = s.lowercase().replace(Regex("[^\\p{L}\\p{N}/ ]+"), " ").replace(Regex("\\s+"), " ").trim()

    /** True when the letters of [w] come in order in [s]: "wrk" in "work", a typed short form. */
    private fun inOrder(w: String, s: String): Boolean {
        var i = 0
        for (ch in s) if (i < w.length && ch == w[i]) i++
        return i == w.length
    }

    /**
     * How well [title] fits [words], 0 when not at all. A whole segment or word that is one of the words wins, then
     * one that starts with it, then a short form of it ("wrk"). A word inside another ("work" in "Network") does not
     * count. Earlier words count more. A shallow path beats a deep one.
     */
    fun score(title: String, words: List<String>): Int {
        val t = norm(title)
        if (t.isEmpty()) return 0
        val parts = t.split('/').map { it.trim() }.filter { it.isNotEmpty() }
        val tokens = parts.flatMap { it.split(' ') }.filter { it.isNotEmpty() }
        var best = 0
        words.forEachIndexed { i, raw ->
            val w = norm(raw)
            if (w.isEmpty()) return@forEachIndexed
            val weight = (words.size - i).coerceAtLeast(1)
            val s = when {
                parts.firstOrNull() == w -> 100
                parts.any { it == w } -> 90
                tokens.any { it == w } -> 80
                tokens.any { it.startsWith(w) } -> 60
                tokens.any { it.length >= 3 && it.length >= w.length - 2 && it.length < w.length && inOrder(it, w) } -> 20
                else -> 0
            }
            if (s > 0) best = maxOf(best, s * 10 + weight)
        }
        if (best == 0) return 0
        return (best - (parts.size - 1) * 5).coerceAtLeast(1)
    }

    /**
     * The best choice for [words] among [options] (listed most recent first). Ties go to the more recent. With no
     * fit, or no [words]: the most recent when [orFirst], else null.
     */
    fun guess(options: List<NfcOption>, words: List<String>, orFirst: Boolean = true): NfcOption? {
        if (options.isEmpty()) return null
        if (words.isNotEmpty()) {
            var best: NfcOption? = null
            var top = 0
            options.forEach { o ->
                val s = maxOf(score(o.title, words), score(o.id, words))
                if (s > top) { top = s; best = o }
            }
            if (best != null) return best
        }
        return if (orFirst) options.first() else null
    }

    /** The choices of an ask with the guess first, so the picker opens on it. */
    fun withGuessFirst(options: List<NfcOption>, words: List<String>): List<NfcOption> {
        val g = guess(options, words, orFirst = false) ?: return options
        return listOf(g) + options.filter { it.id != g.id }
    }

    // ------------------------------------------------------------------ making the tag

    /** A free name: "Desk", else "Desk 2", "Desk 3"… */
    fun freeName(doc: NfcDoc, base: String): String {
        val used = doc.tags.map { it.name.trim().lowercase() }.toSet()
        if (base.lowercase() !in used) return base
        var i = 2
        while ("${base.lowercase()} $i" in used) i++
        return "$base $i"
    }

    /**
     * The recipes of [plan], with [answers] filled in and each step titled from [defs] (action key to its
     * definition; a missing one keeps the action id). A path answer also goes into the Timer conditions, so turns
     * look at the path the starter tracks.
     */
    fun recipes(plan: StarterPlan, answers: List<StarterAnswer>, defs: Map<String, NfcActionDef>, newId: () -> String): List<NfcRecipe> {
        val path = answers.firstOrNull { it.key.startsWith("$TIME:") && it.ask == "path" }?.id.orEmpty()
        fun cond(list: List<NfcCondition>) = list.map { if (it.kind == CondKind.Timer && it.path.isBlank() && path.isNotBlank()) it.copy(path = path) else it }
        return plan.recipes.map { (r, picked) ->
            NfcRecipe(
                newId(),
                picked.map { p ->
                    val def = defs[p.act.key]
                    val defaults = def?.params.orEmpty().filter { it.default.isNotBlank() }.associate { it.key to it.default }
                    val answered = answers.filter { it.key == p.act.key }.flatMap { a -> listOf(a.ask to a.id, "${a.ask}.label" to a.title) }.toMap()
                    NfcStep(
                        newId(), p.act.app, p.act.action, def?.title ?: p.act.action,
                        args = defaults + p.act.args + answered,
                        conditions = cond(p.conditions),
                        front = def?.front ?: false,
                    )
                },
                cond(r.conditions),
            )
        }
    }

    /** [base] (a new tag, or one just found) set up as [plan]. Its id, hardware ids and written state stay. */
    fun apply(base: NfcTag, doc: NfcDoc, plan: StarterPlan, answers: List<StarterAnswer>, defs: Map<String, NfcActionDef>, newId: () -> String): NfcTag {
        val s = plan.starter
        val renamed = Regex("^Tag \\d+$").matches(base.name.trim()) || base.name.isBlank()
        return base.copy(
            name = if (renamed) freeName(doc.copy(tags = doc.tags.filter { it.id != base.id }), s.name) else base.name,
            icon = if (base.icon == "nfc") s.icon else base.icon,
            mode = s.mode,
            quiet = base.quiet || s.quiet,
            recipes = recipes(plan, answers, defs, newId),
        )
    }
}
