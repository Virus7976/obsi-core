package app.obsi.core.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import app.obsi.core.data.CardImages

/** The pictures in a card's text, from the vault, one under the other. A picture not found says its name. */
@Composable
fun CardPictures(text: String, modifier: Modifier = Modifier) {
    val names = CardImages.split(text).first
    if (names.isEmpty()) return
    Column(modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        names.forEach { name ->
            val ctx = LocalContext.current
            val pic by produceState<android.graphics.Bitmap?>(null, name) { value = CardImages.load(ctx, name) }
            val p = pic
            if (p != null) Image(
                p.asImageBitmap(), null,
                Modifier.padding(bottom = 16.dp).fillMaxWidth().heightIn(max = 320.dp).clip(RoundedCornerShape(16.dp)),
                contentScale = ContentScale.Fit,
            ) else Text(name, Modifier.padding(bottom = 12.dp), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
