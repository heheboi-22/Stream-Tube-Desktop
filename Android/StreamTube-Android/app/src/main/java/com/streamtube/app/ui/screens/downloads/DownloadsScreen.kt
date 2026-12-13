package com.streamtube.app.ui.screens.downloads

import android.content.ActivityNotFoundException
import android.content.Intent
import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Headphones
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import com.streamtube.app.data.db.DownloadEntity
import com.streamtube.app.data.model.VideoItem
import com.streamtube.app.ui.LocalActions
import com.streamtube.app.ui.LocalContainer
import com.streamtube.app.ui.components.BackTopBar
import com.streamtube.app.ui.components.ChipRow
import com.streamtube.app.ui.components.StateMessage
import com.streamtube.app.ui.theme.StreamTubeTheme
import com.streamtube.app.util.Format
import kotlinx.coroutines.launch

internal fun statusText(d: DownloadEntity): String = when (d.status) {
    DownloadEntity.QUEUED -> "Waiting to download…"
    DownloadEntity.RUNNING -> buildString {
        append("${(d.progress * 100).toInt()}%")
        if (d.totalBytes > 0) append(" of ${Format.bytes(d.totalBytes)}")
    }
    DownloadEntity.MERGING -> "Finishing…"
    DownloadEntity.DONE -> Format.meta(d.qualityLabel, if (d.totalBytes > 0) Format.bytes(d.totalBytes) else null)
    DownloadEntity.FAILED -> d.error ?: "Download failed"
    else -> d.status
}

@Composable
fun DownloadsScreen() {
    val c = LocalContainer.current
    val actions = LocalActions.current
    val context = LocalContext.current
    val list by c.downloads.downloads.collectAsState(null)
    var chip by rememberSaveable { mutableStateOf(0) }
    var confirmDelete by remember { mutableStateOf<DownloadEntity?>(null) }
    val scope = rememberCoroutineScope()

    fun openExternally(d: DownloadEntity) {
        val uri = c.downloads.uriFor(d) ?: return
        val intent = Intent(Intent.ACTION_VIEW).setDataAndType(uri, d.mimeType ?: if (d.audioOnly) "audio/*" else "video/*")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        try { context.startActivity(Intent.createChooser(intent, "Open with").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        catch (_: ActivityNotFoundException) { actions.toast("No app can open this file") }
    }

    fun shareFile(d: DownloadEntity) {
        val uri = c.downloads.uriFor(d) ?: return
        val intent = Intent(Intent.ACTION_SEND).setType(d.mimeType ?: "video/mp4").putExtra(Intent.EXTRA_STREAM, uri)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        context.startActivity(Intent.createChooser(intent, d.title).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    Column(Modifier.fillMaxSize()) {
        BackTopBar("Downloads", list?.let { l -> l.count { it.status == DownloadEntity.DONE }.takeIf { it > 0 }?.let { "$it downloaded • ${Format.bytes(l.filter { d -> d.status == DownloadEntity.DONE }.sumOf { d -> d.totalBytes })}" } })
        val all = list
        if (all != null && all.isNotEmpty()) ChipRow(listOf("All", "Videos", "Audio"), chip, { chip = it }, Modifier.padding(bottom = 6.dp))
        val shown = remember(all, chip) {
            all.orEmpty().filter { when (chip) { 1 -> !it.audioOnly; 2 -> it.audioOnly; else -> true } }
        }
        when {
            all == null -> Unit
            shown.isEmpty() -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                StateMessage(Icons.Outlined.Download, "No downloads", "Download videos or audio from the menu of any video, or from the watch page.")
            }
            else -> LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
                items(shown, key = { it.id }) { d ->
                    DownloadRow(
                        d, Modifier.animateItem(),
                        onOpen = {
                            when (d.status) {
                                DownloadEntity.DONE -> c.downloads.uriFor(d)?.let { uri ->
                                    actions.playOffline(VideoItem(id = d.videoId, title = d.title, channelName = d.channelName, thumbnail = d.thumbnail, durationSec = d.durationSec), uri)
                                }
                                DownloadEntity.FAILED -> scope.launch { c.downloads.retry(d) }
                                else -> Unit
                            }
                        },
                        onOpenExternally = { openExternally(d) },
                        onShare = { shareFile(d) },
                        onRetry = { scope.launch { c.downloads.retry(d) } },
                        onDelete = { confirmDelete = d },
                    )
                }
            }
        }
    }
    confirmDelete?.let { d ->
        AlertDialog(
            onDismissRequest = { confirmDelete = null },
            title = { Text(if (d.status == DownloadEntity.DONE) "Delete download?" else "Cancel download?") },
            text = { Text("\"${d.title}\" will be removed from this device.") },
            confirmButton = { TextButton(onClick = { confirmDelete = null; scope.launch { c.downloads.delete(d) } }) { Text("Delete") } },
            dismissButton = { TextButton(onClick = { confirmDelete = null }) { Text("Keep") } },
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun DownloadRow(
    d: DownloadEntity,
    modifier: Modifier,
    onOpen: () -> Unit,
    onOpenExternally: () -> Unit,
    onShare: () -> Unit,
    onRetry: () -> Unit,
    onDelete: () -> Unit,
) {
    var menu by remember { mutableStateOf(false) }
    val done = d.status == DownloadEntity.DONE
    val failed = d.status == DownloadEntity.FAILED
    Row(
        modifier.fillMaxWidth().combinedClickable(onClick = onOpen, onLongClick = { menu = true }).padding(start = 12.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.width(140.dp).aspectRatio(16f / 9f).clip(RoundedCornerShape(8.dp)).background(StreamTubeTheme.extra.skeleton)) {
            AsyncImage(d.thumbnail, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
            if (!done) Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.45f)), contentAlignment = Alignment.Center) {
                Icon(if (failed) Icons.Outlined.ErrorOutline else Icons.Outlined.Download, null, tint = Color.White)
            } else {
                Box(Modifier.align(Alignment.BottomEnd).padding(4.dp).background(Color.Black.copy(alpha = 0.75f), RoundedCornerShape(4.dp)).padding(horizontal = 4.dp, vertical = 1.dp)) {
                    if (d.audioOnly) Icon(Icons.Outlined.Headphones, "Audio", tint = Color.White, modifier = Modifier.size(14.dp))
                    else Text(Format.duration(d.durationSec), color = Color.White, style = MaterialTheme.typography.labelSmall)
                }
            }
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(d.title, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Spacer(Modifier.height(2.dp))
            Text(d.channelName, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
            Spacer(Modifier.height(4.dp))
            AnimatedContent(d.status, label = "status") { st ->
                Column {
                    if (st == DownloadEntity.RUNNING || st == DownloadEntity.QUEUED || st == DownloadEntity.MERGING) {
                        if (st == DownloadEntity.RUNNING) LinearProgressIndicator(progress = { d.progress }, modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp))
                        else LinearProgressIndicator(Modifier.fillMaxWidth().padding(vertical = 4.dp))
                    }
                    Text(
                        statusText(d), style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis,
                        color = if (failed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                        fontWeight = if (failed) FontWeight.Medium else FontWeight.Normal,
                    )
                }
            }
        }
        Box {
            IconButton(onClick = { menu = true }) { Icon(Icons.Filled.MoreVert, "More", Modifier.size(20.dp)) }
            DropdownMenu(menu, { menu = false }) {
                if (done) {
                    DropdownMenuItem({ Text("Play") }, { menu = false; onOpen() }, leadingIcon = { Icon(Icons.Outlined.PlayArrow, null) })
                    DropdownMenuItem({ Text("Open with…") }, { menu = false; onOpenExternally() }, leadingIcon = { Icon(Icons.AutoMirrored.Outlined.OpenInNew, null) })
                    DropdownMenuItem({ Text("Share file") }, { menu = false; onShare() }, leadingIcon = { Icon(Icons.Outlined.Share, null) })
                }
                if (failed) DropdownMenuItem({ Text("Retry") }, { menu = false; onRetry() }, leadingIcon = { Icon(Icons.Outlined.Refresh, null) })
                DropdownMenuItem({ Text(if (done || failed) "Delete" else "Cancel") }, { menu = false; onDelete() }, leadingIcon = { Icon(Icons.Outlined.Delete, null) })
            }
        }
    }
}
