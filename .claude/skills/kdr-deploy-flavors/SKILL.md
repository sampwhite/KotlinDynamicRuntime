---
name: kdr-deploy-flavors
description: Give a KotlinDynamicRuntime deployment a named variant with deployment flavors (KDR_DEPLOY_FLAVORS) — declaring a flavor on a component (FlavorDef), contributing to one with the `flavor(name) { set(...); default(...) }` DSL, how and when flavors resolve, the precedence of a flavor's values against the deployment's own settings, the boot refusals, and the operator view. Use when a deployment needs a variant (a reference instance, a dedicated deploy), when adding a switch a flavor should set, or when booting a test with a flavor.
---

# Deployment flavors (`common/flavor`)

A **deployment flavor** is a named package of configuration changes a deployment chooses with
`KDR_DEPLOY_FLAVORS` -- a comma-separated list, such as `reference`. Issues #1217-#1221 build it up; the design
is in `kdr-design/thoughts-on-flavors.md` (private `sampwhite/Actions`).

**The rule everything else follows: a flavor sets values, and code reads the values.** Nothing tests a flavor
except the engine. A component that should behave differently under a flavor reads a config key or an
environment variable, the same way it reads any other, and the flavor sets that key or variable. So each switch
also works alone, a test sets one without the rest of the package, and the operator view can say where a value
came from. It is also what keeps flavors from interacting: a flavor is a list of changes with no logic in it.

## Declaring and contributing

**`reference`** (`FLV.reference`, issue #1221) is core's, for a public reference deployment, and the fullest example:
core rewords the home page, fills the sign-in page's `login.intro`, and offers joining a demo client from
`public` (`publicJoinOffered`), provisioning `designdemo` at boot so there is one to join (issue #1248); the sample
defaults `KDR_LOAD_SAMPLE` and fills `publicHome.demosNote`; kdn sets `confDemoProvisionAtBoot` (its `ConfDemoBootService` then
provisions the conference demo as the node starts), fills the demo's **workflow help**, and names dynamicruntime.org's
privacy policy and terms (`HCFG.privacyPolicyDoc`, `HCFG.termsOfServiceDoc`, issue #1711), the documents it then
declares. Copy slots exist for this, each empty as shipped so nothing shows until something fills it: the public home
page's `publicHome.demosNote` and `walkThrough`, `login.intro` above the sign-in form, and the help line under a workflow
page's title -- the backend file `workflowHelp`, namespace the client, key the workflow id (`WVF.helpFile`), whose base a
component ships with an empty key per workflow so the overlay check holds an overlay to real workflows. A word on the
home page itself goes in by overlaying its document, `page.home` (issue #1795).

The sample component's **`samples`** (`SampleComponent.samplesFlavor`): it defaults
`KDR_LOAD_SAMPLE` and points the home page at the sample clients through `sampleSamples_omnibus.md`. To try a
deployment's own copy, boot with `KDR_DEPLOY_FLAVORS=samples` and a `flavor-overlays/samples.md` in the
workspace (`# !home`, `# @home`, `# +intro ...`).

One component **owns** a flavor and declares it; any component may **contribute** values to it:

```kotlin
class ReferenceComponent : ComponentDefinition {
    override fun flavorDefs(cxt: KdrCxt) = listOf(FlavorDef("reference", "A public reference deployment."))

    override fun flavors(cxt: KdrCxt) = listOf(
        flavor("reference") {
            set("confDemoDocLinks", true)        // an instance-config key
            default(sampleLoadEnvVar, "true")    // an EXISTING environment variable
            add("envGateAllowList", "GET /auth/ui/config") // an entry in a list-valued key
            omnibusOverlay("kdrReference")       // md-fragments/kdrReference_omnibus.md
        },
    )
}
```

- **`set(key, value)`** sets an instance-config key. This is how a **new** switch is made: never add an
  environment variable for a flavor to set, since keeping their number down is what flavors are for.
- **`default(def, value)`** defaults an environment variable that **already exists**, for a setting configured
  through one today. Name it by its `EnvVarDef`, as every read does.
- **`add(key, values...)`** adds entries to a **list-valued** instance-config key (issue #1866), such as the env gate's
  allow list. Unlike `set`, any number of components may add to one key, for a flavor they own or not: the active
  flavors' entries go into one list, in flavor order and then component order, each entry once. So each component
  adds what it brings -- the endpoints it serves to a public site, say -- without one of them having to own the
  whole list. A key is either added to or set, never both.
- Set an existing setting through its environment variable, never through a config key that falls back to it:
  the key would beat a variable the deployment set on purpose.
- **`omnibusOverlay(id)`** overlays the fragment files an omnibus file names (issue #1219), and
  **`fragments { ... }`** any other overlay layers (a `fragmentInline`, say). Copy is what a flavor changes most.
  The layers are made only for an **active** flavor, so an inactive flavor's files are never read, and only for a
  component that loaded. Each must be an overlay for every client. The `fragments` block runs as the layers are made, once
  every setting is in place, so it may return none where a claim would not be true: the assistant's module says that an
  AI sets up what a visitor describes only where the deployment offers that (issue #2151).

## Where a flavor's copy ranks

A flavor's fragment overlays rank **above the components' own overlays and below every client layer** (inherited,
code, and configured): a deployment varies what components ship, and a client that reworded its copy keeps its
wording. Among flavors, the later in `KDR_DEPLOY_FLAVORS` wins; within one, component order. The rule is
`overlayPrecedence` plus each layer's `flavorRank`, not the order layers happened to register in.

**A deployment's own copy** goes in the **flavor directory** (issue #1220): `KDR_FLAVOR_DIR`, by default
`flavor-overlays/` under the workspace (a relative path resolves there; on a server, point it anywhere, such as
`/etc/kdr/flavor-overlays`). It holds one `<flavor>.md` per flavor, in the omnibus format, ranked just above every
component's layers for that flavor -- so below a later flavor's -- key by key: it names only what the deployment
changes, and its name matches no component's file. A missing directory or file is normal. The startup log names
each file read; one that will not parse is left out and judged as a fragment fault (refused outside production,
reported in it). In ranks, that is two steps per flavor (`flavorLayerRank`): the components', then the deployment's.

`FlavorsTest` (sample module) boots once with each declared flavor on its own, so a flavor overlay naming
a key its base dropped fails the build. It enumerates the declarations: a new flavor is covered with no change.

## When and in what order

Flavors resolve **once**, in `InstanceRegistry.getOrCreateInstanceConfig`: after the deployment's own
configuration is in place, and before the derived config, the node's profile, and every component's
`presence`/`isLoaded`. So a flavor's value may decide what loads. Every component is asked for its
declarations and contributions, loaded or not. Answer from nothing that is not yet in place.

Precedence:

- **A config key** a flavor sets goes in only where it is not already set. The deployment's explicit
  configuration (its `AppConfigApplier`, or a test's boot overlay) wins, then the flavor, then a component's
  `applyInstanceConfig` defaults (which read before writing), then the reader's built-in default.
- **An environment variable** a flavor defaults sits in a **flavor layer** below everything:
  instance-config entries (the workspace defaults file among them), then the process environment, then the
  flavor (`EVSRC.flavor`), then the variable's documented default. It is a layer and not a config entry because a
  config entry beats the process environment.
- **Between flavors**, the later in `KDR_DEPLOY_FLAVORS` wins. Within one flavor two contributions may not set
  the same value at all.
- **A list-valued key** that flavors `add` to gets every active flavor's entries, combined; the deployment's own
  configuration, when it sets the key, replaces the whole list, and every added entry is reported as overridden.

## Refusals

The boot is refused for:
- a name in `KDR_DEPLOY_FLAVORS` that no component declares (`none` alone means no flavors; beside others it is
  refused, as is a name listed twice);
- a flavor declared twice;
- a contribution to an undeclared flavor;
- two contributions to one flavor setting the same key or variable;
- a key that is both set and added to, by one contribution or two, in any flavor;
- a default for an `EnvVarDef` marked `bootstrap` -- one read before flavors resolve (`KDR_ENV`,
  `KDR_WORKSPACE_DIR`, `KDR_DEFAULTS_FILE`, `KDR_CUSTOM_CONFIG`, the log levels, `KDR_DEPLOY_FLAVORS` itself).
  Mark any new variable read at pre-boot the same way.

All but the first are checked over every contribution, active or not, so a mistake in a flavor this node is not
running still fails.

## Seeing what a flavor did

- The startup log names the active flavors.
- `GET /operator/flavors` lists the declared flavors, the active ones, and each value an active flavor set, with
  whether it took effect and, if not, what decided instead. An entry `add` contributed is a row of its own, marked
  `added`, naming the component that added it.
- `/operator/env/reference` shows a variable a flavor defaulted as coming from a deployment flavor.
- In code, `DeployFlavors.get(cxt)` is the same report. It is for diagnostics: code reads values, not flavors.

## In a test

Name the flavors in the boot overlay, as any variable:

```kotlin
val cxt = Startup.mkTestBootCxt(
    "myFlavorTest", "myFlavorTest", mapOf(FLV.deployFlavorsEnvVar.name to "reference"),
    additionalComponents = listOf(ReferenceComponent()),
)
```

Test the change a flavor makes through the value it sets, not through the flavor. `DeployFlavorsTest` (resolution,
called directly on a hand-built config) and `DeployFlavorsBootTest` (a value deciding what loads) cover the engine.
