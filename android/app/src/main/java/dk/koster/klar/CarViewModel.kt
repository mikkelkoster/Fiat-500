package dk.koster.klar

import android.app.Application
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import dk.koster.klar.core.KlarText
import dk.koster.klar.core.UconnectClient
import dk.koster.klar.data.AndroidKlarStrings
import dk.koster.klar.data.KeystoreAccountStore
import dk.koster.klar.data.SharedPrefsSettings
import dk.koster.klar.model.CarController
import dk.koster.klar.model.DemoOptions
import dk.koster.klar.model.UconnectCarClient
import kotlinx.coroutines.launch

/** Holds the one [CarController] for the app's screens, on the real client, Keystore and settings. */
class CarViewModel(app: Application) : AndroidViewModel(app) {
    val controller: CarController

    init {
        KlarText.strings = AndroidKlarStrings(app)
        val log: (String) -> Unit = { line -> Log.i("Klar", line) }
        controller = CarController(
            client = UconnectCarClient(UconnectClient(log = log)),
            accounts = KeystoreAccountStore(app),
            settings = SharedPrefsSettings(app),
            scope = viewModelScope,
            texts = CarController.Texts(
                defaultCarName = app.getString(R.string.my_car),
                sampleCarName = app.getString(R.string.sample_car),
                statusTimeout = app.getString(R.string.fiat_didnt_answer),
            ),
            log = log,
        )
    }

    private var started = false

    /** Once per process: reads the stored account; [launch] opens on the sample car (screenshots). */
    fun start(launch: DemoOptions?) {
        if (started) return
        started = true
        viewModelScope.launch { controller.start(launch) }
    }
}
