package com.dynamicruntime.common.gedra

import com.dynamicruntime.common.schema.SCT
import com.dynamicruntime.common.schema.SchTypeBuilder

/**
 * One JSON projection for a [GedraTrait] and a [ClientTraitUsage], shared by the config serializer
 * (`GedraConfigSerialize`) and the client-definition endpoints (`ClientEndpoints`) so each shape is written in
 * one place (issue #702). The map and the schema for it live side by side here, the way
 * [ClientDef.toInfo]/[ClientDef.defineInfoType] co-locate their pair -- so a field added to the map and to its
 * schema is one edit, and the two cannot drift.
 *
 * They are **extension functions in `base/common`**, not methods on the kernel types, on purpose: the field-name
 * constants ([CCT]) live in `base/common` while the types live in `base/kernel`, so the projection cannot sit on
 * the type without moving those constants across the module boundary. As extensions the call site still reads
 * `trait.toMetadataMap()`, and the constants stay where the config subsystem already keeps them.
 *
 * Scope: this is the **metadata** projection the endpoints and the serializer share, not the whole stored form.
 * The serializer adds a trait's config-only extras on top -- the description (read back from the generated entry
 * type) and the `dataSchema` body -- because those need the [GedraConfig] around the trait, which a projection
 * of the trait alone does not have. And the *computed* display value ([computeDisplayValues], keyed by [UF]) is
 * a different projection again -- a value off a row, not this rule -- and stays separate.
 */

/**
 * A trait's metadata as a wire map (issue #702): its id, the generated entry type, the gedra kinds it applies
 * to, and its write rule (issue #2065). Its key is no part of it (issue #1521): that is its data type's `g-primaryKey`,
 * read where the type is. The serializer layers its `description`/`dataSchema`/`stateClass` on top of this; the endpoint uses it as-is.
 */
fun GedraTrait.toMetadataMap(): Map<String, Any?> = buildMap {
    put(CCT.traitId, traitId)
    put(CCT.typeName, typeName)
    put(CCT.appliesTo, appliesTo.map { it.name })
    writeWhen?.let { put(CCT.writeWhen, it) }
    writeMessage?.let { put(CCT.writeMessage, it) }
}

/** The schema of [toMetadataMap] -- called inside a `type(...) { }` block by both surfaces that emit a trait. */
fun SchTypeBuilder.traitMetadataFields() {
    property(
        CCT.traitId, "The trait's id, unique within its client's view: its own and the global traits.",
        required = true,
    )
    property(CCT.typeName, "The fully qualified name of the entry type this trait generated.", required = true)
    property(CCT.appliesTo, "The gedra kinds an entry of this trait may be carried on.", required = true) {
        type = SCT.array
        items { options(GedraDataType.entries) }
    }
    writeRuleFields()
}

/** A trait's write rule (issue #2065), as a stored declaration and the trait's metadata both give it. */
fun SchTypeBuilder.writeRuleFields() {
    // Parse-checked, against the client's facts, by the write's trial.
    property(
        CCT.writeWhen,
        "When an entry of the trait may be added, changed, or removed: a cfact expression over the facts of the form and of the " +
            "workflows it is in, as they stood before the write. It holds for everyone, on every path, and a new form has no " +
            "facts. Absent, the trait may be written at any time.",
    )
    property(CCT.writeMessage, "What a person is told when `${CCT.writeWhen}` does not hold. Absent, a sentence naming the trait.")
}

/**
 * The schema of [toRuleMap] -- called inside a `type(...) { }` block; [includeDisplay] mirrors the map's. The map
 * itself is in `base/kernel`, beside [ClientTraitUsage], since the client page builds and reads it too (issue #1491).
 */
fun SchTypeBuilder.usageRuleFields(includeDisplay: Boolean = true) {
    property(CCT.traitId, "The trait whose value the column shows.", required = true)
    property(CCT.label, "The column header.", required = true)
    if (includeDisplay) {
        property(CCT.display, "The string-script expression evaluated against the trait's data for the value.", required = true)
    }
    property(CCT.kind, "How the value is read and compared, when the rule says; absent takes it from the field (issue #1508).") {
        options(UsageKind.entries)
    }
    property(CCT.substring, "Whether a string column also offers a contains search.", required = true) { type = SCT.boolean }
    property(CCT.presentation, "How the column's cell reads: a string script over the trait's data, with the column's value as `value`.")
    property(CCT.columnId, "The column's own name, when it is not the trait id (issue #1490).")
    property(CCT.width, "How much room the column wants, when not `normal` (issue #1855).") { options(ColumnWidth.entries) }
}
