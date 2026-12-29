package com.dynamicruntime.common.site

/**
 * A client's live member sites as its definition's read answers them (issue #2190): the keys of each, which the Clients
 * page reads. A **member site** is a website of the client's own, apart from the application: what declares one is
 * `SiteDef`, in `base:common`, and which are live is the deployment's `KDR_SITES`.
 */
@Suppress("ConstPropertyName")
object CSITE {
    /** Schema type name for one of a client's live member sites. */
    const val typeName = "ClientSite"

    /** The site's name, which `KDR_SITES` names it by. */
    const val name = "name"

    /** What the site is for, as the component that declares it says. */
    const val description = "description"

    /** Where this node serves the site's pages, as a path: `/cp/staff/`. Absent when they are served elsewhere. */
    const val address = "address"

    /** Who signs in through the site: a [SiteSignIn] name. */
    const val signIn = "signIn"

    /** Whether every visitor is shown the site's pages, whatever client they are signed in to. */
    const val shownToEveryone = "shownToEveryone"

    /**
     * Whether whoever asked is shown the site's pages as they are signed in now, rather than its placeholder. Absent with no
     * [address], since a site whose pages are served elsewhere decides that itself.
     */
    const val shownToCaller = "shownToCaller"
}

/** Who signs in through a member site (issue #2145): `SiteDef.signIn`. */
@Suppress("EnumEntryName")
enum class SiteSignIn {
    /** Anyone: a visitor registers through the site, or signs in, and joins its client either way, as `SiteDef.member` says. */
    anyone,

    /**
     * The people who already have a user in the site's client, which an administrator made: each signs in as that user,
     * whatever its persona, roles, and labels, none of which the site changes. Nobody registers through the site, and it
     * makes no user, so a person with none there is refused.
     */
    existingUsers,

    /** Nobody (issue #2094): its pages only show things. */
    nobody,
}
