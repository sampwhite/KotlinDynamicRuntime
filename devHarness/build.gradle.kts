// `devHarness` -- the development-only harnesses (issue #1986): programs that start or attach to nodes and drive them
// from outside the gate. One module, so a workspace includes one line for all of them and the distribution leaves out one
// jar. Its scope, which keeps it from becoming a drawer for anything development-only:
//
// - **It holds harnesses.** A scratch script belongs in `playground`, and a shared test helper with the tests that use it.
// - **Nothing depends on it**, but `launch`, which puts it on its runtime classpath (guarded, since a workspace's settings
//   may not include it) so the in-node fixtures load for development. Each harness is its own package.
// - **It never ships**: `launch` leaves its jar out of the deployable distribution.
//
// Its harnesses:
//
// - `multinode` (issue #872): the multi-node harness and the in-backend fixtures it drives. Its `MultiNodeTestComponent`
//   stays inert unless its configuration switches it on.
// - `trials` (issue #1859): named, repeatable runs of the configuration assistant against the real model -- a node started
//   with the assistant on, a fresh client per trial configured through prompts alone, and a report of what the assistant
//   did and where it varied from what was expected.
// - `perf` (issue #1990): the create harness, timing a form's creation on an in-process node -- serially, concurrently,
//   and as forms accumulate -- from the spans `_debug=timing` returns, into a report of where the time goes.
//
// Every harness's runs sit outside `check`, `test`, and `allTests`: they start processes, need Postgres, spend money, or take minutes.
// The module's own unit tests are in the gate as any module's are.
plugins {
    id("kdr.kotlin-conventions")
}

dependencies {
    // The harnesses talk to nodes over HTTP; the trials never link the assistant.
    implementation(project(":config"))

    // The trials' own unit test runs a trial in-process against a scripted model, so the assistant is on the test
    // classpath alone, and only when the workspace builds it.
    findProject(":assistant")?.let { testImplementation(project(it.path)) }
}

val launchProject = project(":launch")
val launchJar = launchProject.layout.buildDirectory.file("libs/launch-path.jar").get().asFile.path

// The multi-node harness: `./gradlew :devHarness:multiNode` starts three backends on a dedicated Postgres database and
// runs the scenario suites against them; `-Pattach=http://localhost:7071,http://localhost:7073` runs them against nodes
// already running instead (started by hand, say, in IntelliJ). It takes a minute or two.
tasks.register<JavaExec>("multiNode") {
    group = "verification"
    description = "Runs the multi-node test suites against backends it starts (or -Pattach=<urls>)."
    dependsOn(":launch:pathingJar")
    classpath = sourceSets.main.get().runtimeClasspath
    mainClass.set("com.dynamicruntime.multinode.MultiNodeHarnessKt")
    systemProperty("kdr.multiNode.launchJar", launchJar)
    systemProperty("kdr.multiNode.logDir", layout.buildDirectory.dir("multiNode").get().asFile.path)
    providers.gradleProperty("attach").orNull?.let { args("--attach", it) }
    providers.gradleProperty("suite").orNull?.let { args("--suite", it) }
}

/** What each trials task hands the harness: where the node's classpath is, and where runs are kept. */
fun JavaExec.trials(command: String) {
    group = "verification"
    classpath = sourceSets.main.get().runtimeClasspath
    mainClass.set("com.dynamicruntime.trials.TrialRunnerKt")
    systemProperty("kdr.trials.launchJar", launchJar)
    systemProperty("kdr.trials.runsDir", layout.buildDirectory.dir("trialRuns").get().asFile.path)
    args(command)
}

// `./gradlew :devHarness:runTrials -Ptrials=grantsBasics` starts a node on the first free port of 7076-7079, runs the
// named trials, writes the report, and leaves the node running. Not `run`: a bare `./gradlew run` reaches every project's
// task of that name, and a run of this one spends money. `-Ptrials=list` lists the trials and their variants.
tasks.register<JavaExec>("runTrials") {
    description = "Runs named configuration-assistant trials against the real model (-Ptrials=<name>,<name>; costs money)."
    dependsOn(":launch:pathingJar")
    trials("run")
    for (option in listOf("trials", "variant", "attach", "model", "effort", "budget", "provider")) {
        providers.gradleProperty(option).orNull?.let { args("--$option", it) }
    }
}

// `./gradlew :devHarness:stopTrials` lists the trial nodes still running; `-Pport=7076` or `-Pport=all` stops them.
tasks.register<JavaExec>("stopTrials") {
    description = "Lists the trial nodes still running, and stops the ones -Pport names (a port, or all)."
    trials("stop")
    providers.gradleProperty("port").orNull?.let { args("--port", it) }
}

// `./gradlew :devHarness:recheckTrials -Prun=20261119-093707` holds a saved run to the checks as they are now, from its
// transcripts and configuration (`-Prun=all` for every one). It starts nothing and costs nothing.
tasks.register<JavaExec>("recheckTrials") {
    description = "Holds saved trial runs to the checks as they are now (-Prun=<runId>, or all)."
    trials("recheck")
    providers.gradleProperty("run").orNull?.let { args("--run", it) }
}

// `./gradlew :devHarness:walkTrials -Prun=20261119-093707` uses what a run configured, as an applicant, a reviewer, and an
// administrator, on the run's node, which must be running. It costs nothing: no call reaches the model.
tasks.register<JavaExec>("walkTrials") {
    description = "Walks through what a trial run configured, on its running node (-Prun=<runId>)."
    trials("walk")
    providers.gradleProperty("run").orNull?.let { args("--run", it) }
}

// `./gradlew :devHarness:restartTrials -Prun=20261119-093707` starts a run's node again, on its port and database and from
// the run's own copy of the jars, after a reboot or anything else that stopped it.
tasks.register<JavaExec>("restartTrials") {
    description = "Starts a trial run's node again, as the run left it (-Prun=<runId>)."
    dependsOn(":launch:pathingJar")
    trials("restart")
    providers.gradleProperty("run").orNull?.let { args("--run", it) }
}

// `./gradlew :devHarness:perfCreate` times creating a form on an in-process node over in-memory H2 and writes a report to
// build/perfCreate. Options: -Pparts=serial,concurrent,growth, -Pruns=500, -Pwarmup=300, -Pthreads=1,2,4,8,16,
// -PperThread=150, -Pgrowth=1000,5000. It takes a minute or two, and a run's numbers are only comparable on one machine.
tasks.register<JavaExec>("perfCreate") {
    group = "verification"
    description = "Times creating a form, serially, concurrently, and as forms accumulate, into a report (issue #1990)."
    classpath = sourceSets.main.get().runtimeClasspath
    mainClass.set("com.dynamicruntime.perf.CreateHarnessKt")
    maxHeapSize = "3g"
    systemProperty("kdr.perf.outDir", layout.buildDirectory.dir("perfCreate").get().asFile.path)
    for (option in listOf("parts", "runs", "warmup", "threads", "perThread", "growth")) {
        providers.gradleProperty(option).orNull?.let { args("--$option", it) }
    }
}
