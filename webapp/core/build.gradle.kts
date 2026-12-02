// `webapp:core` -- the web front end's code that needs no React and draws no page (issue #1976): the HTTP layer and how
// a failure becomes an error with its status, the auth calls, fetching a widget group's copy, and trace ids. `webapp` and
// `embed` both build from it, so the browser has one way to talk to the backend, not two drifting apart.
//
// **The boundary is "no React, no antd, and no page".** Anything here must run in a page KDR does not draw, such as a
// site using `embed.js`. Its package stays `com.dynamicruntime.webapp`, so nothing that moved here needed a new import.
plugins {
    id("kdr.kotlin-multiplatform-conventions")
}

kotlin {
    js {
        // A library for the browser bundles that build from it, `webapp` and `embed`.
        browser()
        // For `jsNodeTest`: the pure-logic tests of what moved here run under Node, as `webapp`'s do (issue #161).
        nodejs()
    }

    sourceSets {
        getByName("jsMain") {
            dependencies {
                // `api`: the kernel's types (`Parsed`, the JSON maps) and coroutines are in this module's own API.
                api(project(":base:kernel"))
                // The version is the one `webapp` resolves through its kotlin-wrappers BOM.
                api("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.11.0")
            }
        }
        getByName("jsTest") {
            dependencies {
                implementation(kotlin("test"))
            }
        }
    }
}

// Its tests are pure logic and run under Node, so `check` never needs a headless Chrome (as in `webapp`).
tasks.named("jsBrowserTest") { enabled = false }
