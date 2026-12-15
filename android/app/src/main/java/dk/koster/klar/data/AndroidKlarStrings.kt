package dk.koster.klar.data

import android.content.Context
import dk.koster.klar.R
import dk.koster.klar.core.Brand
import dk.koster.klar.core.KlarStrings

/**
 * The text `:core` produces (errors, region names), from the app's string resources so it follows
 * the phone's language. Text for the later steps (timers, schedules) keeps the English defaults.
 */
class AndroidKlarStrings(context: Context) : KlarStrings {
    private val res = context.applicationContext.resources

    override fun regionName(region: Brand.Region): String = res.getString(
        when (region) {
            Brand.Region.EUROPE -> R.string.region_europe
            Brand.Region.NORTH_AMERICA -> R.string.region_north_america
            Brand.Region.ASIA -> R.string.region_asia
        },
    )

    override val fiatPackageHelp: String get() = res.getString(R.string.fiat_package_help)
    override val missingAccount: String get() = res.getString(R.string.missing_account)
    override val wrongEmailOrPassword: String get() = res.getString(R.string.wrong_email_or_password)
    override fun loginFailed(reason: String): String = res.getString(R.string.login_failed, reason)
    override val serviceNotSupported: String get() = res.getString(R.string.service_not_supported)
    override fun serverReturned(code: Int, body: String): String = res.getString(R.string.server_returned, code, body)
    override fun commandRejected(reason: String): String = res.getString(R.string.command_rejected, reason)
    override fun unexpectedResponse(detail: String): String = res.getString(R.string.unexpected_response, detail)
    override val pinNotAccepted: String get() = res.getString(R.string.pin_not_accepted)
    override val charging: String get() = res.getString(R.string.charging)
    override val climate: String get() = res.getString(R.string.climate)
}
