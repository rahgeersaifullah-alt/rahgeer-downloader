package com.rahgeer.downloader

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import org.json.JSONArray
import org.json.JSONTokener

private val MEDIA_EXT = listOf(".mp4", ".webm", ".mkv", ".mov", ".m4v", ".mp3", ".m4a", ".aac", ".ogg", ".wav", ".flac")

private fun isMediaUrl(u: String): Boolean {
    if (!u.startsWith("https://")) return false
    val path = u.substringBefore('?').substringBefore('#').lowercase()
    return MEDIA_EXT.any { path.endsWith(it) }
}

private fun normalize(t: String): String {
    val s = t.trim()
    return when {
        s.startsWith("http://") || s.startsWith("https://") -> s
        s.contains(' ') || !s.contains('.') -> "https://duckduckgo.com/?q=" + Uri.encode(s)
        else -> "https://$s"
    }
}

private fun loadHistory(c: Context): List<String> =
    (c.getSharedPreferences("rg_browser", Context.MODE_PRIVATE).getString("h", "") ?: "")
        .split('\n').filter { it.isNotBlank() }

private fun saveHistory(c: Context, l: List<String>) {
    c.getSharedPreferences("rg_browser", Context.MODE_PRIVATE).edit().putString("h", l.joinToString("\n")).apply()
}

private const val SCAN_JS =
    "(function(){var r=[];document.querySelectorAll('video,audio,source').forEach(function(e){" +
        "var s=e.currentSrc||e.src;if(s&&s.indexOf('https://')===0)r.push(s)});return JSON.stringify(r)})()"

@SuppressLint("SetJavaScriptEnabled")
@Composable
fun BrowserScreen(vm: MainVM, onBack: () -> Unit) {
    val ctx = LocalContext.current
    val clip = LocalClipboardManager.current
    var web by remember { mutableStateOf<WebView?>(null) }
    var addr by remember { mutableStateOf("") }
    var pageUrl by remember { mutableStateOf("") }
    var canBack by remember { mutableStateOf(false) }
    var canFwd by remember { mutableStateOf(false) }
    var progress by remember { mutableIntStateOf(100) }
    var showFound by remember { mutableStateOf(false) }
    var showHist by remember { mutableStateOf(false) }
    val found = remember { mutableStateListOf<String>() }
    val history = remember { mutableStateListOf<String>().also { it.addAll(loadHistory(ctx)) } }

    fun addFound(u: String) {
        if (platformOf(pageUrl) == null && u.startsWith("https://") && u !in found) found.add(u)
    }

    fun addHistory(u: String) {
        if (u.startsWith("http") && history.firstOrNull() != u) {
            history.add(0, u)
            while (history.size > 50) history.removeAt(history.size - 1)
            saveHistory(ctx, history.toList())
        }
    }

    BackHandler(enabled = canBack) { web?.goBack() }
    DisposableEffect(Unit) {
        onDispose { web?.apply { stopLoading(); destroy() } }
    }

    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { Icon(Icons.Rounded.ArrowBack, stringResource(R.string.back)) }
            OutlinedTextField(
                value = addr, onValueChange = { addr = it },
                modifier = Modifier.weight(1f),
                singleLine = true,
                shape = RoundedCornerShape(24.dp),
                placeholder = { Text(stringResource(R.string.browser_hint), fontSize = 13.sp) },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Go),
                keyboardActions = KeyboardActions(onGo = { web?.loadUrl(normalize(addr)) })
            )
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.CenterVertically) {
            IconButton(enabled = canBack, onClick = { web?.goBack() }) { Icon(Icons.Rounded.ArrowBack, null) }
            IconButton(enabled = canFwd, onClick = { web?.goForward() }) { Icon(Icons.Rounded.ArrowForward, null) }
            IconButton(onClick = { web?.reload() }) { Icon(Icons.Rounded.Refresh, null) }
            IconButton(onClick = {
                if (pageUrl.isNotEmpty()) {
                    clip.setText(AnnotatedString(pageUrl))
                    vm.msg.value = Msg(R.string.link_copied)
                }
            }) { Icon(Icons.Rounded.ContentCopy, stringResource(R.string.copy_link)) }
            IconButton(onClick = {
                if (pageUrl.isNotEmpty()) {
                    val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, pageUrl)
                    ctx.startActivity(Intent.createChooser(send, null))
                }
            }) { Icon(Icons.Rounded.Share, stringResource(R.string.share_link)) }
            IconButton(onClick = { showHist = true }) { Icon(Icons.Rounded.History, stringResource(R.string.history_title)) }
            BadgedBox(badge = { if (found.isNotEmpty()) Badge { Text("${found.size}") } }) {
                IconButton(onClick = { showFound = true }) { Icon(Icons.Rounded.Download, stringResource(R.string.found_title)) }
            }
        }
        if (progress < 100) LinearProgressIndicator(progress = { progress / 100f }, Modifier.fillMaxWidth())
        if (platformOf(pageUrl) != null) {
            Text(stringResource(R.string.browser_platform_note), fontSize = 12.sp, modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp))
        }
        AndroidView(
            modifier = Modifier.fillMaxWidth().weight(1f),
            factory = { c ->
                WebView(c).apply {
                    settings.javaScriptEnabled = true
                    settings.domStorageEnabled = true
                    webViewClient = object : WebViewClient() {
                        override fun onPageStarted(v: WebView, u: String, f: Bitmap?) {
                            pageUrl = u
                            addr = u
                            found.clear()
                            canBack = v.canGoBack()
                            canFwd = v.canGoForward()
                        }

                        override fun onPageFinished(v: WebView, u: String) {
                            canBack = v.canGoBack()
                            canFwd = v.canGoForward()
                            addHistory(u)
                            v.evaluateJavascript(SCAN_JS) { r ->
                                runCatching {
                                    val s = JSONTokener(r).nextValue() as String
                                    val a = JSONArray(s)
                                    for (i in 0 until a.length()) addFound(a.getString(i))
                                }
                            }
                        }

                        override fun shouldInterceptRequest(v: WebView, r: WebResourceRequest): WebResourceResponse? {
                            val u = r.url.toString()
                            if (isMediaUrl(u)) v.post { addFound(u) }
                            return null
                        }
                    }
                    webChromeClient = object : WebChromeClient() {
                        override fun onProgressChanged(v: WebView, p: Int) {
                            progress = p
                        }
                    }
                    setDownloadListener { u, _, _, _, _ -> addFound(u) }
                    web = this
                    loadUrl("https://duckduckgo.com")
                }
            }
        )
    }

    if (showFound) {
        AlertDialog(
            onDismissRequest = { showFound = false },
            title = { Text(stringResource(R.string.found_title)) },
            text = {
                if (found.isEmpty()) Text(stringResource(R.string.browser_none))
                else LazyColumn {
                    items(found.toList()) { u ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                u.substringBefore('?').substringAfterLast('/'),
                                maxLines = 2, overflow = TextOverflow.Ellipsis, fontSize = 13.sp,
                                modifier = Modifier.weight(1f)
                            )
                            TextButton(onClick = { vm.startDownload(u); showFound = false }) {
                                Text(stringResource(R.string.info_download))
                            }
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { showFound = false }) { Text(stringResource(R.string.close)) } }
        )
    }

    if (showHist) {
        AlertDialog(
            onDismissRequest = { showHist = false },
            title = { Text(stringResource(R.string.history_title)) },
            text = {
                if (history.isEmpty()) Text(stringResource(R.string.empty_list))
                else LazyColumn {
                    items(history.toList()) { u ->
                        TextButton(onClick = { web?.loadUrl(u); showHist = false }, modifier = Modifier.fillMaxWidth()) {
                            Text(u, maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 13.sp)
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { showHist = false }) { Text(stringResource(R.string.close)) } }
        )
    }
}
