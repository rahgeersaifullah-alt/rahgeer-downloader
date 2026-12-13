package com.rahgeer.downloader

import android.content.Intent
import android.net.Uri
import android.text.format.Formatter
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private data class PlatX(val name: String, val letter: String, val color: Color)

private val platformsX = listOf(
    PlatX("YouTube", "▶", Color(0xFFE62117)),
    PlatX("Facebook", "f", Color(0xFF1877F2)),
    PlatX("Instagram", "IG", Color(0xFFC13584)),
    PlatX("TikTok", "♪", Color(0xFF111111)),
    PlatX("WhatsApp", "W", Color(0xFF25D366)),
    PlatX("X", "X", Color(0xFF000000)),
    PlatX("Pinterest", "P", Color(0xFFE60023))
)

@Composable
fun HomeScreen2(vm: MainVM, onOpen: (String) -> Unit, onTab: (Int) -> Unit) {
    val clip = LocalClipboardManager.current
    val url by vm.inputUrl.collectAsState()
    var dlg by remember { mutableStateOf<String?>(null) }
    var menu by remember { mutableStateOf(false) }
    val busy by vm.busy.collectAsState()
    val info by vm.info.collectAsState()

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Box {
                IconButton(onClick = { menu = true }) { Icon(Icons.Rounded.Menu, stringResource(R.string.menu)) }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    DropdownMenuItem(text = { Text(stringResource(R.string.about)) },
                        onClick = { menu = false; onOpen("about") })
                    DropdownMenuItem(text = { Text(stringResource(R.string.privacy)) },
                        onClick = { menu = false; onOpen("privacy") })
                }
            }
            Spacer(Modifier.weight(1f))
            IconButton(onClick = { onTab(3) }) { Icon(Icons.Rounded.Settings, stringResource(R.string.settings)) }
        }

        Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
            Text("👑", fontSize = 26.sp)
            Text("RAHGEER", fontSize = 40.sp, fontWeight = FontWeight.Black, fontStyle = FontStyle.Italic)
            Text(
                "DOWNLOADER", fontSize = 34.sp, fontWeight = FontWeight.Black, fontStyle = FontStyle.Italic,
                style = TextStyle(brush = Brush.horizontalGradient(listOf(Gold, Color(0xFFFF9F1A))))
            )
            Text(stringResource(R.string.tagline), fontStyle = FontStyle.Italic, fontSize = 15.sp)
        }
        Spacer(Modifier.height(18.dp))

        OutlinedTextField(
            value = url, onValueChange = { vm.inputUrl.value = it },
            modifier = Modifier.fillMaxWidth(),
            placeholder = { Text(stringResource(R.string.paste_hint)) },
            leadingIcon = { Icon(Icons.Rounded.Link, null) },
            trailingIcon = {
                Row {
                    IconButton(onClick = {
                        val t = clip.getText()?.text
                        if (t != null) {
                            vm.inputUrl.value = t
                            if (extractUrl(t) != null) vm.analyze(t)
                        }
                    }) { Icon(Icons.Rounded.ContentPaste, stringResource(R.string.paste)) }
                    if (url.isNotEmpty()) IconButton(onClick = { vm.inputUrl.value = ""; vm.info.value = null }) {
                        Icon(Icons.Rounded.Close, stringResource(R.string.clear))
                    }
                }
            },
            singleLine = true,
            shape = RoundedCornerShape(18.dp),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Go),
            keyboardActions = KeyboardActions(onGo = { vm.analyze(url) })
        )
        Spacer(Modifier.height(14.dp))
        GradientButton(stringResource(R.string.download_now), Icons.Rounded.Download, loading = busy) {
            vm.analyze(url)
        }

        info?.let {
            Spacer(Modifier.height(14.dp))
            InfoCard(it, vm, onOpen)
        }
        Spacer(Modifier.height(18.dp))

        GlassCard(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(14.dp)) {
                Text("🔥  " + stringResource(R.string.supported), fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(12.dp))
                Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    platformsX.forEach { p ->
                        Column(horizontalAlignment = Alignment.CenterHorizontally,
                            modifier = Modifier.clip(RoundedCornerShape(12.dp)).clickableNoRipple { dlg = p.name }) {
                            Box(
                                Modifier.size(44.dp).clip(CircleShape).background(p.color),
                                contentAlignment = Alignment.Center
                            ) { Text(p.letter, color = Color.White, fontWeight = FontWeight.Bold) }
                            Spacer(Modifier.height(4.dp))
                            Text(p.name, fontSize = 10.sp, maxLines = 1)
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(14.dp))

        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            TileX(R.string.status_saver, Icons.Rounded.PlayCircle, Purple) { onOpen("status") }
            TileX(R.string.image_saver, Icons.Rounded.Image, Color(0xFF2ECC71)) { onOpen("image") }
            TileX(R.string.audio_extractor, Icons.Rounded.MusicNote, Magenta) { onOpen("audio") }
        }
        Spacer(Modifier.height(10.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            TileX(R.string.my_files, Icons.Rounded.Folder, Gold) { onOpen("files") }
            TileX(R.string.history, Icons.Rounded.History, Blue) { onTab(1) }
            TileX(R.string.player, Icons.Rounded.VideoLibrary, Color(0xFF00C2FF)) { onTab(2) }
        }
        Spacer(Modifier.height(16.dp))
    }

    dlg?.let { name ->
        val wa = name == "WhatsApp"
        AlertDialog(
            onDismissRequest = { dlg = null },
            title = { Text(name) },
            text = { Text(stringResource(noteResFor(name))) },
            confirmButton = {
                TextButton(onClick = { dlg = null; if (wa) onOpen("status") }) {
                    Text(stringResource(if (wa) R.string.status_saver else R.string.ok))
                }
            },
            dismissButton = if (wa) ({
                TextButton(onClick = { dlg = null }) { Text(stringResource(R.string.close)) }
            }) else null
        )
    }
}

@Composable
fun InfoCard(info: LinkInfo, vm: MainVM, onOpen: (String) -> Unit) {
    val ctx = LocalContext.current
    GlassCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp)) {
            Row(verticalAlignment = Alignment.Top) {
                Box(
                    Modifier.size(84.dp).clip(RoundedCornerShape(14.dp)).background(Color.White.copy(alpha = 0.08f)),
                    contentAlignment = Alignment.Center
                ) {
                    val b = info.thumb
                    if (b != null) Image(b.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                    else Icon(Icons.Rounded.VideoLibrary, null)
                }
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    info.platform?.let { Text(it, color = Gold, fontSize = 12.sp, fontWeight = FontWeight.Bold) }
                    Text(info.title ?: info.fileName ?: "", maxLines = 2, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.SemiBold)
                    info.author?.let { Text(it, fontSize = 12.sp) }
                    val meta = listOfNotNull(
                        info.mime,
                        if (info.size > 0) Formatter.formatFileSize(ctx, info.size) else null,
                        if (info.durationMs > 0) fmtDur(info.durationMs) else null
                    ).joinToString(" • ")
                    if (meta.isNotEmpty()) Text(meta, fontSize = 12.sp)
                }
                IconButton(onClick = { vm.info.value = null }) { Icon(Icons.Rounded.Close, stringResource(R.string.close)) }
            }
            info.noteRes?.let {
                Spacer(Modifier.height(8.dp))
                Text(stringResource(it), fontSize = 13.sp)
            }
            Spacer(Modifier.height(10.dp))
            if (info.mediaUrl != null) {
                GradientButton(stringResource(R.string.info_download), Icons.Rounded.Download) { vm.download(info) }
            } else if (info.platform == "WhatsApp") {
                Button(onClick = { onOpen("status") }, Modifier.fillMaxWidth()) { Text(stringResource(R.string.status_saver)) }
            } else if (info.openUrl != null) {
                OutlinedButton(
                    onClick = {
                        runCatching {
                            ctx.startActivity(
                                Intent(Intent.ACTION_VIEW, Uri.parse(info.openUrl)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            )
                        }
                    },
                    Modifier.fillMaxWidth()
                ) {
                    Icon(Icons.Rounded.OpenInNew, null)
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.open_official))
                }
            }
        }
    }
}

@Composable
private fun RowScope.TileX(label: Int, icon: ImageVector, tint: Color, onClick: () -> Unit) {
    GlassCard(Modifier.weight(1f).height(98.dp), onClick = onClick) {
        Column(
            Modifier.fillMaxSize().padding(6.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            Icon(icon, null, tint = tint, modifier = Modifier.size(32.dp))
            Spacer(Modifier.height(6.dp))
            Text(stringResource(label), fontSize = 12.sp, textAlign = TextAlign.Center, maxLines = 2)
        }
    }
}
