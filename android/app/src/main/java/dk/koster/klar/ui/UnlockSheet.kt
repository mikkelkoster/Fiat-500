package dk.koster.klar.ui

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dk.koster.klar.R
import dk.koster.klar.model.PlanProduct
import dk.koster.klar.model.UnlockController
import dk.koster.klar.model.UnlockState
import java.time.Instant

private const val TERMS_URL = "https://play.google.com/about/play-terms/"
private const val PRIVACY_URL = "https://klar-car.vercel.app/privacy.html"

/**
 * The unlock, kept calm (UnlockSheet.swift): one headline, what it opens, two plans side by side,
 * one button. Price, period, renewal, Restore, Terms and Privacy stay on screen. Until the
 * subscriptions exist in Google Play (or with no Play Store) the plans are missing and the sheet
 * says they aren't available yet.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun UnlockSheet(unlock: UnlockController, state: UnlockState, now: Instant, onDismiss: () -> Unit) {
    val context = LocalContext.current
    var selection by remember { mutableStateOf(Plan.YEARLY) }
    LaunchedEffect(Unit) { unlock.launchLoadProducts() }
    // Paid: done here.
    LaunchedEffect(state.owned) { if (state.owned) onDismiss() }

    fun product(plan: Plan): PlanProduct? = if (plan == Plan.YEARLY) state.yearly else state.monthly
    val available = Plan.entries.filter { product(it) != null }
    // The picked plan, or the first one the store returned if the picked one is missing.
    val chosen = if (selection in available) selection else available.firstOrNull()
    val chosenProduct = chosen?.let(::product)

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = V.surface,
        shape = RoundedCornerShape(topStart = V.radiusSheet, topEnd = V.radiusSheet),
        dragHandle = { Box(Modifier.padding(top = 10.dp).size(40.dp, 4.dp).clip(CircleShape).background(V.outline)) },
    ) {
        Column(Modifier.fillMaxSize().navigationBarsPadding()) {
            VSheetHeader(stringResource(R.string.subscription), stringResource(R.string.unlock_klar), onDismiss)
            Column(
                Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = V.gutter).padding(top = 14.dp, bottom = 20.dp),
                verticalArrangement = Arrangement.spacedBy(22.dp),
            ) {
                if (state.inTrial(now) && !unlock.demoLocked) {
                    val days = state.trialDaysLeft(now)
                    Text(
                        pluralStringResource(R.plurals.trial_days_left, days, days),
                        style = V.sora(13.sp, FontWeight.SemiBold), color = V.ground,
                        modifier = Modifier.clip(CircleShape).background(V.text).padding(horizontal = 12.dp, vertical = 6.dp),
                    )
                }
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    FeatureRow(stringResource(R.string.feature_climate_schedules)) { ClimateArt() }
                    FeatureRow(stringResource(R.string.feature_lock_lights)) { LockArt() }
                }
                // The two subscriptions are separate: said here, where the price is.
                Column(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(V.radiusCard)).background(V.raised).padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(stringResource(R.string.addon_title), style = V.body, color = V.text)
                    Text(stringResource(R.string.addon_body), style = V.label, color = V.textMuted)
                }
            }

            Column(
                Modifier.padding(horizontal = V.gutter).padding(top = 8.dp, bottom = 12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                if (available.size > 1) {
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        for (plan in available) {
                            PlanCard(plan, product(plan)!!, picked = plan == chosen, saving = if (plan == Plan.YEARLY) state.savingPercent else null, Modifier.weight(1f)) {
                                selection = plan
                            }
                        }
                    }
                }
                val message = state.message ?: when {
                    available.isNotEmpty() -> null
                    state.notAvailable -> stringResource(R.string.not_available_yet)
                    state.productsTried -> stringResource(R.string.play_didnt_answer)
                    else -> null
                }
                message?.let { Text(it, style = V.label, color = V.textMuted, textAlign = TextAlign.Center) }
                VButton(stringResource(R.string.subscribe), loading = state.busy, enabled = !state.busy && chosenProduct != null) {
                    unlock.launchBuy(chosenProduct)
                }
                if (chosenProduct != null) {
                    Text(
                        stringResource(if (chosen == Plan.YEARLY) R.string.renews_yearly else R.string.renews_monthly, chosenProduct.formattedPrice),
                        style = V.sora(12.sp), color = V.textMuted, textAlign = TextAlign.Center,
                    )
                }
                Row(Modifier.heightIn(min = 32.dp), horizontalArrangement = Arrangement.spacedBy(18.dp), verticalAlignment = Alignment.CenterVertically) {
                    LinkText(stringResource(R.string.restore), enabled = !state.busy) { unlock.launchRestore() }
                    LinkText(stringResource(R.string.terms)) { open(context, TERMS_URL) }
                    LinkText(stringResource(R.string.privacy)) { open(context, PRIVACY_URL) }
                }
            }
        }
    }
}

private enum class Plan { YEARLY, MONTHLY }

@Composable
private fun LinkText(text: String, enabled: Boolean = true, onClick: () -> Unit) {
    Text(text, style = V.sora(13.sp), color = V.textMuted, modifier = Modifier.pressable(enabled = enabled, onClick = onClick).padding(vertical = 6.dp))
}

@Composable
private fun PlanCard(plan: Plan, product: PlanProduct, picked: Boolean, saving: Int?, modifier: Modifier, onClick: () -> Unit) {
    val shape = RoundedCornerShape(V.radiusCard)
    Column(
        modifier
            .clip(shape)
            .background(V.raised)
            .border(2.dp, if (picked) V.positive else Color.Transparent, shape)
            .pressable(onClick = onClick)
            .semantics { selected = picked }
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(stringResource(if (plan == Plan.YEARLY) R.string.yearly else R.string.monthly), style = V.sora(15.sp, FontWeight.SemiBold), color = V.text)
            if (saving != null) {
                Text(
                    stringResource(R.string.saving_percent, saving), style = V.sora(11.sp, FontWeight.SemiBold), color = V.ground,
                    modifier = Modifier.clip(CircleShape).background(V.text).padding(horizontal = 7.dp, vertical = 2.dp),
                )
            }
        }
        Text(product.formattedPrice, style = V.sora(22.sp, FontWeight.SemiBold), color = V.text, maxLines = 1)
        Text(stringResource(if (plan == Plan.YEARLY) R.string.a_year else R.string.a_month), style = V.label, color = V.textMuted)
    }
}

/** One feature as a full-width row: a small picture and its name. */
@Composable
private fun FeatureRow(label: String, art: @Composable () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(V.radiusCard)).background(V.raised).padding(horizontal = 14.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Box(Modifier.size(width = 84.dp, height = 72.dp), contentAlignment = Alignment.Center) { art() }
        Text(label, style = V.sora(17.sp, FontWeight.Medium), color = V.text)
    }
}

/** A temperature dial: the cabin warming to 21°. */
@Composable
private fun ClimateArt() {
    Box(Modifier.size(66.dp), contentAlignment = Alignment.Center) {
        Canvas(Modifier.size(66.dp)) {
            val stroke = 6.dp.toPx()
            val inset = stroke / 2
            val arcSize = Size(size.width - stroke, size.height - stroke)
            // From the bottom-left round to the bottom-right, a gap at the bottom.
            drawArc(V.textFaint.copy(alpha = 0.35f), 133.2f, 273.6f, false, Offset(inset, inset), arcSize, style = Stroke(stroke, cap = StrokeCap.Round))
            drawArc(V.positive, 133.2f, 201.6f, false, Offset(inset, inset), arcSize, style = Stroke(stroke, cap = StrokeCap.Round))
        }
        Text("21°", style = V.sora(20.sp, FontWeight.SemiBold), color = V.text)
    }
}

/** The lock slider, mid-swipe. */
@Composable
private fun LockArt() {
    Box(Modifier.size(width = 74.dp, height = 34.dp), contentAlignment = Alignment.CenterStart) {
        Box(Modifier.size(width = 74.dp, height = 34.dp).clip(CircleShape).background(V.ground.copy(alpha = 0.6f)))
        Box(Modifier.size(width = 52.dp, height = 34.dp).clip(CircleShape).background(V.positive.copy(alpha = 0.25f)))
        Row {
            Spacer(Modifier.width(23.dp))
            Box(Modifier.size(28.dp).clip(CircleShape).background(V.positive), contentAlignment = Alignment.Center) {
                PhIcon(R.drawable.ph_lock, 14.dp, V.ground)
            }
        }
    }
}

private fun open(context: Context, url: String) {
    try {
        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    } catch (_: ActivityNotFoundException) {
    }
}
