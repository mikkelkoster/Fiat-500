package dk.koster.klar.core

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import java.util.Locale

/**
 * Endpoints and public client keys used by the official brand apps.
 *
 * There is no public API for Stellantis connected services. These values come from the
 * open-source py-uconnect project (https://github.com/hass-uconnect/py-uconnect), which
 * mirrors what the brand web/mobile apps send. Stellantis can change them at any time.
 */
data class UconnectConfig(
    val region: String,
    val gigyaURL: String,
    val gigyaAPIKey: String,
    val tokenURL: String,
    val apiURL: String,
    val apiKey: String,
    val authURL: String,
    val authKey: String,
    val locale: String,
    val brandCode: String,
) {
    val cognitoURL: String get() = "https://cognito-identity.$region.amazonaws.com/"

    companion object {
        val fiatEU: UconnectConfig get() = Brand.FIAT.config(Brand.Region.EUROPE)
    }
}

/**
 * The car brands Varme signs in to. Each brand has its own login service; the car data behind
 * it is Stellantis' shared Uconnect platform, one for Europe and Asia, one for the Americas.
 *
 * Serial names are the Swift raw values, so stored data reads the same on both platforms.
 */
@Serializable
enum class Brand(val rawValue: String) {
    @SerialName("fiat") FIAT("fiat"),
    @SerialName("jeep") JEEP("jeep"),
    @SerialName("alfaRomeo") ALFA_ROMEO("alfaRomeo"),
    @SerialName("maserati") MASERATI("maserati"),
    @SerialName("chrysler") CHRYSLER("chrysler"),
    @SerialName("dodge") DODGE("dodge"),
    @SerialName("ram") RAM("ram"),
    @SerialName("abarth") ABARTH("abarth"),
    @SerialName("lancia") LANCIA("lancia");

    val id: String get() = rawValue

    val displayName: String
        get() = when (this) {
            FIAT -> "Fiat"
            JEEP -> "Jeep"
            ALFA_ROMEO -> "Alfa Romeo"
            MASERATI -> "Maserati"
            CHRYSLER -> "Chrysler"
            DODGE -> "Dodge"
            RAM -> "Ram"
            ABARTH -> "Abarth"
            LANCIA -> "Lancia"
        }

    /** What the brand calls the paid package that unlocks remote commands. */
    val remotePackageName: String
        get() = when (this) {
            // Newer Fiats sell remote control inside Connect PLUS; there is no My Remote to find.
            FIAT, ABARTH -> "My Remote / Connect PLUS"
            ALFA_ROMEO, JEEP, MASERATI, LANCIA -> "My Remote"
            CHRYSLER, DODGE, RAM -> "Uconnect Services"
        }

    /**
     * Which of the brand's packages is which, where the names mislead (seen in Fiat's Danish
     * shop, December 2026). Null where the one name says it all.
     */
    val remotePackageHelp: String?
        get() = when (this) {
            FIAT, ABARTH -> KlarText.strings.fiatPackageHelp
            else -> null
        }

    /** Where the brand sells cars with Uconnect Services, as py-uconnect lists it. */
    val regions: List<Region>
        get() = when (this) {
            FIAT -> listOf(Region.EUROPE, Region.NORTH_AMERICA, Region.ASIA)
            JEEP -> listOf(Region.EUROPE, Region.NORTH_AMERICA, Region.ASIA)
            ALFA_ROMEO -> listOf(Region.EUROPE, Region.NORTH_AMERICA, Region.ASIA)
            MASERATI -> listOf(Region.EUROPE, Region.NORTH_AMERICA, Region.ASIA)
            CHRYSLER, DODGE, RAM -> listOf(Region.NORTH_AMERICA)
            // Abarth signs in through Fiat's login; the Lancia Ypsilon Electric through Jeep's (reported by py-uconnect users).
            ABARTH -> listOf(Region.EUROPE, Region.NORTH_AMERICA, Region.ASIA)
            LANCIA -> listOf(Region.EUROPE)
        }

    @Serializable
    enum class Region(val rawValue: String) {
        @SerialName("europe") EUROPE("europe"),
        @SerialName("northAmerica") NORTH_AMERICA("northAmerica"),
        @SerialName("asia") ASIA("asia");

        val id: String get() = rawValue
        val displayName: String get() = KlarText.strings.regionName(this)

        companion object {
            /** Where a phone set to this country most likely bought its car. */
            fun likely(countryCode: String?): Region {
                val northAmerica = setOf("US", "CA", "PR", "MX")
                val asiaPacific = setOf("JP", "KR", "CN", "TW", "HK", "SG", "MY", "TH", "ID", "PH", "VN", "IN", "AU", "NZ")
                val code = countryCode?.uppercase(Locale.ROOT) ?: return EUROPE
                if (code in northAmerica) return NORTH_AMERICA
                if (code in asiaPacific) return ASIA
                return EUROPE
            }
        }
    }

    /** The brand's regions, the phone's likely one first: the order sign-in tries them in. */
    fun regionsToTry(countryCode: String? = Locale.getDefault().country.ifEmpty { null }): List<Region> {
        val first = Region.likely(countryCode)
        return if (first in regions) listOf(first) + regions.filter { it != first } else regions
    }

    fun config(region: Region): UconnectConfig {
        val (loginURL, loginKey) = login(region)
        val americas = region == Region.NORTH_AMERICA
        return UconnectConfig(
            region = if (americas) "us-east-1" else "eu-west-1",
            gigyaURL = loginURL,
            gigyaAPIKey = loginKey,
            tokenURL = if (americas) "https://authz.sdpr-02.fcagcv.com/v2/cognito/identity/token" else "https://authz.sdpr-01.fcagcv.com/v2/cognito/identity/token",
            apiURL = if (americas) "https://channels.sdpr-02.fcagcv.com" else "https://channels.sdpr-01.fcagcv.com",
            apiKey = if (americas) "OgNqp2eAv84oZvMrXPIzP8mR8a6d9bVm1aaH9LqU" else "2wGyL6PHec9o1UeLPYpoYa1SkEWqeBur9bLsi24i",
            authURL = if (americas) "https://mfa.fcl-02.fcagcv.com" else "https://mfa.fcl-01.fcagcv.com",
            authKey = if (americas) "fNQO6NjR1N6W0E5A6sTzR3YY4JGbuPv48Nj9aZci" else "JWRYW7IYhW9v0RqDghQSx4UcRYRILNmc8zAuh5ys",
            locale = if (americas) "en_us" else "de_de",
            brandCode = brandCode(region),
        )
    }

    private fun login(region: Region): Pair<String, String> = when {
        this == ABARTH -> FIAT.login(region)
        this == LANCIA -> JEEP.login(region)
        this == FIAT && region == Region.EUROPE -> "https://loginmyuconnect.fiat.com" to "3_mOx_J2dRgjXYCdyhchv3b5lhi54eBcdCTX4BI8MORqmZCoQWhA0mV2PTlptLGUQI"
        this == FIAT && region == Region.NORTH_AMERICA -> "https://login-us.fiat.com" to "3_WfFvlZJwcSdOD0LFQCngUV3W390R4Yshpuq3RsZvnV4VG0c9Q6R0RtDwcXc8dTrI"
        this == FIAT && region == Region.ASIA -> "https://login-iap.fiat.com" to "4_YAQNaPqdPEUbbzhvhunKAA"
        this == JEEP && region == Region.EUROPE -> "https://login.jeep.com" to "3_ZvJpoiZQ4jT5ACwouBG5D1seGEntHGhlL0JYlZNtj95yERzqpH4fFyIewVMmmK7j"
        this == JEEP && region == Region.NORTH_AMERICA -> "https://login-us.jeep.com" to "3_5qxvrevRPG7--nEXe6huWdVvF5kV7bmmJcyLdaTJ8A45XUYpaR398QNeHkd7EB1X"
        this == JEEP && region == Region.ASIA -> "https://login-iap.jeep.com" to "4_zqGYHC7rM8RCHHl4YFDebA"
        this == ALFA_ROMEO && region == Region.EUROPE -> "https://login.alfaromeo.com" to "3_h8sj2VQI-KYXiunPq9a1QuAA4yWkY0r5AD1u8A8B1RPn_Cvl54xcoc2-InH5onJ1"
        this == ALFA_ROMEO && region == Region.NORTH_AMERICA -> "https://login-us.alfaromeo.com" to "3_FSxGyaktviayTDRcgp9r9o2KjuFSrHT13wWNN9zPrvAGUCoXPDqoIPOwlBUhck4A"
        this == ALFA_ROMEO && region == Region.ASIA -> "https://login-iap.alfaromeo.com" to "4_PSQeADnQ4p5XOaDgT0B5pA"
        this == MASERATI && region == Region.EUROPE -> "https://login.maserati.com" to "3_rNbVuhn2gIt3BnLjlGsJcMo26Lft3avDne_FLRT34Dy_9OxHtCVOnplwY436lGZa"
        this == MASERATI && region == Region.NORTH_AMERICA -> "https://login-us.maserati.com" to "3_nShL4-O7IL0OGqroO8AzwiRU0-ZHcBZ4TLBrh5MORusMo5XYxhCLXPYfjI4OOLOy"
        this == MASERATI && region == Region.ASIA -> "https://accounts.au1.gigya.com" to "4_uwF-in6KF-aMbEkPAb-fOg"
        this == CHRYSLER -> "https://login-us.chrysler.com" to "3_cv4AzHkJh48-cqwaf_Ahcg1HnsmQqz1lm0sOdVdHW5FjT3m6SyywywOBaskBQqwn"
        this == DODGE -> "https://login-us.dodge.com" to "4_dSRvo6ZIpp8_St7BF9VHGA"
        this == RAM -> "https://login-us.ramtrucks.com" to "3_7YjzjoSb7dYtCP5-D6FhPsCciggJFvM14hNPvXN9OsIiV1ujDqa4fNltDJYnHawO"
        else -> error("unreachable: $this in $region")
    }

    /** The `brand` filter the vehicle list takes. The Americas platform answers to ALL. */
    private fun brandCode(region: Region): String {
        if (region == Region.NORTH_AMERICA) return "ALL"
        return when (this) {
            FIAT, ABARTH -> "FIAT"
            JEEP, LANCIA -> "REST"
            ALFA_ROMEO -> "ALFAROMEO"
            MASERATI -> "MASERATI"
            CHRYSLER, DODGE, RAM -> "ALL"
        }
    }
}

/**
 * Remote commands understood by the vehicle, as listed by py-uconnect. Each is POSTed with a PIN
 * token to `/{version}/accounts/{uid}/vehicles/{vin}/{path}`. The raw value is also the service
 * code in the car's `services` list: the car refuses a command whose service isn't enabled, and on
 * the 500e everything here except climate comes with Fiat's paid "My Remote" package.
 */
enum class RemoteCommand(val rawValue: String) {
    /** Cabin climate. The 500e heats or cools to the temperature last set in the car. */
    PRECONDITION_ON("ROPRECOND"),
    PRECONDITION_OFF("ROPRECOND_OFF"),
    LOCK("RDL"),
    UNLOCK("RDU"),
    LIGHTS("ROLIGHTS"),
    TRUNK_UNLOCK("ROTRUNKUNLOCK"),
    /** Not every car offers it; where it isn't listed, locking the car locks the boot too. */
    TRUNK_LOCK("ROTRUNKLOCK"),
    /** Cars with a liftgate (most Jeeps) list these instead of the boot ones. */
    LIFTGATE_UNLOCK("ROLIFTGATEUNLOCK"),
    LIFTGATE_LOCK("ROLIFTGATELOCK"),
    /** Horn and lights together: what many North American cars offer to find them. */
    HORN_LIGHTS("HBLF"),
    CHARGE_NOW("CNOW"),
    /** Wakes the car so it reports fresh battery and charging data. */
    DEEP_REFRESH("DEEPREFRESH"),
    /** Asks the car for its position; read it afterwards from `location/lastknown`. */
    LOCATE("VF");

    data class Endpoint(val command: String, val version: String, val path: String)

    val endpoint: Endpoint
        get() = when (this) {
            TRUNK_UNLOCK, TRUNK_LOCK, LIFTGATE_UNLOCK, LIFTGATE_LOCK -> Endpoint(rawValue, "v2", "remote")
            CHARGE_NOW -> Endpoint(rawValue, "v1", "ev/chargenow")
            DEEP_REFRESH -> Endpoint(rawValue, "v1", "ev")
            LOCATE -> Endpoint(rawValue, "v1", "location/")
            else -> Endpoint(rawValue, "v1", "remote")
        }

    /** Newer cars answer 403 to the first form of some commands; py-uconnect then retries this one. */
    val fallback: Endpoint?
        get() = when (this) {
            // Untested on a liftgate car: if v2 refuses, try the plain remote path.
            LIFTGATE_UNLOCK, LIFTGATE_LOCK -> Endpoint(rawValue, "v1", "remote")
            CHARGE_NOW -> Endpoint("START_CHARGE", "v4", "ev/chargenow")
            // The v2 endpoint names it DEEPREFRESH too: Fiat answers 400 "must be DEEPREFRESH" to
            // the DEEPREFRESH2 py-uconnect sends (seen on a 2022 500e, 2026-10-18).
            DEEP_REFRESH -> Endpoint("DEEPREFRESH", "v2", "ev")
            else -> null
        }

    companion object {
        fun fromRaw(raw: String): RemoteCommand? = entries.firstOrNull { it.rawValue == raw }
    }
}
