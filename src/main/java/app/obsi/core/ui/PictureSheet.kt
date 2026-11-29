package app.obsi.core.ui

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.OpenInFull
import androidx.compose.material.icons.rounded.Save
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import app.obsi.core.obsidian.ObsiFolder

/**
 * What you can do with a picture in a page. It opens when a picture is held down: look at it closer, keep it on
 * the phone, keep it in your vault, share it, copy it, or copy the address it came from. [onSaid] shows one line
 * about what happened, [onDismiss] closes the sheet.
 */
@Composable
fun PictureSheet(
    bitmap: Bitmap,
    url: String?,
    title: String,
    onSaid: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val settings = LocalSettings.current
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var big by remember { mutableStateOf(false) }
    val name = remember(url, title) { PictureFiles.nameOf(url, title) }
    val vaultFolder = remember(settings.obsiFolder) { ObsiFolder.of(settings, PictureFiles.VAULT_FOLDER) }
    val picture = remember(bitmap) { bitmap.asImageBitmap() }
    val scheme = MaterialTheme.colorScheme

    SmoothSheet(onDismissRequest = onDismiss, sheetState = sheet) {
        Column(Modifier.padding(bottom = 16.dp)) {
            Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Picture", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                IconButton(onClick = onDismiss) { Icon(Icons.Rounded.Close, "Close") }
            }
            Text(
                title,
                Modifier.padding(horizontal = 20.dp),
                maxLines = 1,
                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                style = MaterialTheme.typography.bodySmall,
                color = scheme.onSurfaceVariant,
            )
            // The picture itself: tap it to see it on the whole screen.
            Image(
                bitmap = picture,
                contentDescription = "The picture",
                modifier = Modifier
                    .padding(horizontal = 20.dp, vertical = 12.dp)
                    .fillMaxWidth()
                    .heightIn(max = 220.dp)
                    .clip(RoundedCornerShape(18.dp))
                    .clickable(onClickLabel = "See the picture on the whole screen") { big = true },
                contentScale = ContentScale.Fit,
            )
            SheetRow("See it bigger", icon = Icons.Rounded.OpenInFull) { big = true }
            SheetRow("Save to the phone", "In ${PictureFiles.GALLERY_FOLDER}", Icons.Rounded.Download) {
                val ok = PictureFiles.saveToPhone(context, bitmap, name) != null
                onSaid(if (ok) "Saved to ${PictureFiles.GALLERY_FOLDER}." else "Could not save the picture.")
                onDismiss()
            }
            SheetRow("Save to your vault", "In $vaultFolder", Icons.Rounded.Save) {
                val where = PictureFiles.saveToVault(context, settings, bitmap, name)
                onSaid(if (where != null) "Saved in $where." else "Could not save the picture. Pick your vault in Settings.")
                onDismiss()
            }
            SheetRow("Share", icon = Icons.Rounded.Share) {
                PictureFiles.share(context, bitmap, name, title)
                onDismiss()
            }
            SheetRow("Copy the picture", icon = Icons.Rounded.ContentCopy) {
                val ok = PictureFiles.copyImage(context, bitmap, name)
                onSaid(if (ok) "Picture copied." else "Could not copy the picture.")
                onDismiss()
            }
            if (!url.isNullOrBlank()) {
                SheetRow("Copy the address", url, Icons.Rounded.Link) {
                    PictureFiles.copyAddress(context, url)
                    onSaid("Address copied.")
                    onDismiss()
                }
            }
        }
    }
    if (big) PictureViewer(picture, onClose = { big = false })
}

/** A line in the picture sheet: an icon, a name and, when it says more, one short line under it. */
@Composable
private fun SheetRow(name: String, about: String? = null, icon: ImageVector, onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Row(
        Modifier.fillMaxWidth().clickable(onClickLabel = name, onClick = onClick).padding(horizontal = 20.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Icon(icon, null, Modifier.size(22.dp), tint = scheme.primary)
        Column(Modifier.weight(1f)) {
            Text(name, style = MaterialTheme.typography.bodyLarge)
            if (!about.isNullOrBlank()) Text(
                about,
                style = MaterialTheme.typography.bodySmall,
                color = scheme.onSurfaceVariant,
                maxLines = 1,
                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
            )
        }
    }
}

/** One picture on a dark screen. Pinch to zoom, drag to move, tap or the X to leave. */
@Composable
fun PictureViewer(bitmap: androidx.compose.ui.graphics.ImageBitmap, onClose: () -> Unit) {
    var scale by remember { mutableFloatStateOf(1f) }
    var dx by remember { mutableFloatStateOf(0f) }
    var dy by remember { mutableFloatStateOf(0f) }
    val zoom = rememberTransformableState { z, pan, _ ->
        scale = (scale * z).coerceIn(1f, 6f)
        if (scale > 1f) {
            dx += pan.x
            dy += pan.y
        } else {
            dx = 0f
            dy = 0f
        }
    }
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Box(Modifier.fillMaxSize().background(Color.Black)) {
            Image(
                bitmap = bitmap,
                contentDescription = "The picture",
                modifier = Modifier
                    .fillMaxSize()
                    .transformable(zoom)
                    .graphicsLayer { scaleX = scale; scaleY = scale; translationX = dx; translationY = dy }
                    .pointerInput(Unit) { detectTapGestures { onClose() } },
                contentScale = ContentScale.Fit,
            )
            IconButton(onClick = onClose, Modifier.align(Alignment.TopEnd).padding(12.dp)) {
                Icon(Icons.Rounded.Close, "Close", tint = Color.White)
            }
        }
    }
}
