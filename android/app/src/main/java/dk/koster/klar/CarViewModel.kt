package dk.koster.klar

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import dk.koster.klar.model.DemoOptions
import kotlinx.coroutines.launch

/** Hands the screens the app's one [AppGraph]: the car controller, the unlock and the notifier. */
class CarViewModel(app: Application) : AndroidViewModel(app) {
    val graph: AppGraph = (app as KlarApplication).graph
    val controller get() = graph.controller
    val unlock get() = graph.unlock

    private var started = false

    /** Once per screen: reads the stored account; [launch] opens on the sample car (screenshots). */
    fun start(launch: DemoOptions?) {
        if (started) return
        started = true
        viewModelScope.launch { graph.ensureStarted(launch) }
    }
}
