package com.adityaapte.virtualcockpit

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Log
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.IntentSenderRequest
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.adityaapte.virtualcockpit.flightdata.NavData
import com.google.android.play.core.appupdate.AppUpdateManager
import com.google.android.play.core.appupdate.AppUpdateManagerFactory
import com.google.android.play.core.appupdate.AppUpdateOptions
import com.google.android.play.core.install.InstallException
import com.google.android.play.core.install.InstallStateUpdatedListener
import com.google.android.play.core.install.model.AppUpdateType
import com.google.android.play.core.install.model.InstallErrorCode
import com.google.android.play.core.install.model.InstallStatus
import com.google.android.play.core.install.model.UpdateAvailability
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** What Google Play last said about a newer version of this app. */
sealed interface UpdateState {
    data object Unknown : UpdateState
    data object UpToDate : UpdateState
    /** [failed]: the last download attempt did not finish. */
    data class Available(val versionCode: Int, val failed: Boolean = false) : UpdateState
    /** [percent] is null until Play reports the size. */
    data class Downloading(val percent: Int?) : UpdateState
    /** Downloaded; installs when the app restarts. */
    data object Ready : UpdateState
    /** Offline, or Play did not answer. */
    data object CheckFailed : UpdateState
    /** Sideloaded or debug build, or no Play Store: Play has no updates for this copy. */
    data object NotFromPlay : UpdateState
}

/** Maps Play's availability and install status to the state the UI shows. */
internal fun updateStateOf(availability: Int, installStatus: Int, versionCode: Int): UpdateState = when {
    installStatus == InstallStatus.DOWNLOADED -> UpdateState.Ready
    installStatus == InstallStatus.PENDING || installStatus == InstallStatus.DOWNLOADING ||
        installStatus == InstallStatus.INSTALLING -> UpdateState.Downloading(null)
    availability == UpdateAvailability.UPDATE_AVAILABLE ||
        availability == UpdateAvailability.DEVELOPER_TRIGGERED_UPDATE_IN_PROGRESS ->
        UpdateState.Available(versionCode, failed = installStatus == InstallStatus.FAILED)
    availability == UpdateAvailability.UPDATE_NOT_AVAILABLE -> UpdateState.UpToDate
    else -> UpdateState.Unknown
}

/** Play answers "no update" for a sideloaded copy it doesn't track (Fold test build 349): don't call that the latest version. */
internal fun UpdateState.orNotFromPlay(installedByPlay: Boolean): UpdateState =
    if (this == UpdateState.UpToDate && !installedByPlay) UpdateState.NotFromPlay else this

@Suppress("DEPRECATION")
private fun installedByPlay(ctx: Context): Boolean = runCatching {
    val pm = ctx.packageManager
    val by = if (android.os.Build.VERSION.SDK_INT >= 30) pm.getInstallSourceInfo(ctx.packageName).installingPackageName
    else pm.getInstallerPackageName(ctx.packageName)
    by == "com.android.vending"
}.getOrDefault(false)

internal fun percentOf(done: Long, total: Long): Int? =
    if (total <= 0L) null else (done * 100 / total).toInt().coerceIn(0, 100)

/** LATER hides the banner for this version for [SNOOZE_MS]; a newer version asks again at once. */
internal fun isSnoozed(versionCode: Int, snoozedCode: Int, snoozedAtMs: Long, nowMs: Long): Boolean =
    versionCode == snoozedCode && nowMs - snoozedAtMs in 0 until SNOOZE_MS

internal const val SNOOZE_MS = 3 * 24 * 3600_000L

/** No update banner in flight, while recording or in a demo: updating restarts the app. */
internal fun updateBannerAllowed(recording: Boolean, demo: Boolean, airborne: Boolean, groundSpeedKt: Double?): Boolean =
    !recording && !demo && !airborne && (groundSpeedKt ?: 0.0) < 30.0

fun NavData.allowsUpdateBanner(): Boolean =
    updateBannerAllowed(recording, isDemo, phase?.airborne == true, groundSpeedKt)

/**
 * Google Play in-app updates (flexible flow): Play downloads in the background, the app keeps working,
 * and the new version installs only when the user taps RESTART. Works for copies installed from Play.
 */
object AppUpdates {
    private const val TAG = "AppUpdates"
    private const val KEY_CODE = "update_snooze_code"
    private const val KEY_AT = "update_snooze_at"

    private val _state = MutableStateFlow<UpdateState>(UpdateState.Unknown)
    val state: StateFlow<UpdateState> = _state

    /** Banner hidden by LATER. Settings still shows the update. */
    private val _dismissed = MutableStateFlow(false)
    val dismissed: StateFlow<Boolean> = _dismissed

    private var manager: AppUpdateManager? = null
    private var launcher: ActivityResultLauncher<IntentSenderRequest>? = null
    private var preview = false

    private val listener = InstallStateUpdatedListener { s ->
        when (s.installStatus()) {
            InstallStatus.PENDING, InstallStatus.DOWNLOADING ->
                _state.value = UpdateState.Downloading(percentOf(s.bytesDownloaded(), s.totalBytesToDownload()))
            InstallStatus.DOWNLOADED -> { _dismissed.value = false; _state.value = UpdateState.Ready }
            InstallStatus.FAILED -> {
                Log.w(TAG, "update failed: ${s.installErrorCode()}")
                lastAvailable?.let { _state.value = it.copy(failed = true) }
            }
            InstallStatus.CANCELED -> lastAvailable?.let { _state.value = it }
            else -> Unit
        }
    }
    private var lastAvailable: UpdateState.Available? = null

    fun attach(ctx: Context, l: ActivityResultLauncher<IntentSenderRequest>) {
        launcher = l
        if (manager == null) manager = AppUpdateManagerFactory.create(ctx.applicationContext).also { it.registerListener(listener) }
    }

    fun detach(l: ActivityResultLauncher<IntentSenderRequest>) { if (launcher === l) launcher = null }

    /** Asks Play for the current state. Called on every resume, so a finished download is never forgotten. */
    fun refresh(ctx: Context) {
        if (preview) return
        val app = ctx.applicationContext
        val m = manager ?: return
        m.appUpdateInfo.addOnSuccessListener { info ->
            val next = updateStateOf(info.updateAvailability(), info.installStatus(), info.availableVersionCode())
                .orNotFromPlay(installedByPlay(app))
            if (next is UpdateState.Available) {
                lastAvailable = next
                val p = prefs(app)
                _dismissed.value = isSnoozed(next.versionCode, p.getInt(KEY_CODE, -1), p.getLong(KEY_AT, 0L), System.currentTimeMillis())
            }
            // Keep the percentage the listener already reported.
            if (!(next is UpdateState.Downloading && _state.value is UpdateState.Downloading)) _state.value = next
        }.addOnFailureListener { e ->
            Log.i(TAG, "check failed: ${e.message}")
            val s = _state.value
            if (s !is UpdateState.Downloading && s != UpdateState.Ready) _state.value = when ((e as? InstallException)?.errorCode) {
                InstallErrorCode.ERROR_APP_NOT_OWNED, InstallErrorCode.ERROR_PLAY_STORE_NOT_FOUND,
                InstallErrorCode.ERROR_API_NOT_AVAILABLE -> UpdateState.NotFromPlay
                else -> UpdateState.CheckFailed
            }
        }
    }

    /** Opens Play's own update dialog. An AppUpdateInfo works once, so this asks for a fresh one. */
    fun start(ctx: Context) {
        val m = manager
        if (preview || m == null) { openPlay(ctx); return }
        m.appUpdateInfo.addOnSuccessListener { info ->
            val l = launcher ?: return@addOnSuccessListener
            val started = info.isUpdateTypeAllowed(AppUpdateType.FLEXIBLE) && runCatching {
                m.startUpdateFlowForResult(info, l, AppUpdateOptions.newBuilder(AppUpdateType.FLEXIBLE).build())
            }.onFailure { Log.w(TAG, "update flow", it) }.getOrDefault(false)
            if (!started) openPlay(ctx)
        }.addOnFailureListener { openPlay(ctx) }
    }

    /** Result of Play's dialog: "No thanks" counts as LATER. */
    fun onFlowResult(ctx: Context, resultCode: Int) {
        when (resultCode) {
            Activity.RESULT_OK -> if (_state.value is UpdateState.Available) _state.value = UpdateState.Downloading(null)
            Activity.RESULT_CANCELED -> later(ctx)
            else -> lastAvailable?.let { _state.value = it.copy(failed = true) }
        }
    }

    fun later(ctx: Context) {
        _dismissed.value = true
        (_state.value as? UpdateState.Available)?.let {
            prefs(ctx).edit().putInt(KEY_CODE, it.versionCode).putLong(KEY_AT, System.currentTimeMillis()).apply()
        }
    }

    /** Installs the downloaded update; Play restarts the app. */
    fun restart() {
        if (preview) return
        manager?.completeUpdate()?.addOnFailureListener { Log.w(TAG, "completeUpdate", it) }
    }

    fun openPlay(ctx: Context) {
        val id = "com.adityaapte.virtualcockpit"
        fun open(u: String) = runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(u)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        open("market://details?id=$id").recoverCatching { open("https://play.google.com/store/apps/details?id=$id").getOrThrow() }
            .onFailure { android.widget.Toast.makeText(ctx, "Google Play is not available on this phone.", android.widget.Toast.LENGTH_LONG).show() }
    }

    /** Debug only (TestHooks vc_update): shows a state without Play, which never offers updates to the test package. */
    fun preview(name: String) {
        if (!BuildConfig.DEBUG) return
        preview = true
        _dismissed.value = false
        _state.value = when (name) {
            "downloading" -> UpdateState.Downloading(42)
            "ready" -> UpdateState.Ready
            else -> UpdateState.Available(999)
        }
    }

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(UI_PREFS, Context.MODE_PRIVATE)
}

/** Slim update banner, shared by both shells. [allowed] is false in flight, while recording, in a demo or when locked. */
@Composable
fun UpdateBanner(allowed: Boolean, modifier: Modifier = Modifier) {
    val state by AppUpdates.state.collectAsState()
    val dismissed by AppUpdates.dismissed.collectAsState()
    if (!allowed || dismissed) return
    val ctx = LocalContext.current
    val s = state
    val (title, detail) = when (s) {
        is UpdateState.Available ->
            if (s.failed) "Update didn't finish" to "Check your connection and try again."
            else "Update available" to "Downloads in the background while you use the app."
        UpdateState.Ready -> "Update downloaded" to "Restart the app to install it."
        else -> return
    }
    val shape = RoundedCornerShape(AvRadius.md)
    Column(
        modifier
            .padding(AvSpace.sm)
            .widthIn(max = 420.dp)
            .fillMaxWidth()
            // Glass Deck panels are translucent: an opaque base keeps the text readable over chips and scenery.
            .background(if (LocalAvColors.current.isLight) Color.White else Color.Black, shape)
            .background(Av.panel, shape)
            .border(1.dp, Av.cyan.copy(alpha = 0.7f), shape)
            .padding(horizontal = AvSpace.lg, vertical = AvSpace.sm)
    ) {
        Text(title, color = Av.text, style = AvType.bodyLarge)
        Text(detail, color = Av.dim, style = AvType.caption)
        Row(
            Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(AvSpace.sm, Alignment.End)
        ) {
            AvButton("LATER") { AppUpdates.later(ctx) }
            if (s == UpdateState.Ready) AvButton("RESTART", selected = true) { AppUpdates.restart() }
            else AvButton(if ((s as? UpdateState.Available)?.failed == true) "TRY AGAIN" else "UPDATE", selected = true) { AppUpdates.start(ctx) }
        }
    }
}

/** Settings › APP UPDATE: the same update, always reachable, plus a manual check. */
@Composable
fun UpdateSettingRow(recording: Boolean) {
    val ctx = LocalContext.current
    val s = AppUpdates.state.collectAsState().value
    val text = when (s) {
        UpdateState.Unknown -> "Not checked yet."
        UpdateState.UpToDate -> "You have the latest version."
        is UpdateState.Available -> if (s.failed) "The update didn't finish. Check your connection and try again." else "A newer version is on Google Play."
        is UpdateState.Downloading -> "Downloading" + (s.percent?.let { " $it%" } ?: "…")
        UpdateState.Ready -> if (recording) "Downloaded. Stop the recording before restarting." else "Downloaded. Restart to install it."
        UpdateState.CheckFailed -> "Couldn't check. Connect to the internet and try again."
        UpdateState.NotFromPlay -> "This copy wasn't installed from Google Play, so it can't update itself."
    }
    AvSettingRow("App update", subtitle = text) {
        when (s) {
            is UpdateState.Available -> AvButton("UPDATE") { AppUpdates.start(ctx) }
            is UpdateState.Downloading -> Unit
            UpdateState.Ready -> AvButton("RESTART", enabled = !recording) { AppUpdates.restart() }
            UpdateState.NotFromPlay -> AvButton("OPEN PLAY") { AppUpdates.openPlay(ctx) }
            else -> AvButton("CHECK") { AppUpdates.refresh(ctx) }
        }
    }
}
