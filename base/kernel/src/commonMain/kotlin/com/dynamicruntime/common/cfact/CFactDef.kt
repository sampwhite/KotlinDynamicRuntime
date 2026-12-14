package com.dynamicruntime.common.cfact

import com.dynamicruntime.common.exception.KdrException
import com.dynamicruntime.common.http.request.SECT

/** Path and response field names for the cfact reference endpoint (issues #455, #488). */
@Suppress("ConstPropertyName")
object CFD {
    /**
     * The cfacts reference endpoint's path. In the kernel beside the field names for the reason #393 moved the
     * gedra paths there: the page that presents this is built from the same string the backend serves it
     * under, and a path spelled twice is a rename that empties a page.
     *
     * The `clientOperator` section (issue #488), moved down from `clientAdmin`. Reading what a cfact means --
     * and what it currently evaluates to -- is what somebody keeping a *client's* deployment running does, not
     * only a config author, so it belongs a rung below admin: `clientOperator` admits an operator **or** an
     * admin, still confined by scope, which is the confinement this needs since one client must not read what
     * another declared. The bare `operator` section would be wrong for the opposite reason `clientAdmin` was:
     * it is for somebody running the *deployment* and takes `allClients`, which a client's own operator lacks.
     */
    const val cfactsPath = "/${SECT.clientOperator}/cfacts"

    /** The one field of the [CFactDef] reference's response: the assembled Markdown document. */
    const val markdown = "markdown"

    /** Schema type name for the reference response ({ [markdown] }). */
    const val referenceType = "CFactReference"
}

/**
 * A cfact's **cscope** (issue #2088): the subject a declared cfact is about, which decides both what may give it and
 * which tests can see it. Every cfact has one, the platform's and a client's, declared under the key `scope`, and the
 * configuration is checked at both ends when it loads: a producer may give only a cfact of its own cscope, and a test
 * may name only cfacts of the cscopes its place sees. Without it, a test could name a cfact that is never present where
 * the test is judged, and be silently never true -- the failure the declaration rule exists to prevent.
 *
 * "cscope" is the coined word for the concept, as "cfact" is for the fact, so "the form cscope" is never mistaken for
 * another sense of form or scope. Each entry names a subject; one for each further kind of Gedra record (user data, a
 * container workflow's record) is expected beside [form] when such a record has cfacts of its own.
 */
@Suppress("EnumEntryName")
enum class CScope(
    /** What a cfact of this cscope is about, in words for a message: "the caller". */
    val words: String,
) {
    /**
     * About the caller and the node, worked out from the request alone: whether they are signed in, how far their
     * administration reaches, a user label they hold. The same whatever is being looked at.
     */
    caller("the caller"),

    /**
     * About one task as it is shown to one person, never stored: whether it is the next step, and what the task's
     * functions say of the person looking -- a reviewer, a step's assignee -- and whether they own the form.
     */
    task("a task, as it is shown to the person looking"),

    /**
     * About a form's engagement in one workflow: what the workflow's functions conclude from its data, and the approvals
     * given. Not named `workflow`, which a container workflow's own record would make ambiguous.
     */
    engagement("a form's engagement in one workflow"),

    /**
     * About a form, kept with it: what the core details workflow concludes from its data, and what its workflows give it,
     * such as `kdr:finished`.
     */
    form("a form"),
    ;

    companion object {
        /** The cscope named [name], or null when there is none. */
        fun of(name: String?): CScope? = entries.firstOrNull { it.name == name }
    }
}

/**
 * One declared cfact: the name an expression may write, the group it presents under, and what makes it
 * true (issue #455).
 *
 * **Declaring is what makes a name writable.** [CFactParser] refuses any name outside the registered set,
 * so the registry is not documentation that happens to exist -- it is the thing that turns a typo into a
 * refused boot instead of a menu item shown to everybody (see [CFactNot] for why a mistyped negation is the
 * dangerous direction).
 *
 * **Only components and clients declare, never an activity.** A client declares up front whatever a workflow
 * it plans to build will need. The cost is a declaration ahead of time, and what it buys is that the known
 * set does not vary by activity: if the registry could grow while something ran, "unknown cfact" would mean
 * either a typo *or* a name belonging to something not loaded here, and the safe answer to that ambiguity is
 * to allow -- which would weaken the check exactly where it matters. Static per deployment and client keeps
 * "unknown" unambiguously wrong.
 */
class CFactDef(
    /**
     * The name an expression writes. Not namespaced by [group]: an author should not have to write the group
     * every time, and two things called `active` that mean different things is a modeling problem better
     * refused than silently namespaced apart.
     *
     * **Unique within what a client sees, whatever its [scope], not across clients.** An expression never writes
     * the cscope, so one name is one cfact wherever it is tested. A component's name is refused a second declaration, and
     * a client may not take a name a component declared -- but two clients may each declare `underAudit` and
     * mean different things by it, and that is allowed on purpose rather than by omission.
     *
     * Refusing it would make one client's boot fail because of what *another* client declared, which leaks:
     * a client could learn what its neighbors are building by trying names until one was refused. The two
     * registries cannot see each other, so nothing is ambiguous at the point an expression is parsed, and the
     * cost is paid only later -- a name promoted to a component-level declaration collides with every client
     * already using it. The mature answer is an operator report of the conflicts that exist, so we can
     * suggest a rename to the client concerned; refusing at boot is not it. The same reasoning a trait id
     * gets, and for the same reason.
     */
    val name: String,
    /**
     * The thematic group this presents under -- a **friendly label**, metadata only.
     *
     * It has no effect on names, on matching, or on validation. It exists so a page listing what a deployment
     * knows can be read in sections rather than as one alphabetical wall.
     */
    val group: String,
    /**
     * What makes this cfact **true** -- not what it means.
     *
     * Somebody writing an expression is trying to predict when it fires, so "true when the caller holds
     * `admin`, or `operator` by the ladder" is useful where "admin-ness" is not. This is the difference
     * between a discovery endpoint people use and one they read once.
     */
    val description: String,
    /**
     * Whether this cfact is **delivered to the frontend** (issue #564), so a `g-visibleWhen` expression naming
     * it can be evaluated client-side.
     *
     * Default false: a cfact crosses the wire only by opting in, which keeps a client's private vocabulary off
     * it (the concern `UiBlockService` raised against putting whole cfact sets on the wire). A boot check
     * refuses a `g-visibleWhen` that names a cfact this is not set on -- such a gate would silently fail closed
     * on the frontend, hiding the field from the very callers meant to see it.
     */
    val toFrontend: Boolean = false,
    /**
     * The user label that gives this cfact (issue #2076): present for a request while the user acting holds the label,
     * absent otherwise and for a caller backed by no user. Only a client's own cfact may name one, and only a label the
     * client suggests, since labels are the client's; null for a cfact something else sets.
     *
     * It is a fact about the caller, so every rule over the request's facts may name it -- a form type's `setWhen`, a
     * lock's `overrideWhen` -- where before only a task's `userHasLabel` function could test a label, and only on its
     * task.
     */
    val userLabel: String? = null,
    /**
     * The cfact's cscope (issue #2088): what it is about, so what may give it and which tests can see it. Last, and
     * written by name at every declaration, so a reader sees it without counting arguments.
     */
    val scope: CScope,
) {
    init {
        if (userLabel != null && scope != CScope.caller) {
            throw KdrException.mkConv(
                "The cfact '$name' is given by the user label '$userLabel' but is about ${scope.words}. A label is held by " +
                    "the caller, so a fact it gives is about ${CScope.caller.words} (scope '${CScope.caller.name}').",
            )
        }
        if (userLabel != null && (userLabel.isBlank() || userLabel != userLabel.trim())) {
            throw KdrException.mkConv(
                "The cfact '$name' is given by the user label '$userLabel', which is not a label: a label is written " +
                    "once, trimmed, and is not blank.",
            )
        }
        if (!isCFactName(name)) {
            throw KdrException.mkConv(
                "'$name' cannot be a cfact name. A name is one or more letters, digits, '_' or '.', which is " +
                    "exactly what an expression can spell -- a name an expression cannot write could never be " +
                    "referred to. (A leading '${CFACT.literal}' marks a literal such as ${CFACT.alwaysName}, " +
                    "which is not a cfact at all.)",
            )
        }
    }

    override fun toString(): String = name
}
