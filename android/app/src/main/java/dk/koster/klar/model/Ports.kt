package dk.koster.klar.model

import dk.koster.klar.core.CarLocation
import dk.koster.klar.core.OperationResult
import dk.koster.klar.core.RemoteCommand
import dk.koster.klar.core.ScheduleService
import dk.koster.klar.core.UconnectAccount
import dk.koster.klar.core.UconnectClient
import dk.koster.klar.core.Vehicle
import dk.koster.klar.core.VehicleStatus
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

// What CarController needs from the outside world, as interfaces, so its logic runs in plain JVM
// tests against fakes: the brand's servers, the stored account, and the app's settings.

/** The parts of [UconnectClient] the app uses. */
interface CarClient {
    val ownerFirstName: String?
    fun setAccount(account: UconnectAccount?)
    fun resetSignIn()
    fun freshConnections()
    suspend fun vehicles(): List<Vehicle>
    suspend fun status(vin: String): VehicleStatus
    suspend fun location(vin: String): CarLocation
    suspend fun send(command: RemoteCommand, vin: String): String
    suspend fun waitForResult(vin: String, correlationId: String, timeout: Duration = 90.seconds): OperationResult
    /** Both status replies as Fiat sends them: the car's own timer slots are in `status.evInfo`. */
    suspend fun rawStatus(vin: String): Map<String, Any?> = throw UnsupportedOperationException("rawStatus")
    /** Writes all of the car's timer slots; returns the correlation id to wait on. */
    suspend fun setCarSchedules(vin: String, service: ScheduleService, slots: List<Map<String, Any?>>): String =
        throw UnsupportedOperationException("setCarSchedules")
    /** The eco-coaching trip list, as the brand sends it. */
    suspend fun trips(vin: String): Map<String, Any?> = throw UnsupportedOperationException("trips")
}

class UconnectCarClient(private val client: UconnectClient) : CarClient {
    override val ownerFirstName: String? get() = client.ownerFirstName
    override fun setAccount(account: UconnectAccount?) = client.setAccount(account)
    override fun resetSignIn() = client.resetSignIn()
    override fun freshConnections() = client.freshConnections()
    override suspend fun vehicles() = client.vehicles()
    override suspend fun status(vin: String) = client.status(vin)
    override suspend fun location(vin: String) = client.location(vin)
    override suspend fun send(command: RemoteCommand, vin: String) = client.send(command, vin)
    override suspend fun waitForResult(vin: String, correlationId: String, timeout: Duration) =
        client.waitForResult(vin, correlationId, timeout)
    override suspend fun rawStatus(vin: String) = client.rawStatus(vin)
    override suspend fun setCarSchedules(vin: String, service: ScheduleService, slots: List<Map<String, Any?>>) =
        client.setCarSchedules(vin, service, slots)
    override suspend fun trips(vin: String) = client.trips(vin)
}

/** The brand account (Keychain.swift's AccountStore): email, password, PIN, brand and region. */
interface AccountStore {
    suspend fun load(): UconnectAccount?
    suspend fun save(account: UconnectAccount)
    suspend fun delete()
}

/** UserDefaults: small settings that aren't secret. */
interface Settings {
    fun getString(key: String): String?
    fun putString(key: String, value: String?)
    fun getBoolean(key: String): Boolean? = getString(key)?.toBooleanStrictOrNull()
    fun putBoolean(key: String, value: Boolean?) = putString(key, value?.toString())
    fun getDouble(key: String): Double? = getString(key)?.toDoubleOrNull()
    fun putDouble(key: String, value: Double?) = putString(key, value?.toString())
    fun keys(): Set<String>
    fun remove(key: String) = putString(key, null)
}

class MemorySettings : Settings {
    private val map = java.util.concurrent.ConcurrentHashMap<String, String>()
    override fun getString(key: String): String? = map[key]
    override fun putString(key: String, value: String?) {
        if (value == null) map.remove(key) else map[key] = value
    }
    override fun keys(): Set<String> = map.keys.toSet()
}

class MemoryAccountStore(var account: UconnectAccount? = null) : AccountStore {
    override suspend fun load() = account
    override suspend fun save(account: UconnectAccount) { this.account = account }
    override suspend fun delete() { account = null }
}
