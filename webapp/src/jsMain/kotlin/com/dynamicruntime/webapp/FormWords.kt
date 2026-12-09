package com.dynamicruntime.webapp

import com.dynamicruntime.common.home.HFRAG
import com.dynamicruntime.common.util.analyzeTemplate

/**
 * What the client calls a form (issue #1940), from the home file's [HFRAG.formsNs] and [HFRAG.filesNs]: the word
 * ([form]), its plural ([forms]), and with its article ([aForm]), and the sentences about forms that are keys of their
 * own -- each a template over those three. As shipped until the shell's copy arrives, and wherever a client's copy
 * leaves a key out.
 *
 * Sentences in code use the words too ("Couldn't delete the ${'$'}{words.form}."), so a client that calls a form a claim
 * sets the three words and every sentence follows; the keys are for a client that wants a sentence worded otherwise.
 * The admin pages (Clients, Customers, Reports' counts) keep "form": the platform's words for the platform's people.
 * Pure, covered under `jsNodeTest`.
 *
 * Theme: #TPLPS.
 */
data class FormWords(
    val form: String = "form",
    val forms: String = "forms",
    val aForm: String = "a form",
    val newForm: String = $$"New ${form}",
    val editForm: String = $$"Edit ${form}",
    val viewForm: String = $$"View ${form}",
    val deleteForm: String = $$"Delete ${form}",
    val createFirst: String = $$"Create ${aForm}",
    val noneYet: String = $$"You haven't created any ${forms} yet.",
    val noneToList: String = $$"This account has no ${forms} to list.",
    val noneMatch: String = $$"No ${forms} match your search.",
    /** Over `state` too: the state a workflow's forms list shows ("listed" when it names none). */
    val noneInState: String = $$"No ${forms} are ${state} here.",
    val filesIntroOwn: String = shippedIntroOwn,
    val filesIntroClient: String = shippedIntroClient,
) {
    /** The words a sentence is evaluated over: `form`, `forms`, and `aForm`, and [extra] beside them. */
    private fun vars(extra: Map<String, String>): Map<String, Any?> = mapOf("form" to form, "forms" to forms, "aForm" to aForm) + extra

    /**
     * [template] in the client's words; [shipped], the key as shipped, where a client's own does not evaluate (a name it
     * misspelled), so a sentence never shows its braces.
     */
    private fun say(template: String, shipped: String, extra: Map<String, String> = emptyMap()): String =
        template.analyzeTemplate(evaluateWith = vars(extra)).value
            ?: shipped.analyzeTemplate(evaluateWith = vars(extra)).value
            ?: template

    private val shippedWords get() = FormWords()

    val newFormText: String get() = say(newForm, shippedWords.newForm)
    val editFormText: String get() = say(editForm, shippedWords.editForm)
    val viewFormText: String get() = say(viewForm, shippedWords.viewForm)
    val deleteFormText: String get() = say(deleteForm, shippedWords.deleteForm)
    val createFirstText: String get() = say(createFirst, shippedWords.createFirst)
    val noneYetText: String get() = say(noneYet, shippedWords.noneYet)
    val noneToListText: String get() = say(noneToList, shippedWords.noneToList)
    val noneMatchText: String get() = say(noneMatch, shippedWords.noneMatch)

    /** A workflow's forms list with none in [state] ("listed" where it names none). */
    fun noneInStateText(state: String): String = say(noneInState, shippedWords.noneInState, mapOf("state" to state))

    /** The Files page's line under its heading, for one who sees every file of their client ([client]) or only their own. */
    fun filesIntroText(client: Boolean): String =
        if (client) say(filesIntroClient, shippedIntroClient) else say(filesIntroOwn, shippedIntroOwn)

    /** [n] forms, the noun agreeing: "1 form", "3 forms". */
    fun count(n: Number): String = if (n.toLong() == 1L) "1 $form" else "$n $forms"

    /** [aForm] opening a sentence: "A form", "An application". */
    val aFormCapitalized: String get() = aForm.replaceFirstChar { it.uppercaseChar() }

    @Suppress("ConstPropertyName")
    companion object {
        private const val shippedIntroOwn = $$"The files you uploaded for ${forms}, and the ${forms} that use each. A file " +
            $$"no ${form} uses can be removed here, and is removed by itself after a while; one ${aForm} uses is taken " +
            $$"out of the ${form} first."
        private const val shippedIntroClient = $$"Every file uploaded for your client's ${forms}, and the ${forms} that " +
            $$"use each. A file no ${form} uses can be removed here, and is removed by itself after a while; one ${aForm} " +
            $$"uses is taken out of the ${form} first."

        /** The words [copy] gives, each one it does not -- or gives blank -- falling back to the shipped one. */
        fun of(copy: Copy): FormWords {
            val shipped = FormWords()
            fun t(ns: String, key: String, dflt: String) = copy.opt(ns, key)?.trim()?.ifBlank { null } ?: dflt
            fun f(key: String, dflt: String) = t(HFRAG.formsNs, key, dflt)
            return FormWords(
                form = f(HFRAG.formWord, shipped.form),
                forms = f(HFRAG.formsWord, shipped.forms),
                aForm = f(HFRAG.aFormWord, shipped.aForm),
                newForm = f(HFRAG.newFormKey, shipped.newForm),
                editForm = f(HFRAG.editFormKey, shipped.editForm),
                viewForm = f(HFRAG.viewFormKey, shipped.viewForm),
                deleteForm = f(HFRAG.deleteFormKey, shipped.deleteForm),
                createFirst = f(HFRAG.createFirstKey, shipped.createFirst),
                noneYet = f(HFRAG.noneYetKey, shipped.noneYet),
                noneToList = f(HFRAG.noneToListKey, shipped.noneToList),
                noneMatch = f(HFRAG.noneMatchKey, shipped.noneMatch),
                noneInState = f(HFRAG.noneInStateKey, shipped.noneInState),
                filesIntroOwn = t(HFRAG.filesNs, HFRAG.filesIntroOwn, shipped.filesIntroOwn),
                filesIntroClient = t(HFRAG.filesNs, HFRAG.filesIntroClient, shipped.filesIntroClient),
            )
        }
    }
}
