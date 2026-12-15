package dk.koster.klar.core

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.time.Instant
import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList

/**
 * The client against a fake backend: no real server is ever called. Every request is recorded;
 * `route` answers by URL.
 */
private class FakeBackend(val route: suspend FakeBackend.(HttpRequest) -> HttpResponse) : HttpSessionFactory {
    val requests = CopyOnWriteArrayList<HttpRequest>()
    var sessionsMade = 0

    override fun newSession(): HttpSession {
        sessionsMade++
        return object : HttpSession {
            override suspend fun execute(request: HttpRequest): HttpResponse {
                requests += request
                return route(request)
            }

            override fun close() {}
        }
    }

    fun count(fragment: String) = requests.count { fragment in it.url }
}

private val now: Instant = Instant.parse("2026-12-15T10:00:00Z")
private val account = UconnectAccount("owner@example.com", "test-password", "1234")

private fun ok(json: String) = HttpResponse(200, json)

/** The five sign-in steps, answering as Gigya, the token service and Cognito do. */
private fun login(request: HttpRequest): HttpResponse? = when {
    "accounts.webSdkBootstrap" in request.url -> ok("""{"statusCode":200}""")
    "accounts.login" in request.url -> ok("""{"statusCode":"200","UID":"uid1","sessionInfo":{"login_token":"lt"},"profile":{"firstName":"Mikkel"}}""")
    "accounts.getJWT" in request.url -> ok("""{"statusCode":200,"id_token":"jwt"}""")
    "cognito/identity/token" in request.url -> ok("""{"Token":"tok","IdentityId":"eu-west-1:id"}""")
    "cognito-identity." in request.url -> ok("""{"Credentials":{"AccessKeyId":"AK","SecretKey":"SK","SessionToken":"ST","Expiration":${now.epochSecond + 3600}}}""")
    else -> null
}

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class UconnectClientTest {
    private fun client(backend: FakeBackend) = UconnectClient(sessions = backend, clock = { now }).apply { setAccount(account) }

    @Test
    fun signsInAndReadsTheVehicleList() = runBlocking {
        val backend = FakeBackend { r ->
            login(r) ?: if ("/v4/accounts/uid1/vehicles" in r.url) ok(
                """{"vehicles":[{"vin":"VIN1","nickname":"Lille","modelDescription":"500e","vehicleImageURL":"https://img/1.png",
                    "services":[{"service":"ROPRECOND","vehicleCapable":true,"serviceEnabled":true},
                                {"service":"RDL","vehicleCapable":true,"serviceEnabled":false},
                                {"service":"VF","vehicleCapable":false,"serviceEnabled":true}]},
                   {"nickname":"no vin"}]}""",
            ) else HttpResponse(404, "")
        }
        val client = client(backend)
        val vehicles = client.vehicles()
        assertEquals(listOf(Vehicle("VIN1", "Lille", "500e", listOf("ROPRECOND"), listOf("RDL"), "https://img/1.png")), vehicles)
        assertEquals("Mikkel", client.ownerFirstName)

        // Gigya gets its parameters in the query, encoded; the caller's win over the defaults.
        val loginRequest = backend.requests.first { "accounts.login" in it.url }
        assertEquals("POST", loginRequest.method)
        assertTrue(loginRequest.url, loginRequest.url.startsWith("https://loginmyuconnect.fiat.com/accounts.login?"))
        assertTrue(loginRequest.url.contains("loginID=owner%40example.com"))
        assertTrue(loginRequest.url.contains("include=profile%2Cdata%2Cemails%2Csubscriptions%2Cpreferences"))
        assertTrue(loginRequest.url.contains("APIKey=3_mOx_J2dRgjXYCdyhchv3b5lhi54eBcdCTX4BI8MORqmZCoQWhA0mV2PTlptLGUQI"))
        assertEquals(UconnectClient.USER_AGENT, loginRequest.header("User-Agent"))

        // The token exchange carries the client headers and is not signed.
        val token = backend.requests.first { "cognito/identity/token" in it.url }
        assertEquals("""{"gigya_token":"jwt"}""", token.bodyText)
        assertEquals("2wGyL6PHec9o1UeLPYpoYa1SkEWqeBur9bLsi24i", token.header("x-api-key"))
        assertNull(token.header("Authorization"))

        val cognito = backend.requests.first { "cognito-identity.eu-west-1.amazonaws.com" in it.url }
        assertEquals("AWSCognitoIdentityService.GetCredentialsForIdentity", cognito.header("X-Amz-Target"))
        assertEquals("application/x-amz-json-1.1", cognito.header("content-type"))

        // The vehicle list: sorted, encoded query; client headers; signed.
        val list = backend.requests.last()
        assertEquals("https://channels.sdpr-01.fcagcv.com/v4/accounts/uid1/vehicles?brand=FIAT&sdp=ALL&stage=ALL", list.url)
        assertEquals("CWP", list.header("x-clientapp-name"))
        assertEquals("de_de", list.header("locale"))
        assertEquals("web", list.header("x-originator-type"))
        assertEquals(16, list.header("clientrequestid")!!.length)
        assertEquals("ST", list.header("x-amz-security-token"))
        assertTrue(list.header("Authorization")!!.startsWith("AWS4-HMAC-SHA256 Credential=AK/20261215/eu-west-1/execute-api/aws4_request, "))

        // Signed in once; the next call reuses it.
        client.vehicles()
        assertEquals(1, backend.count("accounts.login"))
    }

    @Test
    fun wrongPasswordIsALoginError() = runBlocking {
        val backend = FakeBackend { r ->
            if ("accounts.login" in r.url) ok("""{"statusCode":403,"errorDetails":"invalid loginID or password"}""")
            else login(r) ?: HttpResponse(500, "")
        }
        try {
            client(backend).vehicles()
            fail()
        } catch (e: UconnectException.LoginFailed) {
            assertEquals("login: invalid loginID or password", e.reason)
            assertEquals(EnglishStrings.wrongEmailOrPassword, e.message)
        }
    }

    @Test
    fun noAccountNoSignIn() = runBlocking {
        val backend = FakeBackend { HttpResponse(500, "") }
        try {
            UconnectClient(sessions = backend, clock = { now }).vehicles()
            fail()
        } catch (e: UconnectException.MissingAccount) {
            assertTrue(backend.requests.isEmpty())
        }
    }

    @Test
    fun callersAtLaunchShareOneSignIn() = runBlocking {
        val gate = CompletableDeferred<Unit>()
        val backend = FakeBackend { r ->
            if ("accounts.webSdkBootstrap" in r.url) gate.await()
            login(r) ?: ok("""{"vehicles":[]}""")
        }
        val client = client(backend)
        val calls = List(3) { async { client.vehicles() } }
        kotlinx.coroutines.delay(100)
        gate.complete(Unit)
        calls.awaitAll()
        assertEquals(1, backend.count("accounts.login"))
        assertEquals(3, backend.count("/vehicles"))
    }

    @Test
    fun statusAddsTheLocksAndSurvivesTheirFailure() = runBlocking {
        var remoteFails = false
        val backend = FakeBackend { r ->
            login(r) ?: when {
                r.url.endsWith("/v3/accounts/uid1/vehicles/VIN1/status/") -> ok("""{"evInfo":{"battery":{"stateOfCharge":80}}}""")
                r.url.endsWith("/remote/status") ->
                    if (remoteFails) HttpResponse(500, "down") else ok("""{"doors":{"driver":{"status":"LOCKED"}},"liftgate":{"status":"LOCKED"}}""")
                else -> HttpResponse(404, "")
            }
        }
        val client = client(backend)
        val status = client.status("VIN1")
        assertEquals(80.0, status.stateOfCharge!!, 0.0)
        assertEquals(true, status.isLocked)
        assertEquals(true, status.isTrunkLocked)
        assertEquals(now, status.updatedAt)

        remoteFails = true
        val again = client.status("VIN1")
        assertNull(again.isLocked)
        assertEquals(80.0, again.stateOfCharge!!, 0.0)
    }

    @Test
    fun forbiddenDropsTheCredentialsSoTheNextCallSignsInAgain() = runBlocking {
        var forbid = true
        val backend = FakeBackend { r ->
            login(r) ?: if (forbid) HttpResponse(403, "INVALID_TOKEN").also { forbid = false } else ok("""{"vehicles":[]}""")
        }
        val client = client(backend)
        try {
            client.vehicles()
            fail()
        } catch (e: UconnectException.RequestFailed) {
            assertEquals(403, e.code)
            assertEquals("INVALID_TOKEN", e.body)
        }
        client.vehicles()
        assertEquals(2, backend.count("accounts.login"))
    }

    @Test
    fun commandsSendThePinTokenAndFallBackOn403() = runBlocking {
        val backend = FakeBackend { r ->
            login(r) ?: when {
                r.url == "https://mfa.fcl-01.fcagcv.com/v1/accounts/uid1/ignite/pin/authenticate" -> ok("""{"token":"pintoken"}""")
                r.url.endsWith("/v1/accounts/uid1/vehicles/VIN1/ev/chargenow") -> HttpResponse(403, "{}")
                r.url.endsWith("/v4/accounts/uid1/vehicles/VIN1/ev/chargenow") -> ok("""{"responseStatus":"pending","correlationId":"c-1"}""")
                else -> HttpResponse(404, "")
            }
        }
        val client = client(backend)
        assertEquals("c-1", client.send(RemoteCommand.CHARGE_NOW, "VIN1"))

        val pin = backend.requests.first { "ignite/pin/authenticate" in it.url }
        assertEquals("JWRYW7IYhW9v0RqDghQSx4UcRYRILNmc8zAuh5ys", pin.header("x-api-key"))
        assertEquals("""{"pin":"${Base64.getEncoder().encodeToString("1234".toByteArray())}"}""", pin.bodyText)
        assertTrue(pin.header("Authorization") != null)

        val retry = backend.requests.last()
        assertEquals("""{"command":"START_CHARGE","pinAuth":"pintoken"}""", retry.bodyText)
        assertEquals("the 403 dropped the credentials: signed in again before the retry", 2, backend.count("accounts.login"))
    }

    @Test
    fun aCommandThatIsNotPendingIsRejected() = runBlocking {
        val backend = FakeBackend { r ->
            login(r) ?: when {
                "pin/authenticate" in r.url -> ok("""{"token":"t"}""")
                else -> ok("""{"responseStatus":"failed","debugMsg":"no"}""")
            }
        }
        try {
            client(backend).send(RemoteCommand.LOCK, "VIN1")
            fail()
        } catch (e: UconnectException.CommandRejected) {
            assertEquals("no", e.reason)
        }
    }

    @Test
    fun aMissingPinTokenSaysSo() = runBlocking {
        val backend = FakeBackend { r -> login(r) ?: ok("{}") }
        try {
            client(backend).send(RemoteCommand.UNLOCK, "VIN1")
            fail()
        } catch (e: UconnectException.CommandRejected) {
            assertEquals(EnglishStrings.pinNotAccepted, e.reason)
        }
    }

    @Test
    fun waitsForTheResultThroughTheNotificationFeed() = runTest {
        var polls = 0
        val backend = FakeBackend { r ->
            login(r) ?: when {
                "/remote/c-9/status/" in r.url -> HttpResponse(404, "")
                "/notifications?limit=30" in r.url -> {
                    polls++
                    if (polls < 3) ok("""{"notifications":{"items":[]}}""")
                    else ok("""{"notifications":{"items":[{"correlationId":"c-9","notification":{"data":{"status":"SUCCESS"}}}]}}""")
                }
                else -> HttpResponse(404, "")
            }
        }
        val client = UconnectClient(
            sessions = backend, clock = { now }, timeSource = testScheduler.timeSource,
            loginContext = StandardTestDispatcher(testScheduler),
        ).apply { setAccount(account) }
        assertEquals(OperationResult.SUCCEEDED, client.waitForResult("VIN1", "c-9"))
        assertEquals(3, polls)
        assertEquals(9_000, testScheduler.currentTime)
    }

    @Test
    fun anUnreadableFeedItemIsAFailureAndSilenceIsUnknown() = runTest {
        var feed = """{"notifications":{"items":[{"correlationId":"c-1","notification":{"data":{"status":"PENDING"}}}]}}"""
        val backend = FakeBackend { r ->
            login(r) ?: when {
                "/remote/c-1/status/" in r.url -> ok("""{"status":"IN_PROGRESS"}""")
                "/notifications" in r.url -> ok(feed)
                else -> HttpResponse(404, "")
            }
        }
        val client = UconnectClient(
            sessions = backend, clock = { now }, timeSource = testScheduler.timeSource,
            loginContext = StandardTestDispatcher(testScheduler),
        ).apply { setAccount(account) }
        // Swift: an item found but unreadable as a result counts as failed... unless it reads as waiting:
        // "PENDING" parses to nil, and nil from the feed is `.failed`.
        assertEquals(OperationResult.FAILED, client.waitForResult("VIN1", "c-1"))

        feed = """{"notifications":{"items":[]}}"""
        assertEquals(OperationResult.UNKNOWN, client.waitForResult("VIN1", "c-1"))
        assertFalse(testScheduler.currentTime < 90_000)
    }

    @Test
    fun tripsTryTheNextShapeOnlyOn400() = runBlocking {
        val bodies = mutableListOf<String?>()
        val backend = FakeBackend { r ->
            login(r) ?: when {
                "get-trips" in r.url -> {
                    bodies += r.bodyText
                    if (bodies.size < 3) HttpResponse(400, "parameter missing") else ok("""{"trips":[]}""")
                }
                else -> HttpResponse(404, "")
            }
        }
        assertEquals(mapOf("trips" to emptyList<Any>()), client(backend).trips("VIN1"))
        assertEquals("{}", bodies[0])
        assertEquals("""{"vin":"VIN1"}""", bodies[1])
        assertEquals("""{"startTime":${now.toEpochMilli() - 30L * 86_400_000},"endTime":${now.toEpochMilli()}}""", bodies[2])
    }

    @Test
    fun tripsFallBackToTheLastTripAndReportThe400IfThatFailsToo() = runBlocking {
        val backend = FakeBackend { r ->
            login(r) ?: when {
                "get-trips" in r.url -> HttpResponse(400, "bad ${r.bodyText}")
                "get-last-trip" in r.url -> HttpResponse(500, "down")
                else -> HttpResponse(404, "")
            }
        }
        try {
            client(backend).trips("VIN1")
            fail()
        } catch (e: UconnectException.RequestFailed) {
            assertEquals(400, e.code)
            assertEquals("""bad {"fromDate":"2026-11-15T10:00:00Z","toDate":"2026-12-15T10:00:00Z"}""", e.body)
        }
    }

    @Test
    fun imageAndLocation() = runBlocking {
        val backend = FakeBackend { r ->
            login(r) ?: when {
                "/image/" in r.url -> ok("""{"x":[{"id":"VIN1","url":"https://cdn/car.png"}]}""")
                "/location/lastknown" in r.url -> ok("""{"latitude":"56.17","longitude":9.55,"timeStamp":1765790000000}""")
                else -> HttpResponse(404, "")
            }
        }
        val client = client(backend)
        assertEquals("https://cdn/car.png", client.imageURL("VIN1"))
        assertEquals(
            """{"imageURLs":[{"id":"VIN1","width":1200,"height":640,"resp":"png"}]}""",
            backend.requests.first { "/image/" in it.url }.bodyText,
        )
        assertEquals(56.17, client.location("VIN1").latitude, 0.0)
    }

    @Test
    fun resetSignInStartsAFreshSession() = runBlocking {
        val backend = FakeBackend { r -> login(r) ?: ok("""{"vehicles":[]}""") }
        val client = client(backend)
        client.vehicles()
        val before = backend.sessionsMade
        client.resetSignIn()
        client.vehicles()
        assertEquals(before + 1, backend.sessionsMade)
        assertEquals(2, backend.count("accounts.login"))
    }
}
