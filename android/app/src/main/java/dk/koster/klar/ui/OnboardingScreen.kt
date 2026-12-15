package dk.koster.klar.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dk.koster.klar.R
import dk.koster.klar.core.Brand
import dk.koster.klar.model.CarController
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/**
 * First run, the part this step needs: welcome (or the sample car), the brand, and sign in (the
 * region is found by trying). What it costs and the remote-package screen come with billing.
 */
@Composable
fun OnboardingScreen(controller: CarController, initialStep: Int = 0) {
    var step by rememberSaveable { mutableIntStateOf(initialStep) }
    var brand by rememberSaveable { mutableStateOf(Brand.FIAT) }
    BackHandler(enabled = step > 0) { step-- }
    Box(Modifier.fillMaxSize().background(V.ground).safeDrawingPadding()) {
        AnimatedContent(step, transitionSpec = { fadeIn() togetherWith fadeOut() }, label = "step") { s ->
            when (s) {
                0 -> Welcome(onStart = { step = 1 }, onSample = { controller.startSampleCar() })
                1 -> BrandStep(brand, onPick = { brand = it }, onContinue = { step = 2 })
                else -> SignInStep(controller, brand)
            }
        }
    }
}

@Composable
private fun Welcome(onStart: () -> Unit, onSample: () -> Unit) {
    Column(
        Modifier.fillMaxSize().padding(horizontal = V.gutter).padding(bottom = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(stringResource(R.string.app_name).uppercase(), style = V.eyebrow, color = V.textMuted, modifier = Modifier.padding(top = 28.dp))
        Text(
            stringResource(R.string.welcome_title), style = V.sora(34.sp, FontWeight.Light, (-1).sp), color = V.text,
            textAlign = TextAlign.Center, modifier = Modifier.padding(top = 14.dp),
        )
        Spacer(Modifier.weight(1f))
        Image(
            painterResource(R.drawable.intro_covered), contentDescription = null, contentScale = ContentScale.Fit,
            modifier = Modifier.fillMaxWidth().weight(3f, fill = false).padding(vertical = 12.dp),
        )
        Features()
        Spacer(Modifier.weight(1f))
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            VButton(stringResource(R.string.get_started), onClick = onStart)
            // No car on hand: the whole app on a made-up car.
            VButton(stringResource(R.string.try_sample), prominent = false, onClick = onSample)
        }
        Text(stringResource(R.string.works_with).uppercase(), style = V.eyebrow, color = V.textMuted, modifier = Modifier.padding(top = 22.dp, bottom = 10.dp))
        Text(
            Brand.entries.joinToString("  ·  ") { it.displayName.uppercase() },
            style = V.sora(11.sp, FontWeight.SemiBold, 1.5.sp), color = V.text.copy(alpha = 0.6f), textAlign = TextAlign.Center,
        )
    }
}

/** The six things the app does, an icon and two or three words each. */
@Composable
private fun Features() {
    val items = listOf(
        R.drawable.ph_battery to R.string.feature_charge, R.drawable.ph_road to R.string.feature_range,
        R.drawable.ph_wind to R.string.feature_climate, R.drawable.ph_lock to R.string.feature_lock,
        R.drawable.ph_map_pin to R.string.feature_find, R.drawable.ph_sun to R.string.feature_lights,
    )
    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        for (row in items.chunked(3)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for ((icon, title) in row) {
                    Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        PhIcon(icon, 22.dp)
                        Text(stringResource(title), style = V.label, color = V.textMuted, maxLines = 1)
                    }
                }
            }
        }
    }
}

/** A step: progress bars, eyebrow, title and text, the content scrolling, the footer fixed. */
@Composable
private fun StepPage(
    step: Int,
    eyebrow: String,
    title: String,
    body: String?,
    footer: @Composable ColumnScope.() -> Unit = {},
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(Modifier.fillMaxSize().imePadding().padding(horizontal = V.gutter).padding(top = 12.dp, bottom = 16.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(bottom = 22.dp)) {
            for (i in 1..2) Box(Modifier.weight(1f).height(4.dp).clip(CircleShape).background(if (i <= step) V.text else V.raised))
        }
        Text(eyebrow.uppercase(), style = V.eyebrow, color = V.textMuted)
        Text(title, style = V.sora(32.sp, FontWeight.Light, (-1).sp), color = V.text, modifier = Modifier.padding(top = 8.dp))
        body?.let { Text(it, style = V.body, color = V.textMuted, modifier = Modifier.padding(top = 12.dp)) }
        Column(
            Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(top = 20.dp, bottom = 12.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
            content = content,
        )
        Column(verticalArrangement = Arrangement.spacedBy(8.dp), content = footer)
    }
}

@Composable
private fun BrandStep(brand: Brand, onPick: (Brand) -> Unit, onContinue: () -> Unit) {
    StepPage(
        step = 1,
        eyebrow = stringResource(R.string.step_1_of_2),
        title = stringResource(R.string.brand_title),
        body = stringResource(R.string.brand_body),
        footer = { VButton(stringResource(R.string.continue_), onClick = onContinue) },
    ) {
        for (row in Brand.entries.chunked(2)) {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                for (b in row) {
                    val picked = b == brand
                    val shape = RoundedCornerShape(V.radiusCard)
                    Box(
                        Modifier
                            .weight(1f)
                            .height(84.dp)
                            .graphicsLayer { alpha = if (picked) 1f else 0.75f }
                            .clip(shape)
                            .background(if (picked) V.raised else V.surface)
                            .border(if (picked) 1.5.dp else 1.dp, if (picked) V.text else V.raised, shape)
                            .pressable { onPick(b) },
                        contentAlignment = Alignment.Center,
                    ) {
                        // TODO: the brands' white logos (logo-fiat, logo-jeep…) once exported; their names until then.
                        Text(b.displayName.uppercase(), style = V.sora(13.sp, FontWeight.SemiBold, 2.sp), color = V.text, maxLines = 1)
                    }
                }
                if (row.size == 1) Spacer(Modifier.weight(1f))
            }
        }
    }
}

@Composable
private fun SignInStep(controller: CarController, brand: Brand) {
    val scope = rememberCoroutineScope()
    var email by rememberSaveable { mutableStateOf("") }
    var password by rememberSaveable { mutableStateOf("") }
    var pin by rememberSaveable { mutableStateOf("") }
    var signingIn by rememberSaveable { mutableStateOf(false) }
    var error by rememberSaveable { mutableStateOf<String?>(null) }
    val name = brand.displayName

    fun signIn() {
        signingIn = true
        error = null
        scope.launch {
            try {
                // Where the car was sold is worked out by trying the brand's regions, the phone's first.
                controller.signIn(email.trim(), password, pin, brand)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = e.message ?: e.toString()
            } finally {
                signingIn = false
            }
        }
    }

    StepPage(
        step = 2,
        eyebrow = stringResource(R.string.step_2_of_2),
        title = stringResource(R.string.sign_in_title, name),
        body = stringResource(R.string.sign_in_body, name, name),
    ) {
        // What it needs, said before anyone signs in: the brand's own remote subscription.
        val shape = RoundedCornerShape(V.radiusCard)
        Row(
            Modifier.fillMaxWidth().clip(shape).background(V.surface).border(1.dp, V.raised, shape).padding(16.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            PhIcon(R.drawable.ph_lock_open, 18.dp, modifier = Modifier.padding(top = 2.dp))
            Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(stringResource(R.string.needs_package, brand.remotePackageName), style = V.body, color = V.text)
                Text(stringResource(R.string.package_explainer, name), style = V.label, color = V.textMuted)
            }
        }
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            FormField(stringResource(R.string.email), email, { email = it }, KeyboardOptions(keyboardType = KeyboardType.Email, imeAction = ImeAction.Next))
            FormField(stringResource(R.string.password), password, { password = it }, KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Next), secure = true)
            FormField(
                stringResource(R.string.pin), pin, { pin = it.filter(Char::isDigit).take(8) },
                KeyboardOptions(keyboardType = KeyboardType.NumberPassword, imeAction = ImeAction.Done), secure = true,
            )
            Text(stringResource(R.string.pin_hint, name), style = V.label, color = V.textMuted)
            error?.let { Text(it, style = V.label, color = V.danger) }
        }
        VButton(
            stringResource(if (signingIn) R.string.signing_in else R.string.sign_in),
            loading = signingIn,
            enabled = !signingIn && email.isNotBlank() && password.isNotEmpty() && pin.length >= 4,
            onClick = ::signIn,
            modifier = Modifier.padding(top = 4.dp),
        )
        Text(
            stringResource(R.string.login_stays, name), style = V.label, color = V.textMuted,
            textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
private fun FormField(placeholder: String, value: String, onChange: (String) -> Unit, keyboard: KeyboardOptions, secure: Boolean = false) {
    val shape = RoundedCornerShape(16.dp)
    BasicTextField(
        value = value,
        onValueChange = onChange,
        singleLine = true,
        textStyle = V.body.copy(color = V.text),
        cursorBrush = SolidColor(V.text),
        keyboardOptions = keyboard,
        visualTransformation = if (secure) PasswordVisualTransformation() else VisualTransformation.None,
        modifier = Modifier.fillMaxWidth().height(52.dp).clip(shape).background(V.surface).border(1.dp, V.raised, shape),
        decorationBox = { field ->
            Box(Modifier.padding(horizontal = 16.dp), contentAlignment = Alignment.CenterStart) {
                if (value.isEmpty()) Text(placeholder, style = V.body, color = V.textFaint)
                field()
            }
        },
    )
}
