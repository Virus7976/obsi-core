package app.obsi.core.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.unit.dp
import app.obsi.core.player.PlayerKeys

/** True while a real keyboard is plugged in or paired. Keyboard-only help stays hidden without one. */
@Composable
fun hasKeyboard(): Boolean {
    val c = LocalConfiguration.current
    return c.keyboard == android.content.res.Configuration.KEYBOARD_QWERTY &&
        c.hardKeyboardHidden != android.content.res.Configuration.HARDKEYBOARDHIDDEN_YES
}

/** The keyboard shortcuts, in groups, each key in a quiet key cap. Opened with ? or from ⋮ when a keyboard is there. */
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
fun ShortcutsSheet(onDismiss: () -> Unit, groups: List<Pair<String, List<PlayerKeys.Help>>> = PlayerKeys.HELP) {
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scheme = MaterialTheme.colorScheme
    SmoothSheet(onDismissRequest = onDismiss, sheetState = sheet) {
        SheetHeader("Keyboard shortcuts", "They pause while you type")
        Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 24.dp).padding(bottom = 32.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            groups.forEach { (title, rows) ->
                Text(title, Modifier.padding(top = 12.dp, bottom = 4.dp), style = MaterialTheme.typography.labelLarge, color = scheme.primary)
                rows.forEach { h ->
                    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        Surface(shape = RoundedCornerShape(6.dp), color = scheme.surfaceContainerHighest, modifier = Modifier.width(150.dp)) {
                            Text(h.keys, Modifier.padding(horizontal = 10.dp, vertical = 6.dp), style = MaterialTheme.typography.labelLarge)
                        }
                        Text(h.does, Modifier.padding(start = 16.dp), style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
        }
    }
}
