package io.prismy.core.music.innertube

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive

internal fun JsonObject.string(name: String): String? =
    (this[name] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }

internal fun JsonObject.obj(name: String): JsonObject? = this[name] as? JsonObject

internal fun JsonObject.array(name: String): JsonArray? = this[name] as? JsonArray

internal fun JsonElement.asObjectOrNull(): JsonObject? = this as? JsonObject

internal fun JsonElement.asArrayOrNull(): JsonArray? = this as? JsonArray

internal fun JsonObject.intOrNull(name: String): Int? =
    string(name)?.toIntOrNull() ?: (this[name] as? JsonPrimitive)?.contentOrNull?.toIntOrNull()

internal fun JsonObject.longOrNull(name: String): Long? =
    string(name)?.toLongOrNull() ?: (this[name] as? JsonPrimitive)?.contentOrNull?.toLongOrNull()

/** Recursively collects every object stored under [key] anywhere in the tree. */
internal fun JsonElement.collectNamedObjects(key: String): List<JsonObject> {
    val result = mutableListOf<JsonObject>()
    fun visit(element: JsonElement) {
        when (element) {
            is JsonObject -> element.forEach { (name, value) ->
                if (name == key) (value as? JsonObject)?.let(result::add)
                visit(value)
            }
            is JsonArray -> element.forEach(::visit)
            else -> Unit
        }
    }
    visit(this)
    return result
}

internal fun JsonObject.runsText(): String =
    array("runs")
        ?.mapNotNull { run -> (run as? JsonObject)?.string("text") }
        ?.joinToString("")
        .orEmpty()
