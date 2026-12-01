package com.dynamicruntime.embed

import com.dynamicruntime.common.schema.SchOpts
import com.dynamicruntime.common.schema.coerceAndValidate
import com.dynamicruntime.common.schema.parseSchemaTypes
import com.dynamicruntime.common.util.jsonMap
import kotlinx.browser.document
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.await
import kotlinx.coroutines.launch
import kotlin.js.Promise

/** The attribute that marks a form the embed attaches to (issue #1975). Its value names the schema to fetch. */
private const val formAttribute = "data-kdr-form"

@JsName("fetch")
private external fun browserFetch(input: String): Promise<dynamic>

/**
 * The embed's entry point (issue #1975). For now it reaches only what its first features will use, so that the
 * script's measured size is theirs: finding a marked form, fetching its schema with a suspending call (as the
 * webapp's HTTP layer, which the embed will share, does), parsing the schema, and validating the form's values with
 * `coerceAndValidate(..., forInput = true)`. The features themselves are issue #1977.
 */
fun main() {
    val form = document.querySelector("form[$formAttribute]") ?: return
    val schemaUrl = form.getAttribute(formAttribute) ?: return
    MainScope().launch {
        val response = browserFetch(schemaUrl).await()
        val defs = (response.text() as Promise<String>).await().jsonMap() ?: return@launch
        val type = parseSchemaTypes(defs).values.firstOrNull() ?: return@launch
        val result = coerceAndValidate(type, emptyMap<String, Any?>(), SchOpts(forInput = true))
        console.log("kdr embed: ${result.failures.size} problem(s) in an empty form")
    }
}
