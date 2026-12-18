package app.obsi.core.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.obsi.core.ai.Ai
import app.obsi.core.ai.ColourCoach
import app.obsi.core.data.HighlightColors

/** The words Which colour? was asked about. */
class CoachAsk(val first: Int, val last: Int, val text: String, val around: String)

/**
 * Which colour? You guess the job the picked words do first, then it shows the colour and why.
 * It never paints by itself: you tap the colour you want. The answer is asked for as the sheet opens,
 * so it is there when you guess.
 */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
fun ColourCoachSheet(ask: CoachAsk, onPaint: (first: Int, last: Int, colour: Int) -> Unit, onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    val scheme = MaterialTheme.colorScheme
    var answer by remember(ask) { mutableStateOf(ColourCoach.cached(ctx, ask.text)) }
    var failed by remember(ask) { mutableStateOf<String?>(null) }
    var tries by remember(ask) { mutableIntStateOf(0) }
    // -2: not guessed yet. -1: "Just tell me". 0..5: the colour guessed.
    var guess by remember(ask) { mutableIntStateOf(-2) }
    LaunchedEffect(ask, tries) {
        if (answer != null) return@LaunchedEffect
        failed = null
        runCatching { ColourCoach.ask(ctx, ask.text, ask.around) }
            .onSuccess { answer = it }.onFailure { failed = it.message ?: "No answer came back." }
    }
    SmoothSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = false)) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp).padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            SheetHeader("Which colour?")
            Text(ask.text, style = MaterialTheme.typography.bodyMedium, color = scheme.onSurfaceVariant, maxLines = 6, overflow = TextOverflow.Ellipsis)
            if (guess == -2) {
                Text("What job do these words do?", style = MaterialTheme.typography.titleSmall)
                androidx.compose.foundation.layout.FlowRow(
                    Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp),
                    maxItemsInEachRow = 2,
                ) {
                    ColourCoach.jobs.forEachIndexed { i, job ->
                        val c = HighlightColors[i]
                        Row(
                            Modifier.weight(1f).clip(RoundedCornerShape(16.dp)).background(scheme.surfaceContainerHigh)
                                .clickable(onClickLabel = "Guess ${job.word}") { guess = i }.padding(horizontal = 12.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Box(Modifier.size(14.dp).clip(CircleShape).background(Color(c.ui)))
                            Spacer(Modifier.width(10.dp))
                            Column {
                                Text(job.word, style = MaterialTheme.typography.labelLarge)
                                Text(c.name, style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
                            }
                        }
                    }
                }
                TextButton(onClick = { guess = -1 }) { Text("Just tell me") }
            } else {
                val a = answer
                when {
                    a != null -> Answer(a, guess)
                    failed != null -> {
                        Text(failed!!, color = scheme.error)
                        TextButton(onClick = { tries++ }) { Text("Try again") }
                    }
                    else -> Box(Modifier.fillMaxWidth().padding(vertical = 12.dp), contentAlignment = Alignment.Center) { androidx.compose.material3.LoadingIndicator() }
                }
                if (a != null) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (a.colour >= 0) FilledTonalButton(onClick = { onPaint(ask.first, ask.last, a.colour); onDismiss() }) {
                        Text("Highlight ${HighlightColors[a.colour].name}")
                    }
                    if (guess >= 0 && guess != a.colour) OutlinedButton(onClick = { onPaint(ask.first, ask.last, guess); onDismiss() }) {
                        Text("Use ${HighlightColors[guess].name}")
                    }
                }
            }
            TextButton(onClick = { Ai.store(ctx).update { it.copy(coach = false) }; onDismiss() }) {
                Text("Turn off Which colour?", color = scheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun Answer(a: ColourCoach.Answer, guess: Int) {
    val scheme = MaterialTheme.colorScheme
    val tone = HighlightColors.getOrNull(a.colour)?.let { Color(it.ui) } ?: scheme.outline
    val verdict = when {
        guess < 0 -> null
        guess == a.colour -> "You got it."
        a.colour < 0 -> "You picked ${ColourCoach.jobs[guess].word}. This one may not need a mark."
        else -> "You picked ${ColourCoach.jobs[guess].word}. Here is why it is ${ColourCoach.jobs[a.colour].word}."
    }
    Surface(shape = RoundedCornerShape(18.dp), color = scheme.surfaceContainerHigh, modifier = Modifier.border(1.dp, tone.copy(alpha = 0.5f), RoundedCornerShape(18.dp))) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(14.dp).clip(CircleShape).background(tone))
                Spacer(Modifier.width(10.dp))
                Text(
                    if (a.colour < 0) "Leave it blank" else "${HighlightColors[a.colour].name} · ${ColourCoach.jobs[a.colour].word}",
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                )
            }
            verdict?.let { Text(it, style = MaterialTheme.typography.labelLarge, color = if (guess == a.colour) scheme.primary else scheme.onSurfaceVariant) }
            Text(a.why, style = MaterialTheme.typography.bodyLarge)
            if (a.colour >= 0) Text(
                "Ask: ${ColourCoach.jobs[a.colour].question}",
                style = MaterialTheme.typography.bodyMedium.copy(fontStyle = FontStyle.Italic), color = scheme.onSurfaceVariant,
            )
        }
    }
}
