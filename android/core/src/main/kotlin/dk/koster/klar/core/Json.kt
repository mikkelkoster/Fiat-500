package dk.koster.klar.core

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * Fiat's replies are undocumented and differ by car, so (like the Swift, which works on
 * `[String: Any]` from JSONSerialization) they are read as plain values: objects become
 * `Map<String, Any?>` (in reply order), arrays `List<Any?>`, numbers `Long` or `Double`,
 * plus `String`, `Boolean` and `null`.
 *
 * The casts below copy what Swift's `as?` does on JSONSerialization output, quirks included:
 * a JSON 0 or 1 reads as a Bool, a Bool reads as the number 1 or 0, and a list cast to a list of
 * objects fails if any item isn't one.
 */
object JsonValue {
    fun parse(text: String): Any? = fromElement(Json.parseToJsonElement(text))

    /** Parses a reply that must be a JSON object; anything else is null. */
    fun parseObject(text: String): Map<String, Any?>? = parse(text).asMap()

    fun stringify(value: Any?): String = toElement(value).toString()

    fun fromElement(element: JsonElement): Any? = when (element) {
        is JsonNull -> null
        is JsonObject -> LinkedHashMap<String, Any?>().apply { element.forEach { (k, v) -> put(k, fromElement(v)) } }
        is JsonArray -> element.map { fromElement(it) }
        is JsonPrimitive -> when {
            element.isString -> element.content
            element.content == "true" -> true
            element.content == "false" -> false
            else -> element.content.let { c ->
                if (c.any { it == '.' || it == 'e' || it == 'E' }) c.toDouble() else c.toLongOrNull() ?: c.toDouble()
            }
        }
    }

    fun toElement(value: Any?): JsonElement = when (value) {
        null -> JsonNull
        is JsonElement -> value
        is String -> JsonPrimitive(value)
        is Boolean -> JsonPrimitive(value)
        is Number -> JsonPrimitive(value)
        is Map<*, *> -> JsonObject(value.entries.associate { (k, v) -> k.toString() to toElement(v) })
        is Iterable<*> -> JsonArray(value.map { toElement(it) })
        is Array<*> -> JsonArray(value.map { toElement(it) })
        else -> throw IllegalArgumentException("Not a JSON value: ${value::class}")
    }
}

/** Swift `as? [String: Any]`. */
@Suppress("UNCHECKED_CAST")
fun Any?.asMap(): Map<String, Any?>? = this as? Map<String, Any?>

/** Swift `as? [[String: Any]]`: every item must be an object. */
@Suppress("UNCHECKED_CAST")
fun Any?.asMapList(): List<Map<String, Any?>>? =
    (this as? List<*>)?.takeIf { list -> list.all { it is Map<*, *> } } as List<Map<String, Any?>>?

/** Swift `as? [Any]`. */
fun Any?.asList(): List<Any?>? = this as? List<Any?>

/** Swift `as? String`. */
fun Any?.asString(): String? = this as? String

/** Swift `as? Bool` on a JSONSerialization value: true/false, or a number that is exactly 0 or 1. */
fun Any?.asBool(): Boolean? = when (this) {
    is Boolean -> this
    is Number -> when (this.toDouble()) { 0.0 -> false; 1.0 -> true; else -> null }
    else -> null
}

/** Swift `as? [String: Bool]`: every value must read as a Bool. */
fun Any?.asBoolMap(): Map<String, Boolean>? {
    val map = asMap() ?: return null
    val out = LinkedHashMap<String, Boolean>()
    for ((k, v) in map) out[k] = v.asBool() ?: return null
    return out
}

/**
 * A number, as Fiat sends them: JSON numbers or numeric strings. (NSNumber covers Bools too, so
 * true reads as 1, as in the Swift.)
 */
fun number(value: Any?): Double? = when (value) {
    is Boolean -> if (value) 1.0 else 0.0
    is Number -> value.toDouble()
    is String -> swiftDouble(value)
    else -> null
}

private val decimal = Regex("^[+-]?(\\d+\\.?\\d*|\\.\\d+)([eE][+-]?\\d+)?$")
private val hex = Regex("^[+-]?0[xX][0-9a-fA-F]+$")

/** Swift's `Double(String)`: no surrounding spaces, no Java-only suffixes like "1f". */
internal fun swiftDouble(text: String): Double? {
    if (decimal.matches(text)) return text.toDoubleOrNull()
    if (hex.matches(text)) return text.replace("0x", "").replace("0X", "").toLongOrNull(16)?.toDouble()
    return when (text.lowercase().removePrefix("+")) {
        "nan" -> Double.NaN
        "inf", "infinity" -> Double.POSITIVE_INFINITY
        "-inf", "-infinity" -> Double.NEGATIVE_INFINITY
        else -> null
    }
}

/** `NSObject.isEqual` on JSON values: numbers and Bools compare by value, collections deeply. */
fun jsonEquals(a: Any?, b: Any?): Boolean = when {
    a == null || b == null -> a == null && b == null
    (a is Number || a is Boolean) && (b is Number || b is Boolean) -> number(a) == number(b)
    a is Map<*, *> && b is Map<*, *> -> a.size == b.size && a.all { (k, v) -> b.containsKey(k) && jsonEquals(v, b[k]) }
    a is List<*> && b is List<*> -> a.size == b.size && a.indices.all { jsonEquals(a[it], b[it]) }
    else -> a == b
}
