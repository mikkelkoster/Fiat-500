package dk.koster.klar.model

import dk.koster.klar.core.Brand
import dk.koster.klar.core.CarTimerSlot
import dk.koster.klar.core.JsonValue
import dk.koster.klar.core.KlarText
import dk.koster.klar.core.LatLng
import dk.koster.klar.core.Trip
import dk.koster.klar.core.Weather
import dk.koster.klar.core.OperationResult
import dk.koster.klar.core.PreheatSchedule
import dk.koster.klar.core.RemoteCommand
import dk.koster.klar.core.ScheduleService
import dk.koster.klar.core.UconnectAccount
import dk.koster.klar.core.UconnectException
import dk.koster.klar.core.Vehicle
import dk.koster.klar.core.VehicleStatus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import java.time.Instant
import java.util.Locale
import java.util.UUID
import kotlin.time.Duration.Companion.seconds

/**
 * The car and its commands: the platform-free part of CarModel.swift. Sign-in across regions,
 * reading the status, remote commands and what they change, the lock override, the charge
 * estimate and the sample car. The ViewModel owns one and the screens draw [state].
 *
 * Also the schedules and the car's own timers (writing Klar's schedules into the car's slots),
 * the alerts on each status read, and the paid gate on commands.
 *
 * Also the car's trip list, the weather where it stands and the owner's settings (name, plate,
 * units, PIN). Not ported: widgets and waking a sleeping car on refresh.
 *
 * @param scope where work runs that must outlive the screen that asked for it (a status read
 *   started before the app went to the background still lands).
 * @param allows the paid gate (Unlock): whether a command may be sent; the flag is the sample car.
 * @param alerts checked with every status read; null in tests that don't need them.
 * @param reminders told which schedules Klar has to start itself (those the car doesn't keep).
 */
class CarController(
    private val client: CarClient,
    private val accounts: AccountStore,
    private val settings: Settings,
    private val scope: CoroutineScope,
    private val texts: Texts = Texts(),
    private val now: () -> Instant = Instant::now,
    private val countryCode: String? = Locale.getDefault().country.ifEmpty { null },
    private val log: (String) -> Unit = {},
    private val allows: (RemoteCommand, Boolean) -> Boolean = { _, _ -> true },
    private val alerts: CarAlerts? = null,
    private val reminders: ScheduleReminders? = null,
    /** Every fresh status, for the trip learning. */
    private val onStatus: (VehicleStatus) -> Unit = {},
    /** The outside temperature where the car stands, for cars that don't report it. */
    private val weather: Weather? = null,
    /** Temperatures in °F until the owner chooses (the phone's region). */
    private val fahrenheitByDefault: Boolean = false,
) {
    /** The few words the model itself says (localised by the app). */
    data class Texts(
        val defaultCarName: String = "My car",
        val sampleCarName: String = "Sample car",
        val statusTimeout: String = "Fiat didn't answer. Pull down to try again.",
        val lockedMessage: String = "Climate, locking and lights are part of Klar's subscription. Open Klar to subscribe.",
        val carDidntTakeTimers: String = "The car didn't take the timers.",
    )

    private val _state = MutableStateFlow(CarState(carName = texts.defaultCarName))
    val state: StateFlow<CarState> = _state.asStateFlow()
    private val current: CarState get() = _state.value
    private fun update(block: (CarState) -> CarState) = _state.update(block)

    /** The stored account, read once and kept (the Keychain read on every call in the Swift). */
    private var account: UconnectAccount? = null

    /** Non-null while the sample car is on. */
    private var demo: DemoOptions? = null

    private var commandId = 0
    private var pendingWait: Deferred<OperationResult>? = null

    private data class LockOverride(val at: Instant, val doors: Boolean?, val boot: Boolean?)

    /**
     * What Klar's own confirmed lock commands set, and when. A report from before that is older
     * news: without this, the next read put back the car's earlier "boot unlocked" right after a
     * confirmed lock.
     */
    private var lockOverride: LockOverride? = null

    private val json = Json { ignoreUnknownKeys = true }

    private object Keys {
        const val VIN = "selectedVIN"
        const val VEHICLES = "vehicles"
        const val PLATE = "plate"
        const val CAR_NAME = "carName"
        const val OWNER_NAME = "ownerName"
        const val USE_MILES = "useMiles"
        const val LAST_PREHEAT = "lastPreheatStart"
        const val SAMPLE = "sampleCar"
        const val SCHEDULES = "schedules"
        const val USE_FAHRENHEIT = "useFahrenheit"
    }

    // MARK: Start

    /** Reads what was saved; with [launch] (intent extras), opens on the sample car. */
    suspend fun start(launch: DemoOptions? = null) {
        account = accounts.load()
        val vehicles = settings.getString(Keys.VEHICLES)?.let { runCatching { json.decodeFromString(ListSerializer(Vehicle.serializer()), it) }.getOrNull() }
        update {
            it.copy(
                hasAccount = account != null,
                vehicles = vehicles ?: emptyList(),
                useMiles = settings.getBoolean(Keys.USE_MILES) ?: false,
                useFahrenheit = settings.getBoolean(Keys.USE_FAHRENHEIT) ?: fahrenheitByDefault,
                brand = account?.brand,
                email = account?.email,
                lastPreheatStart = settings.getString(Keys.LAST_PREHEAT)?.toLongOrNull()?.let(Instant::ofEpochMilli),
                schedules = savedSchedules(),
            )
        }
        select(settings.getString(Keys.VIN), persist = false)
        demo = when {
            launch?.launched == true -> launch
            settings.getBoolean(Keys.SAMPLE) == true -> DemoOptions()
            else -> null
        }
        demo?.let { loadSample(it) }
        update { it.copy(loaded = true) }
        rescheduleReminders()
    }

    /** Opens the sample car from launch extras when the app was already running (a background job started it). */
    fun openDemo(options: DemoOptions) {
        demo = options
        loadSample(options)
        rescheduleReminders()
    }

    /** "Try with a sample car": the whole app on pretend data, nothing sent anywhere. */
    fun startSampleCar() {
        settings.putBoolean(Keys.SAMPLE, true)
        val options = DemoOptions()
        demo = options
        loadSample(options)
    }

    private fun loadSample(options: DemoOptions) {
        val sample = !options.launched
        val time = now()
        update {
            it.copy(
                hasAccount = true,
                isDemo = true,
                isSample = sample,
                vehicles = Demo.vehicles(options),
                brand = Brand.FIAT,
                email = Demo.account.email,
                weatherCelsius = 3.0,
                selectedVin = Demo.vehicle.vin,
                // The sample is no particular car; the screenshot demo keeps its 500e.
                plate = if (sample) "VARME" else "ED 35079",
                carName = options.name ?: if (sample) texts.sampleCarName else "Fiat 500e",
                status = if (options.loading) null else Demo.status(options, time),
                bestFullRangeKm = 300.0,
                location = Demo.location(time),
                lastPreheatStart = if (options.screen == "preheating") time.minusSeconds(6 * 60) else null,
                statusError = null,
                commandState = CommandState.Idle,
                // The sample car's schedules are pretend: nothing saved, nothing scheduled.
                schedules = Demo.schedules(),
                schedulesInCar = emptySet(),
                carKeepsTimers = true,
                carTimerSync = CarTimerSync.Idle,
                otherCarTimers = emptyList(),
            )
        }
    }

    // MARK: Cars

    /** Shows a car: its name, plate and last numbers, as saved for it. */
    private fun select(vin: String?, persist: Boolean = true) {
        if (persist && demo == null) settings.putString(Keys.VIN, vin)
        update { s ->
            val vehicle = s.vehicles.firstOrNull { it.vin == vin }
            s.copy(
                selectedVin = vin,
                plate = settings.getString(carKey(Keys.PLATE, vin)) ?: "",
                carName = settings.getString(carKey(Keys.CAR_NAME, vin))
                    ?: vehicle?.let { it.nickname ?: it.model } ?: texts.defaultCarName,
                location = null,
                status = savedStatus(vin),
                bestFullRangeKm = vin?.let { settings.getDouble("bestFullRange.$it") },
                schedulesInCar = if (demo != null) s.schedulesInCar else slotMapping(vin).keys,
                carKeepsTimers = demo != null || (vin != null && settings.getBoolean("carKeepsTimers.$vin") == true),
                otherCarTimers = emptyList(),
                carTimerSync = CarTimerSync.Idle,
            )
        }
    }

    private fun carKey(base: String, vin: String?) = vin?.let { "$base.$it" } ?: base

    private fun savedStatus(vin: String?): VehicleStatus? {
        val text = vin?.let { settings.getString("status.$it") } ?: return null
        return runCatching { json.decodeFromString(VehicleStatus.serializer(), text) }.getOrNull()
    }

    /** The name given to another car on the account, for the switcher. */
    fun savedName(vehicle: Vehicle): String? = settings.getString("${Keys.CAR_NAME}.${vehicle.vin}")

    suspend fun switchCar(vin: String) {
        if (vin == current.selectedVin) return
        select(vin)
        lockOverride = null
        update { it.copy(lockSetAt = null, chargeSamples = emptyList()) }
        demo?.let { options ->
            update { it.copy(status = Demo.status(options, now()), location = Demo.location(now())) }
            return
        }
        refreshStatus()
        loadLocation()
    }

    // MARK: Account

    /**
     * Signs in without asking where the car was sold: each brand keeps a separate account system
     * for Europe, North America and Asia, so this tries the phone's likely region first and the
     * others only if the account isn't there (a failed login). A region where the account exists
     * but has no cars is kept as a fallback in case none has any. Other failures (no network)
     * stop at once rather than being repeated in every region.
     */
    suspend fun signIn(email: String, password: String, pin: String, brand: Brand) {
        var firstFailure: UconnectException? = null
        var emptyAccount: UconnectAccount? = null
        val regions = brand.regionsToTry(countryCode)
        for (region in regions) {
            val candidate = UconnectAccount(email = email, password = password, pin = pin, brand = brand, region = region)
            client.setAccount(candidate)
            try {
                val found = client.vehicles()
                if (found.isEmpty() && region != regions.last()) {
                    if (emptyAccount == null) emptyAccount = candidate
                    continue
                }
                signedIn(candidate, found)
                return
            } catch (e: UconnectException.LoginFailed) {
                if (firstFailure == null) firstFailure = e
            }
        }
        emptyAccount?.let {
            client.setAccount(it)
            signedIn(it, client.vehicles())
            return
        }
        throw firstFailure ?: UconnectException.LoginFailed("no account")
    }

    /** Saves the account with the cars it found. */
    private suspend fun signedIn(account: UconnectAccount, found: List<Vehicle>) {
        accounts.save(account)
        this.account = account
        saveVehicles(found)
        update { it.copy(hasAccount = true, vehicles = found, brand = account.brand, email = account.email) }
        if (current.selectedVin == null || found.none { it.vin == current.selectedVin }) select(found.firstOrNull()?.vin)
        if (settings.getString(Keys.OWNER_NAME) == null) client.ownerFirstName?.let { settings.putString(Keys.OWNER_NAME, it) }
        val name = current.carName
        val vehicle = current.vehicle
        if ((name == texts.defaultCarName || name == "My car") && vehicle != null) {
            update { it.copy(carName = vehicle.nickname ?: vehicle.model ?: name) }
        }
        if (settings.getBoolean(Keys.USE_MILES) == null && account.region == Brand.Region.NORTH_AMERICA) {
            settings.putBoolean(Keys.USE_MILES, true)
            update { it.copy(useMiles = true) }
        }
        refreshStatus()
    }

    suspend fun signOut() {
        if (current.isSample || demo != null) {
            // Back to the welcome screen with the owner's own things as they were.
            settings.remove(Keys.SAMPLE)
            demo = null
            update {
                CarState(loaded = true, carName = texts.defaultCarName, useMiles = it.useMiles, useFahrenheit = it.useFahrenheit, schedules = savedSchedules())
            }
            rescheduleReminders()
            return
        }
        accounts.delete()
        account = null
        client.setAccount(null)
        settings.remove(Keys.VEHICLES)
        settings.remove(Keys.VIN)
        for (key in settings.keys()) if (key.startsWith("status.")) settings.remove(key)
        lockOverride = null
        update { CarState(loaded = true, carName = texts.defaultCarName, useMiles = it.useMiles, useFahrenheit = it.useFahrenheit, schedules = it.schedules) }
        rescheduleReminders()
    }

    private fun saveVehicles(vehicles: List<Vehicle>) {
        settings.putString(Keys.VEHICLES, json.encodeToString(ListSerializer(Vehicle.serializer()), vehicles))
    }

    // MARK: Status

    /** Its own job: leaving the screen mid-read must not cancel it, or the numbers stay old. */
    suspend fun refreshStatus() {
        scope.async { readStatusNow() }.await()
    }

    private suspend fun readStatusNow() {
        if (!current.hasAccount) return
        demo?.let { options ->
            update { it.copy(status = Demo.status(options, now())) }
            return
        }
        client.setAccount(account)
        // Fiat can be slow, but not this slow: past 40 s it's stuck, and saying so beats waiting.
        val watchdog = scope.launch {
            delay(40.seconds)
            update { it.copy(statusError = texts.statusTimeout) }
        }
        try {
            try {
                readStatus()
            } catch (e: UconnectException.RequestFailed) {
                if (e.code != 403 || !e.body.contains("INVALID_TOKEN")) throw e
                // Fiat sometimes stops accepting a sign-in before it expires; start over once.
                log("status 403 INVALID_TOKEN, signing in again")
                client.resetSignIn()
                readStatus()
            }
            update { it.copy(statusError = null) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val message = e.message ?: e.toString()
            update { it.copy(statusError = message) }
            log("status failed: ${message.take(300)}")
        } finally {
            watchdog.cancel()
        }
    }

    private suspend fun readStatus() {
        // Fetched every time: the service list changes when a brand subscription starts or ends.
        val vehicles = client.vehicles()
        saveVehicles(vehicles)
        update { it.copy(vehicles = vehicles) }
        if (current.selectedVin == null || current.vehicle == null) select(vehicles.firstOrNull()?.vin)
        val vin = current.selectedVin ?: return
        val fresh = applyingLockOverride(client.status(vin).withoutGlitchedCharge(current.status))
        update { it.copy(status = fresh) }
        noteChargeReport(fresh)
        settings.putString("status.$vin", json.encodeToString(VehicleStatus.serializer(), fresh))
        learnFullRange()
        alerts?.evaluate(fresh, current.carName, rangeText(), now())
        onStatus(fresh)
        if (weather != null) scope.launch { loadWeather() }
    }

    /** "208 km" (or miles), for the alerts. */
    private fun rangeText(): String {
        val km = current.rangeKm ?: return ""
        val value = if (current.useMiles) km / 1.609 else km
        return "%,d %s".format(Locale.getDefault(), Math.round(value), if (current.useMiles) "mi" else "km")
    }

    /** Above 30 % the projection to a full charge is steady enough to learn from. */
    private fun learnFullRange() {
        val s = current
        val km = s.rangeKm ?: return
        val soc = s.status?.stateOfCharge ?: return
        if (soc < 30) return
        val full = km * 100 / soc
        if (full > (s.bestFullRangeKm ?: 0.0)) {
            s.selectedVin?.let { settings.putDouble("bestFullRange.$it", full) }
            update { it.copy(bestFullRangeKm = full) }
        }
    }

    private fun noteChargeReport(report: VehicleStatus) {
        val soc = report.stateOfCharge
        if (report.isCharging != true || soc == null) {
            update { it.copy(chargeSamples = emptyList()) }
            return
        }
        val at = report.reportedAt ?: report.updatedAt
        var samples = current.chargeSamples
        samples.lastOrNull()?.let { last ->
            if (!at.isAfter(last.at)) return
            // Lower than before means a new charge, or a correction: start again from here.
            if (soc < last.soc) samples = emptyList()
        }
        update { it.copy(chargeSamples = (samples + ChargeSample(at, soc)).takeLast(12)) }
    }

    private fun setLocks(doors: Boolean? = null, boot: Boolean? = null) {
        val keep = lockOverride
        lockOverride = LockOverride(now(), doors ?: keep?.doors, boot ?: keep?.boot)
    }

    /** Keeps what Klar's own commands set over a report that's older than them. */
    private fun applyingLockOverride(report: VehicleStatus): VehicleStatus {
        val o = lockOverride ?: return report
        if (!(report.reportedAt ?: report.updatedAt).isBefore(o.at)) {
            lockOverride = null
            return report
        }
        var kept = report
        o.doors?.let { kept = kept.copy(isLocked = it) }
        o.boot?.let { kept = kept.copy(isTrunkLocked = it) }
        return kept
    }

    // MARK: Location

    suspend fun loadLocation() {
        val vin = current.selectedVin
        if (!current.hasAccount || demo != null || vin == null) return
        client.setAccount(account)
        try {
            val location = client.location(vin)
            update { it.copy(location = location, locationError = null) }
            if (weather != null) scope.launch { loadWeather() }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            update { it.copy(locationError = e.message ?: e.toString()) }
        }
    }

    // MARK: While the app is open

    /**
     * Back at the front: after more than a few minutes away, new connections (the old ones may have
     * died while the app was suspended); then the status and position, and the status again every
     * minute (every 30 s while charging). Reads of what the car last reported, never wake-ups.
     * Runs until cancelled (the screen leaves the foreground).
     */
    suspend fun whileInForeground(awaySeconds: Long?) {
        if (demo != null) return
        if (awaySeconds != null && awaySeconds > 5 * 60) client.freshConnections()
        coroutineScope {
            launch { loadLocation() }
            refreshStatus()
        }
        syncCarTimersIfDue()
        while (currentCoroutineContext().isActive) {
            delay(if (current.status?.isCharging == true) 30.seconds else 60.seconds)
            if (!current.refreshing) refreshStatus()
        }
    }

    /**
     * Pull to refresh: battery, range, lock state and where the car is, all at once. The spinner
     * goes after at most 25 s even if Fiat hasn't answered; the numbers still update when it does.
     */
    suspend fun refresh(): RefreshOutcome {
        update { it.copy(refreshing = true) }
        val work = scope.launch {
            launch { readStatusNow() }
            launch { loadLocation() }
            // At least a moment, so a quick answer still reads as a refresh.
            launch { delay(1.seconds) }
        }
        val finished = withTimeoutOrNull(25.seconds) { work.join(); true } ?: false
        update { it.copy(refreshing = false) }
        // TODO(step 4): wakeQuietly() — ask a stale car for fresh numbers (DEEPREFRESH / VF).
        val error = current.statusError
        return when {
            !finished -> RefreshOutcome.Slow
            error != null -> RefreshOutcome.Failed(error)
            else -> RefreshOutcome.Ok
        }
    }

    // MARK: Settings

    fun setCarName(name: String) {
        update { it.copy(carName = name) }
        if (demo == null) settings.putString(carKey(Keys.CAR_NAME, current.selectedVin), name)
    }

    fun setPlate(plate: String) {
        val upper = plate.uppercase(Locale.getDefault())
        update { it.copy(plate = upper) }
        if (demo == null) settings.putString(carKey(Keys.PLATE, current.selectedVin), upper)
    }

    fun setUseMiles(on: Boolean) {
        update { it.copy(useMiles = on) }
        settings.putBoolean(Keys.USE_MILES, on)
    }

    fun setUseFahrenheit(on: Boolean) {
        update { it.copy(useFahrenheit = on) }
        settings.putBoolean(Keys.USE_FAHRENHEIT, on)
    }

    /** The owner changed the PIN in the brand's app: keep the new one (commands are signed with it). */
    suspend fun changePin(pin: String) {
        val a = account ?: return
        if (demo != null) return
        val changed = a.copy(pin = pin)
        accounts.save(changed)
        account = changed
        client.setAccount(changed)
    }

    // MARK: Trips

    /** The brand's trip list as it came, for the owner to copy when the app can't read part of it. */
    var lastTripsReply: String? = null
        private set

    suspend fun loadTrips(): List<Trip> {
        val vin = current.selectedVin
        if (!current.hasAccount || vin == null) return emptyList()
        if (demo != null) return Demo.trips(now())
        client.setAccount(account)
        val reply = client.trips(vin)
        lastTripsReply = runCatching { JsonValue.stringify(reply) }.getOrNull()
        return Trip.list(reply)
    }

    // MARK: Weather

    private var weatherFetchedAt: Instant? = null

    /** The weather where the car is parked, when the car doesn't say; at most every 15 minutes. */
    suspend fun loadWeather() {
        val w = weather ?: return
        if (demo != null || current.status?.outsideTemperature != null) return
        val at = current.location ?: return
        val last = weatherFetchedAt
        if (last != null && java.time.Duration.between(last, now()).seconds < 15 * 60) return
        weatherFetchedAt = now()
        val celsius = runCatching { w.temperature(LatLng(at.latitude, at.longitude)) }.getOrNull() ?: return
        update { it.copy(weatherCelsius = celsius) }
    }

    // MARK: Commands

    suspend fun startPreheat(waitForCar: Boolean = true) = run(RemoteCommand.PRECONDITION_ON, waitForCar)

    suspend fun stopPreheat(waitForCar: Boolean = true) = run(RemoteCommand.PRECONDITION_OFF, waitForCar)

    /** Sends any remote command and, unless told not to, waits for the car to confirm it. */
    fun perform(command: RemoteCommand, waitForCar: Boolean = true) {
        scope.launch { run(command, waitForCar) }
    }

    suspend fun run(command: RemoteCommand, waitForCar: Boolean = true): CommandState {
        val vin = current.selectedVin
        if (!current.hasAccount || vin == null) {
            update { it.copy(commandState = CommandState.Failed(UconnectException.MissingAccount().message ?: "")) }
            return current.commandState
        }
        // The screens ask for the unlock before they get here; schedules and notification actions land here.
        if (!allows(command, demo != null)) {
            update { it.copy(commandState = CommandState.Failed(texts.lockedMessage)) }
            return current.commandState
        }
        pendingWait?.cancel()
        commandId += 1
        val id = commandId
        update { it.copy(commandState = CommandState.Sending(command)) }

        if (demo != null) {
            delay(1.seconds)
            recordAccepted(command)
            if (waitForCar) {
                update { it.copy(commandState = CommandState.WaitingForCar(command)) }
                val wait = scope.async { delay(4.seconds); OperationResult.SUCCEEDED }
                pendingWait = wait
                awaitOrUnknown(wait)
                if (id != commandId) return CommandState.Done(command, OperationResult.UNKNOWN, now())
            }
            followUp(command)
            update { it.copy(commandState = CommandState.Done(command, OperationResult.SUCCEEDED, now())) }
            return current.commandState
        }

        client.setAccount(account)
        try {
            val correlationId = client.send(command, vin)
            recordAccepted(command)
            if (!waitForCar) {
                update { it.copy(commandState = CommandState.Done(command, OperationResult.UNKNOWN, now())) }
                return current.commandState
            }
            update { it.copy(commandState = CommandState.WaitingForCar(command)) }
            val wait = scope.async { client.waitForResult(vin, correlationId) }
            pendingWait = wait
            val result = awaitOrUnknown(wait)
            log("${command.rawValue} → $result")
            if (result == OperationResult.UNKNOWN && command == RemoteCommand.PRECONDITION_ON) checkPreheatLater(vin, correlationId)
            if (id != commandId) return CommandState.Done(command, result, now())
            if (result == OperationResult.FAILED && command == RemoteCommand.PRECONDITION_ON) setLastPreheat(null)
            if (result == OperationResult.SUCCEEDED) followUp(command)
            update { it.copy(commandState = CommandState.Done(command, result, now())) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (id == commandId) update { it.copy(commandState = CommandState.Failed(e.message ?: e.toString())) }
        }
        return current.commandState
    }

    /** A wait called off by a newer command reads as "no answer", as the Swift's cancelled Task did. */
    private suspend fun awaitOrUnknown(wait: Deferred<OperationResult>): OperationResult = try {
        wait.await()
    } catch (e: CancellationException) {
        if (!currentCoroutineContext().isActive) throw e
        OperationResult.UNKNOWN
    }

    /**
     * The car didn't answer a climate start within the first wait. Fiat often answers a few
     * minutes later, so keep asking for a while; a refusal ends "Climate on" instead of leaving it
     * counting down for a climate that never started.
     */
    private fun checkPreheatLater(vin: String, correlationId: String) {
        val started = current.lastPreheatStart
        scope.launch {
            val result = client.waitForResult(vin, correlationId, 300.seconds)
            log("ROPRECOND late → $result")
            if (result != OperationResult.FAILED || started == null || current.lastPreheatStart != started) return@launch
            setLastPreheat(null)
            val state = current.commandState
            if (state is CommandState.Done && state.command == RemoteCommand.PRECONDITION_ON && state.result == OperationResult.UNKNOWN) {
                update { it.copy(commandState = CommandState.Done(RemoteCommand.PRECONDITION_ON, OperationResult.FAILED, now())) }
            }
        }
    }

    private fun recordAccepted(command: RemoteCommand) {
        when (command) {
            RemoteCommand.PRECONDITION_ON -> setLastPreheat(now())
            RemoteCommand.PRECONDITION_OFF -> setLastPreheat(null)
            else -> Unit
        }
    }

    /** Reads back what a confirmed command changed, so the screen shows the car's new state. */
    private suspend fun followUp(command: RemoteCommand) {
        fun status(change: (VehicleStatus) -> VehicleStatus) = update { s -> s.copy(status = s.status?.let(change)) }
        when (command) {
            // Central locking takes the boot with it.
            RemoteCommand.LOCK -> {
                status { it.copy(isLocked = true, isTrunkLocked = true) }
                update { it.copy(lockSetAt = now()) }
                setLocks(doors = true, boot = true)
            }
            RemoteCommand.TRUNK_LOCK, RemoteCommand.LIFTGATE_LOCK -> {
                status { it.copy(isTrunkLocked = true) }
                setLocks(boot = true)
            }
            RemoteCommand.TRUNK_UNLOCK, RemoteCommand.LIFTGATE_UNLOCK -> {
                status { it.copy(isTrunkLocked = false) }
                setLocks(boot = false)
            }
            RemoteCommand.UNLOCK -> {
                status { it.copy(isLocked = false) }
                update { it.copy(lockSetAt = now()) }
                setLocks(doors = false)
            }
            RemoteCommand.LOCATE -> loadLocation()
            RemoteCommand.DEEP_REFRESH, RemoteCommand.CHARGE_NOW -> refreshStatus()
            else -> Unit
        }
    }

    private fun setLastPreheat(at: Instant?) {
        update { it.copy(lastPreheatStart = at) }
        if (demo == null) settings.putString(Keys.LAST_PREHEAT, at?.toEpochMilli()?.toString())
    }

    // MARK: Schedules

    private fun savedSchedules(): List<PreheatSchedule> = settings.getString(Keys.SCHEDULES)
        ?.let { runCatching { json.decodeFromString(ListSerializer(PreheatSchedule.serializer()), it) }.getOrNull() }
        ?: emptyList()

    internal fun setSchedules(schedules: List<PreheatSchedule>) {
        update { it.copy(schedules = schedules) }
        // The sample car's schedules are pretend: nothing saved, nothing scheduled.
        if (demo != null) return
        settings.putString(Keys.SCHEDULES, json.encodeToString(ListSerializer(PreheatSchedule.serializer()), schedules))
        rescheduleReminders()
    }

    private fun setSchedulesInCar(ids: Set<UUID>) {
        if (ids == current.schedulesInCar) return
        update { it.copy(schedulesInCar = ids) }
        rescheduleReminders()
    }

    /** Tells the alarms which schedules are Klar's to start: on, and not kept by the car. */
    private fun rescheduleReminders() {
        val r = reminders ?: return
        r.reschedule(if (demo != null || !current.hasAccount) emptyList() else current.reminderSchedules)
    }

    /**
     * Adds or changes a schedule at once, then writes the car's timers in the background (closing
     * the sheet doesn't stop the write); the returned job is that write.
     */
    fun saveSchedule(schedule: PreheatSchedule): Job {
        val list = current.schedules
        val index = list.indexOfFirst { it.id == schedule.id }
        setSchedules(if (index >= 0) list.toMutableList().also { it[index] = schedule } else list + schedule)
        return scope.launch { syncCarTimers() }
    }

    fun deleteSchedule(id: UUID): Job {
        setSchedules(current.schedules.filter { it.id != id })
        return scope.launch { syncCarTimers() }
    }

    /** One-offs that have run are done; they leave the list (and the car, at the next sync). */
    fun dropPassedOneOffs(): Boolean {
        val time = now()
        val kept = current.schedules.filterNot { it.hasPassed(time) }
        if (kept.size == current.schedules.size) return false
        setSchedules(kept)
        return true
    }

    private var carTimersCheckedAt: Instant? = null

    /**
     * On opening the app: clears one-offs that have run and checks the car's timers now and then,
     * so a slot changed in the car (or a one-off the car has used) is put right. A slot Klar has
     * handed back but the car still shows on is checked every time.
     */
    suspend fun syncCarTimersIfDue() {
        val dropped = dropPassedOneOffs()
        val vin = current.selectedVin
        val releasing = vin != null && ownedSlots(vin).minus(slotMapping(vin).values.toSet()).isNotEmpty()
        val last = carTimersCheckedAt
        if (!dropped && !releasing && last != null && java.time.Duration.between(last, now()).seconds <= 3600) return
        syncCarTimers()
    }

    private fun slotMapping(vin: String?): Map<UUID, Int> {
        val text = vin?.let { settings.getString("carTimerSlots.$it") } ?: return emptyMap()
        val stored = runCatching { json.decodeFromString(MapSerializer(String.serializer(), Int.serializer()), text) }.getOrNull() ?: return emptyMap()
        return stored.mapNotNull { (key, slot) -> runCatching { UUID.fromString(key) }.getOrNull()?.let { it to slot } }.toMap()
    }

    private fun setSlotMapping(vin: String, mapping: Map<UUID, Int>) {
        val stored = mapping.mapKeys { it.key.toString().uppercase(Locale.ROOT) }
        settings.putString("carTimerSlots.$vin", json.encodeToString(MapSerializer(String.serializer(), Int.serializer()), stored))
    }

    /**
     * Every slot Klar has written to and not yet seen off again: the slots holding its schedules,
     * plus any it has handed back that the car still reports on. Klar keeps clearing those until
     * the car shows them off, so a clear the car missed can't leave a timer running.
     */
    private fun ownedSlots(vin: String): Set<Int> {
        val text = settings.getString("carTimerOwned.$vin") ?: return slotMapping(vin).values.toSet()
        return runCatching { json.decodeFromString(ListSerializer(Int.serializer()), text).toSet() }.getOrNull() ?: slotMapping(vin).values.toSet()
    }

    private fun setOwnedSlots(vin: String, slots: Set<Int>) {
        settings.putString("carTimerOwned.$vin", json.encodeToString(ListSerializer(Int.serializer()), slots.sorted()))
    }

    private var syncJob: Deferred<Unit>? = null
    private var syncAgain = false
    private val slotsToTurnOff = mutableSetOf<Int>()

    /**
     * Writes the switched-on schedules into the car's own timers, which run on the car's clock
     * with the phone off. Klar uses slots that are off or already its own, never a timer the owner
     * set in the car; schedules that don't fit, or a car without timers, are Klar's to start.
     *
     * One sync runs at a time. Changes made while one runs are written by one more pass
     * afterwards, so the car always ends up with the latest list.
     */
    suspend fun syncCarTimers() {
        syncJob?.takeIf { it.isActive }?.let {
            syncAgain = true
            it.await()
            return
        }
        val job = scope.async {
            do {
                syncAgain = false
                syncCarTimersOnce()
            } while (syncAgain)
        }
        syncJob = job
        job.await()
    }

    /** Switches off one of the car's timers that isn't one of Klar's schedules. */
    fun turnOffCarTimer(slot: Int): Job {
        slotsToTurnOff += slot
        update { s -> s.copy(otherCarTimers = s.otherCarTimers.filter { it.slot != slot }) }
        return scope.launch { syncCarTimers() }
    }

    private suspend fun syncCarTimersOnce() {
        demo?.let { options ->
            update { s ->
                s.copy(
                    schedulesInCar = s.schedules.filter { it.isEnabled }.map { it.id }.toSet(),
                    otherCarTimers = if (options.otherTimer) {
                        listOf(CarTimerSlot.Info(2, KlarText.strings.climateReadyBy("09:30"), KlarText.strings.everyDay)).filter { it.slot !in slotsToTurnOff }
                    } else emptyList(),
                    carTimerSync = CarTimerSync.Saved,
                )
            }
            return
        }
        val vin = current.selectedVin
        if (!current.hasAccount || vin == null) return
        dropPassedOneOffs()
        carTimersCheckedAt = now()
        update { it.copy(carTimerSync = CarTimerSync.Saving) }
        client.setAccount(account)
        val raw = try {
            client.rawStatus(vin)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // The car's timers are as Klar last left them; only the save is in doubt.
            setSchedulesInCar(slotMapping(vin).keys)
            update { it.copy(carTimerSync = CarTimerSync.Failed(e.message ?: e.toString())) }
            return
        }
        @Suppress("UNCHECKED_CAST")
        val evInfo = ((raw["status"] as? Map<String, Any?>)?.get("evInfo")) as? Map<String, Any?>
        val service = ScheduleService.of(current.vehicle?.services ?: emptyList(), evInfo)
        @Suppress("UNCHECKED_CAST")
        val slots = service?.let { (evInfo?.get(it.field) as? List<*>)?.filterIsInstance<Map<String, Any?>>() } ?: emptyList()
        if (service == null || service.version == "v1" || slots.isEmpty()) {
            settings.putBoolean("carKeepsTimers.$vin", false)
            update { it.copy(carKeepsTimers = false, carTimerSync = CarTimerSync.Unsupported) }
            setSchedulesInCar(emptySet())
            return
        }
        settings.putBoolean("carKeepsTimers.$vin", true)
        update { it.copy(carKeepsTimers = true) }

        val turningOff = slotsToTurnOff.toSet()
        val plan = CarTimerSlot.plan(slots, current.schedules.filter { it.isEnabled }, slotMapping(vin), ownedSlots(vin) + turningOff)
        fun others(owned: Set<Int>) = plan.slots.indices.filter { it !in owned }.mapNotNull { CarTimerSlot.info(plan.slots[it], it) }

        if (plan.slots.size == slots.size && plan.slots.indices.all { CarTimerSlot.same(plan.slots[it], slots[it]) }) {
            setSlotMapping(vin, plan.mapping)
            setOwnedSlots(vin, plan.mapping.values.toSet())
            slotsToTurnOff -= turningOff
            update { it.copy(otherCarTimers = others(plan.mapping.values.toSet()), carTimerSync = CarTimerSync.Saved) }
            setSchedulesInCar(plan.mapping.keys)
            return
        }
        try {
            val id = client.setCarSchedules(vin, service, plan.slots)
            val result = client.waitForResult(vin, id)
            log("timers → $result")
            if (result == OperationResult.FAILED) {
                setSchedulesInCar(emptySet())
                update { it.copy(carTimerSync = CarTimerSync.Failed(texts.carDidntTakeTimers)) }
            } else {
                // No answer yet is usually a sleeping car that takes it later. Slots handed back
                // stay Klar's until the car reports them off, so a missed clear is sent again.
                val owned = plan.mapping.values.toSet() + plan.releasing
                setSlotMapping(vin, plan.mapping)
                setOwnedSlots(vin, owned)
                slotsToTurnOff -= turningOff
                update { it.copy(otherCarTimers = others(owned), carTimerSync = CarTimerSync.Saved) }
                setSchedulesInCar(plan.mapping.keys)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            setSchedulesInCar(emptySet())
            update { it.copy(carTimerSync = CarTimerSync.Failed(e.message ?: e.toString())) }
        }
    }

    /**
     * Fired by an alarm or a "Start now" tap for one schedule: honours its "only when plugged in".
     * Only for a schedule that still exists and is on: an alarm left over from one deleted or
     * switched off must not start the car.
     */
    suspend fun scheduledPreheat(scheduleId: UUID?): ScheduledOutcome {
        val schedule = current.schedules.firstOrNull { it.id == scheduleId && it.isEnabled } ?: return ScheduledOutcome.NOT_FOUND
        if (schedule.onlyWhenPluggedIn) {
            refreshStatus()
            if (current.status?.isPluggedIn == false) return ScheduledOutcome.NOT_PLUGGED_IN
        }
        return if (startPreheat(waitForCar = false) is CommandState.Done) ScheduledOutcome.SENT else ScheduledOutcome.FAILED
    }
}
