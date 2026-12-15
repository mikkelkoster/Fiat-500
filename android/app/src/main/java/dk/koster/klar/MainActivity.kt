package dk.koster.klar

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dk.koster.klar.core.Brand
import dk.koster.klar.ui.KlarTheme
import dk.koster.klar.ui.V

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent { KlarTheme { HomePlaceholder() } }
    }
}

/** Step 1 only proves the app builds on `:core`; the real home screen comes next. */
@Composable
fun HomePlaceholder() {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(V.ground)
            .safeDrawingPadding()
            .padding(24.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(stringResource(R.string.app_name), color = V.text, fontSize = 56.sp, fontWeight = FontWeight.SemiBold)
        Text(
            stringResource(R.string.tagline).uppercase(),
            color = V.textMuted,
            fontSize = 12.sp,
            letterSpacing = 3.sp,
        )
        Spacer(Modifier.height(32.dp))
        Text(
            Brand.entries.joinToString(" · ") { it.displayName },
            color = V.textFaint,
            fontSize = 13.sp,
            modifier = Modifier
                .fillMaxWidth()
                .background(V.surface, RoundedCornerShape(V.radiusCard))
                .padding(20.dp),
        )
    }
}

@Preview
@Composable
private fun HomePlaceholderPreview() {
    KlarTheme { HomePlaceholder() }
}
