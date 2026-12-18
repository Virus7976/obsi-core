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
import androidx.compose.material.icons.rounded.BorderColor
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
 * about what happened, [onDismiss] closes the sheet. [onHighlight], when given, highlights the picture, or
 * opens its highlight when [highlighted] is true.
 */
@Composable
fun PictureSheet(
    bitmap: Bitmap,
    url: String?,
    title: String,
    onSaid: (String) -> Unit,
    onDismiss: () -> Unit,
    highlighted: Boolean = false,
    onHighlight: (() -> Unit)? = null,
) {
    val context = LocalContext.current
    val settings = LocalSettings.current
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = false)
    var big by remember { mutableStateOf(false) }
    val name = remember(url, title) { PictureFiles.nameOf(url, title) }
    val vaultFolder = remember(settings.obsiFolder) { ObsiFolder.of(settings, PictureFiles.VAULT_FOLDER) }
    val picture = remember(bitmap) { bitmap.asImageBitmap() }
    val scheme = MaterialTheme.colorScheme

    SmoothSheet(onDismissRequest = onDismiss, sheetState = sheet) {
        Column(Modifier.padding(bottom = 16.dp)) {
            SheetHeader("Picture", title, modifier = Modifier.padding(start = 20.dp, end = 8.dp)) {
                IconButton(onClick = onDismiss) { Icon(Icons.Rounded.Close, "Close") }
            }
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
            if (onHighlight != null) {
                if (highlighted) SheetRow("Open its highlight", "Add a note, or delete it", Icons.Rounded.BorderColor) { onHighlight(); onDismiss() }
                else SheetRow("Highlight", "It goes in your note like a quote", Icons.Rounded.BorderColor) { onHighlight(); onDismiss() }
            }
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
private fun SheetRow(name: String, about: String? = null, icon: ImageVector, onClick: () -> Unit) =
    ListRow(icon, name, subtitle = about, onClick = onClick)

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
