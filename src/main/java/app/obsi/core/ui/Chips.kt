package app.obsi.core.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.ArrowDropDown
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/*
 * The two chips every list uses to narrow and order what it shows, so all lists in all apps work the same:
 * one chip per choice, and the chip opens its own options. No row of separate buttons for each option.
 */

/** One option of a [MenuChip]. [count] shows beside it, when given. */
data class MenuChoice(val id: String, val label: String, val count: Int? = null)

/**
 * A chip that shows what is picked and opens the other options. It looks picked when anything but the
 * first option is picked, so a filter that is on is easy to see.
 */
@Composable
fun MenuChip(choices: List<MenuChoice>, picked: String, onPick: (String) -> Unit, modifier: Modifier = Modifier) {
    var open by remember { mutableStateOf(false) }
    val now = choices.firstOrNull { it.id == picked } ?: choices.first()
    Box(modifier) {
        FilterChip(
            selected = now.id != choices.first().id,
            onClick = { open = true },
            label = { Text(now.label + (now.count?.let { " · $it" } ?: "")) },
            trailingIcon = { Icon(Icons.Rounded.ArrowDropDown, null, Modifier.size(18.dp)) },
        )
        DropdownMenu(open, { open = false }) {
            choices.forEach { c ->
                DropdownMenuItem(
                    text = { Text(c.label) },
                    onClick = { onPick(c.id); open = false },
                    trailingIcon = {
                        if (c.id == now.id) Icon(Icons.Rounded.Check, "Picked")
                        else c.count?.let { Text("$it", color = MaterialTheme.colorScheme.onSurfaceVariant) }
                    },
                )
            }
        }
    }
}

/** One way to sort. [firstDown] is the order it starts in: newest first for dates, A to Z for names. */
data class SortChoice(val id: String, val label: String, val firstDown: Boolean = true)

/**
 * A chip for the order of a list. It opens the ways to sort; picking the one in use again turns it the
 * other way round. The arrow on the chip shows which way it runs.
 */
@Composable
fun SortChip(choices: List<SortChoice>, sort: String, down: Boolean, onChange: (sort: String, down: Boolean) -> Unit, modifier: Modifier = Modifier) {
    var open by remember { mutableStateOf(false) }
    val now = choices.firstOrNull { it.id == sort } ?: choices.first()
    val arrow = if (down) Icons.Rounded.ArrowDownward else Icons.Rounded.ArrowUpward
    Box(modifier) {
        FilterChip(
            selected = false,
            onClick = { open = true },
            label = { Text(now.label) },
            leadingIcon = { Icon(arrow, if (down) "Down" else "Up", Modifier.size(16.dp)) },
        )
        DropdownMenu(open, { open = false }) {
            choices.forEach { c ->
                val here = c.id == now.id
                DropdownMenuItem(
                    text = { Text(c.label) },
                    onClick = { if (here) onChange(c.id, !down) else onChange(c.id, c.firstDown); open = false },
                    trailingIcon = { if (here) Icon(arrow, "Tap to turn round") },
                )
            }
        }
    }
}

/** [list] in the order a [SortChoice] gives, turned round when [down] is not its first order. */
fun <T> List<T>.sortedFor(choice: SortChoice?, down: Boolean, natural: (List<T>) -> List<T>): List<T> {
    val n = natural(this)
    return if (choice == null || down == choice.firstDown) n else n.reversed()
}
