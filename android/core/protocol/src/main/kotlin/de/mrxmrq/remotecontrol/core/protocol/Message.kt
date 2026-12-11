package de.mrxmrq.remotecontrol.core.protocol

import java.util.Base64
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/** A peer broke the protocol or answered with `core.error`. [code] is a `core.error` code. */
class ProtocolError(val code: String, message: String = code) : Exception(message)

/** One JSON message, see docs/PROTOCOL.md (Messages). */
data class Message(
    val type: String,
    val data: JsonObject = EMPTY,
    val id: Int? = null,
    val re: Int? = null
) {
    val namespace: String get() = type.substringBefore('.')

    /** The JSON payload of a frame, without the frame header. */
    fun toJson(): String = buildJsonObject {
        put("type", type)
        id?.let { put("id", it) }
        re?.let { put("re", it) }
        if (data.isNotEmpty()) put("data", data)
    }.toString()

    companion object {
        val EMPTY = JsonObject(emptyMap())

        fun fromJson(json: String): Message {
            val body = try {
                Json.parseToJsonElement(json).jsonObject
            } catch (e: IllegalArgumentException) {
                throw ProtocolError("invalid_message", "frame is not a JSON object")
            }
            val type = body.string("type")
            if (type == null ||
                '.' !in type
            ) {
                throw ProtocolError("invalid_message", "malformed type")
            }
            val data = body["data"] ?: EMPTY
            if (data !is JsonObject) throw ProtocolError("invalid_message", "data is not an object")
            return Message(type, data, body.int("id"), body.int("re"))
        }
    }
}

fun JsonObject.string(key: String): String? = primitive(key)?.takeIf { it.isString }?.content

fun JsonObject.int(key: String): Int? = primitive(key)?.takeUnless { it.isString }?.intOrNull

fun JsonObject.long(key: String): Long? = primitive(key)?.takeUnless { it.isString }?.longOrNull

fun JsonObject.boolean(key: String): Boolean? = primitive(key)?.takeUnless {
    it.isString
}?.booleanOrNull

/** Binary value in base64; null if missing, malformed or not [size] bytes long. */
fun JsonObject.bytes(key: String, size: Int? = null): ByteArray? {
    val text = string(key) ?: return null
    val bytes = try {
        Base64.getDecoder().decode(text)
    } catch (e: IllegalArgumentException) {
        return null
    }
    return bytes.takeIf { size == null || it.size == size }
}

private fun JsonObject.primitive(key: String): JsonPrimitive? = get(key) as? JsonPrimitive

/** Message data from key-value pairs. Byte arrays become base64, null values are left out. */
fun jsonData(vararg fields: Pair<String, Any?>): JsonObject = buildJsonObject {
    for ((key, value) in fields) {
        when (value) {
            null -> Unit
            is String -> put(key, value)
            is Number -> put(key, value)
            is Boolean -> put(key, value)
            is ByteArray -> put(key, Base64.getEncoder().encodeToString(value))
            is JsonElement -> put(key, value)
            else -> throw IllegalArgumentException("Unsupported value for $key")
        }
    }
}
