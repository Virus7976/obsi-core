package app.obsi.core.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.rounded.Archive
import androidx.compose.material.icons.rounded.TaskAlt
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.obsi.core.data.ListFinish

/**
 * The one row at the foot of a list whose every item is done ([ListFinish.offer]): "Next: Stoicism" opens the
 * next list with something left, or "Archive this list" puts this one away. A plain row in the list, never a
 * dialog, so it is there when you look and in the way of nothing. [archive] names putting it away.
 */
@Composable
fun FinishRow(offer: ListFinish.Offer, total: Int, onClick: () -> Unit, archive: String = "Archive this list") {
    val scheme = MaterialTheme.colorScheme
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 20.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Rounded.TaskAlt, null, Modifier.size(24.dp), tint = scheme.primary)
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f)) {
            Text(
                ListFinish.label(offer, archive), style = MaterialTheme.typography.titleSmall, color = scheme.primary,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            Text(
                ListFinish.detail(offer, total), style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        }
        Icon(
            if (offer is ListFinish.Offer.Next) Icons.AutoMirrored.Rounded.ArrowForward else Icons.Rounded.Archive, null,
            Modifier.size(20.dp), tint = scheme.onSurfaceVariant,
        )
    }
}
