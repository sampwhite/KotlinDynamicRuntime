package com.dynamicruntime.common.user

import com.dynamicruntime.common.exception.KdrException
import com.dynamicruntime.common.util.analyzeTemplate
import com.dynamicruntime.common.util.evalTemplate
import com.dynamicruntime.common.util.toJsonMapOrEmpty

/**
 * The labels a user field requires (its `g-userLabels`, issue #1937), which may be **templates**: `region-${region}`,
 * where `region` is a field of the same trait entry, so who may be named follows the form's own data -- an adjuster of
 * the claim's region. A template's paths start at the trait entry's data, wherever in it the user field sits. A label
 * without a `${…}` block is a label as written.
 *
 * Resolved the same way on the backend, where a save and a step's assignment judge a user, and in a form, where the
 * picker asks for the candidates of what is being edited.
 *
 * Theme: #TPLPS.
 */
@Suppress("ConstPropertyName")
object UserFieldLabels {
    /**
     * The most label sets [expand] works out. Past it the labels are not checked: a template over several large
     * choices names more labels than a client would suggest one by one.
     */
    const val maxExpansions = 500

    /** Whether [label] is a template, holding a `${…}` block, rather than a label as written. */
    fun isTemplate(label: String): Boolean = $$"${" in label

    /** The fields of the trait entry [labels] read, by dotted path from its data: none when no label is a template. */
    fun paths(labels: List<String>): Set<String> =
        labels.filter(::isTemplate).flatMapTo(LinkedHashSet()) { label ->
            label.analyzeTemplate().paths.let { it.required + it.optional }
        }

    /**
     * [labels] resolved against [data], the trait entry's data: each template rendered, trimmed. Null when one cannot
     * be -- a field it reads is not filled in, or it renders blank -- since a label that cannot be worked out is one
     * nobody holds, so nobody may be named until it can.
     */
    fun resolve(labels: List<String>, data: Any?): List<String>? {
        if (labels.none(::isTemplate)) return labels
        val values = data.toJsonMapOrEmpty()
        return labels.map { label ->
            if (!isTemplate(label)) return@map label
            val rendered = try {
                label.evalTemplate(values)
            } catch (_: KdrException) {
                return null
            }
            rendered.trim().ifEmpty { return null }
        }.distinct()
    }

    /**
     * Every label [labels] can resolve to, given the values each path they read may take ([choices], by dotted path):
     * the boot's check of a templated label against the labels a client suggests. Null when some path read has no
     * closed list of values in [choices], or when the combinations number more than [maxExpansions] -- nothing then
     * says which labels the field can require. A combination a template cannot render with is skipped.
     */
    fun expand(labels: List<String>, choices: Map<String, List<String>>): Set<String>? {
        val combinations = combinations(paths(labels), choices) ?: return null
        return combinations.flatMapTo(LinkedHashSet()) { combination ->
            resolve(labels, nested(combination)).orEmpty()
        }
    }

    /**
     * Every label [labels] can resolve to, as [expand] works them out, each with the values of the paths it reads under
     * which the field requires it: `region-southwest` to `[{region: southwest}]`. A label as written is required
     * whatever the data, and has an empty list. What a client's Users page says of a templated label (issue #1937): a
     * holder may be assigned a step while the region is the Southwest. Null as [expand] is.
     */
    fun expandByLabel(labels: List<String>, choices: Map<String, List<String>>): Map<String, List<Map<String, String>>>? {
        val out = LinkedHashMap<String, MutableList<Map<String, String>>>()
        val always = labels.filterNot(::isTemplate).toSet()
        for (label in always) out[label] = mutableListOf()
        for (label in labels.filter(::isTemplate)) {
            for (combination in combinations(paths(listOf(label)), choices) ?: return null) {
                val resolved = resolve(listOf(label), nested(combination))?.firstOrNull() ?: continue
                val under = out.getOrPut(resolved) { mutableListOf() }
                if (resolved !in always && combination !in under) under.add(combination)
            }
        }
        return out
    }

    /** Each combination of the values [paths] may take ([choices]); null past [maxExpansions] or for a path with none. */
    private fun combinations(paths: Set<String>, choices: Map<String, List<String>>): List<Map<String, String>>? {
        if (paths.any { it !in choices }) return null
        var combinations: List<Map<String, String>> = listOf(emptyMap())
        for (path in paths) {
            val values = choices.getValue(path)
            if (combinations.size.toLong() * values.size > maxExpansions) return null
            combinations = combinations.flatMap { combination -> values.map { combination + (path to it) } }
        }
        return combinations
    }

    /** Dotted paths and their values as the nested data a template reads them from: `a.b` is `{a: {b: …}}`. */
    private fun nested(paths: Map<String, String>): Map<String, Any?> {
        val root = LinkedHashMap<String, Any?>()
        for ((path, value) in paths) {
            val segments = path.split('.')
            var at = root
            for (segment in segments.dropLast(1)) {
                @Suppress("UNCHECKED_CAST")
                at = at.getOrPut(segment) { LinkedHashMap<String, Any?>() } as LinkedHashMap<String, Any?>
            }
            at[segments.last()] = value
        }
        return root
    }
}
