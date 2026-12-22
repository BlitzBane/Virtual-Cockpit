package com.adityaapte.virtualcockpit

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp

/**
 * What the app does without the location permission. Refusing it used to block every section (Fold test,
 * build 364). The choice to go on without it is kept, and the strip below stays until location is allowed.
 */
object LocationAccess {
    private const val KEY = "without_location"

    /** The user chose to use the app without location. */
    var skipped by mutableStateOf(false)
        private set

    /** Android no longer shows its permission prompt, so only the app's page in Android settings can allow it. */
    var blocked by mutableStateOf(false)

    fun load(ctx: Context) { skipped = prefs(ctx).getBoolean(KEY, false) }

    fun skip(ctx: Context) {
        skipped = true
        prefs(ctx).edit().putBoolean(KEY, true).apply()
    }

    fun openAppSettings(ctx: Context) {
        runCatching {
            ctx.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", ctx.packageName, null))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("ui_prefs", Context.MODE_PRIVATE)
}

/** First screen while location is not allowed: ask for it, or go on without it. */
@Composable
internal fun PermissionGate(onRequestPermission: () -> Unit) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    Column(
        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text("The instruments need your precise location.", color = Av.text, textAlign = TextAlign.Center)
        Text(
            if (LocationAccess.blocked) "Android has blocked the request. In the app's Android settings, open Permissions, then Location, and allow precise location."
            else "Allow it once, then the app works offline in flight mode.",
            color = Av.dim, fontSize = AvType.base, textAlign = TextAlign.Center
        )
        AvButton(if (LocationAccess.blocked) "OPEN ANDROID SETTINGS" else "ALLOW LOCATION", selected = true, onClick = onRequestPermission)
        AvButton("CONTINUE WITHOUT LOCATION", onClick = { LocationAccess.skip(ctx) })
        Text("Plans, charts, demos and saved flights work without it.", color = Av.dim, fontSize = AvType.md, textAlign = TextAlign.Center)
    }
}

/** Shown above both shells while the app runs without location. */
@Composable
internal fun NoLocationStrip(onRequestPermission: () -> Unit, modifier: Modifier = Modifier) {
    Row(
        modifier.fillMaxWidth().background(Av.panel).padding(horizontal = 12.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically
    ) {
        Text("Location is off: no GPS on the instruments", color = Av.amber, fontSize = AvType.md, modifier = Modifier.weight(1f))
        AvButton(if (LocationAccess.blocked) "SETTINGS" else "ALLOW", onClick = onRequestPermission)
    }
}
