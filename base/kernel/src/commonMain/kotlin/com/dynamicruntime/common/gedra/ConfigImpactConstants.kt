package com.dynamicruntime.common.gedra

/**
 * The names of a **publish impact report** (issue #935): what publishing one of a client's stored configurations
 * would do to the data the client already stores. The report is computed in `base:common` (`ConfigImpact`); the
 * names are here, in the kernel, so the web app reads a report -- from the report endpoint, or from a refused
 * publish's `extraData` -- by the names the backend writes it under.
 */
@Suppress("ConstPropertyName")
object IMP {
    // --- type names (in the config endpoints' namespaces) ---
    const val reportType = "ConfigImpactReport"
    const val findingType = "ConfigImpactFinding"
    const val configType = "ConfigImpactConfig"

    // --- the report's fields (each matches its value) ---
    /** The client whose data the report is about: always the configuration's owner, never a sandbox. */
    const val client = "client"

    /**
     * The stored configurations whose publishing is judged together (issue #1352), each a [name] and a [version]: a
     * group publish is judged as one change, so its report is one report.
     */
    const val configs = "configs"

    /** A configuration's name, in one of [configs]. */
    const val name = "name"

    /** The version of that configuration's latest revision, the one a publish would make live. */
    const val version = "version"

    /** How many stored rows were examined. */
    const val scanned = "scanned"

    /**
     * True when the client stores more rows than one report reads (`KDR_IMPACT_SCAN_LIMIT`): nothing was examined,
     * and a publish asks for acknowledgement all the same, since nothing says it is harmless.
     */
    const val tooLarge = "tooLarge"

    /** The findings, one per kind and subject; empty when publishing changes nothing stored data relies on. */
    const val findings = "findings"

    // --- a finding's fields ---
    /** Which [ImpactKind] this is, by name. */
    const val kind = "kind"

    /** The trait a trait finding is about. */
    const val traitId = "traitId"

    /** The workflow a workflow finding is about. */
    const val workflowId = "workflowId"

    /** The task a stranded-state finding is about. */
    const val taskId = "taskId"

    /** The field of the trait's data a finding is about (issue #1918), with `[]` for an element of a list. */
    const val field = "field"

    /** Why that field would no longer validate: a validation failure's code. */
    const val code = "code"

    /** How many rows the finding applies to. */
    const val count = "count"

    /** A few of those rows' gedra ids (at most [sampleLimit]), so an administrator can go and look. */
    const val sampleIds = "sampleIds"

    /** The most sample ids a finding carries. */
    const val sampleLimit = 5

    // --- the publish side ---
    /**
     * On a publish request: go ahead although the report finds something. Without it, a publish whose report is not
     * empty is refused, and the refusal carries the report.
     */
    const val acknowledgeImpact = "acknowledgeImpact"

    /** The `errorCode` of a publish refused over its impact; the report is under [report] in its `extraData`. */
    const val refusedCode = "publishImpact"

    /** The `extraData` key a refused publish carries its report under. */
    const val report = "impactReport"
}

/**
 * What a publish would do to a stored row (issue #935). Each finding counts rows that are fine under the
 * configuration the client runs now and would not be under the candidate -- a row that already has the problem is
 * not the publish's doing, and is not reported.
 */
@Suppress("EnumEntryName")
enum class ImpactKind {
    /** An entry's trait is one the client would no longer support: its entries stop being validated or offered. */
    traitGone,

    /**
     * An entry no longer validates against its trait: a field removed or narrowed, or a required one added. Other edits of
     * the form are still taken, since a write answers only for the problems it causes (issue #2139), but the value itself can
     * only be changed to one the trait accepts. The form reads as invalid only where the trait is one its core details workflow
     * saves, and from its next write, when its state is worked out again.
     */
    dataInvalid,

    /**
     * Forms of one owner that share a value a field made unique would let only one hold (issue #1851). They are kept as
     * they are; each is refused that value only once it has changed to another and back.
     */
    valuesShared,

    /**
     * A form created by, or taking part in, a workflow the client would no longer have -- one live now: deleting a
     * workflow already past its lifetime is a safe delete, and is not reported (issue #1354).
     */
    workflowGone,

    /** A form whose recorded state names a task its workflow -- live now -- would no longer define. */
    stateStranded,

    /**
     * A form engaged with a workflow whose time windows (issue #1121) would, now, stop it being calculated: out of its
     * relevancy, the form's state is kept as last calculated -- frozen, and read-only -- until relevancy reopens.
     */
    workflowFrozen,

    /**
     * A form engaged with a workflow whose time windows (issue #1121) would, now, put it outside its lifetime: the
     * workflow is as good as not configured, and nothing shows the form's part in it, though its data is kept.
     */
    workflowHidden,

    /**
     * A form engaged with a workflow whose visibility (issue #1384) would no longer include the form's owner: the
     * workflow is as good as not configured for them, and nothing shows them the form's part in it, though its progress
     * is kept and whoever still sees the workflow carries on.
     */
    workflowUnseen,

    /**
     * A form engaged with a workflow that would be bound to form types (issue #1905) the form is not of: the form would no
     * longer have the workflow, and nothing would show its part in it, though its progress is kept for when the form's
     * type is one of them again.
     */
    workflowNotForType,

    /**
     * An entry whose computed values (issue #1501) -- what its trait's `g-onWrite` functions store -- would come out
     * different under the candidate: the stored values change at the form's next write, or when its client's forms are
     * recalculated, whichever comes first.
     */
    valuesRecomputed,
}
