package com.dynamicruntime.common.user

import com.dynamicruntime.common.context.ACFG
import com.dynamicruntime.common.context.CL
import com.dynamicruntime.common.context.ENV
import com.dynamicruntime.common.context.KdrCxt
import com.dynamicruntime.common.context.KdrInstanceConfig
import com.dynamicruntime.common.exception.EXC
import com.dynamicruntime.common.exception.KdrException
import com.dynamicruntime.common.http.request.ROLE
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe

/**
 * What a controlled address says about the user it creates (issue #352): only whether it is one of the
 * deployment's own, since the `+client%persona` tags were retired (issue #750). The interesting mistakes are
 * in the domain check -- an address is supplied by whoever is registering -- so that is what is exercised.
 */
class AddressRulesTest : StringSpec({

    fun cxtIn(env: String, adminDomain: String? = null): KdrCxt {
        val config = KdrInstanceConfig("addr-$env-$adminDomain", env, ENV.liveSource)
        adminDomain?.let { config.put(ACFG.adminEmailDomain, it) }
        return KdrCxt("addr", config)
    }

    // --- whether anybody should be listening ------------------------------------

    "the example domain is controlled outside production" {
        AddressRules.isControlledDomain(cxtIn(ENV.local), "user1@example.com") shouldBe true
        AddressRules.isControlledDomain(cxtIn(ENV.unit), "user1@example.com") shouldBe true
    }

    // An address nobody can receive mail at should not name a client on a deployment that has real ones.
    "the example domain is not controlled in production" {
        AddressRules.isControlledDomain(cxtIn(ENV.prod), "user1@example.com") shouldBe false
    }

    "the configured admin domain is controlled, in production too" {
        AddressRules.isControlledDomain(cxtIn(ENV.prod, "acme.com"), "user1@acme.com") shouldBe true
    }

    "a subdomain of the admin domain is controlled" {
        AddressRules.isControlledDomain(cxtIn(ENV.local, "acme.com"), "user1@mail.acme.com") shouldBe true
    }

    // The mistake that would otherwise sell a choice of client for the price of a domain registration.
    "a domain merely ending in the admin domain is not controlled" {
        AddressRules.isControlledDomain(cxtIn(ENV.local, "acme.com"), "user1@notacme.com") shouldBe false
    }

    "an ordinary domain is not controlled" {
        AddressRules.isControlledDomain(cxtIn(ENV.local, "acme.com"), "user1@gmail.com") shouldBe false
    }

    "an address with no domain is not controlled" {
        AddressRules.isControlledDomain(cxtIn(ENV.local), "user1") shouldBe false
    }

    "the admin domain is the deployment's own, apart from the example domain" {
        val cxt = cxtIn(ENV.local, "acme.com")
        AddressRules.isAdminDomain(cxt, "user1@acme.com") shouldBe true
        AddressRules.isAdminDomain(cxt, "user1@mail.acme.com") shouldBe true
        AddressRules.isAdminDomain(cxt, "user1@example.com") shouldBe false // controlled, but not the admin domain
        AddressRules.isAdminDomain(cxtIn(ENV.local), "user1@acme.com") shouldBe false // none configured
    }

    "a self-registered user lands in the placeholder client" {
        AddressRules.defaultClient(cxtIn(ENV.local), listOf(ROLE.user)) shouldBe CL.public
    }

    // `public` has no client administrators (issue #805): an administrator there reaches only their own users, so
    // one provisioned as an administrator with no client named is meant for a real client, and lands in the hub.
    "a user provisioned as an administrator lands in the hub too" {
        AddressRules.defaultClient(cxtIn(ENV.local), listOf(ROLE.user, ROLE.admin)) shouldBe CL.hub
    }

    // Nor has it editors (issue #1647): an editor's reach is its client's, and `public` gives a client role none.
    "a user provisioned as an editor lands in the hub too" {
        AddressRules.defaultClient(cxtIn(ENV.local), listOf(ROLE.user, ROLE.editor)) shouldBe CL.hub
    }

    "a user granted allClients lands in the hub, the deployment's own client (issue #799)" {
        // The auto-admin grant is the common case: admin and allClients together.
        AddressRules.defaultClient(cxtIn(ENV.local), listOf(ROLE.user, ROLE.admin, ROLE.allClients)) shouldBe CL.hub
        // The capability is what decides, even below the admin rung where it is dormant.
        AddressRules.defaultClient(cxtIn(ENV.local), listOf(ROLE.user, ROLE.allClients)) shouldBe CL.hub
    }

    // --- who may sign in as an example address (issue #1992) -------------------

    "the example domain is held to env auth everywhere but local, unit, and production" {
        AddressRules.exampleNeedsEnvAuth(cxtIn(ENV.dev).instanceConfig) shouldBe true
        AddressRules.exampleNeedsEnvAuth(cxtIn(ENV.integration).instanceConfig) shouldBe true
        AddressRules.exampleNeedsEnvAuth(cxtIn(ENV.local).instanceConfig) shouldBe false
        AddressRules.exampleNeedsEnvAuth(cxtIn(ENV.unit).instanceConfig) shouldBe false
        AddressRules.exampleNeedsEnvAuth(cxtIn(ENV.prod).instanceConfig) shouldBe false
        // The config option decides when set, either way.
        AddressRules.exampleNeedsEnvAuth(cxtIn(ENV.unit).instanceConfig.also { it.put(ACFG.exampleNeedsEnvAuth, true) }) shouldBe true
        AddressRules.exampleNeedsEnvAuth(cxtIn(ENV.dev).instanceConfig.also { it.put(ACFG.exampleNeedsEnvAuth, false) }) shouldBe false
    }

    "where it is held, an example address needs env auth, and no other address is affected" {
        val held = cxtIn(ENV.dev)
        shouldThrow<KdrException> { AddressRules.requireExampleAllowed(held, "dev1@example.com") }.code shouldBe EXC.notAuthorized
        // A subdomain is the same domain; a name merely ending in it is not.
        shouldThrow<KdrException> { AddressRules.requireExampleAllowed(held, "dev1@mail.example.com") }
        AddressRules.requireExampleAllowed(held, "dev1@notexample.com")
        AddressRules.requireExampleAllowed(held, "visitor@public.test")
        AddressRules.requireExampleAllowed(held, "dev1") // a login id that is not an address
        // With env auth it is allowed.
        AddressRules.requireExampleAllowed(cxtIn(ENV.dev).also { it.envAuthEmail = "ops@acme.com" }, "dev1@example.com")
        // Where it is not held, anyone may.
        AddressRules.requireExampleAllowed(cxtIn(ENV.unit), "dev1@example.com")
    }

    // --- whether Google is authoritative for the perimeter (issue #429) ---------

    "the hosted-domain claim is authoritative only when it equals the configured admin domain" {
        val cxt = cxtIn(ENV.local, "acme.com")
        AddressRules.isGoogleAuthoritative(cxt, "acme.com") shouldBe true
        AddressRules.isGoogleAuthoritative(cxt, "ACME.com") shouldBe true // normalized the same way the domain is
        AddressRules.isGoogleAuthoritative(cxt, "evil.com") shouldBe false // present-but-different must fail
    }

    // The case the whole fix exists for: a Google consumer account carries no hd, so there is nothing to match
    // even though its address is verified and on the domain.
    "an absent or empty hosted domain is never authoritative" {
        AddressRules.isGoogleAuthoritative(cxtIn(ENV.local, "acme.com"), null) shouldBe false
        AddressRules.isGoogleAuthoritative(cxtIn(ENV.local, "acme.com"), "  ") shouldBe false
    }

    // Exactness, unlike isControlledDomain's subdomain latitude for addresses: a perimeter wants the tighter rule.
    "a subdomain of the admin domain is not an authoritative hosted domain" {
        AddressRules.isControlledDomain(cxtIn(ENV.local, "acme.com"), "user1@eu.acme.com") shouldBe true
        AddressRules.isGoogleAuthoritative(cxtIn(ENV.local, "acme.com"), "eu.acme.com") shouldBe false
    }

    // Fail closed: neither an unset nor a Gmail-hosted admin domain can name a Workspace whose hd could match.
    "with no admin domain, or a gmail one, nothing is authoritative" {
        AddressRules.isGoogleAuthoritative(cxtIn(ENV.local), "acme.com") shouldBe false
        AddressRules.isGoogleAuthoritative(cxtIn(ENV.local, "gmail.com"), "gmail.com") shouldBe false
        AddressRules.isGoogleAuthoritative(cxtIn(ENV.local, "googlemail.com"), "googlemail.com") shouldBe false
    }
})
