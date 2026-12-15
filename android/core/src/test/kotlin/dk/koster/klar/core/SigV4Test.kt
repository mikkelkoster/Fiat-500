package dk.koster.klar.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

class SigV4Test {
    private fun vanilla(method: String) = SigV4.authorizationHeader(
        method = method,
        path = "/",
        query = "",
        headers = mapOf("host" to "example.amazonaws.com", "x-amz-date" to "20150830T123600Z"),
        payloadHash = SigV4.sha256Hex(ByteArray(0)),
        accessKeyId = "AKIDEXAMPLE",
        secretKey = "wJalrXUtnFEMI/K7MDENG+bPxRfiCYEXAMPLEKEY",
        region = "us-east-1",
        service = "service",
        amzDate = "20150830T123600Z",
        dateStamp = "20150830",
    )

    /** AWS SigV4 test suite, "get-vanilla". */
    @Test
    fun matchesAWSReferenceVector() {
        assertEquals(
            "AWS4-HMAC-SHA256 Credential=AKIDEXAMPLE/20150830/us-east-1/service/aws4_request, " +
                "SignedHeaders=host;x-amz-date, " +
                "Signature=5fa00fa31553b73ebf1942676e86291e8372ff2a2260956d9b8aae1d763fbf31",
            vanilla("GET"),
        )
    }

    /** AWS SigV4 test suite, "post-vanilla". */
    @Test
    fun matchesAWSPostVector() {
        assertTrue(vanilla("POST").endsWith("Signature=5da7c1a2acd57cee7505fc6676e4e544621c30862966e37dddb68e92efbe5d6b"))
    }

    @Test
    fun emptyPayloadHash() {
        assertEquals("e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855", SigV4.sha256Hex(ByteArray(0)))
    }

    @Test
    fun signKeepsTrailingSlashAndSignsSecurityToken() {
        val request = HttpRequest("GET", "https://channels.sdpr-01.fcagcv.com/v3/accounts/abc/vehicles/VIN/status/")
            .withHeader("Content-Type", "application/json")
            .withHeader("x-api-key", "KEY")
        val credentials = AWSCredentials("AK", "SK", "TOKEN", Instant.MAX)
        val signed = SigV4.sign(request, credentials, "eu-west-1")

        assertEquals("TOKEN", signed.header("x-amz-security-token"))
        val auth = signed.header("Authorization")!!
        assertTrue(auth, auth.contains("SignedHeaders=host;x-amz-content-sha256;x-amz-date;x-amz-security-token"))
        assertTrue(auth.contains("/eu-west-1/execute-api/aws4_request"))
    }

    @Test
    fun signsTheSortedQueryAndTheBody() {
        val date = Instant.parse("2026-12-15T10:00:00Z")
        val credentials = AWSCredentials("AK", "SK", "TOKEN", Instant.MAX)
        val body = """{"command":"RDL"}""".toByteArray()
        val signed = SigV4.sign(
            HttpRequest("POST", "https://channels.sdpr-01.fcagcv.com/v1/x?b=2&a=1", body = body),
            credentials, "eu-west-1", date = date,
        )
        assertEquals("20261215T100000Z", signed.header("x-amz-date"))
        assertEquals(SigV4.sha256Hex(body), signed.header("x-amz-content-sha256"))
        val expected = SigV4.authorizationHeader(
            "POST", "/v1/x", "a=1&b=2",
            mapOf(
                "host" to "channels.sdpr-01.fcagcv.com",
                "x-amz-content-sha256" to SigV4.sha256Hex(body),
                "x-amz-date" to "20261215T100000Z",
                "x-amz-security-token" to "TOKEN",
            ),
            SigV4.sha256Hex(body), "AK", "SK", "eu-west-1", "execute-api", "20261215T100000Z", "20261215",
        )
        assertEquals(expected, signed.header("authorization"))
    }
}
