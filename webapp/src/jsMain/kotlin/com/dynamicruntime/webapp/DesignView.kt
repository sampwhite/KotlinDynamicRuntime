package com.dynamicruntime.webapp

import com.dynamicruntime.common.gedra.traitNameOf
import com.dynamicruntime.common.gedra.CCT
import com.dynamicruntime.common.gedra.COV
import com.dynamicruntime.common.gedra.DSV
import com.dynamicruntime.common.gedra.FTYPE
import com.dynamicruntime.common.gedra.IMP
import com.dynamicruntime.common.gedra.DesignOrigin
import com.dynamicruntime.common.gedra.GedraConfigOrigin
import com.dynamicruntime.common.gedra.workflow.WFD
import com.dynamicruntime.common.home.HFRAG
import com.dynamicruntime.common.schema.SCH
import com.dynamicruntime.common.schema.SCT
import com.dynamicruntime.common.schema.SL
import com.dynamicruntime.common.schema.SLLA
import com.dynamicruntime.common.schema.SchLayout
import com.dynamicruntime.common.schema.SchLayoutField
import com.dynamicruntime.common.schema.SchProperty
import com.dynamicruntime.common.schema.SchType
import com.dynamicruntime.common.schema.fieldsAListMustShow
import com.dynamicruntime.common.schema.isListOfEntries
import com.dynamicruntime.common.schema.fieldLabelOf
import com.dynamicruntime.common.util.humanizeFieldName
import com.dynamicruntime.common.util.toJsonListOfMaps
import com.dynamicruntime.common.util.toJsonListOfStrings
import com.dynamicruntime.common.util.toJsonMapOrEmpty
import com.dynamicruntime.common.util.toOptStr
import react.ChildrenBuilder
import react.createContext
import react.dom.html.ReactHTML.button
import react.useEffect
import react.useRef
import react.useState
import web.cssom.ClassName

/*
 * Design View, the webapp's half (issue #972): an administrator's mode that marks each part of a workflow form with
 * the definition it comes from, and opens any of them in a side inspector. Read-only.
 *
 * The page never works out where a definition came from. It asks for Design View with a request header, and the
 * backend -- which alone knows how configuration was merged -- answers with an address and an origin for every
 * type the page draws (the workflow view's `design` block). What the page does decide is its *own* rendering: which
 * fields it hid and why, since those decisions are made here (see `FieldHidden`).
 */

// --- the switch -------------------------------------------------------------------------------------------------

/**
 * Whether this browser session has Design View on. Kept in `sessionStorage` like the debug tags (see [Http]): a
 * mode for a working session, surviving a reload but not the browser. Read on every request, which then carries
 * the view header; the backend honors it only for a client administrator, so it is safe to send from anyone.
 */
private const val designViewStorageKey = "kdrDesignView"

fun designViewRequested(): Boolean = sessionStorageGet(designViewStorageKey) == DSV.design

fun setDesignViewRequested(on: Boolean) = sessionStorageSet(designViewStorageKey, if (on) DSV.design else "")

/**
 * Whether the workflow form offers Design View's switch (issue #1577): only to a caller the backend answers --
 * one who administers a client, their own or every one (`administersClient`, which is `isClientAdministrator`).
 * A `public` administrator, an editor, or an ordinary user would get a switch that does nothing. Pure, covered under
 * `jsNodeTest`.
 */
fun designSwitchOffered(facts: ShellFacts): Boolean = facts.reach.administersClient

/**
 * Turns Design View off for a caller who cannot have it (issue #1577), told on every read of the shell config. The
 * switch is drawn only for a client administrator, so a session that turned it on and then stopped being one --
 * switched to an editor or a `public` user, or had the role taken away -- would keep the flag, and send the view
 * header on every request, with no control left to clear it.
 */
fun dropDesignViewUnlessOffered(administersClient: Boolean) {
    if (!administersClient && designViewRequested()) setDesignViewRequested(false)
}

/**
 * Design View's switch (issues #972, #1577), drawn in the workflow form's header. It names the state and is the
 * control, as the app bar's chips do. [onToggle] is the page's, from [useDesignViewSwitch], which re-reads the view
 * in place, so what has been typed survives.
 */
fun ChildrenBuilder.designSwitch(onToggle: () -> Unit) {
    val designOn = designViewRequested()
    button {
        className = ClassName("bar-badge design-switch" + if (designOn) " on" else "")
        asDynamic()["aria-pressed"] = designOn
        title = if (designOn) {
            "Design view is on: this form shows what defines each part. Click to turn it off."
        } else {
            "Turn on Design view to see what defines each part of this form."
        }
        onClick = { onToggle() }
        +(if (designOn) "Design on" else "Design")
    }
}

/**
 * A workflow page's Design View switch (issues #972, #1577): the toggle its form's [designSwitch] calls, which flips
 * the session's flag and redraws this page alone -- not the app-wide refresh, which would re-read the shell too. The
 * view only carries Design View's block when it was fetched with the switch on, so each flip then runs [reread],
 * which fetches and swaps the view **in place** -- never through the page's loading state -- so a form keeps whatever
 * has been typed into it. It is skipped on the first render, where the page's own load already asked with the switch
 * as it stands. A re-read that gets no usable answer should leave the page as it was (see [designRereadValue]): the
 * switch is a lens, not something to fail a page over.
 */
fun useDesignViewSwitch(reread: suspend () -> Unit): () -> Unit {
    var designOn by useState { designViewRequested() }
    val applied = useRef(designOn)
    useEffect(designOn) {
        if (applied.current == designOn) return@useEffect
        applied.current = designOn
        reread()
    }
    return {
        val next = !designViewRequested()
        setDesignViewRequested(next)
        designOn = next
    }
}

/**
 * What the "Drawn for" choice offers (issue #1903), `label to value`: the form's own type first, as the empty value, then no
 * type, then every other type. [isEdit] is whether there is a form, rather than one about to be made.
 */
fun drawnFtypeChoices(design: WfDesign, isEdit: Boolean): List<Pair<String, String>> = buildList {
    val own = design.ownFtype
    val ownLabel = design.ftypes.firstOrNull { it.first == own }?.second ?: own ?: "no type"
    add((if (isEdit) "This form's type ($ownLabel)" else "A new form ($ownLabel)") to "")
    if (own != null) add("No type" to DSV.noFtype)
    design.ftypes.filter { it.first != own }.forEach { (id, label) -> add(label to id) }
}

/** What the page says while it is drawn for a type that is not the form's (issue #1903), or null when it is the form's. */
fun drawnFtypeNote(design: WfDesign?): String? {
    val drawn = design?.drawnFtype ?: return null
    val label = design.ftypes.firstOrNull { it.first == drawn }?.second
    return "Drawn " + (label?.let { "as a form of the type $it" } ?: "as a form with no type") + ", so nothing is saved from here."
}

/** A Design View re-read's view, or null -- the failure said on the console -- when the call got no usable answer. */
fun <T> ApiResult<T>.designRereadValue(): T? {
    failureOrNull()?.let { console.warn("$errorLogPrefix could not re-read the view for Design View: ${it.message}") }
    return valueOrNull()
}

// --- what the backend sends -------------------------------------------------------------------------------------

/**
 * A definition's address and where it was declared, as the backend's Design View block gives it: the config [slot]
 * and [key] that name the definition, the [path] within its entry where the addressed part sits, the [origin] (a
 * [DesignOrigin] name) and the [config] that declares it, and -- when the client's own configuration alters a shared
 * definition -- that alteration, [alteredBy] (issue #1013).
 */
class DesignAddress(
    val slot: String,
    val key: String,
    val path: String?,
    val origin: String,
    val config: String?,
    val alteredBy: DesignLayer? = null,
    /** Whether the client's stored entry is an overlay of its code's (issue #1670), holding only what it changed. */
    val changesCode: Boolean = false,
) {
    /** This address with [more] appended to its path -- a field inside the definition's body. */
    fun below(more: List<String>): DesignAddress = if (more.isEmpty()) this else {
        DesignAddress(slot, key, (listOfNotNull(path) + more).joinToString("."), origin, config, alteredBy, changesCode)
    }
}

/** One layer behind a definition (issue #1013): where it is held -- the [origin] (a [DesignOrigin] name) and [config]. */
class DesignLayer(val origin: String, val config: String?)

/** A workflow view's Design View block: the workflow's own address, and each carried type's by qualified name. */
class WfDesign(
    val workflow: DesignAddress?,
    val types: Map<String, DesignAddress>,
    /** Whether this caller may edit the workflow's copy here (issue #984); see `DSV.canEdit`. */
    val canEdit: Boolean = false,
    /** Why the copy cannot be edited here, when [canEdit] is false and the backend said why; see `DSV.editRefusal`. */
    val editRefusal: String? = null,
    /** The stamp of the definition the page was drawn from, sent back with an edit (issue #984). */
    val basedOn: String = "",
    /** The layout entries the workflow alters, by type name and then field (issue #984). */
    val layoutEdits: Map<String, Map<String, LayoutEdit>> = emptyMap(),
    /** The headings the workflow sets, by type name (issue #1070). */
    val headingEdits: Map<String, HeadingEdit> = emptyMap(),
    /** By type name, the fields the workflow's own form shows, in order, where it chooses them (issue #1071). */
    val shownFields: Map<String, List<String>> = emptyMap(),
    /** By approval task id, what each approval lays out its own way for what it shows (issue #1875); see `DSV.approvals`. */
    val approvals: Map<String, WfDesign> = emptyMap(),
    /** By type name, the fields whose choices are sourced, which no form restates (issue #1902); see `DSV.sourcedFields`. */
    val sourcedFields: Map<String, List<String>> = emptyMap(),
    /**
     * The client's ftypes (issue #1903), `id to label`, where a task collects its form's type's traits and so the page
     * may be drawn for any of them; empty for any other workflow.
     */
    val ftypes: List<Pair<String, String>> = emptyList(),
    /** Beside [ftypes]: the form's own type, by id; null for none, or a new form. */
    val ownFtype: String? = null,
    /** Beside [ftypes]: the type the page is drawn for when that is not the form's own, or `DSV.noFtype`. */
    val drawnFtype: String? = null,
) {
    /** Whether the choices of [field] of [typeName] are sourced, so a form may not restate them. */
    fun isSourced(typeName: String, field: String): Boolean = field in sourcedFields[typeName].orEmpty()

    /** The workflow's own entry for [field] of [typeName], with what it replaced, or null when it has none. */
    fun layoutEdit(typeName: String, field: String): LayoutEdit? = layoutEdits[typeName]?.get(field)

    /**
     * This block as approval task [taskId] edits it (issue #1875): its own layout entries, headings, and fields shown in
     * place of the workflow's -- none until it makes one -- and everything else the workflow's. Itself for a null [taskId].
     */
    fun forApproval(taskId: String?): WfDesign {
        if (taskId == null) return this
        val own = approvals[taskId]
        return WfDesign(
            workflow, types, canEdit, editRefusal, basedOn,
            own?.layoutEdits.orEmpty(), own?.headingEdits.orEmpty(), own?.shownFields.orEmpty(), approvals, sourcedFields,
            ftypes, ownFtype, drawnFtype,
        )
    }
}

/**
 * A heading and introduction a workflow sets for a type (issues #1070, #1539): the workflow's [label] and [description]
 * -- either may be null, but not both -- the [inherited] heading and [inheritedDescription] they replace (null when the
 * shared layout has none), and whether either has [inheritedChanged] since.
 */
class HeadingEdit(
    val label: String?,
    val inherited: String?,
    val inheritedChanged: Boolean,
    val description: String? = null,
    val inheritedDescription: String? = null,
)

/**
 * One layout entry a workflow alters (issue #984): the workflow's [entry], the [inherited] one it replaces (null when
 * the shared layout has none for the field), and whether that inherited entry has [inheritedChanged] since.
 */
class LayoutEdit(val entry: Map<String, Any?>, val inherited: Map<String, Any?>?, val inheritedChanged: Boolean)

fun parseDesignLayer(m: Map<String, Any?>): DesignLayer =
    DesignLayer(m[DSV.origin].toOptStr() ?: DesignOrigin.global.name, m[DSV.config].toOptStr())

fun parseDesignAddress(raw: Any?): DesignAddress? {
    val m = raw.toJsonMapOrEmpty()
    val slot = m[DSV.slot].toOptStr() ?: return null
    val key = m[DSV.key].toOptStr() ?: return null
    return DesignAddress(
        slot, key, m[DSV.path].toOptStr(), m[DSV.origin].toOptStr() ?: DesignOrigin.global.name,
        m[DSV.config].toOptStr(), (m[DSV.alteredBy] as? Map<*, *>)?.toJsonMapOrEmpty()?.let(::parseDesignLayer),
        changesCode = m[DSV.changesCode] == true,
    )
}

/** The view's Design View block, or null when the response carries none -- an ordinary view. */
fun parseWfDesign(raw: Any?): WfDesign? {
    val m = raw as? Map<*, *> ?: return null
    val block = m.toJsonMapOrEmpty()
    val layouts = parseDesignLayouts(block)
    return WfDesign(
        parseDesignAddress(block[DSV.workflow]),
        block[DSV.types].toJsonMapOrEmpty().mapNotNull { (k, v) -> parseDesignAddress(v)?.let { k to it } }.toMap(),
        canEdit = block[DSV.canEdit] == true,
        editRefusal = block[DSV.editRefusal].toOptStr(),
        basedOn = block[DSV.basedOn].toOptStr().orEmpty(),
        layoutEdits = layouts.layoutEdits,
        headingEdits = layouts.headingEdits,
        shownFields = layouts.shownFields,
        approvals = block[DSV.approvals].toJsonMapOrEmpty().mapValues { (_, a) -> parseDesignLayouts(a.toJsonMapOrEmpty()) },
        sourcedFields = block[DSV.sourcedFields].toJsonMapOrEmpty().mapValues { it.value.toJsonListOfStrings() },
        ftypes = block[DSV.ftypes].toJsonListOfMaps().mapNotNull { t ->
            t[FTYPE.ftypeId].toOptStr()?.let { it to (t[FTYPE.label].toOptStr() ?: it) }
        },
        ownFtype = block[DSV.ownFtype].toOptStr(),
        drawnFtype = block[DSV.drawnFtype].toOptStr(),
    )
}

/**
 * The layout entries, headings, and fields shown that [block] -- the workflow's own, or one approval's (issue #1875) --
 * says are changed, as a block with nothing else.
 */
private fun parseDesignLayouts(block: Map<String, Any?>): WfDesign =
    WfDesign(
        null, emptyMap(),
        layoutEdits = block[DSV.layoutEdits].toJsonMapOrEmpty().mapValues { (_, fields) ->
            fields.toJsonMapOrEmpty().mapValues { (_, raw) ->
                val f = raw.toJsonMapOrEmpty()
                LayoutEdit(
                    entry = f[DSV.entry].toJsonMapOrEmpty(),
                    inherited = (f[DSV.inherited] as? Map<*, *>)?.toJsonMapOrEmpty(),
                    inheritedChanged = f[DSV.inheritedChanged] == true,
                )
            }
        },
        headingEdits = block[DSV.headingEdits].toJsonMapOrEmpty().mapNotNull { (typeName, raw) ->
            val h = raw.toJsonMapOrEmpty()
            val label = h[DSV.label].toOptStr()
            val description = h[DSV.description].toOptStr()
            if (label == null && description == null) return@mapNotNull null
            typeName to HeadingEdit(
                label, h[DSV.inherited].toOptStr(), h[DSV.inheritedChanged] == true, description, h[DSV.inheritedDescription].toOptStr(),
            )
        }.toMap(),
        shownFields = block[DSV.shownFields].toJsonMapOrEmpty().mapValues { it.value.toJsonListOfStrings() },
    )

// --- what the inspector is pointed at ---------------------------------------------------------------------------

/**
 * Why a form left a field out (issue #972) -- each is a decision [SchemaForm] makes itself, so it is the webapp, not
 * the backend, that names it. Design View draws such a field as a ghost carrying its [reason].
 */
@Suppress("EnumEntryName")
enum class FieldHidden(val reason: String) {
    /** The page asked the form to leave this root field off. */
    omitted("This page leaves the field off its form."),

    /** Computed by the system, so a data-entry form does not offer it. */
    derived("The system computes this value, so nobody enters it."),

    /** Its `g-visibleWhen` fails for this viewer -- someone else would see it. */
    notForViewer("Hidden from you by its visibility rule; a viewer it allows would see it."),

    /** Forbidden by the type's conditional rule under the current answers, and empty. */
    forbidden("Not asked for under the current answers."),

    /** An authoritative layout lists the fields the form shows, and this is not one of them. */
    notInLayout("The layout leaves this field out."),

    /** A counter fills it when the form is saved (issue #1852), so a form being filled in has nothing to show for it. */
    givenAtSave("A counter gives this id when the form is saved, so the form shows nothing here until then."),
}

/** What the inspector shows: the workflow, a task or a save of it, one trait of a task, or one field of a trait's form. */
sealed class DesignTarget {
    /** The workflow itself. */
    object Workflow : DesignTarget()

    /** One of the workflow's tasks (issue #1070): its label is the workflow's own. */
    class Task(val task: WfTaskView) : DesignTarget()

    /** One of a task's saves -- its button (issue #1070): its label is the workflow's own. */
    class Save(val task: WfTaskView, val save: WfSaveView) : DesignTarget()

    /** One trait of a task -- or, with [approvalTask], one an approval shows (issue #1875). */
    class Trait(val trait: WfTraitView, val approvalTask: String? = null) : DesignTarget()

    /**
     * A field: its [path] within the trait's data (the form's own path, `a.b`), its property, whether its object
     * requires it, the layout entry its copy comes from, and -- for a ghost -- why the form left it out. [root] is
     * the trait the form draws.
     */
    class Field(
        val root: WfTraitView,
        val path: String,
        val name: String,
        val prop: SchProperty,
        val required: Boolean,
        val layout: SchLayoutField?,
        val hidden: FieldHidden?,
        /** The approval task showing [root], when an approval shows it (issue #1875). */
        val approvalTask: String? = null,
    ) : DesignTarget()

    /** A key the selection can be compared by -- one per distinct thing on the page. */
    val id: String
        get() = when (this) {
            Workflow -> "wf"
            is Task -> "task:${task.id}"
            is Save -> "save:${task.id}:${save.id}"
            is Trait -> "trait:${approvalTask?.let { "$it/" }.orEmpty()}${trait.traitId}"
            is Field -> "field:${approvalTask?.let { "$it/" }.orEmpty()}${root.traitId}:$path"
        }
}

/**
 * Where a field is declared (issue #972): the named type that owns it ([typeName]), and the field's place within
 * that type's body ([schemaPath]). What [fieldOwner] answers.
 */
class FieldOwner(val typeName: String, val schemaPath: List<String>)

/**
 * The named type the field at [dataPath] of [rootType] (named [rootName]) belongs to, and the field's place within
 * that type's body (issue #972). The form addresses a field by its data path (`contact.email`); a definition is
 * addressed by the type that declares the field, so walking down, a property whose value is a **named** type (`$ref`)
 * starts a new owner. An array steps into its items. Pure, so a `jsNodeTest` pins it.
 */
fun fieldOwner(rootName: String, rootType: SchType, dataPath: String): FieldOwner {
    var owner = rootName
    var at = mutableListOf<String>()
    var type: SchType? = rootType
    val segments = dataPath.split('.').filter { it.isNotEmpty() }.map { it.substringBefore('[') }
    segments.forEachIndexed { i, segment ->
        val prop = type?.properties?.get(segment)
        at.add(SCH.properties)
        at.add(segment)
        if (i == segments.lastIndex || prop == null) return@forEachIndexed
        var next = prop.valueType
        if (prop.refName != null && next.name != null) {
            owner = next.name!!
            at = mutableListOf()
        }
        next.itemType?.let { item ->
            at.add(SCH.items)
            if (item.name != null) {
                owner = item.name!!
                at = mutableListOf()
            }
            next = item
        }
        type = next
    }
    return FieldOwner(owner, at)
}

/**
 * Where a definition comes from, in one sentence for the inspector (issue #1013): where it is declared, and the
 * client's own configuration altering it when one does. However the shared part was assembled, the reader sees
 * two things -- what every client shares, and what is this client's own.
 */
fun provenanceText(address: DesignAddress): String {
    val declared = when {
        // An overlay of the code's (issue #1670): the client's change, stored, over what the code declares.
        address.changesCode -> "This client's change to its code, stored in " + layerText(DesignLayer(address.origin, address.config))
        address.origin == DesignOrigin.stored.name || address.origin == DesignOrigin.source.name ->
            "This client's own, declared in " + layerText(DesignLayer(address.origin, address.config))
        else -> "Shared by every client, from " + (address.config ?: "the platform")
    }
    val altered = address.alteredBy?.let { "; altered for this client in " + layerText(it) }.orEmpty()
    return "$declared$altered."
}

/** Where a client's own layer is held, as [provenanceText] says it after "declared in" or "altered … in". */
private fun layerText(layer: DesignLayer): String {
    val named = layer.config?.let { " ($it)" }.orEmpty()
    return if (layer.origin == DesignOrigin.stored.name) "its configuration$named" else "code$named"
}

/** A slot's name for a reader: `kdr:traitDef` reads "trait". */
fun slotWord(slot: String): String = when (slot) {
    CCT.traitDef -> "trait"
    CCT.schemaDef -> "type"
    CCT.workflowDef -> "workflow"
    else -> slot.substringAfter(':')
}

/**
 * An address for people -- "trait eventRequest › properties › venue" -- never parsed back. The path's structural
 * words (`dataSchema`, `properties`, `items`) are dropped, since a reader wants the names, not the JSON Schema.
 */
fun addressLine(address: DesignAddress): String {
    val parts = (address.path ?: "").split('.').filter { it.isNotEmpty() && it !in structuralWords }
    return (listOf("${slotWord(address.slot)} ${address.key}") + parts).joinToString(" › ")
}

private val structuralWords = setOf(CCT.dataSchema, CCT.schema, SCH.properties, SCH.items)

/**
 * The part of an authored [entry] at [path] (dotted), or null when the entry has nothing there. A layout entry is
 * found by its `field` within `g-layout`'s list, which is how the inspector shows a field's layout copy beside its
 * schema.
 */
fun subtreeAt(entry: Map<String, Any?>, path: String?): Any? {
    var at: Any? = entry
    for (segment in (path ?: "").split('.').filter { it.isNotEmpty() }) {
        at = (at as? Map<*, *>)?.get(segment) ?: return null
    }
    return at
}

/** The layout entry for [field] in a type body's `g-layout`, or null. */
fun layoutEntryIn(body: Any?, field: String): Map<String, Any?>? =
    body.toJsonMapOrEmpty()[SCH.layout].toJsonMapOrEmpty()[SL.schemaFields].toJsonListOfMaps()
        .firstOrNull { it[SL.field] == field }

// --- the session the form and the inspector share ---------------------------------------------------------------

/**
 * A Design View session on one workflow page: the backend's [design] block, what is selected, and the two display
 * switches. Provided by the workflow form to every [SchemaForm] under it through [DesignViewContext]; null there --
 * the default -- means no Design View, and the forms draw exactly as they always have.
 */
class DesignSession(
    val design: WfDesign,
    val selected: DesignTarget?,
    val select: (DesignTarget) -> Unit,
    val showAllIds: Boolean,
    val showHidden: Boolean,
    /** The workflow the page draws (issue #984): what an edit of its copy names. */
    val workflowId: String = "",
    /**
     * The client whose form the page draws, when it is not the caller's own -- an administrator who sees every client
     * opening another client's form -- else null. Every Design View read and save names it, since that form's
     * workflows and definitions are its client's ([DSV.client]).
     */
    val client: String? = null,
    /**
     * Re-reads the page's view in place after an edit has saved (issue #984), so the change shows without a reload
     * and unsaved form values survive. A no-op where the page has none.
     */
    val afterEdit: suspend () -> Unit = {},
    /** The trait the enclosing form draws -- set per trait by the workflow form, so a field can name its root. */
    val trait: WfTraitView? = null,
    /** Whether the page edits a form rather than creating one -- which generic title it falls back to (issue #1070). */
    val isEdit: Boolean = false,
    /**
     * The approval task whose shown traits the enclosing form draws (issue #1875), else null: what the forms' fields name
     * as the approval they are shown by, and whose own layouts an edit changes. Its [design] is then the approval's.
     */
    val approvalTask: String? = null,
) {
    /** For the trait [t] a form draws -- shown by approval task [approvalTask], when one shows it (issue #1875). */
    fun forTrait(t: WfTraitView, approvalTask: String? = this.approvalTask): DesignSession =
        DesignSession(
            design.forApproval(approvalTask), selected, select, showAllIds, showHidden, workflowId, client, afterEdit, t, isEdit,
            approvalTask,
        )

    /** For editing approval task [taskId]'s own layouts of what it shows (issue #1875); itself for a null [taskId]. */
    fun forApproval(taskId: String?): DesignSession =
        if (taskId == null) {
            this
        } else {
            DesignSession(
                design.forApproval(taskId), selected, select, showAllIds, showHidden, workflowId, client, afterEdit, trait, isEdit, taskId,
            )
        }

    /** Whose override the inspector edits, in its words (issue #1875): this approval's, over its workflow's, or this workflow's. */
    val overrideWords: OverrideWords get() = if (approvalTask != null) OverrideWords.approval else OverrideWords.workflow

    fun isSelected(target: DesignTarget): Boolean = selected?.id == target.id

    /** Whether the workflow overrides the copy of the field [target] names (issue #984) -- what its badge marks. */
    fun isAltered(target: DesignTarget.Field): Boolean {
        val owner = fieldOwner(target.root.typeName, target.root.type, target.path)
        return design.layoutEdit(owner.typeName, target.name) != null
    }
}

/**
 * Whose override the inspector edits, in its words (issue #1875): a workflow's own, over the shared copy every workflow
 * draws, or an approval's own, over its workflow's. [owner] names it ("this workflow"), [over] what it replaces
 * ("the shared"), [others] who goes on showing that, and [reset] its reset button.
 */
class OverrideWords(val owner: String, val over: String, val others: String, val reset: String) {
    companion object {
        val workflow = OverrideWords("this workflow", "the shared", "every other workflow shows the shared", "Reset to shared")
        val approval = OverrideWords(
            "this approval", "the workflow's", "the workflow's other steps show the workflow's", "Reset to the workflow's",
        )
    }
}

// --- editing a field's copy for this workflow (issue #984) ------------------------------------------------------

/**
 * The copy attributes the edit forms offer for [prop], in the order they show them: every field's label, description,
 * description where it is read (issue #1876), and hint, and the heading each entry has where a form heads entries by it
 * ([entryLabelHeadsEntries], issue #1748, the layout's `entryLabel`), as **Choices on this form** is offered only for a
 * field with a closed list. Not where the field's layout entry draws the list as a grid ([listAs] `grid`, issue #1953),
 * which heads no entries and whose load refuses one. Pure.
 */
fun editableCopyKeys(prop: SchProperty, listAs: String? = null): List<String> =
    if (listAs != SLLA.grid && entryLabelHeadsEntries(prop.valueType)) fieldCopyKeys + SL.entryLabel else fieldCopyKeys

/** The copy attributes every field's edit forms offer. */
private val fieldCopyKeys: List<String> = listOf(SL.label, SL.description, SL.readDescription, SL.hint)

/** Every copy attribute an edit form may offer: what [copyEntryFrom] and [copyChanged] act on, and nothing else. */
private val allCopyKeys: Set<String> = (fieldCopyKeys + SL.entryLabel).toSet()

/**
 * Whether a form heads the entries of a list of type [vt] by its `entryLabel` (issue #1748), so Design View offers it:
 * a list of objects ([isListOfEntries]) neither keyed nor a union. A keyed entry is headed by its key and a union's by
 * its branch's name (`elementRowHeader`), and a list of single values draws no heading at all -- the label would reach
 * only its remove buttons -- so on those the row would change nothing to be seen. The load still accepts one there,
 * written as JSON. Pure.
 */
fun entryLabelHeadsEntries(vt: SchType): Boolean {
    if (!isListOfEntries(vt)) return false
    val item = vt.itemType ?: return false
    if (item.variants != null) return false
    if (item.jsonType != SCT.kObject && item.properties.isEmpty()) return false
    // Keyed as `keyedElementLabel` reads it: the item's own type, or one of its properties' types.
    return item.primaryKey.isEmpty() && item.properties.values.none { it.valueType.primaryKey.isNotEmpty() }
}

/**
 * The layout entry an edit saves: [start] -- the entry being changed, or the one being overridden -- with each key of
 * [values], the copy the editor offers ([editableCopyKeys]), set from it, a blank value removing it; a key of [values]
 * that is no copy attribute is ignored. Every other key of [start] (an error override, a default mode) is kept, since
 * the form does not offer it and saving must not drop it. Pure.
 */
fun copyEntryFrom(start: Map<String, Any?>, field: String, values: Map<String, String>): Map<String, Any?> {
    val out = LinkedHashMap(start)
    out[SL.field] = field
    for (key in values.keys.filter { it in allCopyKeys }) {
        val v = values[key]?.trim().orEmpty()
        if (v.isEmpty()) out.remove(key) else out[key] = v
    }
    return out
}

/**
 * What a form shows for one of [editableCopyKeys] when no layout entry gives it ([text], null for nothing), and a
 * sentence saying so for a blank input ([note]) -- issue #1039.
 */
class CopyFallback(val text: String?, val note: String)

/**
 * What a form shows for [key] of the field [name] when no layout entry gives it: the field's own wording, as
 * `SchemaForm` falls back to it -- its title or a label made from its name, its description, the hint its bounds
 * give, in [boundWords], and each entry's heading from [entryLabel], the client's copy (issue #1748). A blank copy input
 * means this, which the editor says rather than showing an empty box. Pure.
 */
fun copyFallback(
    key: String,
    name: String,
    prop: SchProperty,
    boundWords: FieldBoundWords = FieldBoundWords(),
    entryLabel: String = HFRAG.defaultEntryLabel,
): CopyFallback = when (key) {
    SL.label -> prop.title?.let { CopyFallback(it, "Blank: forms show the field's own title.") }
        ?: CopyFallback(humanizeFieldName(name), "Blank: forms show a label made from the field's name.")
    SL.description -> prop.description?.let { CopyFallback(it, "Blank: forms show the field's own description.") }
        ?: CopyFallback(null, "Blank: forms show no description.")
    // Where it is read, a field nobody enters keeps its own description, and any other shows none (issue #1876).
    SL.readDescription -> prop.description?.takeIf { describesValue(prop.valueType) }
        ?.let { CopyFallback(it, "Blank: a form being read shows the field's own description.") }
        ?: CopyFallback(null, "Blank: a form being read shows no description.")
    SL.hint -> boundHintText(prop.valueType, boundWords)?.let { CopyFallback(it, "Blank: forms show the field's range.") }
        ?: CopyFallback(null, "Blank: forms show no hint.")
    // The template is the placeholder, since it is what is typed; the note says what it reads as.
    SL.entryLabel -> CopyFallback(
        entryLabel,
        "Blank: forms head the entries ${entryHeading(entryLabel, 0)}, ${entryHeading(entryLabel, 1)}, and so on. " +
            "Write \${n} where the entry's number goes.",
    )
    else -> CopyFallback(null, "")
}

// --- a workflow form's own requirements (issue #1048) ---------------------------------------------------------------

/**
 * One of the schema's choices as the workflow copy editor's "Choices on this form" lists it (issue #1048): whether
 * the form [offered] it, and the form's [label] for it -- the schema's ([schemaLabel]) until someone changes it.
 */
class FormChoiceRow(val value: String, val schemaLabel: String, val offered: Boolean, val label: String)

/**
 * The editor's choice rows for a field of type [vt] whose layout entry is [entry] (issue #1048) -- [sourced] when its
 * choices are resolved for the caller and the form (issue #1902), which no form restates -- or null when the
 * field has no closed list for a form to restate. Each row starts with its label filled in -- the entry's, else the
 * schema's -- since a form customizing its list owns all of it, copy included. With no `choices` in the entry, every
 * choice is offered. With some, the offered ones come first in the entry's order -- the editor does not reorder,
 * but keeps an order written by hand -- then the rest in the schema's, not offered. Pure.
 */
fun formChoiceRowsOf(vt: SchType, entry: Map<String, Any?>, sourced: Boolean = false): List<FormChoiceRow>? {
    if (sourced) return null
    val options = vt.options?.takeIf { !vt.openOptions } ?: return null
    val restated = (entry[SL.choices] as? List<*>)?.map { it.toJsonMapOrEmpty() }
        ?: return options.map { FormChoiceRow(it.value, it.label, offered = true, label = it.label) }
    val byValue = options.associateBy { it.value }
    val offered = restated.mapNotNull { c ->
        val value = c[SL.value].toOptStr() ?: return@mapNotNull null
        byValue[value]?.let { FormChoiceRow(value, it.label, offered = true, label = c[SL.label].toOptStr() ?: it.label) }
    }
    val listed = offered.map { it.value }.toSet()
    return offered + options.filter { it.value !in listed }.map { FormChoiceRow(it.value, it.label, offered = false, label = it.label) }
}

/**
 * The layout entry the workflow copy editor saves (issue #1048): [copyEntryFrom]'s, with the form's requirements set
 * from the controls -- [required] written only when true, and the choices from [rows] (null for a field without a
 * closed list, which keeps what [start] has). Rows as the schema has them -- every choice offered, under its own
 * label -- write no `choices`, so the form follows the schema's list again, choices it gains later included. Any
 * other rows write the list in **full**: each offered choice with its label, a blank one taking the schema's. A
 * form that customizes its list is controlling exactly what it shows, so it does not inherit a later relabel. Pure.
 */
fun formEntryFrom(
    start: Map<String, Any?>,
    field: String,
    values: Map<String, String>,
    required: Boolean,
    rows: List<FormChoiceRow>?,
): Map<String, Any?> {
    val out = LinkedHashMap(copyEntryFrom(start, field, values))
    if (required) out[SL.required] = true else out.remove(SL.required)
    if (rows != null) {
        fun labelOf(row: FormChoiceRow) = row.label.trim().ifEmpty { row.schemaLabel }
        if (rows.all { it.offered && labelOf(it) == it.schemaLabel }) {
            out.remove(SL.choices)
        } else {
            out[SL.choices] = rows.filter { it.offered }.map { linkedMapOf<String, Any?>(SL.value to it.value, SL.label to labelOf(it)) }
        }
    }
    return out
}

/** Why the editor's choice rows cannot be saved, or null when they can: a form offers at least one choice. Pure. */
fun formChoicesProblem(rows: List<FormChoiceRow>?): String? =
    if (rows != null && rows.none { it.offered }) "A form offers at least one choice." else null

/**
 * Why "Required on this form" is not offered for [prop] (issue #1048), or null when it is: a field nobody at the form
 * could always fill in, which the layout's load check refuses (#1022) -- so the editor says so rather than letting
 * the save be refused. Pure.
 */
fun formRequiredUnavailable(prop: SchProperty): String? = when {
    prop.valueType.derived -> "The server works this field out, so no form asks for it."
    prop.visibleWhen != null -> "Some people cannot see this field, so a form cannot require it."
    else -> null
}

/** Where a workflow's override of [field] in [typeName] lives in its definition (issue #984), for people and tools. */
fun overridePath(typeName: String, field: String): String =
    "${CCT.definition}.${WFD.types}[\"$typeName\"].${SCH.layout}.${SL.schemaFields}[$field]"

val DesignViewContext = createContext<DesignSession?>(null)

// --- shared wording: copy pulled from a fragment file (issue #1010) -------------------------------------------------

/**
 * One fragment key a copy slot pulls (issue #1010), as the definition read names it: its address, the words this
 * client reads ([value]) and the shipped ones ([baseValue]), and -- when the client's own configuration sets the key --
 * where ([origin], a `GedraConfigOrigin` name) and the client's source value a stored one overrides ([sourceValue]).
 */
class PulledKey(
    val fileId: String,
    val namespace: String,
    val key: String,
    val value: String?,
    val baseValue: String?,
    val origin: String?,
    val sourceValue: String?,
) {
    /** The key as a person names it: `namespace.key`. */
    val name: String get() = "$namespace.$key"
}

/** A copy slot that pulls fragment keys: the [pulls], and whether it is [mixed] with other text. */
class PulledSlot(val mixed: Boolean, val pulls: List<PulledKey>)

/**
 * The pulled copy of [field] of [typeName] in a definition [read] (issue #1010), by copy slot (`label`,
 * `description`, `hint`); empty when the field's copy pulls nothing. Pure.
 */
fun pulledCopyOf(read: Map<String, Any?>?, typeName: String, field: String): Map<String, PulledSlot> =
    read?.get(DSV.pulledCopy).toJsonMapOrEmpty()[typeName].toJsonMapOrEmpty()[field].toJsonMapOrEmpty()
        .mapValues { (_, raw) -> parsePulledSlot(raw) }

/** One pulled copy slot as the definition read gives it -- a field's, a heading's or a label's. Pure. */
fun parsePulledSlot(raw: Any?): PulledSlot {
    val slot = raw.toJsonMapOrEmpty()
    return PulledSlot(
        mixed = slot[DSV.mixed] == true,
        pulls = slot[DSV.pulls].toJsonListOfMaps().map {
            PulledKey(
                fileId = it[COV.fileId].toOptStr().orEmpty(),
                namespace = it[COV.namespaceField].toOptStr().orEmpty(),
                key = it[COV.key].toOptStr().orEmpty(),
                value = it[COV.value].toOptStr(),
                baseValue = it[COV.baseValue].toOptStr(),
                origin = it[COV.origin].toOptStr(),
                sourceValue = it[COV.sourceValue].toOptStr(),
            )
        },
    )
}

/** Why a definition [read]'s shared wording may not be changed from here (issue #1010), or null when it may. Pure. */
fun sharedWordingRefusalOf(read: Map<String, Any?>?): String? = read?.get(DSV.sharedWordingRefusal).toOptStr()

/**
 * The line under a shared wording input (issue #1010): which wording it is, whose, and how far an edit reaches --
 * `Shared wording "questionnaire.topicHelp" (formHelp) -- this client's own; shipped: "…". Used wherever that wording
 * appears, in every workflow.` Pure.
 */
fun pulledSourceLine(pull: PulledKey): String {
    val whose = when (pull.origin) {
        null -> "the shipped wording"
        GedraConfigOrigin.source.name -> "this client's own, set in its code"
        else -> "this client's own" + (pull.baseValue?.takeIf { it != pull.value }?.let { "; shipped: \"$it\"" } ?: "")
    }
    return "Shared wording \"${pull.name}\" (${pull.fileId}) \u2014 $whose. Used wherever that wording appears, in every workflow."
}

/**
 * What **reset** says for [pull] (issue #1010), or null when there is nothing for data to remove: only a value the
 * client's **stored** configuration sets can be reset, back to its source value when it overrides one, else to the
 * shipped wording -- the copy endpoint's own rule (#918). Pure.
 */
fun pulledResetLabel(pull: PulledKey): String? = when {
    pull.origin != GedraConfigOrigin.stored.name -> null
    pull.sourceValue != null -> "Back to the code's wording"
    else -> "Back to shipped"
}

/**
 * The words a copy slot shows as inherited in the workflow copy editor (issue #1010): a pull alone reads as its
 * key's words and names the key; anything else is shown as written. Pure.
 */
fun inheritedCopyText(written: String, slot: PulledSlot?): String {
    val pull = slot?.pulls?.singleOrNull()
    return if (slot == null || slot.mixed || pull == null) written else "${pull.value ?: written} (shared wording ${pull.name})"
}

/**
 * The body of a shared wording save or reset (issue #1010): the key's address, the [value] for a save, and the
 * [client] whose form the page draws when it is not the caller's own. Pure.
 */
fun sharedWordingRequest(pull: PulledKey, value: String?, client: String?): Map<String, Any?> = buildMap {
    client?.let { put(COV.client, it) }
    put(COV.fileId, pull.fileId)
    put(COV.namespaceField, pull.namespace)
    put(COV.key, pull.key)
    value?.let { put(COV.value, it) }
}

// --- the shared editor (issue #1029) ---------------------------------------------------------------------------------

/** A workflow a shared definition reaches, as the definition read names it. */
class UsedBy(val workflowId: String, val label: String)

/**
 * What the definition read says about editing a trait or type **for every workflow** (issue #1029): where it is
 * [usedBy], which workflows override which fields ([variantFields]), and whether it [canEdit] here -- with the
 * [refusal] when not, and the stamp an edit is [basedOn].
 */
class SharedFacts(
    val usedBy: List<UsedBy>,
    val variantFields: Map<String, List<String>>,
    val canEdit: Boolean,
    val refusal: String?,
    val basedOn: String,
    /** By field, why it cannot be given shared copy (issue #1039); a field not named here can. */
    val copyRefusals: Map<String, String> = emptyMap(),
)

/** The shared-editor facts of a definition read, or null for one that carries none (a workflow's). */
fun parseSharedFacts(read: Map<String, Any?>?): SharedFacts? {
    if (read == null || DSV.usedBy !in read) return null
    return SharedFacts(
        usedBy = read[DSV.usedBy].toJsonListOfMaps().mapNotNull { u ->
            val id = u[DSV.workflowId].toOptStr() ?: return@mapNotNull null
            UsedBy(id, u[DSV.label].toOptStr() ?: id)
        },
        variantFields = read[DSV.variantFields].toJsonMapOrEmpty().mapValues { it.value.toJsonListOfStrings() },
        canEdit = read[DSV.canEditShared] == true,
        refusal = read[DSV.sharedRefusal].toOptStr(),
        basedOn = read[DSV.sharedBasedOn].toOptStr().orEmpty(),
        copyRefusals = read[DSV.sharedCopyRefusals].toJsonMapOrEmpty().mapNotNull { (k, v) -> v.toOptStr()?.let { k to it } }.toMap(),
    )
}

/** Where a shared definition is used, in a sentence: "Used by 2 workflows: Request an event, Event request." */
fun usedByText(usedBy: List<UsedBy>): String = when (usedBy.size) {
    0 -> "Not used by any workflow yet."
    1 -> "Used by 1 workflow: ${usedBy.single().label}."
    else -> "Used by ${usedBy.size} workflows: ${usedBy.joinToString(", ") { it.label }}."
}

/**
 * The workflows that keep their own copy of [field] -- a variant (#984) -- and so will not show a shared change, in a
 * sentence; null when none does.
 */
fun variantNote(facts: SharedFacts, field: String): String? {
    val ids = facts.variantFields[field].orEmpty()
    if (ids.isEmpty()) return null
    val labels = ids.map { id -> facts.usedBy.firstOrNull { it.workflowId == id }?.label ?: id }
    val who = if (labels.size == 1) "${labels.single()} keeps its" else "${labels.joinToString(" and ")} keep their"
    return "$who own copy of this field, so a shared change to its copy will not show there."
}

/** One choice in the shared editor: an existing one ([isNew] false, value fixed) or one being added. */
class ChoiceRow(val value: String, val label: String, val isNew: Boolean)

/** A field schema's choices as editor rows, or null when the field has none to edit. */
fun choiceRowsOf(fieldSchema: Any?): List<ChoiceRow>? =
    ((fieldSchema as? Map<*, *>)?.get(SCH.options) as? List<*>)?.mapNotNull { o ->
        val m = o.toJsonMapOrEmpty()
        val value = m[SCH.value].toOptStr() ?: return@mapNotNull null
        ChoiceRow(value, m[SCH.label].toOptStr() ?: value, isNew = false)
    }

/**
 * The choices a shared edit sends, from the editor's [rows]: every row with a value, a blank label read as the value.
 * A value left out is removed (issue #1040); an existing row's value is fixed, so a changed value arrives as a removal
 * and an addition.
 */
fun sharedOptionsPayload(rows: List<ChoiceRow>): List<Map<String, Any?>> =
    rows.filter { it.value.isNotBlank() }.map {
        linkedMapOf(SCH.value to it.value.trim(), SCH.label to it.label.trim().ifEmpty { it.value.trim() })
    }

/** Whether the editor's copy [values] differ from [start]'s, key by key, blanks and absent alike (issue #1029). */
fun copyChanged(start: Map<String, Any?>, values: Map<String, String>): Boolean =
    values.keys.filter { it in allCopyKeys }.any { key -> start[key].toOptStr()?.trim().orEmpty() != values[key]?.trim().orEmpty() }

/** The values of [start]'s choices that [rows] no longer carry: what a save would remove (issue #1040). Pure. */
fun removedChoiceValues(start: List<ChoiceRow>?, rows: List<ChoiceRow>): List<String> {
    val kept = rows.map { it.value.trim() }.toSet()
    return start.orEmpty().map { it.value }.filter { it !in kept }
}

/** "Removing hotel" / "Removing hotel and outdoors" -- what a save removes, as the impact report's subject. Pure. */
fun removingPhrase(values: List<String>): String = "Removing " + when (values.size) {
    0 -> "these choices"
    1 -> values.single()
    else -> values.dropLast(1).joinToString(", ") + " and " + values.last()
}

/** The editor's note while choices are marked for removal, or null when none is. Pure. */
fun removingNote(values: List<String>): String? =
    if (values.isEmpty()) null
    else "${removingPhrase(values)}: saving first checks whether the client's stored forms hold " +
        "${if (values.size == 1) "it" else "them"}."

/**
 * The body of a shared-field edit (issue #1029): the copy [entry] and the [options], each only when given, with
 * [acknowledgeImpact] -- the dialog's **Save anyway** -- when a removal's impact report has been seen (issue #1040).
 * Pure.
 */
fun sharedFieldBody(
    typeName: String,
    field: String,
    entry: Map<String, Any?>?,
    options: List<Map<String, Any?>>?,
    basedOn: String,
    acknowledgeImpact: Boolean,
    client: String? = null,
): Map<String, Any?> = buildMap {
    put(DSV.typeName, typeName)
    put(DSV.field, field)
    entry?.let { put(DSV.entry, it) }
    options?.let { put(DSV.options, it) }
    put(DSV.sharedBasedOn, basedOn)
    if (acknowledgeImpact) put(IMP.acknowledgeImpact, true)
    client?.let { put(DSV.client, it) }
}

/**
 * The query of a Design View definition read: the definition's [slot] and [key], and the [client] whose form the
 * page draws when it is not the caller's own ([DesignSession.client]). Pure.
 */
fun definitionQuery(slot: String, key: String, client: String?): Map<String, Any?> = buildMap {
    put(DSV.slot, slot)
    put(DSV.key, key)
    client?.let { put(DSV.client, it) }
}

// --- page-level copy: the workflow's labels and a trait's heading (issue #1070) ------------------------------------

/**
 * A label the workflow owns (issue #1070): its own -- the page title -- when [taskId] is null, a task's, or with
 * [saveId] a save's. There is no shared level beneath one: the workflow owns it, and an edit changes its definition.
 */
class LabelSlot(val taskId: String?, val saveId: String?) {
    /** The workflow's own label is optional; a task's and a save's are what the page shows for them. */
    val optional: Boolean get() = taskId == null

    /** What the label is, for a heading in the inspector. */
    val title: String
        get() = when {
            taskId == null -> "Page title"
            saveId == null -> "Task label"
            else -> "Button label"
        }
}

/** The label [target] carries, or null for a part whose copy is not a label the workflow owns. Pure. */
fun labelSlotOf(target: DesignTarget?): LabelSlot? = when (target) {
    null, DesignTarget.Workflow -> LabelSlot(null, null)
    is DesignTarget.Task -> LabelSlot(target.task.id, null)
    is DesignTarget.Save -> LabelSlot(target.task.id, target.save.id)
    else -> null
}

/**
 * The label [slot] names as the workflow's definition **writes** it -- a template, before any pull is resolved -- from
 * the workflow's definition [read]; null when it has none or the read has not answered. Pure.
 */
fun writtenLabel(read: Map<String, Any?>?, slot: LabelSlot): String? {
    val def = read?.get(DSV.entry).toJsonMapOrEmpty()[CCT.definition].toJsonMapOrEmpty()
    if (slot.taskId == null) return def[WFD.label].toOptStr()
    val task = def[WFD.tasks].toJsonListOfMaps().firstOrNull { it[WFD.id] == slot.taskId } ?: return null
    if (slot.saveId == null) return task[WFD.label].toOptStr()
    return task[WFD.saves].toJsonListOfMaps().firstOrNull { it[WFD.id] == slot.saveId }?.get(WFD.label).toOptStr()
}

/** The fragment keys the label [slot] pulls, from the workflow's definition [read], or null when it pulls none. Pure. */
fun pulledLabelOf(read: Map<String, Any?>?, slot: LabelSlot): PulledSlot? {
    val labels = read?.get(DSV.pulledLabels).toJsonMapOrEmpty()
    val raw = when {
        slot.taskId == null -> labels[DSV.workflow]
        slot.saveId == null -> labels[DSV.tasks].toJsonMapOrEmpty()[slot.taskId]
        else -> labels[DSV.saves].toJsonMapOrEmpty()[slot.taskId].toJsonMapOrEmpty()[slot.saveId]
    }
    return (raw as? Map<*, *>)?.let(::parsePulledSlot)
}

/** The fragment keys [typeName]'s heading pulls, from a trait's or type's definition [read], or null. Pure. */
fun pulledHeadingOf(read: Map<String, Any?>?, typeName: String): PulledSlot? =
    (read?.get(DSV.pulledHeadings).toJsonMapOrEmpty()[typeName] as? Map<*, *>)?.let(::parsePulledSlot)

/** The heading a type body's own `g-layout` gives it, or null. Pure. */
fun headingIn(typeBody: Any?): String? = typeBody.toJsonMapOrEmpty()[SCH.layout].toJsonMapOrEmpty()[SL.label].toOptStr()

/** The introduction a type body's own `g-layout` gives it (its `description`, issue #1539), or null. Pure. */
fun introIn(typeBody: Any?): String? = typeBody.toJsonMapOrEmpty()[SCH.layout].toJsonMapOrEmpty()[SL.description].toOptStr()

/** The fragment keys [typeName]'s introduction pulls (issue #1539), from a trait's or type's definition [read], or null. Pure. */
fun pulledIntroOf(read: Map<String, Any?>?, typeName: String): PulledSlot? =
    (read?.get(DSV.pulledIntros).toJsonMapOrEmpty()[typeName] as? Map<*, *>)?.let(::parsePulledSlot)

/**
 * What the page shows for [slot] when its label is left blank (issue #1070) -- only the workflow's own label may be:
 * a task's and a save's are required. The page title falls back to `WorkflowForm`'s generic one, "Edit form" on a page
 * editing a form ([isEdit]) and "New form" on one creating it; change the two together. Pure.
 */
fun labelFallback(slot: LabelSlot, isEdit: Boolean): CopyFallback {
    if (!slot.optional) return CopyFallback(null, "A ${if (slot.saveId == null) "task" else "button"} needs a label.")
    val generic = if (isEdit) "Edit form" else "New form"
    return CopyFallback(generic, "Blank: the page shows a generic title, \"$generic\".")
}

/**
 * What a trait's section shows as its heading when no layout gives one (issue #1070): the trait's name with no heading
 * to read (`traitNameOf`, issue #1520) -- its data type's title, else a heading made from the trait's id. Pure.
 */
fun headingFallback(trait: WfTraitView): CopyFallback {
    val shown = if (trait.type.title?.isNotBlank() == true) "its type's own title" else "a heading made from the trait's id"
    return CopyFallback(traitNameOf(trait.traitId, null, trait.type.title), "Blank: the section shows $shown.")
}

/** The body of a label edit (issue #1070): which label, its new text (absent to clear the page title), the stamp. Pure. */
fun labelEditBody(workflowId: String, slot: LabelSlot, label: String?, basedOn: String, client: String?): Map<String, Any?> = buildMap {
    put(DSV.workflowId, workflowId)
    slot.taskId?.let { put(DSV.taskId, it) }
    slot.saveId?.let { put(DSV.saveId, it) }
    label?.trim()?.takeIf { it.isNotEmpty() }?.let { put(DSV.label, it) }
    put(DSV.basedOn, basedOn)
    client?.let { put(DSV.client, it) }
}

/**
 * The body of a heading edit (issue #1070): the workflow's own when [workflowId] is given, against the workflow stamp
 * [basedOn]; else the shared one, against the definition's [basedOn] (`sharedBasedOn`). A blank [label] is sent as
 * absent -- back to the shared heading, or no heading. Pure.
 */
fun headingEditBody(
    workflowId: String?,
    typeName: String,
    label: String?,
    description: String?,
    basedOn: String,
    client: String?,
    /** The approval task whose own heading it is (issue #1875), else null for the workflow's. */
    approvalTask: String? = null,
): Map<String, Any?> = buildMap {
    workflowId?.let { put(DSV.workflowId, it) }
    put(DSV.typeName, typeName)
    label?.trim()?.takeIf { it.isNotEmpty() }?.let { put(DSV.label, it) }
    description?.trim()?.takeIf { it.isNotEmpty() }?.let { put(DSV.description, it) }
    put(if (workflowId != null) DSV.basedOn else DSV.sharedBasedOn, basedOn)
    approvalTask?.let { put(DSV.taskId, it) }
    client?.let { put(DSV.client, it) }
}

// --- which fields a form shows (issue #1071) --------------------------------------------------------------------

/**
 * One field in the checklist of the fields a workflow's form shows (issue #1071): its [name], what the form calls it
 * ([label]), whether the form [shown] it, and -- when it cannot be taken off -- why ([locked]).
 */
class ShownFieldRow(val name: String, val label: String, val shown: Boolean, val locked: String?)

/**
 * The checklist for [type] with the form showing [chosen] (issue #1071): the shown fields first, in their order, then
 * the rest in the type's. A field the list must keep is locked, with why: one the data may require -- the load check's
 * own rule, [fieldsAListMustShow] -- or one this form requires ([layout]'s entry), which must stop being required
 * first. Pure.
 */
fun shownFieldRows(type: SchType, layout: SchLayout?, chosen: List<String>): List<ShownFieldRow> {
    val mustShow = fieldsAListMustShow(type)
    fun row(name: String, shown: Boolean): ShownFieldRow {
        val entry = layout?.fieldFor(name)
        val locked = when {
            name in mustShow -> "The data requires it, so every form shows it."
            shown && entry?.required == true -> "This form requires it; stop requiring it first."
            else -> null
        }
        return ShownFieldRow(name, fieldLabelOf(name, type.properties[name], entry?.label), shown, locked)
    }
    val listed = chosen.filter { it in type.properties }
    return listed.map { row(it, true) } + type.properties.keys.filter { it !in listed }.map { row(it, false) }
}

/** Whether [row] matches the checklist's [filter]: by its name or label, ignoring case; a blank filter matches all. Pure. */
fun shownFieldMatches(row: ShownFieldRow, filter: String): Boolean {
    val f = filter.trim().lowercase()
    return f.isEmpty() || f in row.name.lowercase() || f in row.label.lowercase()
}

/** The body of a shown-fields edit (issue #1071): the list in order, or absent to stop choosing. Pure. */
fun shownFieldsBody(
    workflowId: String,
    typeName: String,
    fields: List<String>?,
    basedOn: String,
    client: String?,
    /** The approval task whose own choice it is (issue #1875), else null for the workflow's. */
    approvalTask: String? = null,
): Map<String, Any?> = buildMap {
    put(DSV.workflowId, workflowId)
    put(DSV.typeName, typeName)
    fields?.let { put(DSV.fields, it) }
    put(DSV.basedOn, basedOn)
    approvalTask?.let { put(DSV.taskId, it) }
    client?.let { put(DSV.client, it) }
}

