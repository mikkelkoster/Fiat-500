package dk.koster.klar.core

/**
 * The user-facing text the core produces (`String(localized:)` in the Swift). `:core` has no
 * Android resources, so the app installs its own translations with [KlarText.strings]; the
 * defaults are the English source strings from the iOS catalog.
 */
interface KlarStrings {
    fun regionName(region: Brand.Region): String = when (region) {
        Brand.Region.EUROPE -> "Europe"
        Brand.Region.NORTH_AMERICA -> "US and Canada"
        Brand.Region.ASIA -> "Asia and Pacific"
    }

    val fiatPackageHelp: String
        get() = "Older cars need My Remote. Newer ones need Connect PLUS, which includes it. Connect ONE, the free plan, and My Car show the battery but can't control the car."

    val missingAccount: String get() = "Add your car brand account in Settings first."
    val wrongEmailOrPassword: String get() = "Wrong email or password. Check that they work in your car brand's app."
    fun loginFailed(reason: String): String = "Login failed: $reason"
    val serviceNotSupported: String
        get() = "The car brand says this car's subscription doesn't include that. It needs the brand's paid remote-control plan: My Remote, or Connect PLUS on newer Fiats (the free Connect ONE doesn't include it), or Uconnect Services in North America."
    fun serverReturned(code: Int, body: String): String = "Server returned $code. $body"
    fun commandRejected(reason: String): String = "The car rejected the command: $reason"
    fun unexpectedResponse(detail: String): String = "Unexpected response: $detail"
    val pinNotAccepted: String get() = "PIN not accepted. Use the PIN you chose in your car brand's app."

    val charging: String get() = "Charging"
    val climate: String get() = "Climate"
    val timer: String get() = "Timer"
    val weekends: String get() = "Weekends"
    val everyDay: String get() = "Every day"
    val noDays: String get() = "No days"
    val today: String get() = "Today"
    val tomorrow: String get() = "Tomorrow"
    fun climateReadyBy(end: String): String = "Climate ready by $end"
    fun chargingFromTo(start: String, end: String): String = "Charging $start–$end"
    fun timerUntil(end: String): String = "Timer until $end"
    fun once(days: String): String = "Once, $days"
}

object EnglishStrings : KlarStrings

object KlarText {
    @Volatile
    var strings: KlarStrings = EnglishStrings
}
