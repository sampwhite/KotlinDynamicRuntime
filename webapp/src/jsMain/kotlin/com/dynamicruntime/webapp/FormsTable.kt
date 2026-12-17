package com.dynamicruntime.webapp

import com.dynamicruntime.common.gedra.ColumnWidth
import com.dynamicruntime.common.util.toJsonListOfMaps
import react.ChildrenBuilder
import react.FC
import react.Key
import react.Props
import react.create
import react.dom.html.ReactHTML.a
import react.dom.html.ReactHTML.button
import react.dom.html.ReactHTML.div
import react.dom.html.ReactHTML.li
import react.dom.html.ReactHTML.p
import react.dom.html.ReactHTML.span
import react.dom.html.ReactHTML.strong
import react.dom.html.ReactHTML.ul
import react.useEffectOnce
import react.useRef
import react.useState
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import web.cssom.ClassName
import com.dynamicruntime.common.gedra.GSORT
import com.dynamicruntime.common.gedra.WorkflowLayout
import com.dynamicruntime.common.gedra.ListingColumn
import com.dynamicruntime.common.gedra.workflow.WfColumnCategory
import com.dynamicruntime.common.schema.PSTAT
import com.dynamicruntime.common.user.personaTag
import com.dynamicruntime.common.user.userKeyLabel

/**
 * The caller's form documents as an antd table: one row per form, most recently written first as the endpoint returns
 * them (issue #562), with a User column for a caller who sees other users' documents. The list is the hub for the whole
 * lifecycle (issue #417): a **row click** is the default open -- the core details workflow's **View Info** where the
 * client has a core details workflow, else the raw read-only view (issue #694) -- and a per-row **Actions** column
 * carries **View Info** (the core details workflow's read-only on-boarding view, with its Edit toggle) and Delete, so
 * neither needs the form opened first. There is no separate "View All" action (issue #726): the raw view is the row
 * click where there is no core details workflow, and the raw *editor* is reached from the core details view's Raw edit
 * and the raw view's Edit form. The status chip on an unfinished row is itself a link straight into the
 * core details workflow's edit mode. Delete arms an inline confirm in the row rather than navigating, since it is the
 * one irreversible action here.
 *
 * Presentational: every value is a [FormSummary] the parent already computed and every action is a callback the
 * parent owns, so the table itself knows nothing about gedra shapes or endpoints. An action a caller's surface
 * cannot perform is not offered ([canDelete]), the same "do not show a control that cannot work" rule
 * the view follows.
 */
external interface FormsTableProps : Props {
    /** Each form's id paired with its summary, in display order. */
    var forms: List<Pair<String, FormSummary>>

    /** Each search keyword's words (issue #1596): what a status a keyword sets reads as. Unset reads as none. */
    var ctaKeywords: List<CtaKeywordWords>?

    /** The same words as each other client on the page says them, by client id: a row of one reads in its own. */
    var ctaKeywordsByClient: Map<String, List<CtaKeywordWords>>?

    /** Opens the raw read-only view of a form: the row click where the client has no core details workflow (issue #726). */
    var onView: (String) -> Unit

    /** Whether the caller's surface carries the delete endpoint, so a Delete action can work. */
    var canDelete: Boolean

    /**
     * Whether the caller's deletes are limited -- anyone but an administrator (issue #1432) -- and who it is: a row owned
     * by someone else and in a workflow offers no Delete, which would only be refused ([mayDeleteForm], issue #1452).
     */
    var limitedDelete: Boolean
    var selfUserId: Long?

    /** The gedra id of a row to flash briefly -- the form just saved on the edit page (issue #592); null for
     *  none. The flash is a one-shot CSS animation on the row, so it fades on its own. */
    var highlightId: String?

    /**
     * Whether to draw the User column (issue #562): true for a caller who administers other users, whose rows
     * carry an owner. An ordinary caller's rows are all their own, so the column would say one name over and
     * over -- and the backend sends no owner for them anyway.
     */
    var showOwner: Boolean

    /**
     * Whether to draw the Client column (issue #668): true for a caller who administers across clients
     * (`allClients`), whose listing spans clients. Every row already carries its client, so this is purely which
     * callers see the column -- the cross-client counterpart of [showOwner].
     */
    var showClient: Boolean

    /** Opens the core details workflow's read-only "View Info" view for a form (issue #694), from which its Edit toggle edits. */
    var onCoreDetailsView: (String) -> Unit

    /** The `href` of the core details workflow's **edit-mode** page for a form (issue #694) -- what the Needs Info / Invalid
     *  status chip links to, landing straight on the fields and bypassing the read-only view. */
    var coreDetailsEditHref: (String) -> String

    /**
     * The workflow column's summary (issue #791): what it may show, over every form the caller may see. Empty
     * means no column at all, even for rows that would show nothing.
     */
    var workflowSummary: List<WorkflowSummaryEntry>

    /** What a row with no workflows shows (issue #791): the client's Markdown copy, or null for a dash. */
    var noWorkflowsCopy: String?

    /** The workflow cell's words (issue #1598): its verbs and its muted links' reasons. Unset reads as shipped. */
    var workflowWords: WorkflowCellWords?

    /**
     * How the client draws each row's workflows (issue #1599): `split` adds a Your turn column beside the Workflows cell,
     * which then holds the rest. Unset reads as `split`, the default.
     */
    var workflowLayout: WorkflowLayout?

    /** The Your turn column's header (issue #1599), "To review (4)", worked out by `yourTurnHeader`. */
    var yourTurnHeaderText: String?

    /**
     * The `href` that opens normal workflow `workflowId` against form `gedraId` (issue #791), on `task` when given
     * (the current task of an engaged workflow, the last of a finished one).
     */
    var workflowHref: (gedraId: String, workflowId: String, task: String?, edit: Boolean, engage: Boolean) -> String

    /**
     * The workflow the listing is drilled into from the workflow pages (issue #792), or null. Then each row offers
     * **View Workflow** beside View Info, and a double-click on the row opens the workflow on that form.
     */
    var drillWorkflowId: String?

    /** Opens normal workflow `workflowId` on form `gedraId` (issue #792) -- on `task`, in edit mode when `edit`. */
    var onOpenWorkflow: (gedraId: String, workflowId: String, task: String?, edit: Boolean, engage: Boolean) -> Unit

    /** The form whose Delete is armed (showing the inline confirm), or null when none is. */
    var confirmingDeleteId: String?

    /** The form whose delete is in flight, for the confirm button's spinner. */
    var deletingId: String?

    /** Arms the inline delete confirm on a row. */
    var onArmDelete: (String) -> Unit

    /** Dismisses the inline delete confirm without deleting. */
    var onCancelDelete: () -> Unit

    /** Performs the delete of a form, then (the parent) reloads the page. */
    var onConfirmDelete: (String) -> Unit

    /** The column the list is currently sorted by (issue #666) -- a display trait id, or `updated` / `created`
     *  -- or null for the default order. Drives which header shows the sort arrow. */
    var sortColumn: String?

    /** Whether the current sort is descending. */
    var sortDescending: Boolean

    /** Called when a header sort changes: the new column (a trait id, or `updated`/`created`) and direction, or
     *  null when the sort is cleared (back to the default order). The parent re-fetches. */
    var onSort: (column: String?, descending: Boolean) -> Unit

    /**
     * The listing's columns (issue #1323), from its summary: the client's display columns in order, each with the
     * presentation its cells read through. Empty for a client that declares none.
     */
    var columns: List<ListingColumn>
}

val FormsTable = FC<FormsTableProps> { props ->
    // The display columns a client's trait-usage rules declared (issue #537), as the listing's summary says them
    // (issue #1323). A client with no usage rules has none, and `Contains` carries the identity, as it did before
    // this was configurable.
    val displayCols = props.columns
    // Draw the Status column, and offer "View Info", only when some row carries a core details status (issue #694): a
    // client with no core details workflow has none on any row, so an empty column or a dead-end action would say
    // nothing. (A persistent store's rows written before the core details workflow deriver existed carry none until
    // re-touched or batch-recomputed -- a documented, deferred gap.)
    val anyFormStatus = props.forms.any { it.second.formStatus != null }
    // Whether the Actions column has anything to carry (issue #726 review): View Info needs a core details workflow,
    // Delete needs its endpoint; with neither there is no column, not an empty one.
    val drill = props.drillWorkflowId
    val showActions = anyFormStatus || props.canDelete || drill != null
    // What the Updated and Created columns read their relative times against (issue #1141), and every display
    // column's presentation too (issue #1323), so a due date's "in 3h" moves with them.
    val now = useRelativeClock()
    val env = DisplayZone.scriptEnv(now)
    val columnsById = displayCols.associateBy { it.columnId }
    // Opens the drilled workflow on a row (issue #792), on the task its cell link would -- the current task of an
    // engaged form, ready to edit; the last of a finished one; the workflow itself for an eligible one.
    fun openWorkflow(id: String, items: List<WorkflowCellItem>) {
        val wf = drill ?: return
        val item = items.firstOrNull { it.entry.workflowId == wf }
        props.onOpenWorkflow(id, wf, item?.linkTask, item?.linkEdits == true, item?.linkEngages == true)
    }
    // A pending single-click open (issue #792): in a drilled listing a double-click opens the workflow, so the row's
    // own click waits out a double-click's window rather than navigating away underneath it.
    val clickTimer = useRef<Int>(null)
    // A click still waiting when the table goes away must not navigate afterwards -- the user has already left. An
    // effect is a coroutine React cancels on unmount, which is this wrappers version's cleanup (see DebugChoicePage).
    useEffectOnce {
        try {
            awaitCancellation()
        } finally {
            clickTimer.current?.let { clearFormsTimer(it) }
            clickTimer.current = null
        }
    }
    Table {
        size = "small"
        // Declared widths mean what they say (see `TableProps.tableLayout`): under the default auto layout the
        // User column's unbreakable email would take width from the two date columns, whose content is fixed
        // and cannot give way, and wrap them -- the failure the user table met first. `Contains`, the one
        // column with no width, takes what is left -- and the minimum width below guarantees it a real share,
        // so a card too narrow for the whole set scrolls the table rather than crushing that column.
        tableLayout = "fixed"
        pagination = false
        rowKey = "key"
        // Server-side sort (issue #666): antd reports the header the caller clicked and its direction. The
        // dataIndex it reports **is** the endpoint's sort key -- a display column's is namespaced
        // (`display_<column>`), which is exactly what keeps a column named like a fixed one from colliding
        // with it, so it is sent as-is. Order is undefined on the third click, which clears the sort.
        onChange = { _, _, sorter ->
            val order = sorter.order as? String
            val field = sorter.field as? String
            if (order == null || field == null) props.onSort(null, false) else props.onSort(field, order == "descend")
        }
        val cols = buildList {
            // Namespaced key: a column's name must not shadow the reserved row key ("key") or a fixed column
            // ("contains"/"owner"/"updated"/"created"/"actions") -- overwriting the row key would break which
            // form a click opens.
            // Sortable (issue #666): a display column orders by its value, the date columns by theirs. The
            // header arrow is antd's, controlled from `sortColumn`/`sortDescending`; the sort key sent to the
            // endpoint is the column's dataIndex -- namespaced for a display column, `updated`/`created` for a date.
            displayCols.forEach {
                // Drawn as a time column is (issue #1323): the presented text, with the value behind it on hover.
                add(timeColumn(sortableColumn(it.label, displayColKey(it.columnId), displayColumnWidthOf(it.width), props.sortColumn, props.sortDescending)))
            }
            // What lists the form's parts. With no display column it is the row's identity, so it comes first, as the
            // column pinned left; otherwise it follows the columns a reader acts in.
            val contains = sortableColumn("Contains", GSORT.contains, null, props.sortColumn, props.sortDescending)
            if (displayCols.isEmpty()) add(contains)
            // The columns a reader acts in come first after the client's own: the workflows, then the status. On a demo
            // screen about 1100 pixels wide they are then in view without scrolling sideways.
            // The workflow column (issue #791): drawn when the summary names any workflow -- decided over every form
            // the caller may see, not this page, so it does not come and go as a search narrows.
            if (props.workflowSummary.isNotEmpty()) {
                // In the split layout (issue #1599), the caller's turn has a column of its own, sortable so their work
                // comes to the top, and the Workflows cell holds the rest.
                val split = (props.workflowLayout ?: WorkflowLayout.split) == WorkflowLayout.split
                if (split) add(yourTurnColumn(props))
                add(workflowColumn(props, if (split) WorkflowCellPart.rest else WorkflowCellPart.all))
            }
            // The global status column (issue #694): a fixed, non-sortable column (its sort/filter is
            // deferred to #695), rendering a status chip and a CTA on the unfinished rows.
            if (anyFormStatus) add(statusColumn(props))
            if (displayCols.isNotEmpty()) add(contains)
            if (props.showOwner) add(ownerColumn(props.sortColumn, props.sortDescending))
            // The Client ID column (issue #668), for a cross-client (`allClients`) caller, reading each row's own
            // `client`. Sortable by the row's client protocol field (`allClients`-only on the backend, as the
            // column is), keyed on `GSORT.client` -- both the row-data key and the endpoint's sort key. Headed as an id,
            // since an id is what it shows and sorts by (issue #1438).
            if (props.showClient) add(sortableColumn("Client ID", GSORT.client, 140, props.sortColumn, props.sortDescending))
            // Relative times (issue #1141), with the exact one on hover: `23h 59m ago` at the widest (86px).
            add(timeColumn(sortableColumn("Updated", GSORT.updated, 110, props.sortColumn, props.sortDescending)))
            add(timeColumn(sortableColumn("Created", GSORT.created, 110, props.sortColumn, props.sortDescending)))
            // View Info (core details workflow clients) and Delete (where its endpoint is on the surface). With "View
            // All" gone (issue #726) the column can have nothing to show -- a no-core-details client whose caller
            // cannot delete -- and then it is not drawn at all: an empty column pinned right would be a blank sticky
            // band whose shadow overlays every scrolled row. The row click is the open there.
            if (showActions) add(actionsColumn(props, showCoreDetails = anyFormStatus,
                onViewWorkflow = drill?.let { ::openWorkflow }))
        }
        // Pinned while the table scrolls sideways (issue #726 follow-up): the first column -- the client's first
        // display column, or `Contains` when it declares none, either way the row's identity -- stays on the
        // left, and Actions, when drawn, stays on the right, so a row can be told apart and acted on at any
        // scroll position rather than the identity leaving the viewport just as Actions arrives. antd renders a
        // `fixed` column as sticky, which needs only the `scroll.x` set below.
        cols.first().fixed = "left"
        if (showActions) cols.last().fixed = "right"
        columns = cols.toTypedArray()
        scroll = minTableWidth(cols)
        dataSource = props.forms.map { (id, summary) ->
            val row: dynamic = js("({})")
            row.key = id
            // Each declared column's value for this row, read through its presentation (issue #1323), under the same
            // namespaced key as its column; a blank cell where the row has none. A reworded value is on hover.
            summary.displayValues.forEach {
                val key = displayColKey(it.columnId)
                val column = columnsById[it.columnId]
                val shown = presentedValue(it, column, env)
                row[key] = shown.ifBlank { "—" }
                // A user's name needs no tip: the id behind it says nothing more to a reader (issue #1937).
                if (column?.user != true) presentedCellTip(it, shown)?.let { tip -> row[timeTipKey(key)] = tip }
            }
            row.contains = summary.traitLabels.joinToString(", ")
            summary.updatedAt?.let {
                row.updated = formatRelativeTime(it, now)
                row[timeTipKey(GSORT.updated)] = formatTimestamp(it)
            }
            summary.createdAt?.let {
                row.created = formatRelativeTime(it, now)
                row[timeTipKey(GSORT.created)] = formatTimestamp(it)
            }
            row.ownerName = summary.ownerName
            row.ownerEmail = summary.ownerEmail
            row.ownerPersona = summary.ownerPersona
            row.ownerPersonaSuffix = summary.ownerPersonaSuffix
            row.ownerClient = summary.client
            // The Client column reads this under its `GSORT.client` dataIndex (issue #668).
            row[GSORT.client] = summary.client.ifBlank { "—" }
            // The workflow cell's items (issues #791, #1598), weighed and joined to the summary here so the cell only
            // draws -- its verbs in the row's own client's words.
            row.wfItems = workflowCellOf(
                summary, props.workflowSummary, props.ctaKeywordsByClient?.get(summary.client) ?: props.ctaKeywords.orEmpty(),
                props.workflowWords ?: WorkflowCellWords(), now,
            )
            // Whose form it is (issue #1432), so the actions cell asks who may delete it without searching the rows.
            row.ownerId = summary.ownerId
            // And its state, so the same cell asks whether it is in a workflow (issue #1452).
            row.states = summary.states
            // The core details status for the fixed Status column (issue #694): its chip label + colour class, and
            // whether it warrants the CTA (anything but Valid). Absent on a row with no core details state.
            summary.formStatus?.let {
                // In the row's own client's words (issue #1596): another client's in the cross-client view.
                val words = props.ctaKeywordsByClient?.get(summary.client) ?: props.ctaKeywords.orEmpty()
                row.svyLabel = formStatusLabel(it, words)
                row.svyPstat = it.pstat
                // The unfinished chip links straight into the core details workflow's edit mode; a workflow's Needs
                // Review or Finished chip (issue #789) opens the workflows behind it instead; Valid is a plain chip.
                val cfact = it.singletonCfact
                when {
                    cfact != null -> {
                        row.svyCfact = cfact
                        row.svyGedraId = id
                    }
                    it != FormStatus.valid -> row.svyEditHref = props.coreDetailsEditHref(id)
                }
            }
            row
        }.toTypedArray()
        onRow = { record, _ ->
            val handlers: dynamic = js("({})")
            // The row click is the default open (issue #694): the core details workflow's "View Info" where the client
            // has a core details workflow -- the friendlier on-boarding view, with its Edit toggle and a "Raw edit"
            // escape -- else the raw read-only view. The same signal gates the Status column and the View Info action,
            // so the three can never disagree about whether a core details workflow exists (it is a proxy read off the
            // loaded rows; a persistent store's pre-deriver rows fall back to the raw view until re-touched or
            // batch-recomputed).
            val open = {
                val id = record.key as String
                if (anyFormStatus) props.onCoreDetailsView(id) else props.onView(id)
            }
            if (drill == null) {
                handlers.onClick = open
            } else {
                handlers.onClick = {
                    clickTimer.current?.let { clearFormsTimer(it) }
                    clickTimer.current = setFormsTimer({ clickTimer.current = null; open() }, rowDoubleClickMs)
                }
                handlers.onDoubleClick = {
                    clickTimer.current?.let { clearFormsTimer(it) }
                    clickTimer.current = null
                    openWorkflow(record.key as String, record.wfItems.unsafeCast<List<WorkflowCellItem>>())
                }
            }
            handlers.style = js("({ cursor: 'pointer' })")
            // The just-saved form flashes on arrival from the edit page (issue #592).
            if (props.highlightId != null && record.key == props.highlightId) {
                handlers.className = "forms-row-highlight"
            }
            handlers
        }
    }
}

/**
 * The per-row Actions column (issue #417): **View Info** (the core details workflow's read-only view; offered when the
 * client has a core details workflow, issue #694) and Delete when its endpoint is on the surface. The former "View All"
 * is gone (issue #726): it duplicated the row click. Delete arms an inline confirm on the row it belongs to rather than
 * acting on the first click. `onCell` stops a click anywhere in this cell from bubbling to the row's own click handler,
 * so using an action never also opens the view. The cell content is a component ([FormRowActions]) rendered per row,
 * since the render callback must return a React node.
 */
private fun actionsColumn(
    props: FormsTableProps,
    showCoreDetails: Boolean,
    onViewWorkflow: ((String, List<WorkflowCellItem>) -> Unit)? = null,
): dynamic {
    // Its links stacked, one a line (issue #1599), so the column takes half the width it did side by side -- wider in a
    // drilled listing (issue #792), whose View Workflow is the longest.
    val c = column("Actions", "actions", if (onViewWorkflow != null) 165 else 115)
    // Any click inside the actions cell is for an action, not for opening the row -- keep it from reaching the
    // row's onClick.
    c.onCell = {
        val cellProps: dynamic = js("({})")
        cellProps.onClick = { event: dynamic -> event.stopPropagation() }
        cellProps
    }
    c.render = fun(_: dynamic, record: dynamic, _: dynamic): dynamic {
        val id = record.key as String
        val items = record.wfItems.unsafeCast<List<WorkflowCellItem>>()
        return FormRowActions.create {
            this.id = id
            this.onViewWorkflow = onViewWorkflow?.let { open -> { open(id, items) } }
            this.showCoreDetails = showCoreDetails
            this.onCoreDetailsView = props.onCoreDetailsView
            this.canDelete = props.canDelete && mayDeleteForm(
                record.ownerId as? Long, props.selfUserId, props.limitedDelete,
                // Typed before the call, which the compiler calls needless: an extension called on a `dynamic` is a JS method
                // call, and there is no such method.
                record.states.unsafeCast<Any?>().toJsonListOfMaps(),
            )
            this.otherOwner = otherOwnerLabel(
                record.ownerId as? Long, props.selfUserId, record.ownerName as? String, record.ownerEmail as? String,
            )
            this.confirming = props.confirmingDeleteId == id
            this.deleting = props.deletingId == id
            this.onArmDelete = props.onArmDelete
            this.onCancelDelete = props.onCancelDelete
            this.onConfirmDelete = props.onConfirmDelete
        }
    }
    return c
}

/**
 * The global status column (issue #694): a status chip which, on an unfinished (Invalid / Needs Info) row,
 * **is itself the link** straight into the core details workflow's edit mode -- a real `<a href>`, so it is keyboard
 * reachable and can open in a new tab; Valid is a plain chip. Like [actionsColumn], `onCell` stops a click inside the
 * cell from reaching the row's own handler, so following the chip does not also open the raw view. A row with no core
 * details status renders an em dash. The chip label/colour and the edit href are read off the row (set in the
 * dataSource above), so the table stays free of the `FormStatus` enum itself.
 */
private fun statusColumn(props: FormsTableProps): dynamic {
    val c = column("Status", "status", 150)
    c.onCell = {
        val cellProps: dynamic = js("({})")
        cellProps.onClick = { event: dynamic -> event.stopPropagation() }
        cellProps
    }
    c.render = fun(_: dynamic, record: dynamic, _: dynamic): dynamic {
        return FormStatusCell.create {
            this.label = record.svyLabel as? String
            this.pstat = record.svyPstat as? String
            this.editHref = record.svyEditHref as? String
            this.cfact = record.svyCfact as? String
            this.gedraId = record.svyGedraId as? String
        }
    }
    return c
}

private external interface FormStatusCellProps : Props {
    /** The status chip's label ("Valid"/"Needs Info"/"Invalid"), or null for a row with no core details status. */
    var label: String?
    /** The [PSTAT] colour class for the chip; null falls back to the neutral colour. */
    var pstat: String?
    /** The core details edit-mode href the chip links to on an unfinished row; null makes it a plain chip. */
    var editHref: String?
    /** On a Needs Review / Finished chip (issue #789): the singleton cfact whose workflows its click lists. */
    var cfact: String?
    /** The form the chip belongs to, for that lookup. */
    var gedraId: String?
}

/** One Status cell: the coloured chip -- a link straight into the core details workflow's edit mode on an unfinished row. */
private val FormStatusCell = FC<FormStatusCellProps> { props ->
    val label = props.label
    val cls = ClassName("op-status " + (props.pstat ?: PSTAT.info))
    val href = props.editHref
    val cfact = props.cfact
    val gedraId = props.gedraId
    when {
        label == null -> +"—"
        cfact != null && gedraId != null -> SingletonChip {
            this.label = label
            this.pstat = props.pstat
            this.cfact = cfact
            this.gedraId = gedraId
        }
        href != null -> a {
            className = cls
            this.href = href
            // Belt and braces with the column's onCell: the chip's own click must not also open the row.
            onClick = { it.stopPropagation() }
            +label
        }
        else -> span {
            className = cls
            +label
        }
    }
}

/**
 * The User column (issue #562), for a caller who sees other users' documents: the owner's name with the email
 * in small type beneath, or either alone. The backend sends `ownerName` only when the account has a name
 * that is not its email, so the cell renders what arrives rather than comparing the two; and to a visitor of a shared
 * demo it sends no other person's email (issue #2039), so there the name stands alone. After the first line --
 * the name, or the email when there is none -- a small tag says which of the person's users owns it (issue #1097):
 * `Admin`, `Member B` (`personaTag`; none for a plain member), a pill rather than bracketed text so it never reads as
 * part of the name, with the full label (`userKeyLabel`) on hover.
 *
 * Theme: #VPRIV.
 */
private fun ownerColumn(sortColumn: String?, descending: Boolean): dynamic {
    // Sortable by the owner name (issue #666); the cell still renders the name-over-email block, so the sort key
    // is the column's `owner` dataIndex while the render reads `ownerName`/`ownerEmail` off the row.
    // 240 rather than 200 so a name and its persona tag (issue #1097) usually share the first line.
    val c = sortableColumn("User", GSORT.owner, 240, sortColumn, descending)
    c.render = fun(_: dynamic, record: dynamic, _: dynamic): dynamic = FormOwnerCell.create {
        name = record.ownerName as? String
        email = record.ownerEmail as? String
        persona = record.ownerPersona as? String
        personaSuffix = (record.ownerPersonaSuffix as? String).orEmpty()
        client = (record.ownerClient as? String).orEmpty()
    }
    return c
}

private external interface FormOwnerCellProps : Props {
    var name: String?
    var email: String?
    var persona: String?
    var personaSuffix: String
    var client: String
}

private val FormOwnerCell = FC<FormOwnerCellProps> { props ->
    val email = props.email
    val name = props.name
    val first = name ?: email
    if (first == null) {
        +"—"
        return@FC
    }
    val persona = props.persona
    // The first line, whichever it is, carries the tag: so an owner with no name reads `ada@… (Admin)`.
    fun ChildrenBuilder.firstLine(text: String) {
        +text
        val tag = persona?.let { personaTag(it, props.personaSuffix) } ?: return
        // An ordinary space before the tag is where the line may break, so in a narrow column the tag moves whole to
        // the next line rather than running past the cell's edge.
        +" "
        span {
            className = ClassName("owner-persona")
            title = userKeyLabel(props.client, persona, props.personaSuffix, name)
            +tag
        }
    }
    div {
        firstLine(first)
        if (name != null && email != null) {
            span {
                className = ClassName("owner-email")
                +email
            }
        }
    }
}

/** The one row's action buttons, resolved to this row's id -- see [actionsColumn]. */
private external interface FormRowActionsProps : Props {
    var id: String
    /** Opens the drilled workflow on this form (issue #792); null outside a drilled listing. */
    var onViewWorkflow: (() -> Unit)?
    var showCoreDetails: Boolean
    var onCoreDetailsView: (String) -> Unit
    var canDelete: Boolean
    /** Whose the form is when it is not the caller's (issue #1452), for the delete question; null otherwise. */
    var otherOwner: String?
    var confirming: Boolean
    var deleting: Boolean
    var onArmDelete: (String) -> Unit
    var onCancelDelete: () -> Unit
    var onConfirmDelete: (String) -> Unit
}

private val FormRowActions = FC<FormRowActionsProps> { props ->
    val words = useShellFacts().formWords
    span {
        // Stacked, one link a line (issue #1599): the forms list is short of width, not of height.
        className = ClassName("row-actions row-actions-stacked")
        // The drilled workflow on this form (issue #792), first: it is what the listing was opened to reach.
        props.onViewWorkflow?.let { view ->
            Button {
                type = "link"
                size = "small"
                onClick = { view() }
                +"View Workflow"
            }
        }
        // The core details workflow's read-only on-boarding view (issue #694) -- only where the client has a core details workflow.
        if (props.showCoreDetails) {
            Button {
                type = "link"
                size = "small"
                onClick = { props.onCoreDetailsView(props.id) }
                +"View Info"
            }
        }
        if (props.canDelete) {
            // A popover anchored to the link rather than an inline question (issue #1049): the actions column can sit
            // past a narrow window's edge, and an inline question there left its answers off screen. It opens to the
            // link's left, level with its row, so it stays inside the table's drawn area -- opening below ran past the
            // bottom of a short table -- and antd flips it when that would leave the visible area. It names where
            // the delete acts.
            Popconfirm {
                title = deleteRowQuestion(props.id, props.otherOwner, words)
                okText = "Delete"
                cancelText = "Cancel"
                placement = "left"
                open = props.confirming
                onOpenChange = { open -> if (open) props.onArmDelete(props.id) else props.onCancelDelete() }
                onConfirm = { props.onConfirmDelete(props.id) }
                okButtonProps = js("({ danger: true })")
                Button {
                    type = "link"
                    size = "small"
                    danger = true
                    loading = props.deleting
                    +"Delete"
                }
            }
        }
    }
}

/**
 * What the width-less `Contains` column is guaranteed under the fixed layout, in px -- see [minTableWidth]. Trimmed from
 * 200 (issue #1599): its trait names wrap, and the listing is short of width.
 */
private const val containsMinWidth = 160

/** A display column's width, in px: trimmed from 160 (issue #1599), as the listing gained its Your turn column. */
private const val displayColumnWidth = 144

/**
 * A display column's width for the size its client named (issue #1855), in px: [displayColumnWidth] for `normal`, room
 * for a short id for `narrow`, and room for a long value for `wide`. Pure, and covered under `jsNodeTest`.
 */
fun displayColumnWidthOf(width: ColumnWidth): Int = when (width) {
    ColumnWidth.narrow -> 96
    ColumnWidth.normal -> displayColumnWidth
    ColumnWidth.wide -> 224
}

/**
 * The table's minimum width as an antd `scroll` config: every declared column width plus [containsMinWidth]
 * for the one column declared without one. Above this the width-less column absorbs the extra; below it the
 * table scrolls inside its wrapper, so no card width crushes a column to nothing.
 */
private fun minTableWidth(cols: List<dynamic>): dynamic {
    val declared = cols.sumOf { (it.width as? Int) ?: 0 }
    val scroll: dynamic = js("({})")
    scroll.x = declared + containsMinWidth
    return scroll
}

/** The antd row/column key for a display column: its name (issue #1490), namespaced so it cannot shadow the reserved
 *  row key ("key") or the fixed "contains"/"owner"/"updated"/"created"/"actions" columns (issue #537). */
private fun displayColKey(columnId: String): String = GSORT.displayColumnPrefix + columnId

/**
 * An antd column that sorts server-side (issue #666): `sorter = true` with a **controlled** `sortOrder`, so the
 * arrow reflects [sortColumn]/[descending] the parent holds rather than antd sorting the page itself. The
 * [dataIndex] is both the row-data key and the endpoint's sort key -- namespaced (`display_<column>`) for a
 * display column, so it cannot be read as a fixed `updated`/`created` column.
 */
private fun sortableColumn(
    title: String,
    dataIndex: String,
    width: Int?,
    sortColumn: String?,
    descending: Boolean,
): dynamic {
    val c = column(title, dataIndex, width)
    c.sorter = true
    // The dataIndex is the endpoint's sort key (a display column's is namespaced); the arrow shows only on it.
    c.sortOrder = if (sortColumn == dataIndex) (if (descending) "descend" else "ascend") else null
    return c
}

/**
 * [c], drawn as a time: its cell's text with the exact time on hover (issue #1141) -- and, for a display column, with
 * the value its presentation reworded (issue #1323). A row with nothing filed under the tip key has no tooltip.
 */
private fun timeColumn(c: dynamic): dynamic {
    c.render = timeColumnRender(timeTipKey(c.dataIndex as String))
    return c
}

/** Builds an antd column config `{ title, dataIndex, key, width? }`. */
private fun column(title: String, dataIndex: String, width: Int?): dynamic {
    val c: dynamic = js("({})")
    c.title = title
    c.dataIndex = dataIndex
    c.key = dataIndex
    if (width != null) c.width = width
    return c
}

private external interface SingletonChipProps : Props {
    var label: String
    var pstat: String?
    var cfact: String
    var gedraId: String
}

/**
 * A Needs Review / Finished chip (issue #789): a button-like chip that opens a popover listing the workflows behind
 * it -- each one's name and what its current task asks of *this* caller (the approve button's words for a reviewer,
 * a wait for anyone else). Fetched the first time it opens, not for every row: the answer is per caller and per
 * form, and most chips are never opened.
 */
private val SingletonChip = FC<SingletonChipProps> { props ->
    var open by useState(false)
    var workflows by useState<List<SingletonWorkflow>?>(null)
    var failed by useState<String?>(null)
    // Which load is the latest: a reopen starts a new one, and an older answer arriving after it is dropped.
    val loadSeq = useRef(0)

    // Fetched on every open, not once: the row can stay mounted while a reviewer acts elsewhere, and the status
    // alone does not say so (open findings keep a form at Needs Review). The last answer stays up meanwhile.
    fun load() {
        val seq = (loadSeq.current ?: 0) + 1
        loadSeq.current = seq
        chipScope.launch {
            try {
                val fresh = WorkflowApi.fetchSingletonWorkflows(props.gedraId, props.cfact)
                if (loadSeq.current == seq) {
                    workflows = fresh
                    failed = null
                }
            } catch (e: Throwable) {
                if (loadSeq.current == seq) failed = userFacingError(e).text
            }
        }
    }

    Popover {
        this.open = open
        trigger = "click"
        placement = "bottomLeft"
        title = props.label
        onOpenChange = { next ->
            open = next
            if (next) load()
        }
        content = SingletonChipBody.create {
            this.workflows = workflows
            this.failed = failed
        }
        // A real button, so the chip is reachable and operable from the keyboard like any control; styled as a
        // chip (`button.op-status`). The type is set as a plain attribute, as the catalog does, so the chip can
        // never submit a form it ends up inside.
        button {
            className = ClassName("op-status " + (props.pstat ?: PSTAT.info))
            asDynamic()["type"] = "button"
            onClick = { it.stopPropagation() }
            +props.label
        }
    }
}

private external interface SingletonChipBodyProps : Props {
    var workflows: List<SingletonWorkflow>?
    var failed: String?
}

/** What the chip's popover shows: loading, a failure, or one line per workflow -- its name, then its action. */
private val SingletonChipBody = FC<SingletonChipBodyProps> { props ->
    val workflows = props.workflows
    when {
        props.failed != null -> p { className = ClassName("error-text"); +props.failed!! }
        workflows == null -> p { +"Loading\u2026" }
        workflows.isEmpty() -> p { +"No workflow is behind this status any more." }
        else -> ul {
            className = ClassName("chip-workflows")
            workflows.forEach { wf ->
                li {
                    key = wf.workflowId.unsafeCast<Key>()
                    strong { +wf.label }
                    wf.actionText?.let { +" \u2014 $it" }
                }
            }
        }
    }
}

private val chipScope = MainScope()

/**
 * Which of a row's workflow links a cell draws (issue #1599): [all] of them (the `combined` layout), only the caller's
 * turn (the `split` layout's Your turn column), or the [rest] beside it.
 */
private enum class WorkflowCellPart { all, yourTurn, rest }

/**
 * The workflow column (issues #791, #1598, #1599): each row's workflows weighed by what they ask of the viewer,
 * strongest first -- all of them, or in the split layout the rest beside the Your turn column. Like [statusColumn],
 * `onCell` stops a click in the cell from also opening the row.
 */
private fun workflowColumn(props: FormsTableProps, part: WorkflowCellPart): dynamic =
    workflowCellColumn(column("Workflows", "workflows", 240), props, part)

/**
 * The split layout's Your turn column (issue #1599): only the links that are the caller's turn, never folded. Sorts on
 * the backend by how many of a form's steps wait on the caller ([GSORT.yourTurn]), most first on the first click, so
 * their work comes to the top. Headed by the keyword in use, with the count ([yourTurnHeader]).
 */
private fun yourTurnColumn(props: FormsTableProps): dynamic {
    val c = sortableColumn(props.yourTurnHeaderText ?: "Your turn", GSORT.yourTurn, 200, props.sortColumn, props.sortDescending)
    c.sortDirections = arrayOf("descend", "ascend")
    return workflowCellColumn(c, props, WorkflowCellPart.yourTurn)
}

/** [c], drawn as a workflow cell of [part]; a click in it does not also open the row. */
private fun workflowCellColumn(c: dynamic, props: FormsTableProps, part: WorkflowCellPart): dynamic {
    c.onCell = {
        val cellProps: dynamic = js("({})")
        cellProps.onClick = { event: dynamic -> event.stopPropagation() }
        cellProps
    }
    c.render = fun(_: dynamic, record: dynamic, _: dynamic): dynamic {
        return WorkflowCell.create {
            gedraId = record.key as String
            items = record.wfItems.unsafeCast<List<WorkflowCellItem>>()
            this.part = part
            noWorkflowsCopy = props.noWorkflowsCopy
            words = props.workflowWords ?: WorkflowCellWords()
            workflowHref = props.workflowHref
        }
    }
    return c
}

private external interface WorkflowCellProps : Props {
    var gedraId: String
    var items: List<WorkflowCellItem>
    var part: WorkflowCellPart
    var noWorkflowsCopy: String?
    var words: WorkflowCellWords
    var workflowHref: (String, String, String?, Boolean, Boolean) -> String
}

/** Which of a cell's popovers is open (issue #1598): its folded links, or the whole cell a narrow screen folds. */
private enum class CellPopover { more, all }

/**
 * One row's workflow cell (issues #791, #1598), each link drawn by its kind: the viewer's turn strong, with its verb;
 * one they could start outlined, with "Start"; a waiting one muted, saying why; a finished one small, with a check; one
 * not eligible small and faint, its link opening a dialog with the reasons since there is nowhere to go. A crowded cell
 * folds its last links behind a "+N" ([workflowCellFold]), never the viewer's turn; on a narrow screen the whole cell
 * folds to its counts (`app.css` chooses which shows). A popover of links heads each kind. Every word is the client's
 * copy ([WorkflowCellWords]). A row with nothing to show draws the client's copy for that.
 */
private val WorkflowCell = FC<WorkflowCellProps> { props ->
    var reasonsFor by useState<WorkflowCellItem?>(null)
    var popover by useState<CellPopover?>(null)
    val copyLinks = useShellFacts().copyLinkResolver()
    val all = props.items
    val words = props.words
    // The links this cell draws (issue #1599): the split layout gives the caller's turn a column of its own.
    val items = when (props.part) {
        WorkflowCellPart.all -> all
        WorkflowCellPart.yourTurn -> all.filter { it.kind == WorkflowCellKind.yourTurn }
        WorkflowCellPart.rest -> all.filter { it.kind != WorkflowCellKind.yourTurn }
    }

    fun ChildrenBuilder.link(it: WorkflowCellItem, look: String, tip: String? = null, content: ChildrenBuilder.() -> Unit) {
        if (it.workflow.category == WfColumnCategory.ineligible) {
            button {
                className = ClassName("wf-link $look")
                asDynamic()["type"] = "button"
                onClick = { _ -> popover = null; reasonsFor = it }
                tip?.let { t -> title = t }
                content()
            }
        } else {
            a {
                className = ClassName("wf-link $look")
                href = props.workflowHref(props.gedraId, it.entry.workflowId, it.linkTask, it.linkEdits, it.linkEngages)
                tip?.let { t -> title = t }
                // Followed in the app by the link itself: in a popover, a portal, the cell's stopPropagation keeps the
                // click from the router's listeners (see `installRouting`).
                onClick = { e -> followAppLink(e.nativeEvent) }
                content()
            }
        }
    }

    fun ChildrenBuilder.item(it: WorkflowCellItem) {
        div {
            className = ClassName("wf-cell-item")
            when (it.kind) {
                WorkflowCellKind.yourTurn, WorkflowCellKind.available -> {
                    link(it, "wf-w-${it.weight.name}") {
                        span { className = ClassName("wf-verb"); +it.verb.orEmpty() }
                        +it.entry.label
                    }
                    // Assigned to the viewer, or theirs as one of a pool (issue #1937): under the link, as a reason is.
                    it.note?.let { note -> div { className = ClassName("wf-reason"); +note } }
                }
                WorkflowCellKind.waiting -> {
                    // The reason is drawn under the link, so it is not repeated as a tooltip a screen reader reads twice.
                    link(it, "wf-w-waiting") { +it.entry.label }
                    it.reason?.let { reason ->
                        div {
                            className = ClassName("wf-reason")
                            // Copy, so drawn as the form draws it (issue #2017).
                            MarkdownInline { source = reason; linkResolver = copyLinks }
                        }
                    }
                }
                WorkflowCellKind.finished -> link(it, "wf-w-settled", tip = words.group(WorkflowCellKind.finished)) {
                    span { className = ClassName("wf-check"); +"\u2713" }
                    +it.entry.label
                }
                WorkflowCellKind.notAvailable -> link(it, "wf-w-settled wf-w-ineligible", tip = words.notAvailableTip) {
                    +it.entry.label
                }
            }
        }
    }

    fun ChildrenBuilder.more(which: CellPopover, label: String, shown: List<WorkflowCellItem>, extraClass: String) {
        Popover {
            open = popover == which
            trigger = "click"
            placement = "bottomLeft"
            title = if (which == CellPopover.all) words.allTitle else words.moreTitle
            onOpenChange = { isOpen -> popover = if (isOpen) which else null }
            content = WorkflowCellAll.create {
                this.items = shown
                groupTitle = words::group
                renderItem = { builder, it -> with(builder) { item(it) } }
            }
            button {
                className = ClassName("wf-cell-more $extraClass".trim())
                asDynamic()["type"] = "button"
                +label
            }
        }
    }

    // The Your turn column draws only its strong links, never folded: they are what the column is for.
    if (props.part == WorkflowCellPart.yourTurn) {
        items.forEach { item(it) }
        return@FC
    }
    if (items.isEmpty()) {
        // A row whose every link is in the Your turn column has nothing more to say here.
        if (all.isNotEmpty()) return@FC
        val copy = props.noWorkflowsCopy
        if (copy == null) span { +"\u2014" } else MarkdownInline { source = copy }
        return@FC
    }
    val (drawn, folded) =
        workflowCellFold(items, if (props.part == WorkflowCellPart.rest) WorkflowCellFoldAt.split else WorkflowCellFoldAt.combined)
    div {
        className = ClassName("wf-cell-full")
        drawn.forEach { item(it) }
        if (folded.isNotEmpty()) more(CellPopover.more, words.moreText(folded.size), folded, "")
    }
    more(CellPopover.all, workflowCellCounts(items, words) + " \u2026", items, "wf-cell-folded")
    Modal {
        open = reasonsFor != null
        title = reasonsFor?.let { words.whyNotAvailableText(it.entry.label) }
        onCancel = { reasonsFor = null }
        footer = null
        val reasons = reasonsFor?.reasons.orEmpty()
        if (reasons.isEmpty()) {
            p { +words.noReasons }
        } else {
            ul {
                className = ClassName("wf-reasons")
                reasons.forEachIndexed { i, r ->
                    li {
                        key = i.toString().unsafeCast<Key>()
                        MarkdownInline { source = r }
                    }
                }
            }
        }
    }
}

private external interface WorkflowCellAllProps : Props {
    var items: List<WorkflowCellItem>
    var groupTitle: (WorkflowCellKind) -> String
    var renderItem: (ChildrenBuilder, WorkflowCellItem) -> Unit
}

/**
 * A cell's links behind a count (issues #791, #1598), in cell order, each kind under its own heading -- so a popover of
 * links the form is not eligible for says "Not available", not a word for the classification's weight.
 */
private val WorkflowCellAll = FC<WorkflowCellAllProps> { props ->
    div {
        className = ClassName("wf-cell-all")
        props.items.groupBy { it.kind }.forEach { (kind, links) ->
            div { className = ClassName("wf-cell-group"); +props.groupTitle(kind) }
            links.forEach { props.renderItem(this, it) }
        }
    }
}

/** How long a drilled listing's row waits for a second click before its single click opens the form (issue #792). */
private const val rowDoubleClickMs = 250
