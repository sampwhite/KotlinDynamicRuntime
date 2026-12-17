package com.dynamicruntime.assistant

import com.dynamicruntime.common.assistant.ASST
import com.dynamicruntime.common.cfact.CFACTS
import com.dynamicruntime.common.cfact.CFGRP
import com.dynamicruntime.common.cfact.CFactDef
import com.dynamicruntime.common.cfact.CScope
import com.dynamicruntime.common.context.BOOT
import com.dynamicruntime.common.context.KdrCxt
import com.dynamicruntime.common.flavor.FLV
import com.dynamicruntime.common.flavor.FlavorContribution
import com.dynamicruntime.common.flavor.flavor
import com.dynamicruntime.common.home.HCARD
import com.dynamicruntime.common.home.HFLD
import com.dynamicruntime.common.home.HMENU
import com.dynamicruntime.common.home.HPART
import com.dynamicruntime.common.home.homeCard
import com.dynamicruntime.common.home.homeMenuOrderAfter
import com.dynamicruntime.common.home.menuItem
import com.dynamicruntime.common.page.PGW
import com.dynamicruntime.common.startup.ComponentDefinition
import com.dynamicruntime.common.startup.Presence
import com.dynamicruntime.common.startup.SchemaCollector
import com.dynamicruntime.common.startup.ServiceEntry
import com.dynamicruntime.common.startup.service
import com.dynamicruntime.common.uiblock.UIB
import com.dynamicruntime.common.uiblock.UiBlockSource
import com.dynamicruntime.common.uiblock.UiRoute
import com.dynamicruntime.common.uiblock.uiBlockOverlay

/**
 * The configuration assistant (issues #1524-#1527): a client administrator says in words what they want of
 * their client -- its workflows, forms, wording, menu, forms list, or reports -- and Claude, with this application's own
 * endpoints as tools, drafts it in the client's sandbox for a person to try and publish.
 * This issue (#1525) brings the model ([AssistantService.model]) and the operator's controls: which clients may use
 * it, and how much (`docs/design/configuration-assistant.md`).
 *
 * Found through ServiceLoader, like the edge, and on application nodes only. It always loads -- its tables, its
 * endpoints, its cfact, and its menu entries -- so an operator can see why it is unavailable and switch clients on ahead
 * of a key; **with no key nothing else changes**: [ASST.onCFact] stays false, so no menu offers the page.
 */
class AssistantComponent : ComponentDefinition {
    override val providerName: String = "assistant"

    /** The component's own root: its schema namespace and its cfact live under it. */
    override val ownerRoot: String = ASST.root

    override fun presence(cxt: KdrCxt): Presence = Presence(roles = setOf(BOOT.app))

    override fun addSchema(cxt: KdrCxt, collector: SchemaCollector) {
        collector.addTables(assistantTables(cxt))
        collector.addModule(assistantOperatorSchema(cxt))
        collector.addModule(assistantChatSchema(cxt))
        collector.addCFact(
            CFactDef(
                ASST.onCFact, CFGRP.caller,
                "True when the configuration assistant is available to the caller's client: this node can reach the model, " +
                    "and an operator has switched the client on (a sandbox goes by its parent). Not whether the " +
                    "month's budget is left.",
                scope = CScope.caller,
            ),
        ) { AssistantService.getOrNull(it)?.isOn(it, it.userProfile.client) == true }
        collector.addCFact(
            CFactDef(
                ASST.usableCFact, CFGRP.caller,
                "True when the caller can talk to the configuration assistant, or switch it on: it is on for their client, or " +
                    "offered to it (a self-serve client, issue #1568) -- and, signed in to the client's sandbox, they are " +
                    "there as a user opened from one of the client's own. Not whether they administer the client, nor " +
                    "whether the month's budget is left.",
                scope = CScope.caller,
            ),
        ) {
            // Read only once the switch says yes, so a node with the assistant off asks nothing more of a sandbox caller.
            val service = AssistantService.getOrNull(it)
            val client = it.userProfile.client
            service != null && (service.isOn(it, client) || service.offeredTo(it, client)) && AssistantTurns.personOrNull(it) != null
        }
        collector.addCFact(
            CFactDef(
                ASST.selfServeOfferedCFact, CFGRP.node,
                "True when this deployment offers the configuration assistant to the clients people create for themselves " +
                    "(issue #1636): this node can reach the model, and self-serve clients may switch it on. A fact about " +
                    "the node, whoever is asking.",
                scope = CScope.caller,
            ),
        ) { AssistantService.getOrNull(it)?.offersSelfServe() == true }
    }

    override fun services(cxt: KdrCxt): List<ServiceEntry> = listOf(service(::AssistantService))

    /**
     * What a reference deployment says of the assistant to a visitor who has not signed in (issue #2151): on its home
     * page and in its link preview, that an AI sets up what they describe. Only where a client they make is offered the
     * assistant ([AssistantService.willOfferSelfServe]), since a site must not promise what it does not have. Asked as the
     * layers are made, not here, so a setting a flavor defaults counts.
     */
    override fun flavors(cxt: KdrCxt): List<FlavorContribution> = listOf(
        flavor(FLV.reference) {
            // The full name, since the builder has an `omnibusOverlay` of its own, which is never conditional.
            fragments {
                if (!AssistantService.willOfferSelfServe(cxt)) emptyList()
                else com.dynamicruntime.common.content.omnibusOverlay("assistantReference")
            }
        },
    )

    /**
     * The module's menu entries (issue #1527), added by an overlay so core never names a cfact that exists only while
     * this module is loaded: the page beside Reports, for a client's administrator while [ASST.usableCFact] holds -- in
     * the client, and in its sandbox when the assistant answers for them there, as the page's endpoints do -- and the
     * operator's page last in the Operator group.
     */
    override fun uiBlocks(cxt: KdrCxt): List<UiBlockSource> = listOf(
        uiBlockOverlay(HMENU.block, origin = providerName) {
            items(HFLD.menu) {
                menuItem(
                    ASST.menuItem, "Configuration assistant", UiRoute(ASST.page),
                    cfactExpression = "${CFACTS.administersClient},${ASST.usableCFact},${CFACTS.app}",
                    displayOrder = homeMenuOrderAfter(HMENU.reports),
                )
                menuItem(
                    ASST.operatorMenuItem, "Configuration assistant", UiRoute(ASST.operatorPage),
                    cfactExpression = "${CFACTS.isDeploymentOperator},${CFACTS.app}",
                    displayOrder = homeMenuOrderAfter(HMENU.fileStore), parentId = HMENU.operator,
                )
            }
        },
        // Its home cards (issue #1636), ahead of core's: the assistant offered to whoever its menu entry is, and -- to a
        // public member who has not made their client yet, where a client they create comes with it -- the reason to
        // create one.
        uiBlockOverlay(HCARD.block, origin = providerName) {
            items(HCARD.cards) {
                homeCard(
                    ASST.homeCard, "Configuration assistant",
                    "Describe what you want of your client in your own words: its forms and workflows, the words its " +
                        "pages and mails use, its menu, its forms list, or its reports. The assistant, an AI, drafts it in your " +
                        "client's sandbox, for you to try there and publish when it is right.",
                    action = UiRoute(ASST.page), actionLabel = "Open the configuration assistant",
                    // While it is off and the person may switch it on: the page opens on that panel.
                    offerLabel = "Switch on the assistant",
                    // Named in the row under Home's title too, beside "Start here": the card may sit below a long
                    // introduction, and an assistant not yet switched on is easy to miss there.
                    jumpLabel = "Configuration assistant",
                    kind = ASST.cardKind,
                    cfactExpression = "${CFACTS.administersClient},${ASST.usableCFact},${CFACTS.app}",
                    displayOrder = UIB.orderStep / 2,
                )
                homeCard(
                    ASST.createHomeCard, "Design your own forms",
                    "[Create a client of your own](#${PGW.elementIdPrefix}${HPART.ownClient}) and its configuration assistant, " +
                        "an AI, builds your first workflow with you: describe the form you want people to fill in, the steps it " +
                        "goes through, and the words it uses. It drafts all of that for you to try.",
                    // Not once the person has made their client (issue #1743): the page's own-client section opens it.
                    cfactExpression = "${CFACTS.publicMember},~${CFACTS.madeOwnClient},${ASST.selfServeOfferedCFact},${CFACTS.app}",
                    displayOrder = UIB.orderStep / 2,
                )
            }
        },
    )
}
