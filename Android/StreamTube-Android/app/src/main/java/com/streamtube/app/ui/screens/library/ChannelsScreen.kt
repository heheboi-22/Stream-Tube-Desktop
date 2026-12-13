package com.streamtube.app.ui.screens.library

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Sort
import androidx.compose.material.icons.outlined.FileUpload
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Subscriptions
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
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
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.streamtube.app.ui.LocalActions
import com.streamtube.app.ui.LocalContainer
import com.streamtube.app.ui.components.Avatar
import com.streamtube.app.ui.components.BackTopBar
import com.streamtube.app.ui.components.StateMessage
import com.streamtube.app.ui.components.SubscribeButton
import com.streamtube.app.ui.theme.StreamTubeTheme
import kotlinx.coroutines.launch

/** Every subscribed channel, with search, sort and unsubscribe. */
@Composable
fun ChannelsScreen() {
    val c = LocalContainer.current
    val actions = LocalActions.current
    val subs by c.library.subscriptions.collectAsState(null)
    var query by rememberSaveable { mutableStateOf("") }
    var sort by rememberSaveable { mutableStateOf(0) }
    var sortMenu by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val sorts = listOf("A–Z", "Most recently subscribed", "Oldest first")

    Column(Modifier.fillMaxSize()) {
        BackTopBar("Subscriptions", subs?.let { "${it.size} channels" }) {
            IconButton(onClick = { actions.openSettings("backup") }) { Icon(Icons.Outlined.FileUpload, "Import or export") }
            Box {
                IconButton(onClick = { sortMenu = true }) { Icon(Icons.AutoMirrored.Outlined.Sort, "Sort") }
                DropdownMenu(sortMenu, { sortMenu = false }) {
                    sorts.forEachIndexed { i, label ->
                        DropdownMenuItem({ Text(label) }, { sort = i; sortMenu = false }, leadingIcon = { RadioButton(sort == i, null) })
                    }
                }
            }
        }
        Row(
            Modifier.padding(horizontal = 12.dp, vertical = 4.dp).fillMaxWidth().background(StreamTubeTheme.extra.chip, RoundedCornerShape(20.dp)).padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.Outlined.Search, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.width(10.dp))
            Box(Modifier.weight(1f)) {
                if (query.isEmpty()) Text("Search subscriptions", color = MaterialTheme.colorScheme.onSurfaceVariant)
                BasicTextField(
                    query, { query = it }, singleLine = true,
                    textStyle = MaterialTheme.typography.bodyLarge.copy(color = MaterialTheme.colorScheme.onSurface),
                    cursorBrush = SolidColor(MaterialTheme.colorScheme.primary), modifier = Modifier.fillMaxWidth(),
                )
            }
        }
        val list = subs
        val shown = remember(list, query, sort) {
            val q = query.trim().lowercase()
            val f = list.orEmpty().filter { q.isEmpty() || it.name.lowercase().contains(q) }
            when (sort) {
                1 -> f.sortedByDescending { it.subscribedAt }
                2 -> f.sortedBy { it.subscribedAt }
                else -> f.sortedBy { it.name.lowercase() }
            }
        }
        when {
            list == null -> Unit
            list.isEmpty() -> StateMessage(
                Icons.Outlined.Subscriptions, "No subscriptions",
                "Import them from YouTube (Google Takeout), NewPipe, FreeTube or an OPML file.",
                actionLabel = "Import", onAction = { actions.openSettings("backup") },
            )
            else -> LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(vertical = 8.dp)) {
                items(shown, key = { it.channelUrl }) { s ->
                    Row(
                        Modifier.fillMaxWidth().animateItem().clickable { actions.openChannel(s.channelUrl, s.name) }.padding(horizontal = 16.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Avatar(s.avatar, 44.dp)
                        Spacer(Modifier.width(14.dp))
                        Text(s.name, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                        Spacer(Modifier.width(8.dp))
                        SubscribeButton(true, {
                            scope.launch { c.library.unsubscribe(s.channelUrl) }
                            actions.toast("Unsubscribed from ${s.name}", "Undo") {
                                scope.launch { c.db.subscriptions().upsert(s) }
                            }
                        }, compact = true)
                    }
                }
            }
        }
    }
}
