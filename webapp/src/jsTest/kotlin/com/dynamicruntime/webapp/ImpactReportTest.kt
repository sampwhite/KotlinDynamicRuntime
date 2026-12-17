package com.dynamicruntime.webapp

import com.dynamicruntime.common.gedra.ACEP
import com.dynamicruntime.common.gedra.CFEP
import com.dynamicruntime.common.gedra.IMP
import com.dynamicruntime.common.gedra.ImpactKind
import com.dynamicruntime.common.schema.SchFailCode
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The client page's publish impact dialog (issue #935): a report read off the wire or a refused publish, the sentences
 * the dialog shows for it, and the request "Publish anyway" sends.
 */
class ImpactReportTest {
    private val wire = mapOf(
        IMP.client to "acme", IMP.configs to listOf(mapOf(IMP.name to "traits", IMP.version to 4)), IMP.scanned to 12, IMP.tooLarge to false,
        IMP.findings to listOf(
            mapOf(IMP.kind to ImpactKind.traitGone.name, IMP.traitId to "extra", IMP.count to 7, IMP.sampleIds to listOf("gd.fd.acme.a", "gd.fd.acme.b")),
            mapOf(IMP.kind to ImpactKind.stateStranded.name, IMP.workflowId to "review", IMP.taskId to "check", IMP.count to 1, IMP.sampleIds to listOf("gd.fd.acme.c")),
        ),
    )

    @Test
    fun aReportIsReadOffTheWire() {
        val report = parseImpactReport(wire)
        assertEquals("acme", report.client)
        assertEquals(listOf("traits" to 4), report.configs)
        assertEquals(12, report.scanned)
        assertTrue(report.blocks)
        val gone = report.findings.first()
        assertEquals(ImpactKind.traitGone.name, gone.kind)
        assertEquals(7, gone.count)
        assertEquals(listOf("gd.fd.acme.a", "gd.fd.acme.b"), gone.sampleIds)
        assertEquals("check", report.findings[1].taskId)
    }

    @Test
    fun aRefusedPublishCarriesItsReportAndNoOtherErrorDoes() {
        val refused = ApiError(
            "Publishing configuration 'traits' would affect data.", fromFragment = false, status = 400,
            errorCode = IMP.refusedCode, traceId = null, extraData = mapOf(IMP.report to wire),
        )
        assertEquals(listOf("traits" to 4), impactOf(refused)?.configs)
        assertNull(impactOf(ApiError("Nope.", fromFragment = false, status = 400, errorCode = null, traceId = null)))
        assertNull(impactOf(IllegalStateException("not an API error")))
    }

    @Test
    fun eachFindingReadsAsASentenceNamingWhatHappens() {
        val report = parseImpactReport(wire)
        assertEquals(
            "7 forms hold entries of trait extra, which the client would no longer support.",
            impactFindingText(report.findings[0]),
        )
        // One form takes the singular.
        assertEquals(
            "1 form is at task check of workflow review, which the workflow would no longer define.",
            impactFindingText(report.findings[1]),
        )
        val invalid = ImpactFindingView(ImpactKind.dataInvalid.name, "memo", null, null, 2, emptyList())
        assertEquals(
            "2 forms hold entries of trait memo that would no longer be valid. What is stored stays as it is until " +
                "someone corrects it.",
            impactFindingText(invalid),
        )
        // With the field and why (issue #1918), so it says what to fix.
        val read = parseImpactReport(
            mapOf(
                IMP.findings to listOf(
                    mapOf(
                        IMP.kind to ImpactKind.dataInvalid.name, IMP.traitId to "memo", IMP.count to 1,
                        IMP.field to "lines[].amount", IMP.code to SchFailCode.belowMinimum.name,
                    ),
                    mapOf(IMP.kind to ImpactKind.valuesShared.name, IMP.traitId to "memo", IMP.count to 2, IMP.field to "title"),
                ),
            ),
        ).findings.map { impactFindingText(it) }
        assertEquals(
            "1 form holds entries of trait memo whose lines[].amount would no longer be valid. What is stored stays as it " +
                "is until someone corrects it. ${SchFailCode.belowMinimum.meaning}",
            read[0],
        )
        assertTrue(read[1].startsWith("2 forms share a value of title of trait memo with another form of the same owner."))
        val workflow = ImpactFindingView(ImpactKind.workflowGone.name, null, "aside", null, 3, emptyList())
        assertEquals("3 forms take part in workflow aside, which would no longer exist.", impactFindingText(workflow))
    }

    @Test
    fun theSummarySaysTooLargeNothingOrWhatFollows() {
        val empty = parseImpactReport(wire + (IMP.findings to emptyList<Any?>()))
        assertFalse(empty.blocks)
        assertEquals(
            "Publishing traits would leave none of the client's 12 stored forms broken: no trait, field, workflow or " +
                "task they rely on goes away.",
            impactSummary(empty),
        )
        val large = parseImpactReport(wire + mapOf(IMP.findings to emptyList<Any?>(), IMP.tooLarge to true))
        assertTrue(large.blocks)
        assertTrue(impactSummary(large).contains("unknown"))
        assertTrue(impactSummary(parseImpactReport(wire)).endsWith("already stores:"))
        // A caller other than publish names its own change (issue #1040).
        assertTrue(impactSummary(parseImpactReport(wire), "Removing hotel").startsWith("Removing hotel would affect forms"))
        assertTrue(impactSummary(large, "Removing hotel").contains("what removing hotel would do"))
    }

    @Test
    fun theFormsLinkToTheRawEditorWhereThisSessionCanReadThem() {
        assertEquals("/forms/gd.fd.acme.a/raw", impactFormHref("gd.fd.acme.a"))
        // A sandbox's session is a user of the sandbox, and cannot read its parent's forms; across clients, it can.
        assertFalse(impactFormsOpenable(acrossClients = false, onSandboxPage = true))
        assertTrue(impactFormsOpenable(acrossClients = true, onSandboxPage = true))
        assertTrue(impactFormsOpenable(acrossClients = false, onSandboxPage = false))
    }

    @Test
    fun aGroupIsNamedInFull() {
        val group = parseImpactReport(wire + (IMP.configs to listOf(mapOf(IMP.name to "a", IMP.version to 1), mapOf(IMP.name to "b", IMP.version to 2), mapOf(IMP.name to "c", IMP.version to 3))))
        assertEquals("a, b and c", impactConfigsText(group))
        assertEquals("traits", impactConfigsText(parseImpactReport(wire)))
    }

    @Test
    fun publishAnywaySendsTheAcknowledgement() {
        val anyway = publishBundleRequest("acme", listOf("traits"), acrossClients = false, acknowledgeImpact = true)
        assertEquals(CFEP.bundlePublish, anyway.path)
        assertEquals(listOf("traits"), anyway.body[CFEP.names])
        assertEquals(true, anyway.body[IMP.acknowledgeImpact])
        // Reloaded in the same call, so its answer says what became of the forms (issue #1741).
        assertEquals(true, anyway.body[CFEP.reloadField])
        assertFalse(publishBundleRequest("acme", listOf("traits"), acrossClients = false, acknowledgeImpact = false).body.containsKey(IMP.acknowledgeImpact))
        // Across clients, a sandbox's page publishes its parent's, by name.
        val fromSandbox = publishBundleRequest("acme:sandbox", listOf("traits"), acrossClients = true, acknowledgeImpact = true)
        assertEquals(ACEP.bundlePublish, fromSandbox.path)
        assertEquals("acme", fromSandbox.body[CFEP.client])
        assertEquals(true, fromSandbox.body[IMP.acknowledgeImpact])
    }
}
