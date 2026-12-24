package app.obsi.core.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import app.obsi.core.data.SpeakerNames
import app.obsi.core.data.TranscriptDoc
import app.obsi.core.data.TranscriptTurns

/**
 * "Name this speaker", from a held speaker mark. A quick pick of likely names: who the item is by, the
 * channel, names in the title and description, names the captions give, and names given before in this app.
 * Type any other name. The name goes to every turn of that voice; "Name only this turn" fixes one turn.
 * Names are kept per item ([itemId]) on the phone. Nothing is sent anywhere.
 */
@Composable
fun SpeakerNamePick(
    itemId: String,
    doc: TranscriptDoc,
    turn: Int,
    author: String,
    channel: String,
    title: String,
    description: String,
    onDismiss: () -> Unit,
    /** More likely names with where they came from, like a film's characters ("Rick", "In the cast"). */
    more: List<Pair<String, String>> = emptyList(),
) {
    val ctx = LocalContext.current
    val store = remember { SpeakerNames.get(ctx) }
    val all by store.state.collectAsState()
    val names = all[itemId].orEmpty()
    if (turn !in doc.turns.indices) { SideEffect { onDismiss() }; return }
    var onlyThis by remember(turn) { mutableStateOf(false) }
    val voices = remember(doc) { TranscriptTurns.voices(doc.turns) }
    val who = TranscriptTurns.who(doc.turns, voices, turn, names)
    val ideas = remember(itemId, doc, all) {
        TranscriptTurns.nameIdeas(
            author, channel, title, description,
            captions = doc.turns.mapNotNull { it.speaker }.distinct(),
            given = store.given(),
            more = more,
        )
    }
    val turnName = names["w" + doc.turns[turn].word]
    val items = buildList {
        ideas.forEach { (n, from) -> add(PickItem(n, n, from)) }
        if (!onlyThis) add(PickItem(ONLY, "Name only this turn", "The rest of this voice keeps its name"))
        if (who.name != null) add(PickItem(FORGET, if (onlyThis || turnName != null) "Forget this turn's name" else "Forget this name", "Show it as ${TranscriptTurns.unnamed(who.voice)} again"))
    }
    QuickPick(
        title = if (onlyThis) "Name this turn" else "Name this speaker",
        items = items,
        selected = who.name,
        onPick = { p ->
            when (p.id) {
                ONLY -> onlyThis = true
                FORGET -> {
                    val next = if (turnName != null || onlyThis) names - ("w" + doc.turns[turn].word) else TranscriptTurns.rename(names, doc.turns, turn, "", false)
                    store.set(itemId, next)
                    onDismiss()
                }
                else -> {
                    store.set(itemId, TranscriptTurns.rename(names, doc.turns, turn, p.title, onlyThis))
                    onDismiss()
                }
            }
        },
        onDismiss = onDismiss,
        placeholder = "Type a name",
        empty = "Type their name.",
        allowTyped = true,
        typedTitle = { "Call them \"$it\"" },
    )
}

private const val ONLY = "\u0001only"
private const val FORGET = "\u0001forget"
