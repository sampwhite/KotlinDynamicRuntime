package com.dynamicruntime.webapp

import com.dynamicruntime.common.gedra.workflow.WfColumnCategory
import com.dynamicruntime.common.gedra.workflow.WfPhase
import com.dynamicruntime.common.home.HFLD
import com.dynamicruntime.common.home.HFRAG
import com.dynamicruntime.common.home.HMENU
import com.dynamicruntime.common.uiblock.UIB
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * What the client calls a form (issue #1940): the three words its copy sets, the sentences made from them, and the Files
 * page's name from its menu entry. Pure; no browser.
 */
class FormWordsTest {
    private fun wordsOf(forms: Map<String, String>, files: Map<String, String> = emptyMap()) =
        FormWords.of(Copy(mapOf(HFRAG.formsNs to forms, HFRAG.filesNs to files)))

    private fun uiConfig(features: Map<String, Any?>, state: Map<String, Any?>) =
        UiConfig(FragmentRef("frag", "b1"), features, emptyMap(), state)

    private val claims = wordsOf(mapOf(HFRAG.formWord to "claim", HFRAG.formsWord to "claims", HFRAG.aFormWord to "a claim"))

    @Test
    fun shipsTheAppsWords() {
        val shipped = FormWords.of(Copy(emptyMap()))
        assertEquals(listOf("New form", "New form", "No forms match your search."),
            listOf(shipped.newFormText, shipped.createFirstText, shipped.noneMatchText))
        assertEquals(listOf("1 form", "3 forms", "A form"), listOf(shipped.count(1), shipped.count(3), shipped.aFormCapitalized))
        assertEquals("No forms are listed here.", shipped.noneInStateText("listed"))
        assertEquals(true, shipped.filesIntroText(client = false).startsWith("The files you uploaded for forms, and the forms"))
    }

    @Test
    fun everySentenceFollowsTheThreeWords() {
        // A client sets the three words, and every sentence made from them follows -- no sentence reworded.
        assertEquals(
            listOf("New claim", "Edit claim", "View claim", "Delete claim", "New claim"),
            listOf(claims.newFormText, claims.editFormText, claims.viewFormText, claims.deleteFormText, claims.createFirstText),
        )
        assertEquals(
            listOf("You haven't created any claims yet.", "This account has no claims to list.", "No claims match your search."),
            listOf(claims.noneYetText, claims.noneToListText, claims.noneMatchText),
        )
        assertEquals(listOf("1 claim", "12 claims"), listOf(claims.count(1), claims.count(12)))
        val intro = claims.filesIntroText(client = true)
        assertEquals(true, intro.startsWith("Every file uploaded for your client's claims, and the claims that use each."), intro)
        assertEquals(true, intro.endsWith("one a claim uses is taken out of the claim first."), intro)
        // The article is the client's, so "an application" reads right where a sentence opens with it.
        val grants = wordsOf(mapOf(HFRAG.formWord to "application", HFRAG.formsWord to "applications", HFRAG.aFormWord to "an application"))
        assertEquals("New application" to "An application", grants.createFirstText to grants.aFormCapitalized)
        // The words reach the pure rules that take them.
        assertEquals(listOf("No claim", "1 claim", "2 claims"), listOf(0, 1, 2).map { fileUsedByText(it, claims) })
        assertEquals("And 2 claims you may not open.", fileHiddenUsesText(2, claims))
        assertEquals("Delete Pat's claim?", deleteRowQuestion(null, "Pat", claims))
        // And the workflow listing's line and a workflow's phase.
        assertEquals("The claims finished with this workflow.", workflowDrillNote(WfColumnCategory.finished, words = claims))
        assertEquals("Every claim this workflow applies to.", workflowDrillNote(null, words = claims))
        assertEquals("not taking new claims", workflowPhaseText(WfPhase.relevant, claims))
    }

    @Test
    fun aSentenceKeyRewordsItAlone() {
        val reworded = wordsOf(mapOf(HFRAG.formWord to "claim", HFRAG.newFormKey to $$"Report a ${form}", HFRAG.noneMatchKey to "Nothing found."))
        assertEquals("Report a claim" to "Nothing found.", reworded.newFormText to reworded.noneMatchText)
        // A blank key is the shipped one, and a template naming what it is not given falls back to the shipped sentence
        // rather than showing its braces.
        val broken = wordsOf(mapOf(HFRAG.formWord to " ", HFRAG.newFormKey to $$"New ${thing}"))
        assertEquals("New form", broken.newFormText)
    }

    @Test
    fun theFilesPageIsCalledWhatItsMenuEntryIs() {
        fun facts(features: Map<String, Any?>, vararg menu: Map<String, Any?>) =
            shellFactsOf(homeConfigFrom(uiConfig(features = features, state = mapOf(HFLD.menu to menu.toList()))))
        val own = facts(emptyMap(), mapOf(HFLD.id to "files", HFLD.label to "My evidence", UIB.action to "files"))
        assertEquals("My evidence", filesPageName(own))
        // No entry for the page: the shipped words, by whose files the caller sees.
        assertEquals("My files", filesPageName(ShellFacts(seesClientForms = false)))
        assertEquals("Files", filesPageName(ShellFacts(seesClientForms = true)))
        assertEquals("My files", filesPageName(ShellFacts()))
        // The Clients page likewise (issue #2153), else by whether the caller sees every client.
        val entry = { label: String -> mapOf(HFLD.id to "c", HFLD.label to label, UIB.action to HMENU.pageClients) }
        assertEquals("My client", clientsPageName(facts(emptyMap(), entry("My client"))))
        assertEquals("Our club", clientsPageName(facts(emptyMap(), entry("Our club"))))
        assertEquals("My client", clientsPageName(ShellFacts()))
        assertEquals("Clients", clientsPageName(ShellFacts(reach = CallerReach(allClients = true))))
        // The shell's copy gives the facts their words for a form.
        val config = homeConfigFrom(uiConfig(features = emptyMap(), state = emptyMap()))
        assertEquals("claim", shellFactsOf(config, Copy(mapOf(HFRAG.formsNs to mapOf(HFRAG.formWord to "claim")))).formWords.form)
        assertEquals("form", shellFactsOf(config).formWords.form)
    }
}
