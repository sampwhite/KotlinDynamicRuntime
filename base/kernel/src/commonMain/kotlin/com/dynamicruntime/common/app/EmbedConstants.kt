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

    /** The option of `register` and `signIn` saying the visitor acknowledged a shared demo space, as a site's page asks. */
    const val acknowledgedOption = "acknowledged"
}
