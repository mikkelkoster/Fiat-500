package dk.koster.klar.core

import java.net.URI
import java.security.MessageDigest
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

data class AWSCredentials(
    val accessKeyId: String,
    val secretKey: String,
    val sessionToken: String,
    val expiration: Instant,
)

/**
 * AWS Signature Version 4 for API Gateway (`execute-api`). Signs `host` and every
 * `x-amz-*` header, matching what the Uconnect backend accepts from the official apps.
 */
object SigV4 {
    fun sign(
        request: HttpRequest,
        credentials: AWSCredentials,
        region: String,
        service: String = "execute-api",
        date: Instant = Instant.now(),
    ): HttpRequest {
        val uri = runCatching { URI(request.url) }.getOrNull() ?: return request
        val host = uri.host ?: return request
        val (amzDate, dateStamp) = timestamps(date)
        val payloadHash = sha256Hex(request.body ?: ByteArray(0))

        var signed = request
            .withHeader("x-amz-date", amzDate)
            .withHeader("x-amz-security-token", credentials.sessionToken)
            .withHeader("x-amz-content-sha256", payloadHash)

        val headers = sortedMapOf("host" to host)
        for ((name, value) in signed.headers) {
            if (name.lowercase(Locale.ROOT).startsWith("x-amz-")) {
                headers[name.lowercase(Locale.ROOT)] = value.trim(' ', '\t')
            }
        }

        val path = uri.rawPath ?: "/"
        val authorization = authorizationHeader(
            method = request.method,
            path = path.ifEmpty { "/" },
            query = uri.rawQuery ?: "",
            headers = headers,
            payloadHash = payloadHash,
            accessKeyId = credentials.accessKeyId,
            secretKey = credentials.secretKey,
            region = region,
            service = service,
            amzDate = amzDate,
            dateStamp = dateStamp,
        )
        signed = signed.withHeader("Authorization", authorization)
        return signed
    }

    /** Pure signing step, separated out so it can be checked against AWS's published test vectors. */
    fun authorizationHeader(
        method: String,
        path: String,
        query: String,
        headers: Map<String, String>,
        payloadHash: String,
        accessKeyId: String,
        secretKey: String,
        region: String,
        service: String,
        amzDate: String,
        dateStamp: String,
    ): String {
        val canonicalQuery = query
            .split("&")
            .filter { it.isNotEmpty() }
            .sorted()
            .joinToString("&")
        val signedHeaderNames = headers.keys.sorted()
        val canonicalHeaders = signedHeaderNames.joinToString("") { "$it:${headers[it]}\n" }
        val signedHeaders = signedHeaderNames.joinToString(";")

        val canonicalRequest = listOf(method, path, canonicalQuery, canonicalHeaders, signedHeaders, payloadHash)
            .joinToString("\n")
        val scope = "$dateStamp/$region/$service/aws4_request"
        val stringToSign = listOf("AWS4-HMAC-SHA256", amzDate, scope, sha256Hex(canonicalRequest.toByteArray(Charsets.UTF_8)))
            .joinToString("\n")

        var key = "AWS4$secretKey".toByteArray(Charsets.UTF_8)
        for (part in listOf(dateStamp, region, service, "aws4_request")) {
            key = hmac(key, part)
        }
        val signature = hmac(key, stringToSign).toHex()

        return "AWS4-HMAC-SHA256 Credential=$accessKeyId/$scope, SignedHeaders=$signedHeaders, Signature=$signature"
    }

    fun sha256Hex(data: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(data).toHex()

    private fun hmac(key: ByteArray, message: String): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(key, "HmacSHA256"))
        return mac.doFinal(message.toByteArray(Charsets.UTF_8))
    }

    private val amzFormat = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'", Locale.US).withZone(ZoneOffset.UTC)

    private fun timestamps(date: Instant): Pair<String, String> {
        val amzDate = amzFormat.format(date)
        return amzDate to amzDate.take(8)
    }

    private fun ByteArray.toHex(): String = joinToString("") { "%02x".format(Locale.ROOT, it) }
}
