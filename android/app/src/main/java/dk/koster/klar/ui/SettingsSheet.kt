package dk.koster.klar.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dk.koster.klar.R
import dk.koster.klar.background.AlertWork
import dk.koster.klar.background.Notifier
import dk.koster.klar.model.CarAlerts
import dk.koster.klar.model.CarController
import dk.koster.klar.model.CarState
import dk.koster.klar.model.UnlockState
import kotlinx.coroutines.launch
import java.time.Instant

/**
 * Asks for the notification permission where Android has one (13 and later); [onResult] gets
 * whether notifications can be posted. Returns the function that asks.
 */
@Composable
fun rememberNotificationAsk(notifier: Notifier, onResult: (Boolean) -> Unit = {}): () -> Unit {
    val context = LocalContext.current
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { onResult(notifier.canPost) }
    return remember(launcher) {
        {
            context.getSharedPreferences("klar", Context.MODE_PRIVATE).edit().putBoolean(ASKED, true).apply()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !Notifier.permissionGranted(context)) {
                launcher.launch(Manifest.permission.POST_NOTIFICATIONS)
            } else onResult(notifier.canPost)
        }
    }
}

private const val ASKED = "notificationsAsked"

/**
 * Settings (the parts of SettingsSheet.swift ported so far): the subscription, the alerts with
 * what stops them arriving, and signing out.
 * TODO(step 4): name, plate, units, the car's details and diagnostics.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsSheet(
    controller: CarController,
    state: CarState,
    unlockState: UnlockState,
    alerts: CarAlerts,
    notifier: Notifier,
    now: Instant,
    onUnlock: () -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val on = remember { mutableStateMapOf<CarAlerts.Kind, Boolean>().apply { CarAlerts.Kind.entries.forEach { put(it, alerts.isOn(it)) } } }
    fun asked() = context.getSharedPreferences("klar", Context.MODE_PRIVATE).getBoolean(ASKED, false)
    var problem by remember { mutableStateOf(notifier.problem(asked())) }
    var confirming by remember { mutableStateOf<CarAlerts.Kind?>(null) }
    val ask = rememberNotificationAsk(notifier) { allowed ->
        if (allowed) confirming?.let(alerts::confirm)
        confirming = null
        problem = notifier.problem(asked())
    }
    LaunchedEffect(Unit) { problem = notifier.problem(asked()) }

    fun toggle(kind: CarAlerts.Kind, value: Boolean) {
        on[kind] = value
        alerts.set(kind, value)
        if (kind == CarAlerts.Kind.CHARGED && !value) alerts.setChargedOff()
        AlertWork.update(context, alerts.anyOn)
        if (value) {
            confirming = kind
            ask()
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = V.surface,
        shape = RoundedCornerShape(topStart = V.radiusSheet, topEnd = V.radiusSheet),
        dragHandle = { Box(Modifier.padding(top = 10.dp).size(40.dp, 4.dp).clip(CircleShape).background(V.outline)) },
    ) {
        Column(Modifier.fillMaxWidth().navigationBarsPadding()) {
            VSheetHeader(stringResource(R.string.settings), state.carName, onDismiss)
            Column(
                Modifier.verticalScroll(rememberScrollState()).padding(horizontal = V.gutter).padding(top = 20.dp, bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                UnlockRow(state, unlockState, now, onUnlock) { manageSubscription(context) }

                Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(V.radiusCard)).background(V.raised)) {
                    Text(stringResource(R.string.alerts), style = V.label, color = V.textMuted, modifier = Modifier.padding(start = 18.dp, top = 16.dp, bottom = 4.dp))
                    CarAlerts.Kind.entries.forEachIndexed { i, kind ->
                        if (i > 0) HorizontalDivider(Modifier.padding(start = 18.dp), color = V.outline)
                        val title = alertTitle(kind)
                        Row(Modifier.fillMaxWidth().height(56.dp).padding(start = 18.dp, end = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text(title, style = V.body, color = V.text, modifier = Modifier.weight(1f))
                            VSwitch(on[kind] == true, { toggle(kind, it) }, label = title)
                        }
                    }
                    val shown = problem
                    if (shown != null && on.values.any { it }) {
                        HorizontalDivider(Modifier.padding(start = 18.dp), color = V.outline)
                        Column(
                            Modifier.fillMaxWidth().pressable { openNotificationSettings(context) }.padding(horizontal = 18.dp, vertical = 12.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Text(shown, style = V.label, color = V.amber)
                            Text(stringResource(R.string.open_settings), style = V.label, color = V.text)
                        }
                    }
                }

                VButton(stringResource(if (state.isDemo) R.string.leave_sample else R.string.sign_out), prominent = false) {
                    onDismiss()
                    scope.launch { controller.signOut() }
                }
            }
        }
    }
}

@Composable
private fun alertTitle(kind: CarAlerts.Kind) = stringResource(
    when (kind) {
        CarAlerts.Kind.CHARGED -> R.string.alert_charged
        CarAlerts.Kind.LOW -> R.string.alert_low
        CarAlerts.Kind.UNLOCKED -> R.string.alert_unlocked
        CarAlerts.Kind.SERVICE -> R.string.alert_service
        CarAlerts.Kind.LOW_VOLTAGE -> R.string.alert_low_voltage
    },
)

/** The subscription: active (with the way to manage it), or the way to subscribe. */
@Composable
private fun UnlockRow(state: CarState, unlock: UnlockState, now: Instant, onUnlock: () -> Unit, onManage: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 56.dp).clip(RoundedCornerShape(V.radiusCard)).background(V.raised)
            .padding(start = 18.dp, end = 14.dp, top = 12.dp, bottom = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(stringResource(R.string.app_name), style = V.body, color = V.text)
            val days = unlock.trialDaysLeft(now)
            Text(
                when {
                    unlock.subscribed -> stringResource(R.string.subscription_active)
                    state.isSample -> stringResource(R.string.open_on_sample)
                    days > 0 -> pluralStringResource(R.plurals.open_for_more_days, days, days)
                    else -> stringResource(R.string.klar_plus_pitch)
                },
                style = V.label, color = V.textMuted,
            )
        }
        if (unlock.subscribed) {
            Text(
                stringResource(R.string.manage), style = V.sora(14.sp, FontWeight.SemiBold), color = V.amber,
                modifier = Modifier.pressable(onClick = onManage).padding(vertical = 8.dp),
            )
        } else {
            Text(
                stringResource(R.string.unlock), style = V.sora(14.sp, FontWeight.SemiBold), color = V.ground,
                modifier = Modifier.height(36.dp).clip(CircleShape).background(V.positive).pressable(onClick = onUnlock).padding(horizontal = 14.dp, vertical = 8.dp),
            )
        }
    }
}

/** Google Play's own page to change or cancel the subscription. */
private fun manageSubscription(context: Context) {
    val url = "https://play.google.com/store/account/subscriptions?package=${context.packageName}"
    runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
}

private fun openNotificationSettings(context: Context) {
    val intent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
    runCatching { context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
}
