package com.rahgeer.downloader

import android.content.Intent
import android.net.Uri
import android.text.format.Formatter
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.text.DateFormat
import java.util.Date

private fun openFile(ctx: android.content.Context, item: DownloadItem) {
    val u = item.uri ?: return
    runCatching {
        ctx.startActivity(
            Intent(Intent.ACTION_VIEW).setDataAndType(Uri.parse(u), item.mime)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        )
    }
}

@Composable
fun DownloadsScreen2(vm: MainVM, onPlay: (String) -> Unit) {
    val items by vm.items.collectAsState()
    val tick by DownloadEngine.tick.collectAsState()
    val ctx = LocalContext.current
    var tab by remember { mutableIntStateOf(0) }

    fun inTab(i: DownloadItem, t: Int) = when (t) {
        0 -> i.status == "RUNNING" || i.status == "QUEUED"
        1 -> i.status == "PAUSED"
        2 -> i.status == "COMPLETED"
        else -> i.status == "FAILED" || i.status == "CANCELED"
    }

    val list = items.filter { inTab(it, tab) }
    val used = items.filter { it.status == "COMPLETED" }.sumOf { it.size }

    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        Text(
            stringResource(R.string.downloads), fontSize = 26.sp, fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(top = 12.dp)
        )
        Text(stringResource(R.string.downloaded_fmt, Formatter.formatFileSize(ctx, used)), fontSize = 12.sp)
        Spacer(Modifier.height(8.dp))
        ScrollableTabRow(selectedTabIndex = tab, edgePadding = 0.dp, containerColor = Color.Transparent) {
            listOf(R.string.active, R.string.notif_paused, R.string.completed, R.string.failed).forEachIndexed { idx, r ->
                Tab(
                    selected = tab == idx, onClick = { tab = idx },
                    text = {
                        Text(stringResource(r) + " (" + items.count { inTab(it, idx) } + ")", maxLines = 1, fontSize = 13.sp)
                    }
                )
            }
        }
        if (list.isEmpty()) EmptyState(Icons.Rounded.Download, stringResource(R.string.empty_list))
        else LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(vertical = 8.dp)) {
            items(list, key = { it.id }) { item ->
                DlCard(item, DownloadEngine.speeds[item.id], tick, vm, onPlay)
            }
        }
    }
}

@Composable
private fun DlCard(
    item: DownloadItem,
    speed: String?,
    @Suppress("UNUSED_PARAMETER") tick: Long,
    vm: MainVM,
    onPlay: (String) -> Unit
) {
    val ctx = LocalContext.current
    val active = item.status == "RUNNING" || item.status == "QUEUED"
    val paused = item.status == "PAUSED"
    GlassCard(Modifier.fillMaxWidth().padding(vertical = 5.dp)) {
        Column(Modifier.padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (item.status == "COMPLETED" && item.uri != null && !item.mime.startsWith("audio/")) {
                    Thumb(Uri.parse(item.uri))
                } else {
                    Icon(
                        when {
                            item.mime.startsWith("audio/") -> Icons.Rounded.MusicNote
                            item.mime.startsWith("image/") -> Icons.Rounded.Image
                            else -> Icons.Rounded.VideoLibrary
                        }, null, Modifier.size(40.dp), tint = Purple
                    )
                }
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(item.title, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.SemiBold)
                    val sizeText = if (item.size > 0) Formatter.formatFileSize(ctx, item.size) else ""
                    val line = when (item.status) {
                        "RUNNING" -> "${item.progress}%" + (speed?.let { " • $it" } ?: "") +
                            (if (sizeText.isNotEmpty()) " • $sizeText" else "")
                        "QUEUED" -> stringResource(R.string.queued)
                        "PAUSED" -> stringResource(R.string.notif_paused) + " • ${item.progress}%" +
                            (if (sizeText.isNotEmpty()) " • $sizeText" else "")
                        "COMPLETED" -> stringResource(R.string.st_completed) + " • " + sizeText + " • " +
                            DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(item.createdAt))
                        "CANCELED" -> stringResource(R.string.st_canceled)
                        else -> stringResource(R.string.st_failed)
                    }
                    Text(line, fontSize = 12.sp, color = if (item.status == "COMPLETED") Gold else Color.Unspecified)
                    if (item.status == "COMPLETED") {
                        Text(
                            stringResource(R.string.saved_in, Storage.folderFor(item.title, item.mime)),
                            fontSize = 11.sp
                        )
                    }
                }
            }
            if (active || paused) {
                Spacer(Modifier.height(8.dp))
                if (item.size > 0) LinearProgressIndicator(progress = { item.progress / 100f }, Modifier.fillMaxWidth())
                else LinearProgressIndicator(Modifier.fillMaxWidth())
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                when {
                    active -> {
                        TextButton(onClick = { vm.pause(item) }) { Text(stringResource(R.string.pause)) }
                        TextButton(onClick = { vm.cancel(item) }) { Text(stringResource(R.string.cancel)) }
                    }
                    paused -> {
                        TextButton(onClick = { vm.resume(item) }) { Text(stringResource(R.string.resume)) }
                        TextButton(onClick = { vm.cancel(item) }) { Text(stringResource(R.string.cancel)) }
                    }
                    item.status == "COMPLETED" -> {
                        if (isPlayable(item) && item.uri != null)
                            TextButton(onClick = { onPlay(item.uri) }) { Text(stringResource(R.string.play)) }
                        else
                            TextButton(onClick = { openFile(ctx, item) }) { Text(stringResource(R.string.open_file)) }
                        TextButton(onClick = { shareItem(ctx, item) }) { Text(stringResource(R.string.share)) }
                        TextButton(onClick = { vm.delete(item) }) { Text(stringResource(R.string.delete)) }
                    }
                    else -> {
                        if (item.url.isNotEmpty())
                            TextButton(onClick = { vm.retry(item) }) { Text(stringResource(R.string.retry)) }
                        TextButton(onClick = { vm.delete(item) }) { Text(stringResource(R.string.delete)) }
                    }
                }
            }
        }
    }
}
