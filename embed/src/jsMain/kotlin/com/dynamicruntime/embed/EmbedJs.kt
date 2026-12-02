package com.dynamicruntime.embed

import com.dynamicruntime.webapp.ApiError

/**
 * The boundary between the embed's Kotlin and a site's JavaScript (issue #1977). A site's code passes and receives
 * plain JavaScript only -- objects, arrays, strings, numbers, booleans, and `null` -- never a Kotlin collection, and
 * never a `Long`, which would arrive as a BigInt. Pure, so it is tested under Node.
 */
object EmbedJs {
    /** [value] as plain JavaScript: a map as an object, a list as an array, a `Long` as a number, anything else as it is. */
    fun toPlain(value: Any?): dynamic = when (value) {
        null -> null
        is Map<*, *> -> {
            val obj: dynamic = js("({})")
            for ((k, v) in value) obj[k.toString()] = toPlain(v)
            obj
        }
        is Collection<*> -> value.map { toPlain(it) }.toTypedArray()
        is Array<*> -> value.map { toPlain(it) }.toTypedArray()
        is Long -> value.toDouble()
        else -> value
    }

    /**
     * Plain JavaScript as Kotlin: an object as a map, an array as a list, and anything else as it is, `undefined` as
     * null. What a site's code passes the embed's calls.
     */
    fun fromPlain(value: dynamic): Any? {
        if (value == null || value == undefined) return null
        if (js("Array.isArray(value)") as Boolean) {
            val array = value.unsafeCast<Array<dynamic>>()
            return array.map { fromPlain(it) }
        }
        if (jsTypeOf(value) == "object") {
            val keys = js("Object.keys(value)").unsafeCast<Array<String>>()
            return keys.associateWith { fromPlain(value[it]) }
        }
        return value
    }

    /** [value]'s object as a map, or empty when it is not an object: a call's options, which a site may leave out. */
    fun optionsOf(value: dynamic): Map<String, Any?> {
        @Suppress("UNCHECKED_CAST")
        return fromPlain(value) as? Map<String, Any?> ?: emptyMap()
    }

    /**
     * What a failed call rejects with: a JavaScript `Error` whose `message` is what to show, and, for a refusal the
     * backend answered, its HTTP `status`, its `errorCode`, and its `traceId`, so a site can tell a wrong code from a
     * dropped connection and quote the trace when it asks for help.
     */
    fun errorOf(e: Throwable): dynamic {
        val error: dynamic = js("new Error()")
        error.message = e.message ?: "The request failed."
        if (e is ApiError) {
            e.status?.let { error.status = it }
            e.errorCode?.let { error.errorCode = it }
            e.traceId?.let { error.traceId = it }
        }
        return error
    }
}
