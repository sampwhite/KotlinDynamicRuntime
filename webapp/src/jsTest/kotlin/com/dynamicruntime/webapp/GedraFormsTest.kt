package com.dynamicruntime.webapp

import com.dynamicruntime.common.counter.CTR
import com.dynamicruntime.common.gedra.workflow.WFS
import com.dynamicruntime.common.gedra.workflow.WCOL
import com.dynamicruntime.common.gedra.workflow.WAGG
import com.dynamicruntime.common.gedra.workflow.WfColumnCategory
import com.dynamicruntime.common.gedra.workflow.WfEntry
import com.dynamicruntime.common.gedra.workflow.WfPhase
import com.dynamicruntime.common.home.HMENU
import com.dynamicruntime.common.user.PERSONA
import com.dynamicruntime.common.endpoint.EI
import com.dynamicruntime.common.endpoint.EP
import com.dynamicruntime.common.gedra.GSORT
import com.dynamicruntime.common.endpoint.HttpMethod
import com.dynamicruntime.common.gedra.DUF
import com.dynamicruntime.common.gedra.GDF
import com.dynamicruntime.common.gedra.GE
import com.dynamicruntime.common.gedra.GT
import com.dynamicruntime.common.gedra.GED
import com.dynamicruntime.common.gedra.GEP
import com.dynamicruntime.common.gedra.GPF
import com.dynamicruntime.common.gedra.GedraDataType
import com.dynamicruntime.common.gedra.UF
import com.dynamicruntime.common.gedra.ListingColumn
import com.dynamicruntime.common.gedra.UsageKind
import com.dynamicruntime.common.util.ScriptEnv
import com.dynamicruntime.common.util.ScriptZone
import kotlinx.datetime.FixedOffsetTimeZone
import kotlinx.datetime.UtcOffset
import kotlin.time.Instant
import com.dynamicruntime.common.gedra.GedraEditAction
import com.dynamicruntime.common.gedra.workflow.CDF
import com.dynamicruntime.common.gedra.workflow.WSC
import com.dynamicruntime.common.gedra.workflow.WFD
import com.dynamicruntime.common.gedra.workflow.SWF
import com.dynamicruntime.common.gedra.workflow.FSV
import com.dynamicruntime.common.gedra.workflow.CTAK
import com.dynamicruntime.common.gedra.workflow.CTKF
import com.dynamicruntime.common.schema.SL
import com.dynamicruntime.common.schema.parseSchLayout
import com.dynamicruntime.common.schema.SCH
import com.dynamicruntime.common.schema.SCT
import com.dynamicruntime.common.schema.SchType
import com.dynamicruntime.common.schema.parseSchemaTypes
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Pure-logic coverage (issue #161) for the shared gedra-form helpers (issue #408): finding the client-scoped
 * create and list endpoints in the catalog, dropping a path's section, reaching the entry union, and
 * summarizing a stored form. Maps in, verdict out — no React, no DOM, no server.
 */
class GedraFormsTest {

    private fun ep(method: String, path: String): EndpointInfo =
        EndpointInfo(path, method, "item", "gedra", null, emptyMap(), emptyMap())

    /**
     * The create endpoint is matched by its client-scoped path, not the bare shared constant: the catalog
     * answers with `/gedra/<client>/formDoc/create`, which is the whole point of using it. The GET on the same
     * resource and an unrelated POST must both be passed over.
     */
    @Test
    fun onlyAFormsOwnerOrAnAdministratorIsOfferedItsDelete() {
        // Issue #1432: an editor reaches every form of its client but deletes only its own; an administrator deletes any.
        // Issue #1452: another user's form only while it is in no workflow.
        val engaged = listOf(
            mapOf(GE.traitId to WFS.workflowEngagement, GE.data to mapOf(WFD.workflowId to "audit", WFS.engaged to true)),
        )
        val withdrawn = listOf(
            mapOf(GE.traitId to WFS.workflowEngagement, GE.data to mapOf(WFD.workflowId to "audit", WFS.engaged to false)),
        )
        assertTrue(mayDeleteForm(ownerId = 7, selfUserId = 7, limitedDelete = true, states = engaged))
        assertFalse(mayDeleteForm(ownerId = 8, selfUserId = 7, limitedDelete = true, states = engaged))
        assertTrue(mayDeleteForm(ownerId = 8, selfUserId = 7, limitedDelete = true, states = emptyList()))
        assertTrue(mayDeleteForm(ownerId = 8, selfUserId = 7, limitedDelete = true, states = withdrawn))
        assertFalse(mayDeleteForm(ownerId = null, selfUserId = 7, limitedDelete = true, states = engaged))
        assertTrue(mayDeleteForm(ownerId = 8, selfUserId = 7, limitedDelete = false, states = engaged))
        // A row read alone carries no state, and nothing then says another user's form is free (#1452 review).
        assertFalse(mayDeleteForm(ownerId = 8, selfUserId = 7, limitedDelete = true, states = null))
        assertFalse(mayDeleteForm(ownerId = null, selfUserId = 7, limitedDelete = true, states = null))
        assertTrue(mayDeleteForm(ownerId = 7, selfUserId = 7, limitedDelete = true, states = null))
        // Whose it is, off the row itself.
        val row = mapOf(GDF.userId to 8, GDF.owner to mapOf(DUF.name to "Ada", DUF.email to "ada@x.com"))
        assertEquals("Ada", otherOwnerOf(row, selfUserId = 7))
        assertEquals(null, otherOwnerOf(row, selfUserId = 8))
        // With no email the caller may see (issue #2039), the name still says whose, and with neither, the id does.
        assertEquals("Ada", otherOwnerOf(mapOf(GDF.userId to 8, GDF.owner to mapOf(DUF.name to "Ada")), selfUserId = 7))
        assertEquals("User 8", otherOwnerOf(mapOf(GDF.userId to 8, GDF.owner to mapOf(DUF.persona to "member")), selfUserId = 7))
        assertEquals("ada@x.com", otherOwnerOf(mapOf(GDF.userId to 8, GDF.owner to mapOf(DUF.email to "ada@x.com")), selfUserId = 7))
        // The owner's id rides the row's `userId`.
        assertEquals(42L, summarizeForm(mapOf(GDF.gedraId to "g", GDF.userId to 42), null).ownerId)
    }

    @Test
    fun findsTheScopedCreatePost() {
        val endpoints = listOf(
            ep(HttpMethod.GET.name, "/gedra/acme/formDoc"),
            ep(HttpMethod.POST.name, "/user/admin/create"),
            ep(HttpMethod.POST.name, "/gedra/acme/formDoc/create"),
        )
        assertEquals("/gedra/acme/formDoc/create", findFormCreateEndpoint(endpoints)?.path)
    }

    /** The bare shared path (a caller with no client of their own) still ends with the trait suffix. */
    @Test
    fun findsTheSharedCreatePostToo() {
        assertEquals(GEP.formDocCreate, findFormCreateEndpoint(listOf(ep(HttpMethod.POST.name, GEP.formDocCreate)))?.path)
    }

    /**
     * The list endpoint is the GET whose path ends with `/formDocs` -- distinct from the single-form GET
     * (`/formDoc`, no trailing `s`) and from the create POST.
     */
    @Test
    fun findsTheScopedListGet() {
        val endpoints = listOf(
            ep(HttpMethod.GET.name, "/gedra/acme/formDoc"),
            ep(HttpMethod.POST.name, "/gedra/acme/formDoc/create"),
            ep(HttpMethod.GET.name, "/gedra/acme/formDocs"),
        )
        assertEquals("/gedra/acme/formDocs", findFormsListEndpoint(endpoints)?.path)
    }

    /**
     * The single-form GET is `/formDoc` (no trailing `s`) by the GET method -- not the list (`/formDocs`), and
     * not the DELETE that shares its path. This is what lets the view resolve a form past the loaded page.
     */
    @Test
    fun findsTheScopedSingleGet() {
        val endpoints = listOf(
            ep(HttpMethod.GET.name, "/gedra/acme/formDocs"),
            ep(HttpMethod.DELETE.name, "/gedra/acme/formDoc"),
            ep(HttpMethod.GET.name, "/gedra/acme/formDoc"),
        )
        assertEquals("/gedra/acme/formDoc", findFormGetEndpoint(endpoints)?.path)
        assertEquals("/gedra/acme/formDocs", findFormsListEndpoint(endpoints)?.path)
    }

    /**
     * The values endpoint (issue #581) is `/formDoc/values` by GET -- distinct from the single-form GET
     * (`/formDoc`) and the list (`/formDocs`), and absent (null) on a surface that carries no such endpoint.
     */
    @Test
    fun findsTheScopedValuesGet() {
        val endpoints = listOf(
            ep(HttpMethod.GET.name, "/gedra/acme/formDoc"),
            ep(HttpMethod.GET.name, "/gedra/acme/formDocs"),
            ep(HttpMethod.GET.name, "/gedra/acme/formDoc/values"),
        )
        assertEquals("/gedra/acme/formDoc/values", findFormValuesEndpoint(endpoints)?.path)
        // The single-form and list finders do not pick the values endpoint.
        assertEquals("/gedra/acme/formDoc", findFormGetEndpoint(endpoints)?.path)
        // A surface without it: null, so the filter boxes stay plain text.
        assertNull(findFormValuesEndpoint(listOf(ep(HttpMethod.GET.name, "/gedra/acme/formDocs"))))
    }

    /**
     * The user a listing is confined to (issue #1095), read off the listing's own `summary` and said under the scope
     * bar: which user, who, and what kind of user of that person's.
     */
    @Test
    fun namesTheUserAListingIsConfinedTo() {
        fun summary(vararg fields: Pair<String, Any?>) = mapOf(GDF.scopeUser to mapOf(*fields))
        val named = parseScopeUser(
            summary(
                DUF.userId to 2, DUF.name to "Mem One", DUF.email to "mem1@acme.test", DUF.client to "acme",
                DUF.persona to PERSONA.member, DUF.personaSuffix to "B",
            ),
        )!!
        assertEquals(2L, named.userId)
        // The client only for a caller who could be looking at another client's user.
        assertEquals("User 2: Mem One — mem1@acme.test [Member B]", scopeUserLabel(named, acrossClients = false))
        assertEquals("User 2: Mem One — mem1@acme.test [acme · Member B]", scopeUserLabel(named, acrossClients = true))
        // No name of its own, no suffix: the address stands alone, and the persona is still said.
        val bare = parseScopeUser(summary(DUF.userId to 7, DUF.email to "sam@x.test", DUF.client to "hub", DUF.persona to PERSONA.admin))!!
        assertEquals("User 7: sam@x.test [Admin]", scopeUserLabel(bare, acrossClients = false))
        assertEquals("", bare.personaSuffix)
        // A summary that names nobody -- the workflow column's alone, or none at all -- is nobody.
        assertNull(parseScopeUser(mapOf(WCOL.workflows to emptyList<Any>())))
        assertNull(parseScopeUser(null))
        // A block that does not say which user says nothing the bar can use.
        assertNull(parseScopeUser(summary(DUF.email to "sam@x.test")))
        // A block that does not say the persona is drawn without one, not with an empty bracket.
        val noPersona = parseScopeUser(summary(DUF.userId to 7, DUF.email to "sam@x.test", DUF.client to "hub"))!!
        assertEquals("User 7: sam@x.test", scopeUserLabel(noPersona, acrossClients = false))
        assertEquals("User 7: sam@x.test [hub]", scopeUserLabel(noPersona, acrossClients = true))
        // A visitor of a shared demo is told no other person's email (issue #2039): the name alone, or the id alone.
        val noEmail = parseScopeUser(summary(DUF.userId to 7, DUF.name to "Sam", DUF.client to "hub", DUF.persona to PERSONA.admin))!!
        assertEquals("User 7: Sam [Admin]", scopeUserLabel(noEmail, acrossClients = false))
        val neither = parseScopeUser(summary(DUF.userId to 7, DUF.client to "hub", DUF.persona to PERSONA.admin))!!
        assertEquals("User 7 [Admin]", scopeUserLabel(neither, acrossClients = false))
    }

    /**
     * The name under the scope bar is the applied scope's own answer (issue #1095). The page records a new scope
     * before the listing answers, and a refused scope is never answered, so the answer on hand can be an older one.
     */
    @Test
    fun namesOnlyTheUserTheAppliedScopeWasAnsweredWith() {
        val memOne = parseScopeUser(mapOf(GDF.scopeUser to mapOf(DUF.userId to 2, DUF.email to "mem1@acme.test", DUF.persona to PERSONA.member)))!!
        val answer = ScopeAnswer(askedFor = "2", user = memOne)
        assertEquals(memOne, scopeUserFor("2", answer))
        assertEquals(memOne, scopeUserFor(" 2 ", answer))
        // Another scope was applied since -- one the listing refused, or is still fetching: nobody is named.
        assertNull(scopeUserFor("nosuch@x.test", answer))
        // No scope applied: a page of everyone's has nobody to name, whatever was answered before.
        assertNull(scopeUserFor(null, answer))
        assertNull(scopeUserFor("2", null))
        // An answer that named nobody -- asked with no user -- names nobody for any scope.
        assertNull(scopeUserFor("2", ScopeAnswer(askedFor = null, user = null)))
    }

    /**
     * The user-picker label (issue #581): a real name wins, else the public name (the username), else the
     * email -- so a user found by their username is shown by it, not by an email that carried no part of what
     * was typed. A placeholder username (`@<email>`) is not a public name; the email stands alone.
     */
    @Test
    fun buildsTheUserPickLabel() {
        assertEquals("Ada Lovelace — ada@x.test", userPickLabel("Ada Lovelace", "ada_l", "ada@x.test"))
        // No real name: the username is the public name and leads.
        assertEquals("grace_h — grace@x.test", userPickLabel(null, "grace_h", "grace@x.test"))
        // A placeholder username is not shown; the email stands alone.
        assertEquals("bob@x.test", userPickLabel(null, "@bob@x.test", "bob@x.test"))
        // A blank real name falls through to the username.
        assertEquals("zoe_q — zoe@x.test", userPickLabel("  ", "zoe_q", "zoe@x.test"))
        // Nothing that adds to the email: the email alone.
        assertEquals("sam@x.test", userPickLabel(null, "", "sam@x.test"))
    }

    /**
     * The delete shares the single-form path and is told apart by the DELETE method -- so on a surface that
     * carries GET and DELETE for `/formDoc`, each finder picks its own without cross-matching.
     */
    @Test
    fun findsTheScopedDelete() {
        val endpoints = listOf(
            ep(HttpMethod.GET.name, "/gedra/acme/formDoc"),
            ep(HttpMethod.DELETE.name, "/gedra/acme/formDoc"),
        )
        assertEquals("/gedra/acme/formDoc", findFormDeleteEndpoint(endpoints)?.path)
        assertEquals(HttpMethod.DELETE.name, findFormDeleteEndpoint(endpoints)?.method)
        // The GET finder does not pick the DELETE, and vice versa.
        assertEquals(HttpMethod.GET.name, findFormGetEndpoint(endpoints)?.method)
        assertNull(findFormDeleteEndpoint(listOf(ep(HttpMethod.GET.name, "/gedra/acme/formDoc"))))
    }

    /** A surface with no such endpoint returns null, which the pages report rather than crashing on. */
    @Test
    fun missingEndpointsAreNull() {
        assertNull(findFormCreateEndpoint(listOf(ep(HttpMethod.GET.name, "/gedra/acme/formDoc"))))
        assertNull(findFormsListEndpoint(listOf(ep(HttpMethod.POST.name, "/gedra/acme/formDoc/create"))))
        assertNull(findFormCreateEndpoint(emptyList()))
    }

    /**
     * The section is dropped by position, so the shared and client-scoped forms of a path share a suffix --
     * and go on doing so under a **renamed section**, which is the property the derivation exists for. Cutting
     * a hardcoded "/gedra" would pass the first two of these and fail the rest.
     */
    @Test
    fun dropsTheSectionByPosition() {
        assertEquals("/formDoc/create", pathAfterSection("/gedra/formDoc/create"))
        assertEquals("/acme/formDoc/create", pathAfterSection("/gedra/acme/formDoc/create"))
        val renamed = pathAfterSection("/forms/formDoc/create")
        assertEquals("/formDoc/create", renamed)
        assertTrue("/forms/acme/formDoc/create".endsWith(renamed))
    }

    /**
     * The form's client read from its gedra id (issue #714): the third dot-separated segment. An absent, blank,
     * or unparseable id yields null, so an edit page falls back to the caller's own client-scoped copy.
     */
    @Test
    fun readsTheFormClientFromItsId() {
        assertEquals("acme", formClientOf("gd.fd.acme.u20260914202810102fudi8Q"))
        assertEquals("globex", formClientOf("gd.fd.globex.u20260914202810121FYV76A"))
        // Absent or malformed: null, so the caller's own client-scoped copy is used instead.
        assertNull(formClientOf(null))
        assertNull(formClientOf(""))
        assertNull(formClientOf("not-a-gedra-id"))
    }

    /**
     * Choosing a client (issue #714): the `client` selector is set or dropped, the `user` scope is dropped either
     * way (a user belongs to one client), and every other filter is kept for `loadForClient` to whitelist.
     */
    @Test
    fun choosingAClientSetsTheSelectorAndDropsTheUserScope() {
        val applied = mapOf(EI.user to "42", EI.q to "roof", "acmeSiteAuditContains" to "Grace")
        assertEquals(
            mapOf(EI.q to "roof", "acmeSiteAuditContains" to "Grace", EI.client to "acme"),
            formsSearchForClient(applied, "acme"),
        )
        // Clearing drops the selector and the user scope alike; blank reads as clearing.
        assertEquals(mapOf(EI.q to "roof"), formsSearchForClient(mapOf(EI.client to "acme", EI.user to "42", EI.q to "roof"), null))
        assertEquals(mapOf(EI.q to "roof"), formsSearchForClient(mapOf(EI.client to "acme", EI.q to "roof"), ""))
    }

    /**
     * A shared chosen-client link (issue #714 review): the `client` selector is applied only for a caller who
     * may see across clients; an ordinary caller gets the rest of the search and no filter they cannot clear.
     */
    @Test
    fun theRouteClientAppliesOnlyToACrossClientCaller() {
        val hp = mapOf(HP.page to "forms", EI.client to "acme", EI.q to "roof")
        assertEquals(mapOf(EI.client to "acme", EI.q to "roof"), formsInitialSearch(hp, seeAllClients = true))
        assertEquals(mapOf(EI.q to "roof"), formsInitialSearch(hp, seeAllClients = false))
    }

    /**
     * Which client a resolved endpoint path is the copy for (issue #714): the form's client when the backend
     * answered with its copy, null when the shared endpoint answered (a client that varies nothing) -- so the
     * sibling workflow paths stay bare too -- and null with no form client to compare against.
     */
    @Test
    fun readsTheClientBackOutOfAResolvedPath() {
        assertEquals("acme", clientOfResolvedPath("/gedra/acme/workflow/view", GEP.workflowView, "acme"))
        assertNull(clientOfResolvedPath(GEP.workflowView, GEP.workflowView, "public"))
        assertNull(clientOfResolvedPath("/gedra/acme/workflow/view", GEP.workflowView, null))
        assertNull(clientOfResolvedPath(null, GEP.workflowView, "acme"))
    }

    /**
     * The editors' one way home (issue #726): the forms page, the listing's search and sort carried back out of
     * the editor's address, and the form just worked on flagged to flash -- with the editor's own navigation keys
     * (the open form, the edit flag, the task) left behind so none rides back into the listing as a "search".
     */
    @Test
    fun theListingReturnCarriesSearchAndSortAndFlagsTheForm() {
        val editorRoute = mapOf(
            HP.page to "editForm", HP.gedra to "gd.fd.acme.u1", HP.from to "forms", HP.edit to "1", HP.task to "t2",
            "acmeSiteAuditContains" to "dana", EI.q to "roof", GSORT.sort to "updated", GSORT.sortDir to "desc",
        )
        val back = formsListingReturn(editorRoute, "gd.fd.acme.u1").toMap()
        assertEquals("forms", back[HP.page])
        assertEquals("gd.fd.acme.u1", back[HP.highlight])
        // The search and the sort come home.
        assertEquals("dana", back["acmeSiteAuditContains"])
        assertEquals("roof", back[EI.q])
        assertEquals("updated", back[GSORT.sort])
        assertEquals("desc", back[GSORT.sortDir])
        // The editor's own keys do not.
        assertTrue(HP.gedra !in back && HP.from !in back && HP.edit !in back && HP.task !in back)
    }

    /**
     * The core details workflow's "View raw" (issue #726): the listing page with the form open in place, carrying the
     * listing's search and sort out of the core details workflow's address and none of the core details workflow's own
     * keys (edit flag, task, `from`).
     */
    @Test
    fun theRawViewRouteOpensTheFormOnTheListingWithSearchAndSort() {
        // A DIFFERENT id in the source address than the one passed (review): the argument must win, so a version
        // that carried the address's own `g` through would be caught rather than pass on coinciding values.
        val coreDetailsRoute = mapOf(
            HP.page to "coreDetailsEdit", HP.gedra to "gd.fd.acme.OTHER", HP.from to "forms", HP.edit to "1", HP.task to "t2",
            EI.q to "roof", GSORT.sort to "updated", GSORT.sortDir to "desc",
        )
        val view = formsRawViewRoute(coreDetailsRoute, "gd.fd.acme.u1").toMap()
        assertEquals("forms", view[HP.page])
        assertEquals("gd.fd.acme.u1", view[HP.gedra])
        assertEquals("roof", view[EI.q])
        assertEquals("updated", view[GSORT.sort])
        assertEquals("desc", view[GSORT.sortDir])
        assertTrue(HP.from !in view && HP.edit !in view && HP.task !in view && HP.highlight !in view)
    }

    /**
     * The raw editor's "View info" (issue #726): the core details workflow's read-only view of the form, carrying the
     * listing's search and sort and `from=forms` (so the core details workflow's back link still leads home), and none
     * of the editor's own keys.
     */
    @Test
    fun theCoreDetailsViewRouteOpensViewInfoWithSearchAndSort() {
        // A different id in the source address than the one passed (review), so the argument is seen to win.
        val editorRoute = mapOf(
            HP.page to "editForm", HP.gedra to "gd.fd.acme.OTHER", HP.highlight to "x", HP.edit to "1",
            EI.q to "roof", GSORT.sort to "updated", GSORT.sortDir to "desc",
        )
        val view = formsCoreDetailsViewRoute(editorRoute, "gd.fd.acme.u1").toMap()
        assertEquals(pageCoreDetailsEdit, view[HP.page])
        assertEquals("forms", view[HP.from])
        assertEquals("gd.fd.acme.u1", view[HP.gedra])
        assertEquals("roof", view[EI.q])
        assertEquals("updated", view[GSORT.sort])
        assertEquals("desc", view[GSORT.sortDir])
        assertTrue(HP.highlight !in view && HP.edit !in view)
    }

    /** The note under a chosen client names the client and says where a new form would go. */
    @Test
    fun theChosenClientNoteNamesTheClient() {
        val note = chosenClientNote("Acme")
        assertTrue(note.startsWith("Showing Acme's forms"))
        assertTrue(note.contains(formsAllClientsLabel))
    }

    /**
     * An on-behalf create's body (issues #727, #762): the picked user always names the owner -- a `user` the
     * form's payload carried (the client schema declares the field) loses to the pick, and everything else in
     * the payload rides through untouched. Both create pages build their body this way.
     */
    @Test
    fun theOnBehalfCreateBodyIsOwnedByThePickedUser() {
        val entries = listOf(mapOf(GE.traitId to "name"))
        val payload = mapOf(GDF.entries to entries, GDF.allowAdditionalTraits to true, EI.user to "someone.else@example.org")
        assertEquals(mapOf(GDF.entries to entries, GDF.allowAdditionalTraits to true, EI.user to "42"), formForUserBody("42", payload))
        // No stray user in the payload: the pick is simply added.
        assertEquals(mapOf(GDF.entries to entries, EI.user to "42"), formForUserBody("42", mapOf(GDF.entries to entries)))
    }

    /**
     * What neither create page draws (issue #762): the power flag, and the user and the counters' tokens (issue #1849)
     * the page answers itself.
     */
    @Test
    fun theCreatePagesOmitThePowerFlagAndTheUser() {
        assertEquals(setOf(GDF.allowAdditionalTraits, EI.user, CTR.counterTokens), formCreateOmittedFields.toSet())
    }

    /** A one-branch-per-trait union: a `name` branch and an `expenseReport` branch, the latter with a title. */
    // `expenseReport`'s data type has a title unlike its humanized id; `name` has neither title nor layout. An entry
    // type's own title is not a trait's name (issue #1520), so the one on `t.NameEntry` is ignored.
    private fun unionDefs(): Map<String, Any?> = mapOf(
        "t.NameEntry" to mapOf(
            SCH.type to SCT.kObject,
            SCH.title to "Not the trait's name",
            SCH.properties to mapOf(GE.traitId to mapOf(SCH.type to SCT.string, SCH.const to "name")),
        ),
        "t.ExpenseData" to mapOf(SCH.type to SCT.kObject, SCH.title to "Expense claim"),
        "t.ExpenseEntry" to mapOf(
            SCH.type to SCT.kObject,
            SCH.properties to mapOf(
                GE.traitId to mapOf(SCH.type to SCT.string, SCH.const to "expenseReport"),
                GE.data to mapOf(SCH.dRef to "t.ExpenseData"),
            ),
        ),
        "t.Union" to mapOf(
            SCH.oneOf to listOf(mapOf(SCH.dRef to "t.NameEntry"), mapOf(SCH.dRef to "t.ExpenseEntry")),
            SCH.discriminator to mapOf(SCH.propertyName to GE.traitId),
        ),
    )

    private fun entriesUnion(): SchType = parseSchemaTypes(unionDefs()).getValue("t.Union")

    /** [entriesUnionOf] reaches the union under a form-document type's `entries` array. */
    @Test
    fun reachesTheEntriesUnion() {
        val defs = unionDefs() + mapOf(
            "t.FormDoc" to mapOf(
                SCH.type to SCT.kObject,
                SCH.properties to mapOf(
                    GDF.entries to mapOf(SCH.type to SCT.array, SCH.items to mapOf(SCH.dRef to "t.Union")),
                ),
            ),
        )
        val union = entriesUnionOf(parseSchemaTypes(defs).getValue("t.FormDoc"))
        assertTrue(union?.variants?.byValue?.containsKey("expenseReport") == true)
        // A type that is not shaped like a form document yields null rather than throwing.
        assertNull(entriesUnionOf(null))
    }

    /** One computed display value, as the backend attaches it (issue #537): under its column, the trait's id unless named (#1490). */
    private fun displayValue(
        traitId: String,
        label: String,
        value: String,
        kind: UsageKind = UsageKind.string,
        columnId: String = traitId,
    ): Map<String, Any?> = mapOf(UF.columnId to columnId, UF.traitId to traitId, UF.label to label, UF.value to value, UF.kind to kind.name)

    /** The moment the presentation tests read against, in UTC. */
    private val env = ScriptEnv(ScriptZone.of(FixedOffsetTimeZone(UtcOffset.ZERO)), Instant.parse("2026-10-17T22:00:00Z"))

    /** [summary]'s heading with no presentations: the first non-blank value as it is. */
    private fun heading(summary: FormSummary): String? = formHeading(summary, emptyList(), env)

    /**
     * A column's presentation (issue #1323) reads the trait's data and the column's value: the cell and the heading
     * read through it, the value behind it is the cell's tooltip, and a date column with none reads relative to now.
     */
    @Test
    fun cellsAndTheHeadingReadThroughTheColumnsPresentation() {
        val item = mapOf(
            GDF.gedraId to "gd.fd.acme.u10",
            GDF.displayValues to listOf(
                displayValue("site", "Site", "Austin"),
                displayValue("amount", "Amount", "1234.5", UsageKind.number),
                displayValue("due", "Due", "2026-10-18T01:00:00Z", UsageKind.date),
                // A second column of the amount trait (issue #1490), under its own name and with no presentation.
                displayValue("amount", "Amount (raw)", "1234.5", UsageKind.number, columnId = "amountRaw"),
            ),
            GDF.entries to listOf(
                mapOf(GE.traitId to "site", GE.data to mapOf("city" to "Austin", "state" to "TX")),
                mapOf(GE.traitId to "amount", GE.data to mapOf("amount" to 1234.5)),
                mapOf(GE.traitId to "due", GE.data to mapOf("due" to "2026-10-18T01:00:00Z")),
            ),
        )
        val columns = ListingColumn.listFrom(
            listOf(
                mapOf(
                    UF.columnId to "site", UF.traitId to "site", UF.label to "Site", UF.kind to "string",
                    UF.presentation to $$"${city}, ${state}",
                ),
                mapOf(
                    UF.columnId to "amount", UF.traitId to "amount", UF.label to "Amount", UF.kind to "number",
                    UF.presentation to $$"""${currency(value, "USD")}""",
                ),
                mapOf(UF.columnId to "due", UF.traitId to "due", UF.label to "Due", UF.kind to "date"),
                mapOf(UF.columnId to "amountRaw", UF.traitId to "amount", UF.label to "Amount (raw)", UF.kind to "number"),
            ),
        )
        val info = summarizeForm(item, entriesUnion())
        val shown = info.displayValues.map { dv -> presentedValue(dv, columns.firstOrNull { it.columnId == dv.columnId }, env) }
        // The two columns of one trait each read through their own presentation.
        assertEquals(listOf("Austin, TX", "$1,234.50", "in 3h", "1234.5"), shown)
        assertEquals("Austin, TX", formHeading(info, columns, env))
        // On hover: the value behind a reworded cell, a date's as its moment; a cell showing its value has none.
        assertEquals("1234.5", presentedCellTip(info.displayValues[1], shown[1]))
        assertNull(presentedCellTip(info.displayValues[0], "Austin"))
    }

    @Test
    fun aUserFieldsColumnShowsTheUserByName() {
        val column = ListingColumn.listFrom(
            listOf(mapOf(UF.columnId to "adjuster", UF.traitId to "handling", UF.label to "Adjuster", UF.kind to "string", UF.user to true)),
        ).single()
        assertTrue(column.user)
        fun shown(value: String) = presentedValue(
            DisplayValue("adjuster", "handling", "Adjuster", value), column, env,
        ) { id -> if (id == "12") UserNameView("Ash Adjuster", true) else if (id == "13") UserNameView(null, false) else null }
        assertEquals("Ash Adjuster", shown("12"))
        assertEquals("(name not shown) (no longer active)", shown("13"))
        assertEquals("Unknown user · 14", shown("14"))
        // Nobody named is a blank cell, as any column's.
        assertEquals("", shown(""))
    }

    /** The summary reads each trait by its friendly label, the document's heading and columns from the
     *  client's computed `displayValues`, and the created time as the wire has it (each surface formats it, #1141). */
    @Test
    fun summarizesTraitsDisplayValuesAndTime() {
        val item = mapOf(
            GDF.gedraId to "gd.fd.acme.u123",
            GDF.createdAt to "2026-08-21T19:49:51.568Z",
            GDF.displayValues to listOf(displayValue("name", "Name", "Q3 expenses")),
            GDF.entries to listOf(
                mapOf(GE.traitId to "name", GE.data to mapOf("name" to "Q3 expenses")),
                mapOf(GE.traitId to "expenseReport", GE.data to mapOf("year" to 2026)),
            ),
        )
        val info = summarizeForm(item, entriesUnion())
        assertEquals("gd.fd.acme.u123", info.gedraId)
        // The heading is the first non-blank display value; the column carries label + value.
        assertEquals("Q3 expenses", heading(info))
        assertEquals(listOf("Name"), info.displayValues.map { it.label })
        assertEquals("Q3 expenses", info.displayValues.single().value)
        // "name" has no heading or data-type title, so it humanizes; "expenseReport"'s data type has a title.
        assertEquals(listOf("Name", "Expense claim"), info.traitLabels)
        assertEquals("2026-08-21T19:49:51.568Z", info.createdAt)
    }

    /** The heading is the first **non-blank** display value: a blank one (the row lacks that trait) is skipped. */
    @Test
    fun theHeadingIsTheFirstNonBlankDisplayValue() {
        val item = mapOf(
            GDF.gedraId to "gd.fd.acme.u7",
            GDF.displayValues to listOf(
                displayValue("auditor", "Auditor", ""),
                displayValue("name", "Name", "Q3 expenses"),
            ),
            GDF.entries to listOf(mapOf(GE.traitId to "name", GE.data to mapOf("name" to "Q3 expenses"))),
        )
        val info = summarizeForm(item, entriesUnion())
        assertEquals("Q3 expenses", heading(info))
        // Both columns are present in the client's order, blank cell and all.
        assertEquals(listOf("Auditor", "Name"), info.displayValues.map { it.label })
    }

    /** A form whose display values are all blank -- the row carries none of the presented traits -- is
     *  untitled, but its columns still stand (so the table keeps a stable set). */
    @Test
    fun allBlankDisplayValuesLeaveTheFormUntitledButKeepTheColumns() {
        val item = mapOf(
            GDF.gedraId to "gd.fd.acme.u8",
            GDF.displayValues to listOf(displayValue("name", "Name", "")),
            GDF.entries to listOf(mapOf(GE.traitId to "siteVisit", GE.data to mapOf("place" to "North depot"))),
        )
        val info = summarizeForm(item, entriesUnion())
        assertNull(heading(info))
        assertEquals(listOf("Name"), info.displayValues.map { it.label })
    }

    /** A form with no name-bearing trait and no timestamp: untitled and undated, both legitimate. */
    @Test
    fun anUnnamedFormHasNoTitle() {
        val item = mapOf(
            GDF.gedraId to "gd.fd.acme.u9",
            GDF.entries to listOf(mapOf(GE.traitId to "expenseReport", GE.data to mapOf("year" to 2026))),
        )
        val info = summarizeForm(item, entriesUnion())
        assertNull(heading(info))
        assertNull(info.createdAt)
        assertEquals(listOf("Expense claim"), info.traitLabels)
    }

    /**
     * A trait is named by its data type's layout `label` first (issues #1520, #1534) -- not its introduction -- so the listing
     * says what the form's heading says, and a client's alteration of the heading renames the trait here too.
     */
    @Test
    fun aTraitIsNamedByItsLayoutHeadingBeforeItsTitle() {
        val item = mapOf(
            GDF.gedraId to "gd.fd.acme.u10",
            GDF.entries to listOf(
                mapOf(GE.traitId to "expenseReport", GE.data to emptyMap<String, Any?>()),
                mapOf(GE.traitId to "name", GE.data to emptyMap<String, Any?>()),
            ),
        )
        val layouts = mapOf(
            "t.ExpenseData" to parseSchLayout("t.ExpenseData", mapOf(SL.label to "## Expenses", SL.description to "What you spent.")),
        )
        assertEquals(listOf("Expenses", "Name"), summarizeForm(item, entriesUnion(), layouts).traitLabels)
        // The form's trait choice names a branch the same way.
        val variants = entriesUnion().variants!!
        assertEquals("Expenses", friendlyBranchLabel(variants, "expenseReport", layouts))
        assertEquals("Expense claim", friendlyBranchLabel(variants, "expenseReport", emptyMap()))
    }

    /**
     * A listed row's `traitNames` (issue #1543), worked out for the row's own client, name its traits before the page's
     * catalog does, since a listing across clients holds rows that catalog cannot name. A trait the row has no name for
     * falls back to the catalog.
     */
    @Test
    fun aRowsOwnTraitNamesComeBeforeTheCatalogs() {
        val item = mapOf(
            GDF.gedraId to "gd.fd.globex.u12",
            GDF.entries to listOf(
                mapOf(GE.traitId to "visit", GE.data to emptyMap<String, Any?>()),
                mapOf(GE.traitId to "name", GE.data to emptyMap<String, Any?>()),
                mapOf(GE.traitId to "expenseReport", GE.data to emptyMap<String, Any?>()),
            ),
            GDF.traitNames to mapOf("visit" to "Site visit", "name" to "Talk title"),
        )
        assertEquals(listOf("Site visit", "Talk title", "Expense claim"), summarizeForm(item, entriesUnion()).traitLabels)
    }

    /**
     * A union on another discriminator is no entries union (issue #1541): a friendly form reads its branches by their own
     * titles, else their values humanized -- never by a trait's name, even where a branch's `data` type has a heading.
     */
    @Test
    fun aUnionOnAnotherDiscriminatorKeepsItsBranchTitles() {
        fun kind(value: String) = "kind" to mapOf(SCH.type to SCT.string, SCH.const to value)
        val vehicle = parseSchemaTypes(
            mapOf(
                "t.CarData" to mapOf(SCH.type to SCT.kObject),
                "t.Car" to mapOf(
                    SCH.type to SCT.kObject,
                    SCH.title to "A car",
                    SCH.properties to mapOf(kind("car"), GE.data to mapOf(SCH.dRef to "t.CarData")),
                ),
                "t.Bike" to mapOf(SCH.type to SCT.kObject, SCH.properties to mapOf(kind("bike"))),
                "t.Vehicle" to mapOf(
                    SCH.oneOf to listOf(mapOf(SCH.dRef to "t.Car"), mapOf(SCH.dRef to "t.Bike")),
                    SCH.discriminator to mapOf(SCH.propertyName to "kind"),
                ),
            ),
        ).getValue("t.Vehicle")
        val layouts = mapOf("t.CarData" to parseSchLayout("t.CarData", mapOf(SL.label to "Not a trait's name")))
        val variants = vehicle.variants!!
        assertEquals("A car", friendlyBranchLabel(variants, "car", layouts))
        assertEquals("Bike", friendlyBranchLabel(variants, "bike", layouts))
    }

    /** The owner and the last write (issue #562): carried when the row has them, null when it does not. */
    @Test
    fun carriesTheOwnerAndTheLastWriteWhenPresent() {
        val item = mapOf(
            GDF.gedraId to "gd.fd.acme.u10",
            GDF.client to "acme",
            GDF.createdAt to "2026-08-21T19:49:51.568Z",
            GDF.updatedAt to "2026-08-22T08:05:00.000Z",
            GDF.owner to mapOf(DUF.name to "Ada", DUF.email to "ada@example.com", DUF.persona to "admin", DUF.personaSuffix to "2"),
            GDF.entries to emptyList<Any?>(),
        )
        val info = summarizeForm(item, entriesUnion())
        // Which of the person's users owns it (issue #1097).
        assertEquals("admin", info.ownerPersona)
        assertEquals("2", info.ownerPersonaSuffix)
        assertEquals("2026-08-22T08:05:00.000Z", info.updatedAt)
        assertEquals("Ada", info.ownerName)
        assertEquals("ada@example.com", info.ownerEmail)
        // The owning client (issue #668) feeds the Client column for an allClients caller.
        assertEquals("acme", info.client)
        // An ordinary caller's own row carries no owner, and a row without a write time has none to show.
        val bare = summarizeForm(mapOf(GDF.gedraId to "gd.fd.acme.u11", GDF.entries to emptyList<Any?>()), entriesUnion())
        assertNull(bare.updatedAt)
        assertNull(bare.ownerName)
        assertNull(bare.ownerEmail)
        assertNull(bare.ownerPersona)
        assertEquals("", bare.ownerPersonaSuffix)
    }


    // --- edit / patch (issue #417) ----------------------------------------------------------------------

    /** The patch endpoint is the POST whose path ends with `/patch` -- told apart from the create POST and
     *  from the same-suffix nothing-else by method and suffix. */
    @Test
    fun findsTheScopedPatchPost() {
        val endpoints = listOf(
            ep(HttpMethod.POST.name, "/gedra/acme/formDoc/create"),
            ep(HttpMethod.GET.name, "/gedra/acme/patch"), // wrong method, must be passed over
            ep(HttpMethod.POST.name, "/gedra/acme/patch"),
        )
        assertEquals("/gedra/acme/patch", findFormPatchEndpoint(endpoints)?.path)
        assertNull(findFormPatchEndpoint(listOf(ep(HttpMethod.POST.name, "/gedra/acme/formDoc/create"))))
    }

    /** [seededEdits] turns a stored form's entries into addOrReplace edits carrying trait and data, so the
     *  edit form opens on what the form currently holds. */
    @Test
    fun seedsEditsFromStoredEntries() {
        val form = mapOf(
            GDF.gedraId to "gd.fd.acme.u1",
            GDF.entries to listOf(
                mapOf(GE.traitId to "name", GE.entryId to "e1", GE.data to mapOf("name" to "Q3")),
                mapOf(GE.traitId to "expenseReport", GE.data to mapOf("year" to 2026)),
            ),
        )
        val edits = seededEdits(form)
        assertEquals(2, edits.size)
        assertEquals(GedraEditAction.addOrReplace.name, edits[0][GED.action])
        assertEquals("name", edits[0][GE.traitId])
        assertEquals(mapOf("name" to "Q3"), edits[0][GE.data])
        // The stored entryId is deliberately not seeded, even when the entry has one: a gedra holds one entry
        // per trait, so an absent id already names it, and seeding it broke switching a section's trait.
        assertEquals(false, edits[0].containsKey(GE.entryId))
        assertEquals(false, edits[1].containsKey(GE.entryId))
    }

    /** [formDocPatchBody] wraps one edited target back into the `targets`-grouped-by-kind body the endpoint reads,
     *  and carries `allowAdditionalTraits` only when asked (issue #667). */
    @Test
    fun wrapsATargetIntoThePatchBody() {
        val target = mapOf(GDF.gedraId to "gd.fd.acme.u1", GPF.edits to listOf<Map<String, Any?>>())
        val body = formDocPatchBody(target)
        @Suppress("UNCHECKED_CAST")
        val group = (body[GPF.targets] as Map<String, Any?>)[GedraDataType.formDoc.name] as List<Map<String, Any?>>
        assertEquals(listOf(target), group)
        // An ordinary edit sends no escape hatch; only a free-form trait does (issue #667).
        assertFalse(body.containsKey(GDF.allowAdditionalTraits))
        assertEquals(true, formDocPatchBody(target, allowAdditionalTraits = true)[GDF.allowAdditionalTraits])
    }

    /**
     * Free-form trait entry (issue #667) is offered only on the cross-client admin surface: an `allClients` admin
     * editing on the shared/global copy (no resolved client), whose union lists only the global traits. A
     * per-client copy already offers that client's full set, and an ordinary caller never gets it.
     */
    @Test
    fun freeformTraitEntryOnlyOnTheCrossClientAdminSurface() {
        assertTrue(freeformTraitEntry(canSeeAllClients = true, resolvedClient = null))
        assertFalse(freeformTraitEntry(canSeeAllClients = true, resolvedClient = "acme"))
        assertFalse(freeformTraitEntry(canSeeAllClients = false, resolvedClient = null))
        assertFalse(freeformTraitEntry(canSeeAllClients = false, resolvedClient = "acme"))
    }

    /**
     * A patch target that names a trait the edit union does not list needs `allowAdditionalTraits` (issue #667);
     * one whose every edit names a known trait, or an absent target type, needs nothing -- so an ordinary edit
     * never sends the flag.
     */
    @Test
    fun detectsAFreeFormTraitOutsideTheEditUnion() {
        val defs = unionDefs() + mapOf(
            "t.PatchTarget" to mapOf(
                SCH.type to SCT.kObject,
                SCH.properties to mapOf(
                    GDF.gedraId to mapOf(SCH.type to SCT.string),
                    GPF.edits to mapOf(SCH.type to SCT.array, SCH.items to mapOf(SCH.dRef to "t.Union")),
                ),
            ),
        )
        val targetType = parseSchemaTypes(defs).getValue("t.PatchTarget")
        val unknown = mapOf(GPF.edits to listOf(mapOf(GE.traitId to "acmeSiteAudit", GED.action to GedraEditAction.addOrReplace.name)))
        assertTrue(patchNamesUnknownTrait(targetType, unknown))
        val known = mapOf(GPF.edits to listOf(mapOf(GE.traitId to "name", GED.action to GedraEditAction.addOrReplace.name)))
        assertFalse(patchNamesUnknownTrait(targetType, known))
        // No target type, or no edits: false -- an ordinary form never sends the flag.
        assertFalse(patchNamesUnknownTrait(null, unknown))
        assertFalse(patchNamesUnknownTrait(targetType, emptyMap()))
    }

    /** [formDocPatchTargetType] reaches the one-target `PatchTarget` shape inside the patch input type. */
    @Test
    fun reachesThePatchTargetType() {
        val defs = mapOf(
            "t.PatchTarget" to mapOf(
                SCH.type to SCT.kObject,
                SCH.properties to mapOf(
                    GDF.gedraId to mapOf(SCH.type to SCT.string),
                    GPF.edits to mapOf(SCH.type to SCT.array, SCH.items to mapOf(SCH.type to SCT.kObject)),
                ),
            ),
            "t.PatchTargets" to mapOf(
                SCH.type to SCT.kObject,
                SCH.properties to mapOf(
                    GedraDataType.formDoc.name to
                        mapOf(SCH.type to SCT.array, SCH.items to mapOf(SCH.dRef to "t.PatchTarget")),
                ),
            ),
            "t.PatchInput" to mapOf(
                SCH.type to SCT.kObject,
                SCH.properties to mapOf(GPF.targets to mapOf(SCH.dRef to "t.PatchTargets")),
            ),
        )
        val target = assertNotNull(formDocPatchTargetType(parseSchemaTypes(defs).getValue("t.PatchInput")))
        assertTrue(target.properties.containsKey(GDF.gedraId))
        assertTrue(target.properties.containsKey(GPF.edits))
        assertNull(formDocPatchTargetType(null))
    }


    /**
     * The forms search round-trips through the address (issue #592): the navigation keys (page, the open form, the
     * `from`) are dropped and everything else -- trait filters, the scope-bar user, the free-text q -- is the
     * applied search, so a bookmarked URL and the edit round-trip both reproduce the filter.
     */
    @Test
    fun formsSearchRoundTripsThroughTheAddress() {
        val applied = mapOf("acmeSiteAuditContains" to "dana", EI.user to "7", EI.q to "plan")
        val params = formsSearchRouteParams(applied)
        // An address as it would stand on the list, with navigation keys mixed in.
        // `edit=1` (issue #694) and `task=` (issue #700) are the core details workflow child page's own keys: the chip's link and
        // the rail put them in the address the back link is built from, and neither may ride back into the listing
        // as a "search".
        val route = params.toMap() +
            mapOf(HP.page to "forms", HP.gedra to "gd.fd.acme.u1", HP.from to "forms", HP.edit to "1", HP.task to "extra")
        assertEquals(applied, formsSearchFromRoute(route))
        // The navigation keys are never taken for search.
        val decoded = formsSearchFromRoute(route)
        assertTrue(HP.page !in decoded && HP.gedra !in decoded && HP.from !in decoded)
        assertTrue(HP.edit !in decoded && HP.task !in decoded)
        // A blank value is not a filter, so it neither encodes nor decodes.
        assertTrue(formsSearchRouteParams(mapOf("x" to "  ")).isEmpty())
        assertEquals(emptyMap(), formsSearchFromRoute(mapOf(HP.page to "forms", "x" to "")))
        // No search: nothing but the navigation keys.
        assertEquals(emptyList(), formsSearchRouteParams(emptyMap()))
    }

    /**
     * Seeding whitelists the address against the listing's declared keys (issue #592 review): a stale trait filter
     * from before a client's usage rules changed, or a stray paging param, is dropped rather than sent to an
     * endpoint that would refuse the undeclared property with a 400. `user` and `q` and current trait filters
     * are declared and kept; `offset`/`limit`/`includeUsers` are declared but are not applied-search values.
     */
    @Test
    fun formsSearchKeysWhitelistsToDeclaredSearchFields() {
        val inputSchema = mapOf(
            SCH.properties to mapOf(
                EP.offset to emptyMap<String, Any?>(),
                EP.limit to emptyMap<String, Any?>(),
                EI.includeUsers to emptyMap<String, Any?>(),
                EI.user to emptyMap<String, Any?>(),
                EI.q to emptyMap<String, Any?>(),
                GSORT.sort to emptyMap<String, Any?>(),
                GSORT.sortDir to emptyMap<String, Any?>(),
                "acmeSiteAuditContains" to emptyMap<String, Any?>(),
            ),
        )
        val keys = formsSearchKeys(inputSchema)
        // Kept: the trait filter, the scope-bar user, the free-text q.
        assertTrue("acmeSiteAuditContains" in keys && EI.user in keys && EI.q in keys)
        // Dropped: paging, the owner flag, and the sort column/direction (#666) -- the sort rides its own address
        // params and state, so treating it as an applied filter would double-emit it and wrongly read the listing
        // as narrowed (its empty state would never show).
        assertTrue(EP.offset !in keys && EP.limit !in keys && EI.includeUsers !in keys)
        assertTrue(GSORT.sort !in keys && GSORT.sortDir !in keys)
        // A stale/hand-added key the schema no longer declares is not in the whitelist, so seeding drops it.
        assertTrue("staleTraitContains" !in keys)
        val routeSearch = mapOf("acmeSiteAuditContains" to "dana", "staleTraitContains" to "x", EP.offset to "50")
        assertEquals(mapOf("acmeSiteAuditContains" to "dana"), routeSearch.filterKeys { it in keys })
    }

    /**
     * The saved-but-off-screen note for an **edit** (issue #669): shown only when a row was saved, a filter is
     * active, and the row is not on the loaded page -- so an edit that lands the row in view, or one with no
     * filter, is silent (the flash is feedback enough), while a filtered-out save leaves a clue. A create is
     * never silent; see the tests below (issue #758).
     */
    @Test
    fun savedNotShownNoteAppearsOnlyForAFilteredOutSave() {
        val filter = mapOf("acmeSiteAuditContains" to "dana")
        // Saved, filtered, and absent from the page: the note appears.
        assertTrue(savedNotShownNote("g.fd.acme.new", filter, listOf("g.fd.acme.a", "g.fd.acme.b")) != null)
        // Saved and on the page: no note -- the flash shows it.
        assertNull(savedNotShownNote("g.fd.acme.new", filter, listOf("g.fd.acme.new", "g.fd.acme.b")))
        // A filter, but nothing was saved (an ordinary filtered view): no note.
        assertNull(savedNotShownNote(null, filter, listOf("g.fd.acme.a")))
        // Saved and absent, but no filter is active: left unremarked (the row was on the list the user came from).
        assertNull(savedNotShownNote("g.fd.acme.new", emptyMap(), listOf("g.fd.acme.a")))
    }

    /**
     * On a workflow's listing (issue #792) what makes it that listing is not a filter, which Clear would not remove: a
     * form engaged from the eligible ones is told as having left the list, and only a real filter is named as one.
     */
    @Test
    fun aWorkflowListingSaysWhichFormsItShowsRatherThanBlamingAFilter() {
        val eligible = mapOf(WAGG.workflowId to "rsvp", WAGG.workflowState to WfColumnCategory.eligible.name)
        val others = listOf("g.fd.acme.a")
        assertEquals(
            "The form you just saved isn't shown here — this list shows only the forms eligible for this workflow, not yet in it.",
            savedNotShownNote("g.fd.acme.new", eligible, others),
        )
        val alsoFiltered = savedNotShownNote("g.fd.acme.new", eligible + ("acmeSiteAuditContains" to "dana"), others)!!
        assertTrue(alsoFiltered.contains("eligible for this workflow") && alsoFiltered.contains("filter"))
        // Every form the workflow applies to: no state narrows it, so an edited row's absence is left unremarked.
        assertNull(savedNotShownNote("g.fd.acme.new", mapOf(WAGG.workflowId to "rsvp"), others))
    }

    /**
     * A workflow's listing with no form the workflow runs on (issue #2149) offers to make one: when it lists none at all,
     * and when every form listed is one the workflow cannot start on -- but never on part of the forms.
     */
    @Test
    fun aWorkflowListingKnowsWhenNoFormCanStartTheWorkflow() {
        val drill = mapOf(WAGG.workflowId to "rsvp")
        val summary = listOf(WorkflowSummaryEntry("acme", "rsvp", "RSVP", WfPhase.engageable, emptyMap(), ""))
        fun row(eligible: Boolean, client: String = "acme") = mapOf(
            GDF.client to client,
            GDF.states to listOf(
                mapOf(GE.traitId to WFS.workflowState, GE.data to mapOf(WFD.workflowId to "rsvp", WFS.eligible to eligible)),
            ),
        )
        assertTrue(workflowLacksForm(drill, emptyList(), 0, emptyList()))
        assertTrue(workflowLacksForm(drill, listOf(row(false), row(false)), 2, summary))
        assertFalse(workflowLacksForm(drill, listOf(row(false), row(true)), 2, summary))
        // More forms than are loaded: one of the rest may be one it can start on.
        assertFalse(workflowLacksForm(drill, listOf(row(false)), 2, summary))
        // Narrowed to a state, a person, or a client, an empty listing is not every form.
        assertFalse(workflowLacksForm(drill + (WAGG.workflowState to WfColumnCategory.eligible.name), emptyList(), 0, emptyList()))
        assertFalse(workflowLacksForm(drill + (EI.user to "dana"), emptyList(), 0, emptyList()))
        assertFalse(workflowLacksForm(drill + (EI.client to "acme"), emptyList(), 0, emptyList()))
        // My forms is no workflow's listing.
        assertFalse(workflowLacksForm(emptyMap(), emptyList(), 0, emptyList()))

        val view = WorkflowView(
            "rsvp", WfEntry.normal.name, false, emptyList(), label = "Reply", cfacts = emptyMap(), phase = WfPhase.engageable.name,
        )
        assertTrue(startsOnNewForm(view))
        assertFalse(startsOnNewForm(view.copy(phase = WfPhase.relevant.name)))
        assertFalse(startsOnNewForm(view.copy(entry = WfEntry.creation.name)))
        assertFalse(startsOnNewForm(null))
        // The heading: the summary's label, else the definition's, else the id.
        assertEquals("RSVP", workflowDrillLabel(drill, summary, view))
        assertEquals("Reply", workflowDrillLabel(drill, emptyList(), view))
        assertEquals("rsvp", workflowDrillLabel(drill, emptyList(), view.copy(workflowId = "other")))

        val claims = FormWords(form = "claim", forms = "claims", aForm = "a claim")
        assertEquals(
            "This workflow runs on a claim that already exists. Make one first, then start the workflow on it.",
            workflowNeedsFormNote(hasForms = false, claims),
        )
        assertEquals(
            "This workflow can't start on any of these claims. Make another, then start the workflow on it.",
            workflowNeedsFormNote(hasForms = true, claims),
        )
    }

    /** A form made from a workflow's listing comes back to that listing (issue #2149), where its row starts the workflow. */
    @Test
    fun aFormMadeFromAWorkflowListingReturnsToIt() {
        val launched = mapOf(HP.page to HMENU.pageNewForm, HP.from to pageWorkflowForms, WAGG.workflowId to "rsvp")
        val back = formsCreateReturn(launched, launched, "gd.fd.acme.new")!!.toMap()
        assertEquals(pageWorkflowForms, back[HP.page])
        assertEquals("rsvp", back[WAGG.workflowId])
        assertEquals("gd.fd.acme.new", back[HP.highlight])
    }

    /**
     * A **create** is never silent (issue #758): when the new row is not on the returned page the note says the
     * form was created -- naming the filter when one is the reason, and saying so even with none (a sort or a
     * full first page can hide it), since the flash was going to be the only sign the create happened. On the
     * page, the flash is the confirmation and there is no note.
     */
    @Test
    fun aCreatedFormThatIsNotShownIsStillAnnounced() {
        val filter = mapOf("acmeSiteAuditContains" to "dana")
        val others = listOf("g.fd.acme.a", "g.fd.acme.b")
        val filtered = savedNotShownNote("g.fd.acme.new", filter, others, created = true)
        assertTrue(filtered != null && filtered.startsWith("The form was created") && filtered.contains("filter"))
        val unfiltered = savedNotShownNote("g.fd.acme.new", emptyMap(), others, created = true)
        assertTrue(unfiltered != null && unfiltered.startsWith("The form was created") && !unfiltered.contains("filter"))
        // An edit's wording is unchanged, so the two cannot be mistaken for each other.
        assertTrue(savedNotShownNote("g.fd.acme.new", filter, others)!!.startsWith("The form you just saved"))
        // On the page: the flash says it.
        assertNull(savedNotShownNote("g.fd.acme.new", filter, listOf("g.fd.acme.new"), created = true))
        // No id to look for (a response that carried none): still announced, plainly (#758 review).
        assertEquals("The form was created.", savedNotShownNote(null, filter, others, created = true))
    }

    /**
     * Every create surface returns through the editors' one way home (issue #758), flagged as a create: the
     * launching listing's search and sort carried back, the new row to flash, and the transient `created` mark.
     * An edit's return carries no such mark, and a create whose response had no id returns with no flag at all.
     */
    @Test
    fun aCreateReturnsToItsListingFlaggedAsCreated() {
        val createRoute = mapOf(HP.page to "newForm", HP.from to "forms", EI.client to "acme", GSORT.sort to "name")
        val back = formsListingReturn(createRoute, "gd.fd.acme.new", created = true).toMap()
        assertEquals("forms", back[HP.page])
        assertEquals("gd.fd.acme.new", back[HP.highlight])
        assertTrue(HP.created in back)
        assertEquals("acme", back[EI.client])
        assertEquals("name", back[GSORT.sort])
        assertTrue(HP.from !in back)
        assertTrue(HP.created !in formsListingReturn(createRoute, "gd.fd.acme.u1").toMap())
        // A create whose response carried no id still says it was a create, so the arrival can announce it.
        val noId = formsListingReturn(createRoute, null, created = true).toMap()
        assertTrue(HP.highlight !in noId && HP.created in noId)
        // The mark is a navigation key, so it never rides back in as a "search" term...
        assertTrue(HP.created !in formsSearchFromRoute(mapOf(HP.created to "1", EI.q to "roof")))
        // ...and it is not spelled like a trait id a client could declare a filter on (#758 review).
        assertTrue(HP.created != GSORT.created)
    }

    /**
     * The whole path, return into arrival (#758 review): what a create writes into the address is what the listing
     * reads back, so the flag's spelling cannot drift between the two. On the page: silent. Filtered out: the
     * create wording. An edit's return through the same path keeps the edit wording; no id: announced plainly.
     */
    @Test
    fun aCreatesReturnIsReadBackByTheArrivalNote() {
        val others = listOf("g.fd.acme.a")
        val createRoute = mapOf(HP.page to "newForm", EI.q to "roof")
        val arriving = formsListingReturn(createRoute, "g.fd.acme.new", created = true).toMap()
        val applied = formsSearchFromRoute(arriving)
        assertNull(formsArrivalNote(arriving, applied, listOf("g.fd.acme.new")))
        assertTrue(formsArrivalNote(arriving, applied, others)!!.startsWith("The form was created"))
        val edited = formsListingReturn(createRoute, "g.fd.acme.new").toMap()
        assertTrue(formsArrivalNote(edited, applied, others)!!.startsWith("The form you just saved"))
        val noId = formsListingReturn(createRoute, null, created = true).toMap()
        assertEquals("The form was created.", formsArrivalNote(noId, applied, others))
        // An ordinary arrival -- nothing saved -- says nothing.
        assertNull(formsArrivalNote(mapOf(HP.page to "forms", EI.q to "roof"), applied, others))
    }

    /**
     * The note names the **reason** (#758 review): under a custom sort a filter is not necessarily at fault, so
     * the note says either could be rather than sending the user to clear a filter; with no filter a created
     * row's absence is the sort's doing, and the note says how to bring it up. The default order (absent, or
     * newest-updated first) is not a custom sort.
     */
    @Test
    fun theNoteBlamesTheSortWhenTheSortCanBeAtFault() {
        val others = listOf("g.fd.acme.a")
        val filter = mapOf(EI.q to "roof")
        val both = savedNotShownNote("g.fd.acme.new", filter, others, created = true, customSort = true)!!
        assertTrue(both.contains("filter") && both.contains("sort") && !both.contains("Clear the filter"))
        val sortOnly = savedNotShownNote("g.fd.acme.new", emptyMap(), others, created = true, customSort = true)!!
        assertTrue(sortOnly.contains("sort") && !sortOnly.contains("filter"))
        // An edit with no filter stays unremarked, custom sort or not.
        assertNull(savedNotShownNote("g.fd.acme.new", emptyMap(), others, customSort = true))
        assertTrue(!formsCustomSort(mapOf(HP.page to "forms")))
        assertTrue(!formsCustomSort(mapOf(GSORT.sort to GSORT.updated, GSORT.sortDir to GSORT.desc)))
        assertTrue(formsCustomSort(mapOf(GSORT.sort to GSORT.updated, GSORT.sortDir to GSORT.asc)))
        assertTrue(formsCustomSort(mapOf(GSORT.sort to "name")))
    }

    /**
     * A create returns only while the user is still on the page it was launched from (#758 review): a slow
     * response must not pull them out of wherever they went next. The launching address is the context by default
     * -- create-for-user returns to the listing it came from, as it was (#762 review) -- and a caller may pass
     * another.
     */
    @Test
    fun aCreateReturnsOnlyFromThePageItWasLaunchedOn() {
        val launched = mapOf(HP.page to "newForm", HP.from to "forms", GSORT.sort to "name")
        val back = formsCreateReturn(launched, launched, "g.fd.acme.new")!!.toMap()
        assertEquals("forms", back[HP.page])
        assertEquals("name", back[GSORT.sort])
        assertTrue(HP.created in back)
        assertNull(formsCreateReturn(launched, mapOf(HP.page to "users"), "g.fd.acme.new"))
        assertNull(formsCreateReturn(launched, mapOf(HP.page to "forms"), "g.fd.acme.new"))
        // Create-for-user, launched from a cross-client listing with a search and sort: home is that listing,
        // untouched -- no client chosen on the admin's behalf.
        val forUser = mapOf(HP.page to "createForUser", HP.from to "forms", EI.q to "roof", GSORT.sort to "name")
        val home = formsCreateReturn(forUser, forUser, "g.fd.acme.new")!!.toMap()
        assertEquals("roof", home[EI.q])
        assertEquals("name", home[GSORT.sort])
        assertTrue(EI.client !in home && HP.from !in home)
        // A caller may still name another context.
        assertEquals("acme", formsCreateReturn(forUser, forUser, "g.fd.acme.new", mapOf(EI.client to "acme"))!!.toMap()[EI.client])
    }

    /**
     * The ids counters gave a form at save (issue #1852) ride the return and are named on arrival, on screen or not: the
     * person never saw them. They stay off the search, and an edit's return carries none.
     */
    @Test
    fun aCreateNamesTheIdsItWasGivenAtSave() {
        val launched = mapOf(HP.page to "newForm", EI.q to "roof")
        val arriving = formsCreateReturn(launched, launched, "g.fd.acme.new", givenIds = listOf("T-042"))!!.toMap()
        val applied = formsSearchFromRoute(arriving)
        assertEquals(mapOf(EI.q to "roof"), applied)
        assertEquals("The form T-042 was created.", formsArrivalNote(arriving, applied, listOf("g.fd.acme.new")))
        assertTrue(formsArrivalNote(arriving, applied, listOf("g.fd.acme.a"))!!.startsWith("The form T-042 was created, but"))
        val two = formsListingReturn(launched, null, created = true, createdIds = listOf("A,042", "R-7")).toMap()
        assertEquals("The form A,042 / R-7 was created.", formsArrivalNote(two, applied, emptyList()))
        assertTrue(HP.createdIds !in formsListingReturn(launched, "g.fd.acme.new", createdIds = listOf("T-042")).toMap())
    }

    // --- status column (issue #694) --------------------------------------------------------------

    /** A row's state entries carrying a `coreDetailsCompletion` entry with the given booleans. */
    private fun coreDetailsStates(complete: Boolean?, valid: Boolean?): List<Map<String, Any?>> {
        val data = buildMap<String, Any?> {
            if (complete != null) put(CDF.complete, complete)
            if (valid != null) put(CDF.valid, valid)
        }
        // A second, unrelated state entry too, so the finder must select by trait id rather than take the first.
        return listOf(
            mapOf(GE.traitId to "otherState", GE.data to mapOf("x" to 1)),
            mapOf(GE.traitId to CDF.coreDetailsCompletion, GE.data to data),
        )
    }

    /**
     * A workflow's Needs Review / Finished (issue #789) takes the place of Valid, and only Valid; the chip carries
     * the singleton cfact its click asks about, and a core details status carries none (its chip links to the core details workflow).
     */
    /**
     * A status a search keyword sets reads in the client's words (issue #1596): Needs Review is the `review` keyword's
     * status text when the listing's summary says one, and the enum's label otherwise; a status no keyword sets keeps
     * its own.
     */
    @Test
    fun aKeywordsStatusReadsInTheClientsWords() {
        val words = CtaKeywordWords.listFrom(
            listOf(
                mapOf(
                    CTKF.keyword to CTAK.review, CTKF.verb to "Vet", CTKF.filterLabel to "To vet", CTKF.columnHeader to "Vetting",
                    CTKF.reportLabel to "To vet", CTKF.statusText to "Awaiting vetting",
                ),
                mapOf(CTKF.verb to "No keyword, so skipped"),
            ),
        )
        assertEquals(listOf(CTAK.review), words.map { it.keyword })
        assertEquals("Vet", words.single().verb)
        assertEquals("Awaiting vetting", formStatusLabel(FormStatus.needsReview, words))
        assertEquals("Needs Review", formStatusLabel(FormStatus.needsReview, emptyList()))
        assertEquals("Finished", formStatusLabel(FormStatus.finished, words))
        assertEquals("Valid", formStatusLabel(FormStatus.valid, words))
        assertEquals("Status: Awaiting vetting", formStatusChip(mapOf(GDF.formStatus to FSV.needsReview), words))
        // Another client's words, for its rows in the cross-client view: each client's list read as one is.
        val byClient = CtaKeywordWords.byClientFrom(
            mapOf("globex" to listOf(mapOf(CTKF.keyword to CTAK.review, CTKF.statusText to "Pending audit"))),
        )
        assertEquals("Pending audit", formStatusLabel(FormStatus.needsReview, byClient.getValue("globex")))
        assertEquals(emptyMap(), CtaKeywordWords.byClientFrom(null))
    }

    @Test
    fun aWorkflowSingletonTakesThePlaceOfValid() {
        fun withFacts(complete: Boolean, valid: Boolean, vararg facts: String) = coreDetailsStates(complete, valid) +
            mapOf(GE.traitId to GT.cfacts, GE.data to mapOf(GT.facts to facts.toList()))
        assertEquals(FormStatus.needsReview, formStatusFrom(withFacts(true, true, WSC.needsReview)))
        assertEquals(FormStatus.finished, formStatusFrom(withFacts(true, true, WSC.finished)))
        assertEquals(FormStatus.needsReview, formStatusFrom(withFacts(true, true, WSC.finished, WSC.needsReview)))
        assertEquals(FormStatus.needsInfo, formStatusFrom(withFacts(false, true, WSC.needsReview)))
        assertEquals(WSC.needsReview, FormStatus.needsReview.singletonCfact)
        assertEquals(WSC.finished, FormStatus.finished.singletonCfact)
        assertNull(FormStatus.needsInfo.singletonCfact)
        // The filter offers every status the chip can show, from the same enum.
        assertEquals(FormStatus.needsReview, FormStatus.fromWire(FSV.needsReview))
    }

    /** What the chip's popover lists (issue #789): each workflow's name, its action for this caller, if any. */
    @Test
    fun parsesTheWorkflowsBehindAChip() {
        val parsed = parseSingletonWorkflows(
            mapOf(
                SWF.workflows to listOf(
                    mapOf(WFD.workflowId to "auditReview", WFD.label to "Audit review", SWF.actionText to "Approve the audit", SWF.isReviewer to true),
                    mapOf(WFD.workflowId to "plain"),
                ),
            ),
        )
        assertEquals(listOf("Audit review", "plain"), parsed.map { it.label })
        assertEquals("Approve the audit", parsed[0].actionText)
        assertEquals(true, parsed[0].isReviewer)
        assertNull(parsed[1].actionText)
        assertEquals(false, parsed[1].isReviewer)
    }

    /**
     * The status derivation (issue #694): invalid data trumps incompleteness, an incomplete-but-valid form
     * needs info, and a complete-and-valid one is valid. The chip label and colour ride the enum.
     */
    @Test
    fun derivesCoreDetailsStatusInvalidTrumpsIncomplete() {
        // Invalid whenever the present data fails schema, complete or not.
        assertEquals(FormStatus.invalid, formStatusFrom(coreDetailsStates(complete = false, valid = false)))
        assertEquals(FormStatus.invalid, formStatusFrom(coreDetailsStates(complete = true, valid = false)))
        // Valid data but a required trait missing: needs info.
        assertEquals(FormStatus.needsInfo, formStatusFrom(coreDetailsStates(complete = false, valid = true)))
        // Complete and valid: valid.
        assertEquals(FormStatus.valid, formStatusFrom(coreDetailsStates(complete = true, valid = true)))
        // The wire vocabulary is the kernel's (issue #695): the filter sends what the column reads.
        assertEquals(FormStatus.invalid, FormStatus.fromWire(FSV.invalid))
        assertEquals(FormStatus.needsInfo, FormStatus.fromWire(FSV.needsInfo))
        assertEquals(FormStatus.valid, FormStatus.fromWire(FSV.valid))
        assertNull(FormStatus.fromWire("bogus"))
        assertNull(FormStatus.fromWire(null))
        // The chip contract each status renders under.
        assertEquals("Needs Info" to "warning", FormStatus.needsInfo.label to FormStatus.needsInfo.pstat)
        assertEquals("Invalid" to "error", FormStatus.invalid.label to FormStatus.invalid.pstat)
        assertEquals("Valid" to "ok", FormStatus.valid.label to FormStatus.valid.pstat)
    }

    /** No core details state -> no status (a client with no core details workflow, or a row not yet computed): the column shows
     *  nothing for the row rather than guessing. Missing booleans are treated the same, defensively. */
    @Test
    fun formStatusIsNullWithoutCoreDetailsState() {
        assertNull(formStatusFrom(emptyList()))
        assertNull(formStatusFrom(listOf(mapOf(GE.traitId to "otherState", GE.data to mapOf("x" to 1)))))
        assertNull(formStatusFrom(coreDetailsStates(complete = null, valid = null)))
        assertNull(formStatusFrom(coreDetailsStates(complete = true, valid = null)))
    }

    /** [summarizeForm] carries the core details status read from the row's `states` (issue #694), and none for a row
     *  that carried no state (the listing fetched without `withStates`, or a client with no core details workflow). */
    @Test
    fun summarizeReadsCoreDetailsStatusFromStates() {
        val item = mapOf(
            GDF.gedraId to "gd.fd.acme.u20",
            GDF.entries to emptyList<Any?>(),
            GDF.states to listOf(
                mapOf(GE.traitId to CDF.coreDetailsCompletion, GE.data to mapOf(CDF.complete to false, CDF.valid to true)),
            ),
        )
        assertEquals(FormStatus.needsInfo, summarizeForm(item, entriesUnion()).formStatus)
        val bare = mapOf(GDF.gedraId to "gd.fd.acme.u21", GDF.entries to emptyList<Any?>())
        assertNull(summarizeForm(bare, entriesUnion()).formStatus)
    }

}
