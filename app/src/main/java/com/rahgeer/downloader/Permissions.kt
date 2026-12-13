package com.rahgeer.downloader

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver

fun notifGranted(c: Context): Boolean =
    Build.VERSION.SDK_INT < 33 ||
        ContextCompat.checkSelfPermission(c, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

@Composable
fun PermissionScreen(onDone: () -> Unit) {
    val ctx = LocalContext.current
    var granted by remember { mutableStateOf(notifGranted(ctx)) }
    var asked by remember { mutableStateOf(false) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { g ->
        granted = g
        asked = true
    }
    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner) {
        val obs = LifecycleEventObserver { _, e ->
            if (e == Lifecycle.Event.ON_RESUME) granted = notifGranted(ctx)
        }
        owner.lifecycle.addObserver(obs)
        onDispose { owner.lifecycle.removeObserver(obs) }
    }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Spacer(Modifier.height(24.dp))
        Text("👑", fontSize = 40.sp)
        Text(stringResource(R.string.perm_title), fontSize = 22.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
        Spacer(Modifier.height(8.dp))
        Text(stringResource(R.string.perm_intro), fontSize = 14.sp, textAlign = TextAlign.Center)
        Spacer(Modifier.height(18.dp))

        PermRow(Icons.Rounded.Public, R.string.perm_internet_t, R.string.perm_internet_d, true)

        PermRow(Icons.Rounded.Notifications, R.string.perm_notif_t, R.string.perm_notif_d, granted) {
            if (!granted) {
                Spacer(Modifier.height(8.dp))
                if (asked) {
                    Text(stringResource(R.string.perm_denied_help), fontSize = 12.sp)
                    Spacer(Modifier.height(6.dp))
                    OutlinedButton(onClick = {
                        runCatching {
                            ctx.startActivity(
                                Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                                    .putExtra(Settings.EXTRA_APP_PACKAGE, ctx.packageName)
                                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            )
                        }
                    }) { Text(stringResource(R.string.perm_settings)) }
                } else {
                    Button(onClick = {
                        if (Build.VERSION.SDK_INT >= 33) launcher.launch(Manifest.permission.POST_NOTIFICATIONS)
                    }) { Text(stringResource(R.string.perm_allow)) }
                }
            }
        }

        PermRow(Icons.Rounded.Storage, R.string.perm_storage_t, R.string.perm_storage_d, true)
        PermRow(Icons.Rounded.Sync, R.string.perm_fgs_t, R.string.perm_fgs_d, true)

        Spacer(Modifier.height(18.dp))
        GradientButton(stringResource(R.string.perm_continue), Icons.Rounded.CheckCircle) { onDone() }
        Spacer(Modifier.height(16.dp))
    }
}

@Composable
private fun PermRow(
    icon: ImageVector,
    title: Int,
    desc: Int,
    ok: Boolean,
    action: @Composable (ColumnScope.() -> Unit)? = null
) {
    GlassCard(Modifier.fillMaxWidth().padding(vertical = 5.dp)) {
        Row(Modifier.padding(14.dp), verticalAlignment = Alignment.Top) {
            Icon(icon, null, tint = Gold, modifier = Modifier.size(28.dp))
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(title), fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                    if (ok) Icon(Icons.Rounded.CheckCircle, stringResource(R.string.perm_granted), tint = Color(0xFF2ECC71))
                }
                Text(stringResource(desc), fontSize = 13.sp)
                action?.invoke(this)
            }
        }
    }
}
