package dk.koster.klar.core

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import java.io.IOException
import java.time.Duration
import java.time.Instant
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Base64
import java.util.Locale
import java.util.UUID
import kotlin.coroutines.CoroutineContext
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource
import kotlin.time.Duration as KDuration

/**
 * Talks to Stellantis' Uconnect backend the same way the Fiat app does:
 * Gigya login → Cognito identity → AWS SigV4-signed REST calls → PIN-authorised commands.
 *
 * The Swift is an actor; here the state sits behind a lock that is never held across a
 * suspension, so calls interleave at the same points they do in the actor.
 *
 * @param sessions makes the HTTP sessions (OkHttp by default; tests pass a fake).
 * @param clock wall-clock time: credential expiry, request signing, the trips window.
 * @param timeSource the monotonic clock `waitForResult` measures its timeout on.
 * @param loginContext where the shared sign-in runs (an unstructured Task in the Swift).
 * @param log KlarLog.add in the Swift: short lines kept for support.
 */
class UconnectClient(
    config: UconnectConfig = UconnectConfig.fiatEU,
    private val sessions: HttpSessionFactory = OkHttpSession.factory,
    private val clock: () -> Instant = Instant::now,
    private val timeSource: TimeSource = TimeSource.Monotonic,
    loginContext: CoroutineContext = Dispatchers.IO,
    private val log: (String) -> Unit = {},
) {
    private val lock = Any()
    private var config: UconnectConfig = config
    private var session: HttpSession = sessions.newSession()
    private var account: UconnectAccount? = null
    private var uid: String? = null
    private var aws: AWSCredentials? = null

    /** The owner's first name from the brand account, once signed in. */
    var ownerFirstName: String? = null
        get() = synchronized(lock) { field }
        private set(value) = synchronized(lock) { field = value }

    private val scope = CoroutineScope(SupervisorJob() + loginContext)

    /**
     * The sign-in under way, if any. The status, the location and the car's picture are all
     * asked for at launch; without this each would sign in at once, tripping over the others'
     * cookies. Now the first signs in and the rest wait for it.
     */
    private var signingIn: Deferred<Result<Unit>>? = null

    /**
     * After the app has been away a while: fresh connections, since the old ones may have died
     * while the phone had Klar suspended. The sign-in stays; it is checked on the next call.
     */
    fun freshConnections() = synchronized(lock) {
        session.close()
        session = sessions.newSession()
        signingIn?.cancel()
        signingIn = null
    }

    /**
     * Signs in from scratch on the next call: new cookies, new Fiat and AWS tokens. For when Fiat
     * calls the tokens invalid although they haven't expired.
     */
    fun resetSignIn() = synchronized(lock) {
        uid = null
        aws = null
        signingIn?.cancel()
        signingIn = null
        session.close()
        session = sessions.newSession()
    }

    fun setAccount(account: UconnectAccount?) = synchronized(lock) {
        if (account == this.account) return@synchronized
        this.account = account
        if (account != null) config = account.config
        uid = null
        aws = null
        ownerFirstName = null
        signingIn?.cancel()
        signingIn = null
        session = sessions.newSession()
    }

    // MARK: Vehicles

    suspend fun vehicles(): List<Vehicle> {
        val uid = authenticatedUid()
        val json = signedRequest(
            "GET", "/v4/accounts/$uid/vehicles",
            query = mapOf("stage" to "ALL", "sdp" to "ALL", "brand" to currentConfig().brandCode),
        )
        val list = json["vehicles"].asMapList() ?: throw UconnectException.UnexpectedResponse("$json")
        return list.mapNotNull { item ->
            val vin = item["vin"].asString() ?: return@mapNotNull null
            val capable = (item["services"].asMapList() ?: emptyList())
                .filter { it["vehicleCapable"].asBool() == true }
            Vehicle(
                vin = vin,
                nickname = item["nickname"].asString(),
                model = item["modelDescription"].asString() ?: item["make"].asString(),
                services = capable.filter { it["serviceEnabled"].asBool() == true }
                    .mapNotNull { it["service"].asString() },
                disabledServices = capable.filter { it["serviceEnabled"].asBool() != true }
                    .mapNotNull { it["service"].asString() },
                imageURL = item["vehicleImageURL"].asString(),
            )
        }
    }

    /** Both status replies as Fiat sends them, for the command-line tool and the car report. */
    suspend fun rawStatus(vin: String): Map<String, Any?> {
        val uid = authenticatedUid()
        val out = linkedMapOf<String, Any?>("status" to signedRequest("GET", "/v3/accounts/$uid/vehicles/$vin/status/"))
        attempt { signedRequest("GET", "/v1/accounts/$uid/vehicles/$vin/remote/status") }?.let { out["remote"] = it }
        return out
    }

    suspend fun status(vin: String): VehicleStatus {
        val uid = authenticatedUid()
        val json = signedRequest("GET", "/v3/accounts/$uid/vehicles/$vin/status/")
        var status = parseStatus(json, updatedAt = clock())
        // Doors and boot come from a second endpoint; the battery is the part that matters, so
        // a failure here leaves the lock state unknown instead of failing the refresh.
        attempt { signedRequest("GET", "/v1/accounts/$uid/vehicles/$vin/remote/status") }?.let {
            status = status.applyingRemoteStatus(it)
        }
        return status
    }

    /**
     * Writes the car's own timers (all of its slots, in the shape the status reports them) and
     * returns the correlation id to wait on; the car confirms like a remote command.
     */
    suspend fun setCarSchedules(vin: String, service: ScheduleService, schedules: List<Map<String, Any?>>): String {
        val uid = authenticatedUid()
        val pinToken = pinAuthToken(uid)
        val json = signedRequest(
            "POST", "/${service.version}/accounts/$uid/vehicles/$vin/${service.path}",
            body = linkedMapOf("command" to service.command, "pinAuth" to pinToken, service.field to schedules),
        )
        return json["correlationId"].asString()
            ?: throw UconnectException.CommandRejected(json["debugMsg"].asString() ?: "$json")
    }

    /**
     * The eco-coaching trip list, as Fiat sends it. The request isn't documented and Fiat has
     * answered "parameter missing" to an empty one, so a few shapes are tried in turn, then the
     * last trip on its own.
     */
    suspend fun trips(vin: String): Map<String, Any?> {
        val uid = authenticatedUid()
        val path = "/v2/accounts/$uid/vehicles/$vin/ecocoaching/get-trips/"
        val now = clock()
        val from = now.minusSeconds(30 * 86_400L)
        val ms = { d: Instant -> d.toEpochMilli() }
        // ISO8601DateFormatter's default: whole seconds, UTC, "Z".
        val iso = { d: Instant -> DateTimeFormatter.ISO_INSTANT.format(d.truncatedTo(ChronoUnit.SECONDS)) }
        val bodies: List<Map<String, Any?>> = listOf(
            emptyMap(),
            mapOf("vin" to vin),
            mapOf("startTime" to ms(from), "endTime" to ms(now)),
            mapOf("startDate" to iso(from), "endDate" to iso(now)),
            mapOf("fromDate" to iso(from), "toDate" to iso(now)),
        )
        var lastError: Exception? = null
        for (body in bodies) {
            try {
                return signedRequest("POST", path, body = body)
            } catch (e: UconnectException.RequestFailed) {
                if (e.code != 400) throw e
                lastError = UconnectException.RequestFailed(400, e.body)
            }
        }
        try {
            return signedRequest("POST", "/v2/accounts/$uid/vehicles/$vin/ecocoaching/get-last-trip/", body = emptyMap())
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            throw lastError ?: e
        }
    }

    /** Fiat's own picture of the car, as a PNG address, for cars the app has no picture of. */
    suspend fun imageURL(vin: String, width: Int = 1200, height: Int = 640): String? {
        val uid = authenticatedUid()
        val json = signedRequest(
            "POST", "/v4/accounts/$uid/vehicles/$vin/image/",
            body = mapOf("imageURLs" to listOf(linkedMapOf("id" to vin, "width" to width, "height" to height, "resp" to "png"))),
        )
        return firstURL(json)
    }

    /** The car's last reported position. Send [RemoteCommand.LOCATE] first to ask it for a fresh one. */
    suspend fun location(vin: String): CarLocation {
        val uid = authenticatedUid()
        val json = signedRequest("GET", "/v1/accounts/$uid/vehicles/$vin/location/lastknown")
        return CarLocation.fromJson(json) ?: throw UconnectException.UnexpectedResponse("no position in $json")
    }

    // MARK: Commands

    /**
     * Queues a command and returns its correlation id. The car is reached over the
     * cellular network, so the command is only *queued* when this returns.
     */
    suspend fun send(command: RemoteCommand, vin: String): String {
        val uid = authenticatedUid()
        val pinToken = pinAuthToken(uid)
        suspend fun post(endpoint: RemoteCommand.Endpoint): Map<String, Any?> = signedRequest(
            "POST", "/${endpoint.version}/accounts/$uid/vehicles/$vin/${endpoint.path}",
            body = linkedMapOf("command" to endpoint.command, "pinAuth" to pinToken),
        )
        val fallback = command.fallback
        val json = try {
            post(command.endpoint)
        } catch (e: UconnectException.RequestFailed) {
            if (e.code != 403 || fallback == null) throw e
            // `perform` dropped the credentials on 403; sign in again before the retry.
            authenticatedUid()
            post(fallback)
        }
        val correlationId = json["correlationId"].asString()
        if (json["responseStatus"].asString() != "pending" || correlationId == null) {
            throw UconnectException.CommandRejected(json["debugMsg"].asString() ?: "$json")
        }
        return correlationId
    }

    /**
     * Polls until the car confirms or rejects the command, or the timeout passes.
     * (Cancelling the caller cancels this, as coroutines do; the Swift returned `.unknown`.)
     */
    suspend fun waitForResult(vin: String, correlationId: String, timeout: KDuration = 90.seconds): OperationResult {
        val deadline = timeSource.markNow() + timeout
        while (deadline.hasNotPassedNow() && currentCoroutineContext().isActive) {
            delay(3.seconds)
            operationResult(vin, correlationId)?.let { return it }
        }
        return OperationResult.UNKNOWN
    }

    private suspend fun operationResult(vin: String, correlationId: String): OperationResult? {
        val uid = attempt { authenticatedUid() } ?: return null

        attempt { signedRequest("GET", "/v1/accounts/$uid/vehicles/$vin/remote/$correlationId/status/") }?.let { json ->
            val raw = (if (json.containsKey("status")) json["status"] else json["responseStatus"]).asString()
            parseResult(raw)?.let { result ->
                log("command ${correlationId.take(8)}: ${raw ?: "?"}")
                return result
            }
        }

        // Some accounts get 404 from the status endpoint; the notification feed carries the same outcome.
        val json = attempt {
            signedRequest("GET", "/v1/accounts/$uid/vehicles/$vin/notifications", query = mapOf("limit" to "30"))
        } ?: return null
        val items = json["notifications"].asMap()?.get("items").asMapList() ?: return null
        val match = items.firstOrNull { it["correlationId"].asString() == correlationId } ?: return null
        val data = match["notification"].asMap()?.get("data").asMap()
        val status = data?.get("status").asString()
        // The feed says why, e.g. a car that won't heat on a low battery; keep it for support.
        val why = data?.let { d -> if (d["notification"] != null) d["notification"] else d["title"] } ?: ""
        log("command ${correlationId.take(8)} feed: ${status ?: "?"} ${why.toString().take(120)}")
        return parseResult(status) ?: OperationResult.FAILED
    }

    // MARK: Authentication

    private suspend fun authenticatedUid(): String {
        var started = false
        var task: Deferred<Result<Unit>>? = null
        synchronized(lock) {
            val uid = uid
            val aws = aws
            if (uid != null && aws != null && Duration.between(clock(), aws.expiration).toMillis() > 5 * 60 * 1000) {
                return uid
            }
            task = signingIn ?: scope.async(start = CoroutineStart.LAZY) { runCatching { login() } }.also {
                signingIn = it
                started = true
            }
        }
        val running = task!!
        try {
            if (started) running.start()
            running.await().getOrThrow()
        } catch (e: CancellationException) {
            // The shared sign-in was called off (fresh connections, a reset); for a caller that is
            // still running that's a failed request, as URLSession's "cancelled" error is.
            if (currentCoroutineContext().isActive) throw IOException("sign-in cancelled", e)
            throw e
        } finally {
            if (started) synchronized(lock) { if (signingIn === running) signingIn = null }
        }
        return synchronized(lock) { uid } ?: throw UconnectException.LoginFailed("no account id")
    }

    private suspend fun login() {
        val account = synchronized(lock) { account } ?: throw UconnectException.MissingAccount()
        val config = currentConfig()

        // 1. Gigya (SAP Customer Data Cloud) — sets session cookies.
        val bootstrap = gigya("accounts.webSdkBootstrap", method = "GET", params = mapOf("apiKey" to config.gigyaAPIKey))
        checkGigya(bootstrap, step = "bootstrap")

        // 2. Email + password.
        val loginResponse = gigya(
            "accounts.login",
            params = gigyaDefaults(
                linkedMapOf(
                    "loginID" to account.email,
                    "password" to account.password,
                    "sessionExpiration" to "300",
                    "include" to "profile,data,emails,subscriptions,preferences",
                ),
            ),
        )
        checkGigya(loginResponse, step = "login")
        val uid = loginResponse["UID"].asString()
        val loginToken = loginResponse["sessionInfo"].asMap()?.get("login_token").asString()
        if (uid == null || loginToken == null) throw UconnectException.LoginFailed("missing session")
        ownerFirstName = loginResponse["profile"].asMap()?.get("firstName").asString()

        // 3. Gigya JWT.
        val jwtResponse = gigya(
            "accounts.getJWT",
            params = gigyaDefaults(
                linkedMapOf(
                    "login_token" to loginToken,
                    "fields" to "profile.firstName,profile.lastName,profile.email,country,locale,data.disclaimerCodeGSDP",
                ),
            ),
        )
        checkGigya(jwtResponse, step = "JWT")
        val idToken = jwtResponse["id_token"].asString() ?: throw UconnectException.LoginFailed("missing JWT")

        // 4. Exchange for a Cognito identity.
        val tokenRequest = applyClientHeaders(HttpRequest("POST", config.tokenURL), apiKey = config.apiKey)
            .copy(body = JsonValue.stringify(mapOf("gigya_token" to idToken)).toByteArray())
        val identity = try {
            perform(tokenRequest)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            throw UconnectException.LoginFailed("token exchange: ${e.message}")
        }
        val token = identity["Token"].asString()
        val identityId = identity["IdentityId"].asString()
        if (token == null || identityId == null) throw UconnectException.LoginFailed("no Cognito identity")

        // 5. Temporary AWS credentials for signing API calls.
        val cognito = HttpRequest("POST", config.cognitoURL)
            .withHeader("Content-Type", "application/x-amz-json-1.1")
            .withHeader("X-Amz-Target", "AWSCognitoIdentityService.GetCredentialsForIdentity")
            .copy(
                body = JsonValue.stringify(
                    linkedMapOf(
                        "IdentityId" to identityId,
                        "Logins" to mapOf("cognito-identity.amazonaws.com" to token),
                    ),
                ).toByteArray(),
            )
        val credentials = try {
            perform(cognito)["Credentials"].asMap()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            throw UconnectException.LoginFailed("AWS credentials: ${e.message}")
        }
        val accessKeyId = credentials?.get("AccessKeyId").asString()
        val secretKey = credentials?.get("SecretKey").asString()
        val sessionToken = credentials?.get("SessionToken").asString()
        val expiration = number(credentials?.get("Expiration"))
        if (accessKeyId == null || secretKey == null || sessionToken == null || expiration == null) {
            throw UconnectException.LoginFailed("no AWS credentials")
        }

        synchronized(lock) {
            this.uid = uid
            this.aws = AWSCredentials(accessKeyId, secretKey, sessionToken, instantOfSeconds(expiration))
        }
    }

    private suspend fun pinAuthToken(uid: String): String {
        val pin = synchronized(lock) { account?.pin }
        if (pin.isNullOrEmpty()) throw UconnectException.MissingAccount()
        val config = currentConfig()
        val json = signedRequest(
            "POST", "/v1/accounts/$uid/ignite/pin/authenticate",
            base = config.authURL, apiKey = config.authKey,
            body = mapOf("pin" to Base64.getEncoder().encodeToString(pin.toByteArray(Charsets.UTF_8))),
        )
        return json["token"].asString() ?: throw UconnectException.CommandRejected(KlarText.strings.pinNotAccepted)
    }

    // MARK: HTTP

    private fun currentConfig(): UconnectConfig = synchronized(lock) { config }

    private fun gigyaDefaults(params: Map<String, String>): Map<String, String> {
        val out = LinkedHashMap(params)
        val defaults = linkedMapOf(
            "targetEnv" to "jssdk",
            "loginMode" to "standard",
            "sdk" to "js_latest",
            "authMode" to "cookie",
            "sdkBuild" to "12234",
            "format" to "json",
            "APIKey" to currentConfig().gigyaAPIKey,
        )
        // The caller's value wins.
        for ((k, v) in defaults) if (!out.containsKey(k)) out[k] = v
        return out
    }

    private suspend fun gigya(endpoint: String, method: String = "POST", params: Map<String, String>): Map<String, Any?> {
        val query = params.entries.joinToString("&") { "${it.key}=${percentEncode(it.value)}" }
        val url = appendPath(currentConfig().gigyaURL, endpoint) + (if (query.isEmpty()) "" else "?$query")
        return perform(HttpRequest(method, url))
    }

    private fun checkGigya(json: Map<String, Any?>, step: String) {
        if (number(json["statusCode"]) != 200.0) {
            val reason = json["errorDetails"].asString() ?: json["errorMessage"].asString() ?: "status ${json["statusCode"] ?: "?"}"
            throw UconnectException.LoginFailed("$step: $reason")
        }
    }

    private suspend fun signedRequest(
        method: String,
        path: String,
        base: String? = null,
        apiKey: String? = null,
        query: Map<String, String> = emptyMap(),
        body: Map<String, Any?>? = null,
    ): Map<String, Any?> {
        val (aws, config) = synchronized(lock) { aws to config }
        if (aws == null) throw UconnectException.LoginFailed("not signed in")
        var url = appendPath(base ?: config.apiURL, path)
        if (query.isNotEmpty()) {
            url += "?" + query.entries.sortedBy { it.key }.joinToString("&") { "${it.key}=${percentEncode(it.value)}" }
        }
        var request = applyClientHeaders(HttpRequest(method, url), apiKey = apiKey ?: config.apiKey)
        if (body != null) request = request.copy(body = JsonValue.stringify(body).toByteArray())
        request = SigV4.sign(request, aws, config.region, date = clock())
        return perform(request)
    }

    private fun applyClientHeaders(request: HttpRequest, apiKey: String): HttpRequest = request
        .withHeader("Content-Type", "application/json")
        .withHeader("x-clientapp-name", "CWP")
        .withHeader("x-clientapp-version", "1.0")
        .withHeader("clientrequestid", UUID.randomUUID().toString().replace("-", "").uppercase(Locale.ROOT).take(16))
        .withHeader("x-api-key", apiKey)
        .withHeader("locale", currentConfig().locale)
        .withHeader("x-originator-type", "web")

    private suspend fun perform(request: HttpRequest): Map<String, Any?> {
        val signed = request.withHeader("User-Agent", USER_AGENT)
        val response = synchronized(lock) { session }.execute(signed)
        val code = response.code
        val text = response.body.toString(Charsets.UTF_8)
        if (code !in 200 until 300) {
            if (code == 401 || code == 403) synchronized(lock) { aws = null }
            throw UconnectException.RequestFailed(code, text)
        }
        if (response.body.isEmpty()) return emptyMap()
        return runCatching { JsonValue.parseObject(text) }.getOrNull() ?: throw UconnectException.UnexpectedResponse(text)
    }

    /** Swift's `try?`: any failure is nil, but cancellation still cancels. */
    private inline fun <T> attempt(block: () -> T): T? = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        null
    }

    companion object {
        const val USER_AGENT =
            "Mozilla/5.0 (iPhone; CPU iPhone OS 17_0 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Mobile/15E148"

        /** The status reply, read. The HTTP-free part of `status(vin:)`. */
        fun parseStatus(json: Map<String, Any?>, updatedAt: Instant): VehicleStatus {
            val battery = json["evInfo"].asMap()?.get("battery").asMap()
            val range = battery?.get("distanceToEmpty").asMap()
            val plug = battery?.get("plugInStatus")
            val info = json["vehicleInfo"].asMap()
            // Fuel, for cars with a tank; py-uconnect reads it from vehicleInfo.fuel.
            val fuel = (if (info != null && info.containsKey("fuel")) info["fuel"] else json["fuel"]).asMap()
            val fuelRange = fuel?.get("distanceToEmpty").asMap()
            // The rest of vehicleInfo, as a 2022 500e sends it (seen 2026-10-20).
            fun measure(value: Any?): Double? {
                val d = value.asMap() ?: return null
                val v = number(d["value"]) ?: return null
                return if (d["unit"].asString()?.lowercase(Locale.ROOT)?.startsWith("mi") == true) v * 1.609 else v
            }
            val meters = (info?.get("tripsInfo").asMap()?.get("trips").asMapList() ?: emptyList()).mapNotNull { trip ->
                val name = trip["name"].asString() ?: return@mapNotNull null
                val km = measure(trip["totalDistance"]) ?: return@mapNotNull null
                // "TripA" → "A"
                TripMeter(name.replace("Trip", ""), km)
            }
            // Temperatures: not seen on a 500e yet, so look for any key that names one.
            val temps = temperatures(json)
            val isSetting = { k: String -> listOf("target", "setpoint", "settemp", "set_temp", "desired", "requested").any { k.contains(it) } }
            return VehicleStatus(
                stateOfCharge = number(battery?.get("stateOfCharge")),
                range = number(range?.get("value")),
                rangeUnit = range?.get("unit").asString(),
                isCharging = charging(battery?.get("chargingStatus")),
                isPluggedIn = plug.asBool() ?: plug.asString()?.let {
                    it.uppercase(Locale.ROOT) == "TRUE" || it.uppercase(Locale.ROOT).contains("PLUGGED_IN")
                },
                updatedAt = updatedAt,
                reportedAt = number(json["timestamp"])?.let { instantOfSeconds(it / 1000) },
                fuelLevel = number(fuel?.get("fuelAmountLevel")) ?: number(fuel?.get("fuelLevel")),
                fuelRange = number(fuelRange?.get("value")),
                fuelRangeUnit = fuelRange?.get("unit").asString(),
                odometerKm = measure(info?.get("odometer").asMap()?.get("odometer")),
                serviceDays = number(info?.get("daysToService")),
                serviceKm = measure(info?.get("distanceToService").asMap()?.get("distanceToService")),
                auxBatteryVolts = number(info?.get("batteryInfo").asMap()?.get("batteryVoltage").asMap()?.get("value")),
                tripMeters = meters.ifEmpty { null },
                targetTemperature = temps.firstOrNull { (k, _) -> isSetting(k) }?.second,
                cabinTemperature = temps.firstOrNull { (k, _) ->
                    !isSetting(k) && listOf("cabin", "inside", "interior", "internal", "incar").any { k.contains(it) }
                }?.second,
                outsideTemperature = temps.firstOrNull { (k, _) ->
                    !isSetting(k) && listOf("outside", "outdoor", "exterior", "external", "ambient").any { k.contains(it) }
                }?.second,
                // Some cars send -1 for the levels they can't charge at.
                minutesToFull = listOf("timeToFullyChargeL2", "timeToFullyChargeL3", "timeToFullyChargeL1")
                    .mapNotNull { number(battery?.get(it)) }.firstOrNull { it > 0 },
            )
        }

        /**
         * Fiat words charging differently across cars and years ("CHARGING", "CHARGING_AC",
         * "Charging in progress", "NOT_CHARGING", "CHARGE_COMPLETE"); read the meaning, not one spelling.
         */
        fun charging(value: Any?): Boolean? {
            val text = value.asString()?.uppercase(Locale.ROOT)?.replace(" ", "_")
            if (text.isNullOrEmpty()) return value.asBool()
            if (text.startsWith("NOT") || text.startsWith("NO_") || text.contains("COMPLETE") || text.contains("IDLE") ||
                text.contains("STOP") || text.contains("DISCONNECT")
            ) return false
            return text.contains("CHARGING") || text.contains("IN_PROGRESS")
        }

        /**
         * Every number under a key with "temp" in it, as (lower-cased path, °C). A value next to a
         * Fahrenheit unit is converted; {"value": 4, "unit": "C"} counts under its parent's name.
         */
        fun temperatures(value: Any?, path: String = ""): List<Pair<String, Double>> {
            val out = mutableListOf<Pair<String, Double>>()
            val d = value.asMap()
            val a = value.asList()
            if (d != null) {
                for ((key, inner) in d) {
                    val p = if (path.isEmpty()) key.lowercase(Locale.ROOT) else path + "." + key.lowercase(Locale.ROOT)
                    if (p.contains("temp") && !p.contains("unit")) {
                        val v = number(inner)
                        if (v != null) {
                            val unitValue = if (d.containsKey("unit")) d["unit"] else d["temperatureUnit"]
                            val unit = (unitValue.asString() ?: "C").uppercase(Locale.ROOT)
                            out.add(p to if (unit.startsWith("F")) (v - 32) * 5 / 9 else v)
                            continue
                        }
                    }
                    out += temperatures(inner, p)
                }
            } else if (a != null) {
                for (item in a) out += temperatures(item, path)
            }
            return out
        }

        /** The first web address anywhere in a response, for replies whose shape isn't documented. */
        fun firstURL(value: Any?): String? = when (value) {
            is String -> value.takeIf { it.startsWith("http") }
            is Map<*, *> -> value.values.firstNotNullOfOrNull { firstURL(it) }
            is List<*> -> value.firstNotNullOfOrNull { firstURL(it) }
            else -> null
        }

        fun parseResult(status: String?): OperationResult? {
            val s = status?.lowercase(Locale.ROOT) ?: return null
            return when (s) {
                "success", "succeeded", "completed", "complete" -> OperationResult.SUCCEEDED
                "failure", "failed", "error", "rejected" -> OperationResult.FAILED
                else -> {
                    // Fiat also answers with longer codes (e.g. "FAILURE_…", "NOT_EXECUTED"); without this
                    // they read as "still waiting", and the screen kept saying the climate was on.
                    if (listOf("fail", "reject", "error", "denied", "not_executed", "notexecuted", "timeout", "aborted").any { s.contains(it) }) {
                        OperationResult.FAILED
                    } else null
                }
            }
        }

        private const val UNRESERVED = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-._~"

        /** Percent-encodes everything but RFC 3986's unreserved characters, as the Swift does for query values. */
        fun percentEncode(value: String): String = buildString {
            for (byte in value.toByteArray(Charsets.UTF_8)) {
                val c = (byte.toInt() and 0xff).toChar()
                if (c in UNRESERVED) append(c) else append('%').append("%02X".format(Locale.ROOT, byte.toInt() and 0xff))
            }
        }

        /** `URL.appending(path:)`: one slash between, characters a path can't hold encoded. */
        internal fun appendPath(base: String, path: String): String {
            val allowed = UNRESERVED + "!$&'()*+,;=:@/%"
            val encoded = buildString {
                for (byte in path.toByteArray(Charsets.UTF_8)) {
                    val c = (byte.toInt() and 0xff).toChar()
                    if (c in allowed && c != '%') append(c) else append('%').append("%02X".format(Locale.ROOT, byte.toInt() and 0xff))
                }
            }
            return base.trimEnd('/') + "/" + encoded.trimStart('/')
        }
    }
}
