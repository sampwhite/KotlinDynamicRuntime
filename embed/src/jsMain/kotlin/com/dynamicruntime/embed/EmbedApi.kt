package com.dynamicruntime.embed

import com.dynamicruntime.common.app.EMBED
import com.dynamicruntime.common.endpoint.EP
import com.dynamicruntime.common.endpoint.clientPath
import com.dynamicruntime.common.gedra.GDF
import com.dynamicruntime.common.gedra.GE
import com.dynamicruntime.common.gedra.GEP
import com.dynamicruntime.common.gedra.SFORM
import com.dynamicruntime.common.gedra.workflow.WFD
import com.dynamicruntime.common.user.AEP
import com.dynamicruntime.common.util.toJsonMapOrEmpty
import com.dynamicruntime.webapp.AuthApi
import com.dynamicruntime.webapp.Http
import com.dynamicruntime.webapp.queryString

/**
 * What `window.kdr` does (issue #1977), in Kotlin: registering and signing in a site's visitor by an emailed code, with one
 * call that does either (issue #2120), who is signed in, signing out, creating a form through a client's creation workflow,
 * and, from issue #2007, the visitor's own forms and a member site's copy. Every call goes through the web app's own HTTP
 * layer and auth calls (`webapp:core`), so the embed and the web app talk to the backend one way, and a call's failure is
 * the web app's: the server's message, with its status.
 *
 * **The site reaches KDR on its own host name**, by proxying KDR's context roots, so the session is an ordinary
 * first-party cookie and nothing here is cross-origin. Sign-in on KDR's own pages, and CORS, wait for a site that cannot
 * do that (`deferred-work.md`).
 */
object EmbedApi {
    /**
     * The form token each address's last code was sent under, which the code is then used with: the backend ties a code
     * to the token it was sent with, so registering or signing in needs the one [sendCode] or [sendSignInCode] made.
     */
    private val tokens = HashMap<String, String>()

    /**
     * The member site the page belongs to (issue #2006), from its script element's `data-kdr-site` (`EMBED.siteAttribute`),
     * read once as the script loads; null for a page that names none. Registering and signing in name it, so the visitor
     * joins its client, and so does having a code mailed, so the mail is in its client's words (issue #2120).
     */
    var site: String? = null

    private fun keyOf(address: String): String = address.trim().lowercase()

    private fun tokenFor(address: String, sentBy: String): String =
        tokens[keyOf(address)] ?: error("No code has been sent to $address yet: call $sentBy first.")

    /**
     * Who is now signed in ([me]), and the code sent to [address] done with. Its token goes only once that has answered: a
     * call whose last request failed is a failed call to the page, which may then repeat it with the same code.
     */
    private suspend fun signedIn(address: String): Map<String, Any?> = me().also { tokens.remove(keyOf(address)) }

    /** Emails a code to [email]: one that is new here, for [register], or any address, for [signInOrRegister]. */
    suspend fun sendCode(email: String) {
        val token = AuthApi.createToken()
        AuthApi.sendVerifyNewContact(email.trim(), token, site = site)
        tokens[keyOf(email)] = token
    }

    /**
     * Registers [email] with the [code] [sendCode] mailed, which also signs the visitor in, with [name] as theirs when
     * given; returns who is now signed in ([me]). On a member site's page ([site]) the new user belongs to the site's
     * client, and the visitor must have [acknowledged] a shared demo space; elsewhere the deployment decides.
     *
     * **A failed call may be retried with the same code**, which repeats both steps: the token is kept until the call
     * succeeds, a second `createInitial` answers with the unfinished user the first one left, and a code is not spent by
     * its first use. `AuthFlowTest` holds the backend to that, so a visitor whose connection dropped between the two steps
     * can still finish.
     */
    suspend fun register(email: String, code: String, name: String?, acknowledged: Boolean = false): Map<String, Any?> {
        val token = tokenFor(email, "sendCode")
        val userId = AuthApi.createInitial(email.trim(), token, code.trim(), site = site, acknowledged = acknowledged)
        AuthApi.finishRegistration(userId, token, code.trim(), name = name?.trim()?.ifEmpty { null })
        return signedIn(email)
    }

    /**
     * Signs in [email] with the [code] [sendCode] mailed, registering it first when it has no account (issue #2120): for a
     * page that does not ask the visitor whether they have been here before. A visitor with no name yet takes [name]. Returns
     * who is now signed in ([me]). On a member site's page ([site]) that is the person's user in the site's client either way, having
     * [acknowledged] a shared demo space.
     *
     * One request to the backend, which decides once the code is checked. A failed call may be retried with the same code.
     */
    suspend fun signInOrRegister(email: String, code: String, name: String?, acknowledged: Boolean = false): Map<String, Any?> {
        val token = tokenFor(email, "sendCode")
        AuthApi.loginOrRegister(
            email.trim(), token, code.trim(), name = name?.trim()?.ifEmpty { null }, site = site, acknowledged = acknowledged,
        )
        return signedIn(email)
    }

    /** Emails a sign-in code to [loginId], an address already registered here, for [signIn]. */
    suspend fun sendSignInCode(loginId: String) {
        val token = AuthApi.createToken()
        AuthApi.sendVerifyUser(loginId.trim(), token, site = site)
        tokens[keyOf(loginId)] = token
    }

    /**
     * Signs in [loginId] with the [code] [sendSignInCode] mailed; returns who is now signed in ([me]). On a member site's
     * page ([site]) that is the person's user in the site's client. They get one when they have none there, having
     * [acknowledged] a shared demo space, unless the site is for its client's existing users alone (issue #2145).
     */
    suspend fun signIn(loginId: String, code: String, acknowledged: Boolean = false): Map<String, Any?> {
        val token = tokenFor(loginId, "sendSignInCode")
        AuthApi.loginByCode(loginId.trim(), token, code.trim(), site = site, acknowledged = acknowledged)
        return signedIn(loginId)
    }

    /**
     * Who is signed in: the backend's own answer for the session (`AEP.selfInfo`), with its `authId` `anonymous` when
     * nobody is, and the `client` and `userId` of whoever is.
     */
    suspend fun me(): Map<String, Any?> = Http.getApi(AEP.selfInfo)[EP.results].toJsonMapOrEmpty()

    /** Signs the visitor out. */
    suspend fun signOut() {
        AuthApi.logout()
    }

    /**
     * A page of the visitor's own forms in [client] (issue #2007), most recently written first: what the forms list
     * shows them, as [EmbedForms.pageOf] shapes it. A visitor who is an editor or an administrator there sees the
     * client's, as the web app's forms list does. With [withApprovals], each form says which approval tasks it has been
     * given.
     */
    suspend fun myForms(client: String, limit: Int?, offset: Int?, withApprovals: Boolean = false): Map<String, Any?> {
        val params = mapOf(EP.limit to limit, EP.offset to offset, GDF.withStates to (if (withApprovals) true else null))
        val query = queryString(params.filterValues { it != null })
        return EmbedForms.pageOf(Http.getApi(clientPath(GEP.formDocs, client) + query))
    }

    /**
     * The visitor's form [id] in [client] (issue #2007), as [EmbedForms.formOf] shapes it; one they may not see is a 404.
     * With [withApprovals], a second call reads the form's state, so the form says which approval tasks it has been given.
     */
    suspend fun getForm(client: String, id: String, withApprovals: Boolean = false): Map<String, Any?> {
        val query = queryString(mapOf(GDF.gedraId to id))
        val form = Http.getApi(clientPath(GEP.formDoc, client) + query)
        return EmbedForms.itemOf(form, if (withApprovals) Http.getApi(clientPath(GEP.formDocStates, client) + query) else null)
    }

    /**
     * Deletes the visitor's form [id] in [client] (issue #2199), and answers its id once it is gone. One that is missing,
     * already deleted, or not theirs to see is a 404, and one a component's write guard keeps is refused in its words.
     */
    suspend fun deleteForm(client: String, id: String): Map<String, Any?> {
        val answer = Http.deleteApi(clientPath(GEP.formDoc, client), mapOf(GDF.gedraId to id))
        return mapOf(SFORM.id to answer[EP.results].toJsonMapOrEmpty()[GDF.gedraId])
    }

    /**
     * The member site's copy file [file] (issue #2007), in the words of the client the site's visitors join: each
     * namespace to its keys' Markdown. Only on a member site's page ([site]), which says whose words they are.
     */
    suspend fun copy(file: String): Map<String, Map<String, String>> {
        val site = site ?: error("Copy is a member site's: name the site on the script tag (data-kdr-site).")
        val answer = Http.getApi(EMBED.siteCopyPath + queryString(mapOf(EMBED.siteParam to site, EMBED.fileParam to file)))
        return answer[EP.results].toJsonMapOrEmpty()[EMBED.copy].toJsonMapOrEmpty().mapValues { (_, keys) ->
            keys.toJsonMapOrEmpty().mapValues { (_, words) -> words?.toString().orEmpty() }
        }
    }

    /**
     * [client]'s workflow [workflow], as a page that draws its own form needs it ([EmbedView]): what each task collects
     * and how it saves, and, asked against the form [gedraId] (issue #2029), that form's data and whether it is in the
     * workflow yet. Null when the visitor has no such workflow; one they may not see is refused (a 404).
     */
    suspend fun formView(client: String, workflow: String, gedraId: String? = null): EmbedView? {
        val params = mapOf(WFD.workflowId to workflow, GDF.gedraId to gedraId).filterValues { it != null }
        return embedViewOf(Http.getApi(clientPath(GEP.workflowView, client) + queryString(params))[EP.results].toJsonMapOrEmpty())
    }

    /**
     * Engages the form [gedraId] in [client] with the `normal` workflow [workflow] (issue #2029), which its saves need;
     * refused, with the reasons, when the form fails the workflow's eligibility tests.
     */
    suspend fun engage(client: String, workflow: String, gedraId: String) {
        Http.sendApi("POST", clientPath(GEP.workflowEngage, client), mapOf(GDF.gedraId to gedraId, GDF.workflowId to workflow))
    }

    /**
     * Creates a form through [client]'s creation [workflow]: its [task] and [save], and the [traits] the save collects,
     * each trait's id to its data. Returns the save's answer: `saved` says whether the form was created, `item` is the form
     * when it was, and, when it was not, `unmetTraits` says what it still needs.
     */
    suspend fun createForm(
        client: String, workflow: String, task: String, save: String, traits: Map<String, Any?>,
    ): Map<String, Any?> = saveForm(client, workflow, task, save, null, traits)

    /**
     * Runs [client]'s [workflow]'s [save] of its [task] with the [traits] it collects: a create, or with [gedraId] an
     * edit of that form (issue #2029), which answers `saved` and the form's `gedraId`. An edit writes the [fields] given for a
     * trait and leaves its others as stored (issue #2140, [GDF.pageFields]).
     */
    suspend fun saveForm(
        client: String,
        workflow: String,
        task: String,
        save: String,
        gedraId: String?,
        traits: Map<String, Any?>,
        fields: Map<String, Set<String>> = emptyMap(),
    ): Map<String, Any?> {
        val entries = traits.map { (traitId, data) -> mapOf(GE.traitId to traitId, GE.data to data) }
        val body = mapOf(
            GDF.workflowId to workflow, GDF.taskId to task, GDF.saveId to save, GDF.gedraId to gedraId, GDF.entries to entries,
            GDF.pageFields to fields.mapValues { it.value.toList() }.ifEmpty { null },
        )
        return Http.sendApi("POST", clientPath(GEP.workflowSave, client), body.filterValues { it != null })[EP.results].toJsonMapOrEmpty()
    }
}
