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
import dk.koster.klar.BuildConfig
import dk.koster.klar.R
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.TextButton
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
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
 * Settings (SettingsSheet.swift without the watch, widget and CarPlay rows): the subscription,
 * the car's name and plate, trips, units, the car's own numbers, alerts, the account and PIN,
 * language, help and privacy, and what version this is.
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
    onTrips: () -> Unit = {},
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    var editing by remember { mutableStateOf<EditField?>(null) }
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

                Group {
                    ValueRow(stringResource(R.string.vehicle_name), state.carName) { editing = EditField.NAME }
                    Divider()
                    ValueRow(stringResource(R.string.plate), state.plate.ifEmpty { "—" }) { editing = EditField.PLATE }
                    Divider()
                    ValueRow(stringResource(R.string.trips), "", onClick = onTrips)
                }

                Group {
                    ChoiceRow(stringResource(R.string.distance), listOf(stringResource(R.string.kilometres), stringResource(R.string.miles)), if (state.useMiles) 1 else 0) {
                        controller.setUseMiles(it == 1)
                    }
                    Divider()
                    ChoiceRow(stringResource(R.string.temperature), listOf("°C", "°F"), if (state.useFahrenheit) 1 else 0) {
                        controller.setUseFahrenheit(it == 1)
                    }
                }

                CarNumbers(state)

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

                Group {
                    val brand = state.brand?.displayName ?: "Fiat"
                    ValueRow(stringResource(R.string.account), listOfNotNull(brand, state.email).joinToString(" · "))
                    if (!state.isDemo) {
                        Divider()
                        ValueRow(stringResource(R.string.pin_row), "••••") { editing = EditField.PIN }
                    }
                }

                Group {
                    ValueRow(stringResource(R.string.language), currentLanguage()) { openLanguageSettings(context) }
                    if (Build.VERSION.SDK_INT < 33) {
                        Text(stringResource(R.string.language_note), style = V.label, color = V.textMuted, modifier = Modifier.padding(start = 18.dp, end = 18.dp, bottom = 14.dp))
                    }
                    Divider()
                    ValueRow(stringResource(R.string.help_support), "") { openUrl(context, SUPPORT_URL) }
                    Divider()
                    ValueRow(stringResource(R.string.privacy), "") { openUrl(context, PRIVACY_URL) }
                }

                VButton(stringResource(if (state.isDemo) R.string.leave_sample else R.string.sign_out), prominent = false) {
                    onDismiss()
                    scope.launch { controller.signOut() }
                }

                Column(Modifier.fillMaxWidth().padding(top = 4.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(stringResource(R.string.version_line, BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE), style = V.label, color = V.textFaint)
                    Text(stringResource(R.string.independent_app), style = V.label, color = V.textFaint, textAlign = TextAlign.Center)
                }
            }
        }
    }

    editing?.let { field ->
        EditDialog(
            field = field,
            initial = when (field) {
                EditField.NAME -> state.carName
                EditField.PLATE -> state.plate
                EditField.PIN -> ""
            },
            onDismiss = { editing = null },
        ) { value ->
            when (field) {
                EditField.NAME -> if (value.isNotBlank()) controller.setCarName(value.trim())
                EditField.PLATE -> controller.setPlate(value.trim())
                EditField.PIN -> scope.launch { controller.changePin(value) }
            }
            editing = null
        }
    }
}

private enum class EditField { NAME, PLATE, PIN }

/** A name, a plate or a new PIN, in a small dialog over the sheet. */
@Composable
private fun EditDialog(field: EditField, initial: String, onDismiss: () -> Unit, onSave: (String) -> Unit) {
    var value by remember { mutableStateOf(initial) }
    val pin = field == EditField.PIN
    val valid = if (pin) value.length == 4 && value.all(Char::isDigit) else field == EditField.PLATE || value.isNotBlank()
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = V.surface,
        title = {
            Text(
                stringResource(when (field) { EditField.NAME -> R.string.vehicle_name; EditField.PLATE -> R.string.plate; EditField.PIN -> R.string.pin_row }),
                style = V.title.copy(fontSize = 22.sp), color = V.text,
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (pin) Text(stringResource(R.string.pin_change_note), style = V.label, color = V.textMuted)
                OutlinedTextField(
                    value, { value = if (pin) it.filter(Char::isDigit).take(4) else it.take(40) },
                    singleLine = true,
                    textStyle = V.body.copy(color = V.text),
                    visualTransformation = if (pin) PasswordVisualTransformation() else VisualTransformation.None,
                    keyboardOptions = KeyboardOptions(
                        keyboardType = if (pin) KeyboardType.NumberPassword else KeyboardType.Text,
                        capitalization = if (field == EditField.PLATE) KeyboardCapitalization.Characters else KeyboardCapitalization.Words,
                    ),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel), style = V.body, color = V.textMuted) } },
        confirmButton = { TextButton(onClick = { onSave(value) }, enabled = valid) { Text(stringResource(R.string.save), style = V.body, color = if (valid) V.text else V.textFaint) } },
    )
}

@Composable
private fun Group(content: @Composable () -> Unit) {
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(V.radiusCard)).background(V.raised)) { content() }
}

@Composable
private fun Divider() = HorizontalDivider(Modifier.padding(start = 18.dp), color = V.outline)

/** A label and its value; tappable when it leads somewhere. */
@Composable
private fun ValueRow(title: String, value: String, onClick: (() -> Unit)? = null) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 56.dp).then(if (onClick != null) Modifier.pressable(onClick = onClick) else Modifier)
            .padding(start = 18.dp, end = 14.dp, top = 10.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(title, style = V.body, color = V.text)
        Text(value, style = V.body, color = V.textMuted, maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.End, modifier = Modifier.weight(1f))
        if (onClick != null) PhIcon(R.drawable.ph_caret_right, 14.dp, V.textFaint)
    }
}

/** Two or more choices side by side (km or miles, °C or °F). */
@Composable
private fun ChoiceRow(title: String, choices: List<String>, selected: Int, onSelect: (Int) -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(start = 18.dp, end = 10.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(title, style = V.body, color = V.text, modifier = Modifier.weight(1f))
        Row(Modifier.clip(CircleShape).background(V.surface).padding(3.dp)) {
            choices.forEachIndexed { i, label ->
                val on = i == selected
                Box(
                    Modifier.height(34.dp).clip(CircleShape).background(if (on) V.text else androidx.compose.ui.graphics.Color.Transparent)
                        .pressable { onSelect(i) }.padding(horizontal = 14.dp),
                    contentAlignment = Alignment.Center,
                ) { Text(label, style = V.sora(14.sp, FontWeight.Medium), color = if (on) V.ground else V.textMuted) }
            }
        }
    }
}

/** What the car itself says about its upkeep: odometer, service, the 12 V battery. */
@Composable
private fun CarNumbers(state: CarState) {
    val s = state.status ?: return
    val rows = buildList<Pair<String, String>> {
        s.odometerKm?.let { add(stringResource(R.string.odometer) to Texts.distance(it, state.useMiles)) }
        val days = s.serviceDays?.toInt()?.let { pluralStringResource(R.plurals.n_days, it, it) }
        val km = s.serviceKm?.let { Texts.distance(it, state.useMiles) }
        when {
            days != null && km != null -> add(stringResource(R.string.next_service) to stringResource(R.string.a_or_b, days, km))
            days != null -> add(stringResource(R.string.next_service) to days)
            km != null -> add(stringResource(R.string.next_service) to km)
        }
        s.auxBatteryVolts?.let { v ->
            val volts = "%.1f".format(java.util.Locale.getDefault(), v)
            add(stringResource(R.string.battery_12v) to stringResource(if (v < 12.0) R.string.v_low else if (v < 12.4) R.string.v_fair else R.string.v_good, volts))
        }
    }
    if (rows.isEmpty()) return
    Group {
        rows.forEachIndexed { i, (title, value) ->
            if (i > 0) Divider()
            ValueRow(title, value)
        }
    }
}

@Composable
private fun currentLanguage(): String {
    val locale = LocalContext.current.resources.configuration.locales[0]
    return locale.getDisplayLanguage(locale).replaceFirstChar { it.titlecase(locale) }
}

private const val SUPPORT_URL = "https://klar-car.vercel.app/support.html"
private const val PRIVACY_URL = "https://klar-car.vercel.app/privacy.html"

private fun openUrl(context: Context, url: String) {
    runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
}

/** Android 13+: Klar's own language under Settings › Apps; before that it follows the phone. */
private fun openLanguageSettings(context: Context) {
    val intent = if (Build.VERSION.SDK_INT >= 33) {
        Intent(Settings.ACTION_APP_LOCALE_SETTINGS, Uri.fromParts("package", context.packageName, null))
    } else Intent(Settings.ACTION_LOCALE_SETTINGS)
    runCatching { context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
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
