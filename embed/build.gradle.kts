// `embed` -- KDR's kernel as a script for websites built on their own stack (issue #1975): `embed.js`, which a site
// loads with a script tag to use KDR's forms in its own markup. A Kotlin/JS browser executable over `base:kernel`, built
// as `webapp` is but without React or antd, since a site that is not ours brings its own look.
//
// **Its size is held to a budget** (`embedSizeCheck`, part of `check`), so the script cannot grow unnoticed: a change that
// adds weight fails the build until it raises the budget on purpose. Design: `Actions/kdr-design/thoughts-kdr-as-js-lib.md`.
import java.io.ByteArrayOutputStream
import java.util.zip.GZIPOutputStream

plugins {
    id("kdr.kotlin-multiplatform-conventions")
}

kotlin {
    js {
        browser {
            commonWebpackConfig {
                outputFileName = "embed.js"
            }
        }
        // For `jsNodeTest`: the embed's pure steps are tested under Node, as the webapp's are (issue #161).
        nodejs()
        binaries.executable()
    }

    sourceSets {
        getByName("jsMain") {
            dependencies {
                implementation(project(":base:kernel"))
                // The webapp's HTTP layer, which the embed will share, is suspend-based. The version is the one `webapp`
                // resolves through its kotlin-wrappers BOM, so the two scripts run the same release.
                implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.11.0")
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

/**
 * The most the production `embed.js` may weigh, gzipped, in bytes (issue #1975). Measured at 116 KB gzipped (365 KB
 * minified) when the budget was set, with only parsing, validation, and one suspending fetch reached; the headroom is for
 * the embed's first features (issue #1977). The target is under 1 MB gzipped, so this is a point to look, not a limit
 * on what the embed may become. Raise it on purpose, with the reason, when a change adds weight.
 */
val embedGzipBudget = 256L * 1024

val embedSizeCheck = tasks.register("embedSizeCheck") {
    description = "Fails when the production embed.js, gzipped, is over its budget."
    group = "verification"
    val bundle = layout.buildDirectory.file("dist/js/productionExecutable/embed.js")
    dependsOn("jsBrowserDistribution")
    inputs.file(bundle)
    doLast {
        val bytes = bundle.get().asFile.readBytes()
        val gzipped = ByteArrayOutputStream().also { out -> GZIPOutputStream(out).use { it.write(bytes) } }.size().toLong()
        val kb = { n: Long -> "${n / 1024} KB" }
        logger.lifecycle("embed.js: ${kb(bytes.size.toLong())} minified, ${kb(gzipped)} gzipped (budget ${kb(embedGzipBudget)}).")
        if (gzipped > embedGzipBudget) {
            throw GradleException(
                "embed.js is ${kb(gzipped)} gzipped, over its budget of ${kb(embedGzipBudget)}. If the weight is wanted, " +
                    "raise embedGzipBudget in embed/build.gradle.kts and say why.",
            )
        }
    }
}

tasks.named("check") {
    dependsOn(embedSizeCheck)
}
