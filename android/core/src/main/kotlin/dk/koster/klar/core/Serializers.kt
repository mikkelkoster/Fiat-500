package dk.koster.klar.core

import kotlinx.serialization.KSerializer
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import java.time.Instant
import java.util.UUID

/** Seconds since 2001-01-01 UTC, the way Swift's JSONEncoder writes a `Date` by default. */
object SwiftDateSerializer : KSerializer<Instant> {
    /** 2001-01-01T00:00:00Z as Unix seconds. */
    const val REFERENCE_EPOCH = 978_307_200L

    override val descriptor: SerialDescriptor = PrimitiveSerialDescriptor("SwiftDate", PrimitiveKind.DOUBLE)

    override fun serialize(encoder: Encoder, value: Instant) {
        encoder.encodeDouble((value.epochSecond - REFERENCE_EPOCH) + value.nano / 1e9)
    }

    override fun deserialize(decoder: Decoder): Instant = fromReferenceSeconds(decoder.decodeDouble())

    fun fromReferenceSeconds(seconds: Double): Instant = instantOfSeconds(seconds + REFERENCE_EPOCH)
}

/** Swift encodes a UUID as its upper-case string. */
object UUIDSerializer : KSerializer<UUID> {
    override val descriptor: SerialDescriptor = PrimitiveSerialDescriptor("UUID", PrimitiveKind.STRING)
    override fun serialize(encoder: Encoder, value: UUID) = encoder.encodeString(value.toString().uppercase())
    override fun deserialize(decoder: Decoder): UUID = UUID.fromString(decoder.decodeString())
}

/** `Date(timeIntervalSince1970:)`, fractions kept. */
fun instantOfSeconds(seconds: Double): Instant {
    val whole = Math.floorDiv(Math.round(seconds * 1e9), 1_000_000_000L)
    val nanos = Math.round(seconds * 1e9) - whole * 1_000_000_000L
    return Instant.ofEpochSecond(whole, nanos)
}
