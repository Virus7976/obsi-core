package app.obsi.core.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.obsi.core.search.SearchQuery

/**
 * The round search box every Obsi app uses. A tap anywhere on it, the icon too, opens the keyboard.
 *
 * With [filterKeys], the filters typed in it (`by:x`, `is:done`, `>20m`, see [SearchQuery]) show in the accent
 * colour and a `-word` is struck through, so what narrows the search is plain to see in the box itself.
 * [onGo] runs on the keyboard's search key, for example to open the top result.
 */
@Composable
fun SearchField(
    query: String,
    onQuery: (String) -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier,
    filterKeys: Set<String> = emptySet(),
    onGo: (() -> Unit)? = null,
) {
    val scheme = MaterialTheme.colorScheme
    // Kept with its cursor, so a hint that fills in the rest leaves the cursor at the end, ready for more.
    var field by remember { mutableStateOf(TextFieldValue(query, TextRange(query.length))) }
    if (field.text != query) field = TextFieldValue(query, TextRange(query.length))
    val look = remember(filterKeys, scheme.primary, scheme.onSurfaceVariant) {
        if (filterKeys.isEmpty()) VisualTransformation.None else FilterColours(filterKeys, scheme.primary, scheme.onSurfaceVariant)
    }
    BasicTextField(
        value = field,
        onValueChange = { v -> field = v; if (v.text != query) onQuery(v.text) },
        singleLine = true,
        textStyle = MaterialTheme.typography.bodyLarge.copy(color = scheme.onSurface),
        cursorBrush = SolidColor(scheme.primary),
        visualTransformation = look,
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions(onSearch = { val go = onGo; if (go != null) go() else defaultKeyboardAction(ImeAction.Search) }),
        modifier = modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp).height(46.dp)
            .clip(RoundedCornerShape(50)).background(scheme.surfaceContainerHigh),
        decorationBox = { inner ->
            Row(Modifier.fillMaxSize().padding(start = 16.dp, end = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Rounded.Search, null, Modifier.size(20.dp), tint = scheme.onSurfaceVariant)
                Box(Modifier.weight(1f).padding(horizontal = 12.dp), contentAlignment = Alignment.CenterStart) {
                    if (query.isEmpty()) Text(placeholder, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyLarge, color = scheme.onSurfaceVariant)
                    inner()
                }
                if (query.isNotEmpty()) IconButton(onClick = { onQuery("") }, Modifier.size(34.dp)) { Icon(Icons.Rounded.Close, "Clear", Modifier.size(18.dp)) }
            }
        },
    )
}

/** Colours the filters in a search box. Same length in and out, so the cursor never jumps. */
private class FilterColours(val keys: Set<String>, val accent: Color, val quiet: Color) : VisualTransformation {
    override fun filter(text: AnnotatedString): TransformedText {
        val raw = text.text
        if (raw.none { it == ':' || it == '-' || it == '>' || it == '<' }) return TransformedText(text, OffsetMapping.Identity)
        val q = SearchQuery.parse(raw, keys)
        val b = AnnotatedString.Builder(text)
        val marked = HashSet<Int>()
        for (f in q.filters) {
            val end = (f.range.last + 1).coerceAtMost(raw.length)
            b.addStyle(SpanStyle(color = accent, fontWeight = FontWeight.SemiBold), f.range.first, end)
            marked += f.range.first
        }
        if (q.notWords.isNotEmpty()) {
            for ((token, r) in SearchQuery.tokens(raw)) {
                if (r.first in marked || token.length < 2 || token[0] != '-') continue
                b.addStyle(SpanStyle(color = quiet, textDecoration = TextDecoration.LineThrough), r.first, (r.last + 1).coerceAtMost(raw.length))
            }
        }
        return TransformedText(b.toAnnotatedString(), OffsetMapping.Identity)
    }

    override fun equals(other: Any?) = other is FilterColours && other.keys == keys && other.accent == accent && other.quiet == quiet
    override fun hashCode() = keys.hashCode() * 31 + accent.hashCode()
}
