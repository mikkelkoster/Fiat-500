package dk.koster.klar.data

import android.content.Context
import dk.koster.klar.model.Settings

/** UserDefaults on Android: settings that aren't secret (the account is in [KeystoreAccountStore]). */
class SharedPrefsSettings(context: Context) : Settings {
    private val prefs = context.getSharedPreferences("klar", Context.MODE_PRIVATE)

    override fun getString(key: String): String? = prefs.getString(key, null)

    override fun putString(key: String, value: String?) {
        prefs.edit().apply { if (value == null) remove(key) else putString(key, value) }.apply()
    }

    override fun keys(): Set<String> = prefs.all.keys.toSet()
}
