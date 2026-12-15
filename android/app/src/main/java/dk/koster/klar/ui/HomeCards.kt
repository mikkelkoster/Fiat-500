package dk.koster.klar.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dk.koster.klar.R
import dk.koster.klar.core.Brand
import dk.koster.klar.model.TripState

// The cards that take the place of Where to above the controls (HomeScreen.swift's staleCard,
// packageCard and tripPill): only one shows, the most important first.

/** An amber card that says what's wrong in one line, and explains on a tap. */
@Composable
private fun AmberCard(icon: Int, title: String, subtitle: String, description: String? = null, onClick: () -> Unit) {
    val shape = RoundedCornerShape(28.dp)
    Row(
        Modifier
            .fillMaxWidth()
            .height(56.dp)
            .clip(shape)
            .background(V.activeFill(V.amber))
            .border(1.5.dp, V.amber, shape)
            .pressable(onClick = onClick)
            .then(if (description != null) Modifier.semantics { contentDescription = description } else Modifier)
            .padding(horizontal = 18.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        PhIcon(icon, 20.dp, V.amber)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            BasicText(
                title, style = V.sora(15.sp, FontWeight.SemiBold).copy(color = V.text), maxLines = 1, overflow = TextOverflow.Ellipsis,
                autoSize = TextAutoSize.StepBased(minFontSize = 11.sp, maxFontSize = 15.sp, stepSize = 0.5.sp),
            )
            Text(subtitle, style = V.label, color = V.textMuted, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        PhIcon(R.drawable.ph_caret_right, 16.dp, V.textMuted)
    }
}

@Composable
private fun InfoDialog(title: String, message: String, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = V.surface,
        title = { Text(title, style = V.title.copy(fontSize = 22.sp), color = V.text) },
        text = { Text(message, style = V.body, color = V.textMuted, modifier = Modifier.verticalScroll(rememberScrollState())) },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.ok), style = V.body, color = V.text) } },
    )
}

/**
 * The car hasn't reported for over a day: the numbers are old, and the usual reason is the brand's
 * plan having run out. Takes the place of Where to: an estimate from a month-old charge would be wrong.
 */
@Composable
fun StaleCard(since: String, yesterday: Boolean) {
    var info by remember { mutableStateOf(false) }
    AmberCard(
        R.drawable.ph_clock,
        if (yesterday) stringResource(R.string.no_report_since_yesterday) else stringResource(R.string.no_report_since, since),
        stringResource(R.string.numbers_old_why),
        description = stringResource(R.string.stale_a11y, since),
    ) { info = true }
    if (info) InfoDialog(stringResource(R.string.car_isnt_reporting), stringResource(R.string.stale_explainer, since)) { info = false }
}

/** Grey buttons with no reason read as a broken app; name the brand's package instead. */
@Composable
fun PackageCard(brand: Brand) {
    var info by remember { mutableStateOf(false) }
    AmberCard(
        R.drawable.ph_lock,
        stringResource(R.string.controls_need, brand.remotePackageName),
        stringResource(R.string.brand_plan_why, brand.displayName),
    ) { info = true }
    if (info) {
        InfoDialog(
            stringResource(R.string.brand_hasnt_switched_on, brand.displayName),
            stringResource(R.string.package_explainer_long, brand.remotePackageName, brand.displayName, brand.remotePackageHelp ?: "").replace("\n\n\n\n", "\n\n"),
        ) { info = false }
    }
}

/** Where to: plans a trip, and while one is under way, says what the car should arrive with. */
@Composable
fun TripPill(trip: TripState, compact: Boolean, onClick: () -> Unit) {
    val context = LocalContext.current
    val plan = trip.plan
    val estimate = trip.estimate
    Row(
        Modifier
            .fillMaxWidth()
            .height(if (compact) 52.dp else 60.dp)
            .glassCapsule()
            .pressable(onClick = onClick)
            .semantics { contentDescription = context.getString(if (trip.isActive) R.string.trip_under_way else R.string.where_to_a11y) }
            .padding(horizontal = 18.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (trip.isActive && plan != null && estimate != null) {
            val short = estimate.kmShort != null
            val color = if (short) V.danger else V.batteryColor(estimate.percent)
            PhIcon(R.drawable.ph_navigation_arrow, 18.dp, color)
            Spacer(Modifier.width(10.dp))
            Text(stringResource(R.string.to_place, plan.name), style = V.body, color = V.text, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            Spacer(Modifier.width(8.dp))
            Text(
                if (short) stringResource(R.string.not_enough) else stringResource(R.string.about_percent, estimate.rounded.arrival),
                style = V.sora(15.sp, FontWeight.SemiBold), color = color, maxLines = 1,
            )
        } else {
            PhIcon(R.drawable.ph_navigation_arrow, 18.dp)
            Spacer(Modifier.width(10.dp))
            Text(stringResource(R.string.where_to), style = V.body, color = V.text, modifier = Modifier.weight(1f))
            Text(stringResource(R.string.see_percent_on_arrival), style = V.label, color = V.textMuted, maxLines = 1)
        }
    }
}
