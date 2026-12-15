package com.dynamicruntime.common.app

/**
 * The names `embed.js` is known by (issue #1977): KDR's kernel as a script for a website built on its own stack, which
 * registers a visitor, signs them in, and submits a form from the site's own page. In the kernel so the backend that
 * serves the script and the script itself use one spelling.
 */
@Suppress("ConstPropertyName")
object EMBED {
    /**
     * The script's file name, served under the web app's root (`/wa/embed.js`) with its content hash after a colon
     * (`/wa/embed.js:1a2b3c`), as the web app's own bundle is. The env gate lets a GET of it through whoever asks, since
     * a visitor to a site is not signed in to KDR and the script is public code.
     */
    const val scriptFile = "embed.js"

    /** The endpoint that says where the script is and its integrity hash, for a site's developer to put in a page. */
    const val scriptInfoPath = "/app/embed/script"

    /** The script's address, with its content hash, under the web app's root: what a page's `src` names. */
    const val src = "src"

    /** The script's Subresource Integrity hash (`sha384-...`): what a page's `integrity` names, so a browser runs only it. */
    const val integrity = "integrity"

    /** The global object the script defines, `window.kdr`, a site's code calls. */
    const val globalName = "kdr"

    /**
     * The attribute of the page's `script` element that names the member site the page belongs to (issue #2006):
     * `<script src="..." data-kdr-site="grants">`. A visitor who registers or signs in from the page joins that site's
     * client. Without it, they register into the deployment's default client and sign in as the user they have.
     */
    const val siteAttribute = "data-kdr-site"

    /**
     * The option of `register`, `signIn`, and `signInOrRegister` saying the visitor acknowledged a shared demo space, as a
     * site's page asks.
     */
    const val acknowledgedOption = "acknowledged"

    /**
     * The attribute marking the script tag a node pins as it serves a member site's page (issue #2007): its `src`
     * replaced by the script's hashed address, and its `integrity` added. Served unmodified, the tag loads the bare
     * script, which revalidates by its `ETag`, so the page works either way.
     */
    const val pinAttribute = "data-kdr-pin"

    /**
     * The attribute naming the copy an element shows (issue #2007), `namespace.key` of the file a page's `fillCopy`
     * names: the member site's client's words. The element keeps what the page wrote when the key has none.
     */
    const val copyAttribute = "data-kdr-copy"

    /** The endpoint answering a live member site's copy, a fragment file in its client's words (issue #2007). */
    const val siteCopyPath = "/app/site/copy"

    /** [siteCopyPath]'s parameter naming the site. */
    const val siteParam = "site"

    /** [siteCopyPath]'s parameter naming the fragment file. */
    const val fileParam = "file"

    /** [siteCopyPath]'s answer: the file's `namespace -> key -> value`. */
    const val copy = "copy"

    /** [siteCopyPath]'s answer: the client whose words they are. */
    const val client = "client"
}
