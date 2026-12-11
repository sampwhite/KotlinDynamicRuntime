package com.dynamicruntime.common.gedra.workflow

import com.dynamicruntime.common.cfact.CFactRegistry

/**
 * Evaluating a normal workflow's **form-fact rules** (issues #784, #2088): which facts a workflow gives the form -- the
 * platform's ([WSC]) or the client's own -- given its current cfacts.
 *
 * The rule is a plain cfact expression, so this is the same evaluation eligibility runs; what differs is the
 * direction a broken rule fails in. An eligibility test that no longer parses counts as a *failure*, keeping
 * a form out; a form-fact rule that no longer parses **gives nothing**, since a `Needs Review` or `Finished`
 * chip nobody earned is the wrong way to be wrong. The boot check refuses such a workflow, so either is only
 * the backstop.
 */
object WorkflowFormFactRules {
    /** The facts [def]'s rules give the form over [facts], in rule order. */
    fun emitted(registry: CFactRegistry, def: WfDef, facts: Set<String>): List<String> =
        def.formFacts.filter { rule -> registry.analyze(rule.whenExpr, evaluateWith = facts).value ?: false }
            .map { it.cfact }
}
