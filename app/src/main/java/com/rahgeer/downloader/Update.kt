package com.rahgeer.downloader

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.SystemClock
import android.provider.Settings
import android.text.format.Formatter
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.SystemUpdate
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.FileProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException

object UpdateConfig {
    const val REPO = "rahgeersaifullah-alt/rahgeer-downloader"
    const val API = "https://api.github.com/repos/$REPO/releases/latest"
    const val PAGE = "https://github.com/$REPO/releases/latest"
}

data class UpdateInfo(val build: Int, val name: String, val url: String, val size: Long, val notes: String)

sealed interface UpState {
    data object Idle : UpState
    data object Checking : UpState
    data object UpToDate : UpState
    data class Available(val info: UpdateInfo) : UpState
    data class Downloading(val info: UpdateInfo, val pct: Int, val text: String) : UpState
    data class Ready(val info: UpdateInfo) : UpState
    data class NeedPermission(val info: UpdateInfo) : UpState
    data class Error(val info: UpdateInfo?, val res: Int, val arg: String = "") : UpState
}

object Updater {
    val state = MutableStateFlow<UpState>(UpState.Idle)
    val dismissed = MutableStateFlow(false)
    private var job: Job? = null
    private var lastInfo: UpdateInfo? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Suppress("DEPRECATION")
    fun currentBuild(c: Context): Long = c.packageManager.getPackageInfo(c.packageName, 0).longVersionCode

    fun currentName(c: Context): String = c.packageManager.getPackageInfo(c.packageName, 0).versionName ?: ""

    fun cleanup(c: Context) {
        val s = state.value
        if (s is UpState.Downloading || s is UpState.Ready) return
        File(c.cacheDir, "updates").deleteRecursively()
    }

    fun check(c: Context, manual: Boolean) {
        when (state.value) {
            is UpState.Checking, is UpState.Downloading, is UpState.Ready, is UpState.NeedPermission -> return
            is UpState.Available -> if (!manual) return
            else -> {}
        }
        val app = c.applicationContext
        state.value = UpState.Checking
        scope.launch {
            try {
                val conn = connect(UpdateConfig.API)
                conn.setRequestProperty("Accept", "application/vnd.github+json")
                val body: String? = try {
                    val code = conn.responseCode
                    AppLog.d("Update check: HTTP $code")
                    if (code == 200) conn.inputStream.use { it.readBytes().toString(Charsets.UTF_8) } else null
                } finally {
                    conn.disconnect()
                }
                if (body == null) {
                    state.value = UpState.UpToDate
                    return@launch
                }
                val j = JSONObject(body)
                val tag = j.optString("tag_name")
                val build = Regex("(\\d+)$").find(tag)?.value?.toIntOrNull() ?: 0
                val arr = j.optJSONArray("assets") ?: JSONArray()
                val apk = (0 until arr.length()).map { arr.getJSONObject(it) }
                    .firstOrNull { it.optString("name").endsWith(".apk") }
                val cur = currentBuild(app)
                AppLog.d("Update check: remote build=$build installed build=$cur apk=${apk != null}")
                if (apk == null || build <= cur) {
                    state.value = UpState.UpToDate
                } else {
                    val info = UpdateInfo(
                        build, j.optString("name"), apk.getString("browser_download_url"),
                        apk.optLong("size"), j.optString("body")
                    )
                    lastInfo = info
                    state.value = UpState.Available(info)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                AppLog.d("Update check failed: ${e.javaClass.simpleName}: ${e.message}")
                state.value = if (manual) UpState.Error(null, R.string.upd_err_network) else UpState.Idle
            }
        }
    }

    fun cancel() {
        job?.cancel()
        lastInfo?.let { state.value = UpState.Available(it) }
    }

    fun start(c: Context, info: UpdateInfo) {
        val app = c.applicationContext
        lastInfo = info
        job?.cancel()
        job = scope.launch {
            val dir = File(app.cacheDir, "updates").apply { mkdirs(); listFiles()?.forEach { it.delete() } }
            val f = File(dir, "update.apk")
            try {
                state.value = UpState.Downloading(info, 0, "")
                val conn = connect(info.url)
                conn.connectTimeout = 15000
                conn.readTimeout = 30000
                try {
                    val code = conn.responseCode
                    AppLog.d("Update download: HTTP $code from ${info.url}")
                    if (code != 200) throw HttpErr(code)
                    val total = if (conn.contentLengthLong > 0) conn.contentLengthLong else info.size
                    var got = 0L
                    var lastT = SystemClock.elapsedRealtime()
                    var lastB = 0L
                    conn.inputStream.use { ins ->
                        f.outputStream().use { out ->
                            val buf = ByteArray(64 * 1024)
                            while (true) {
                                ensureActive()
                                val n = ins.read(buf)
                                if (n < 0) break
                                out.write(buf, 0, n)
                                got += n
                                val now = SystemClock.elapsedRealtime()
                                if (now - lastT >= 500) {
                                    val sp = (got - lastB) * 1000 / (now - lastT)
                                    lastT = now
                                    lastB = got
                                    val pct = if (total > 0) (got * 100 / total).toInt() else 0
                                    state.value = UpState.Downloading(info, pct, Formatter.formatFileSize(app, sp) + "/s")
                                }
                            }
                        }
                    }
                    AppLog.d("Update downloaded: $got bytes (expected $total)")
                    if (total > 0 && got != total) throw IOException("size mismatch $got/$total")
                } finally {
                    conn.disconnect()
                }
                val err = verify(app, f)
                if (err != null) {
                    AppLog.d("Update verify failed")
                    f.delete()
                    state.value = UpState.Error(info, err)
                    return@launch
                }
                state.value = UpState.Ready(info)
                withContext(Dispatchers.Main) { install(app) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                AppLog.d("Update download failed: ${e.javaClass.simpleName}: ${e.message}")
                f.delete()
                state.value = UpState.Error(info, R.string.upd_err_download, e.message ?: e.javaClass.simpleName)
            }
        }
    }

    /** Checks package name, newer version and that the signing key matches the installed app. */
    @Suppress("DEPRECATION")
    private fun verify(c: Context, f: File): Int? {
        val pm = c.packageManager
        val arch = pm.getPackageArchiveInfo(f.absolutePath, PackageManager.GET_SIGNING_CERTIFICATES)
            ?: return R.string.upd_err_corrupt
        if (arch.packageName != c.packageName) return R.string.upd_err_corrupt
        if (arch.longVersionCode <= currentBuild(c)) return R.string.upd_err_corrupt
        val newSig = arch.signingInfo?.apkContentsSigners?.map { it.toCharsString() }?.toSet()
        val cur = pm.getPackageInfo(c.packageName, PackageManager.GET_SIGNING_CERTIFICATES)
            .signingInfo?.apkContentsSigners?.map { it.toCharsString() }?.toSet()
        if (newSig == null || cur == null || newSig != cur) return R.string.upd_err_signature
        return null
    }

    fun install(c: Context) {
        val app = c.applicationContext
        val st = state.value
        val info = when (st) {
            is UpState.Ready -> st.info
            is UpState.NeedPermission -> st.info
            else -> return
        }
        if (!app.packageManager.canRequestPackageInstalls()) {
            state.value = UpState.NeedPermission(info)
            return
        }
        val f = File(app.cacheDir, "updates/update.apk")
        if (!f.exists()) {
            state.value = UpState.Error(info, R.string.upd_err_corrupt)
            return
        }
        val uri = FileProvider.getUriForFile(app, app.packageName + ".fileprovider", f)
        val i = Intent(Intent.ACTION_VIEW)
            .setDataAndType(uri, "application/vnd.github.apk".let { "application/vnd.android.package-archive" })
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { app.startActivity(i) }
            .onFailure { AppLog.d("Install launch failed: ${it.message}") }
        state.value = UpState.Ready(info)
    }
}

/** Shown after the app has been replaced by a new version. */
class UpdatedReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        if (i.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        val launch = c.packageManager.getLaunchIntentForPackage(c.packageName) ?: return
        val nm = c.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("rg_update", "Updates", NotificationManager.IMPORTANCE_DEFAULT))
        val pi = PendingIntent.getActivity(c, 77, launch, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val n = NotificationCompat.Builder(c, "rg_update")
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle(c.getString(R.string.upd_done_title))
            .setContentText(c.getString(R.string.upd_done_text))
            .setAutoCancel(true)
            .setContentIntent(pi)
            .build()
        runCatching { NotificationManagerCompat.from(c).notify(77, n) }
    }
}

@Composable
fun UpdateScreen(st: UpState, onLater: () -> Unit) {
    val ctx = LocalContext.current
    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner, st) {
        val obs = LifecycleEventObserver { _, e ->
            if (e == Lifecycle.Event.ON_RESUME && st is UpState.NeedPermission &&
                ctx.packageManager.canRequestPackageInstalls()
            ) Updater.install(ctx)
        }
        owner.lifecycle.addObserver(obs)
        onDispose { owner.lifecycle.removeObserver(obs) }
    }
    val info: UpdateInfo? = when (st) {
        is UpState.Available -> st.info
        is UpState.Downloading -> st.info
        is UpState.Ready -> st.info
        is UpState.NeedPermission -> st.info
        is UpState.Error -> st.info
        else -> null
    }
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Spacer(Modifier.height(48.dp))
        Text("👑", fontSize = 48.sp)
        Text(stringResource(R.string.upd_title), fontSize = 26.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
        Spacer(Modifier.height(10.dp))
        if (info != null) {
            Text(
                stringResource(R.string.upd_versions, Updater.currentName(ctx), Updater.currentBuild(ctx).toInt(), info.build),
                textAlign = TextAlign.Center
            )
            if (info.notes.isNotBlank()) {
                Spacer(Modifier.height(10.dp))
                GlassCard(Modifier.fillMaxWidth()) {
                    Text(info.notes.take(300), Modifier.padding(14.dp), fontSize = 13.sp)
                }
            }
        }
        Spacer(Modifier.height(24.dp))
        when (st) {
            is UpState.Available -> {
                GradientButton(stringResource(R.string.upd_now), Icons.Rounded.SystemUpdate) { Updater.start(ctx, st.info) }
                TextButton(onClick = onLater) { Text(stringResource(R.string.upd_later)) }
            }
            is UpState.Downloading -> {
                Text(stringResource(R.string.upd_downloading))
                Spacer(Modifier.height(10.dp))
                LinearProgressIndicator(progress = { st.pct / 100f }, Modifier.fillMaxWidth())
                Spacer(Modifier.height(6.dp))
                Text("${st.pct}%" + if (st.text.isNotEmpty()) " • ${st.text}" else "")
                TextButton(onClick = { Updater.cancel() }) { Text(stringResource(R.string.cancel)) }
            }
            is UpState.Ready -> {
                Text(stringResource(R.string.upd_installing), textAlign = TextAlign.Center)
                Spacer(Modifier.height(14.dp))
                GradientButton(stringResource(R.string.upd_install), Icons.Rounded.SystemUpdate) { Updater.install(ctx) }
                TextButton(onClick = onLater) { Text(stringResource(R.string.upd_later)) }
            }
            is UpState.NeedPermission -> {
                Text(stringResource(R.string.upd_perm), textAlign = TextAlign.Center)
                Spacer(Modifier.height(14.dp))
                Button(onClick = {
                    runCatching {
                        ctx.startActivity(
                            Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + ctx.packageName))
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        )
                    }
                }) { Text(stringResource(R.string.upd_perm_btn)) }
                TextButton(onClick = onLater) { Text(stringResource(R.string.upd_later)) }
            }
            is UpState.Error -> {
                Text(
                    if (st.arg.isEmpty()) stringResource(st.res) else stringResource(st.res, st.arg),
                    textAlign = TextAlign.Center
                )
                Spacer(Modifier.height(14.dp))
                st.info?.let {
                    GradientButton(stringResource(R.string.retry), Icons.Rounded.SystemUpdate) { Updater.start(ctx, it) }
                }
                OutlinedButton(onClick = {
                    runCatching {
                        ctx.startActivity(
                            Intent(Intent.ACTION_VIEW, Uri.parse(UpdateConfig.PAGE)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        )
                    }
                }, Modifier.fillMaxWidth()) { Text(stringResource(R.string.upd_page)) }
                TextButton(onClick = onLater) { Text(stringResource(R.string.upd_later)) }
            }
            else -> {}
        }
    }
}

/** Settings tab with a "Check for updates" bar pinned at the bottom. */
@Composable
fun SettingsWithUpdate(dark: Boolean, onOpen: (String) -> Unit) {
    val ctx = LocalContext.current
    val st by Updater.state.collectAsState()
    Column(Modifier.fillMaxSize()) {
        Box(Modifier.weight(1f)) { SettingsScreen(dark, onOpen) }
        GlassCard(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
            Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.upd_version, Updater.currentName(ctx), Updater.currentBuild(ctx).toInt()), fontWeight = FontWeight.SemiBold)
                    val s = st
                    val line = when (s) {
                        is UpState.Checking -> stringResource(R.string.upd_checking)
                        is UpState.UpToDate -> stringResource(R.string.upd_uptodate)
                        is UpState.Available -> stringResource(R.string.upd_available_short)
                        is UpState.Error -> if (s.arg.isEmpty()) stringResource(s.res) else stringResource(s.res, s.arg)
                        else -> ""
                    }
                    if (line.isNotEmpty()) Text(line, fontSize = 12.sp)
                }
                Button(
                    enabled = st !is UpState.Checking && st !is UpState.Downloading,
                    onClick = {
                        Updater.dismissed.value = false
                        Updater.check(ctx, true)
                    }
                ) { Text(stringResource(R.string.check_updates), fontSize = 12.sp) }
            }
        }
    }
}
