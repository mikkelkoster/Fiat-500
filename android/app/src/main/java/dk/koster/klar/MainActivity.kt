package dk.koster.klar

import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import dk.koster.klar.model.DemoOptions
import dk.koster.klar.ui.HomeScreen
import dk.koster.klar.ui.KlarTheme
import dk.koster.klar.ui.OnboardingScreen
import dk.koster.klar.ui.V

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Dark only, like the iOS app: light status and navigation bar icons.
        enableEdgeToEdge(SystemBarStyle.dark(Color.TRANSPARENT), SystemBarStyle.dark(Color.TRANSPARENT))
        val launch = demoOptions(intent)
        setContent { KlarTheme { KlarApp(launch) } }
    }

    override fun onResume() {
        super.onResume()
        (application as KlarApplication).graph.activity = java.lang.ref.WeakReference(this)
    }

    override fun onPause() {
        val graph = (application as KlarApplication).graph
        if (graph.activity?.get() === this) graph.activity = null
        super.onPause()
    }

    /**
     * The iOS demo launch arguments as intent extras, for emulator runs and screenshots, e.g.
     * `--ez preheatDemo true --es demoScreen find`. `demoScreen signin` opens the sign-in step
     * without the sample car.
     */
    private fun demoOptions(intent: Intent?): DemoOptions? {
        val extras = intent?.extras ?: return null
        val screen = extras.getString("demoScreen") ?: "home"
        if (!extras.getBoolean("preheatDemo") && screen != "signin") return null
        return DemoOptions(
            launched = screen != "signin",
            screen = screen,
            soc = extras.getString("demoSoc")?.toDoubleOrNull(),
            range = extras.getString("demoRange")?.toDoubleOrNull(),
            unplugged = extras.getBoolean("demoUnplugged"),
            unlocked = extras.getBoolean("demoUnlocked"),
            lockUnknown = extras.getString("demoLock") == "unknown",
            loading = extras.getBoolean("demoLoading"),
            fuel = extras.getString("demoFuel")?.toDoubleOrNull(),
            name = extras.getString("demoName"),
            reportAgeHours = extras.getString("demoReportAge")?.toDoubleOrNull() ?: 0.0,
            locked = extras.getBoolean("demoLocked"),
            noProducts = extras.getBoolean("demoNoProducts"),
            otherTimer = extras.getBoolean("demoOtherTimer"),
        )
    }
}

@Composable
fun KlarApp(launch: DemoOptions?, model: CarViewModel = viewModel()) {
    model.start(launch?.takeIf { it.launched })
    val state by model.controller.state.collectAsStateWithLifecycle()
    Box(Modifier.fillMaxSize().background(V.ground)) {
        when {
            !state.loaded -> Unit
            !state.hasAccount -> OnboardingScreen(model.controller, initialStep = if (launch?.screen == "signin") 2 else 0)
            else -> HomeScreen(model.controller, state, model.unlock, model.graph.notifier, model.graph.alerts, initialSheet = launch?.screen)
        }
    }
}
