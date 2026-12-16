package com.dynamicruntime.kdn

import com.dynamicruntime.common.context.ENV
import com.dynamicruntime.common.context.KdrCxt
import com.dynamicruntime.common.context.ReadScope
import com.dynamicruntime.common.endpoint.EP
import com.dynamicruntime.common.exception.EXC
import com.dynamicruntime.common.gedra.ClientAudience
import com.dynamicruntime.common.gedra.ClientDef
import com.dynamicruntime.common.gedra.ClientUsageType
import com.dynamicruntime.common.gedra.GDF
import com.dynamicruntime.common.gedra.GE
import com.dynamicruntime.common.gedra.GED
import com.dynamicruntime.common.gedra.GEP
import com.dynamicruntime.common.gedra.GIF
import com.dynamicruntime.common.gedra.GPF
import com.dynamicruntime.common.gedra.GedraConfigReload
import com.dynamicruntime.common.gedra.GedraConfigService
import com.dynamicruntime.common.gedra.GedraDataService
import com.dynamicruntime.common.gedra.GedraDataType
import com.dynamicruntime.common.gedra.GedraEditAction
import com.dynamicruntime.common.gedra.UNQ
import com.dynamicruntime.common.gedra.UniqueClaims
import com.dynamicruntime.common.gedra.gedraConfig
import com.dynamicruntime.common.naming.clientNamespace
import com.dynamicruntime.common.schema.SCT
import com.dynamicruntime.common.user.TestUser
import com.dynamicruntime.common.util.toJsonMapOrEmpty
import com.dynamicruntime.common.util.toJsonStr
import com.dynamicruntime.common.util.toOptStr
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain

/**
 * A uniqueness key over several fields (issue #2128): the values of several of a trait's fields together, held as a unique
 * field is, in the same claims, on a create, an edit, and an import; asked about as a form is filled in; and filled in for
 * forms made before the key. Over the shared instance, a client per scenario.
 */
class UniqueTogetherTest : StringSpec({
    val cxt = TestInstances.default("unique2128")
    fun asClient(client: String): KdrCxt = cxt.mkSubContext("uniqueKey", client).also { it.userId = 21280L }

    /** Writes and loads [client]'s configuration: an entry keyed by its title, kind, and year, and picks by genres and kind. */
    fun setKey(client: String, keyed: Boolean) {
        val config = gedraConfig(cxt, "main", clientNamespace(client), client) {
            defineClient(
                ClientDef(
                    clientId = client, name = client, usageType = ClientUsageType.dev, audience = ClientAudience.internal,
                    enabledEnvironments = setOf(ENV.unit, ENV.local),
                ),
            )
            trait("EntryEntry", "entry", setOf(GedraDataType.formDoc), "A title watched for.") {
                property("title", "Its title.")
                property("kind", "Movie or series.") { option("movie"); option("series") }
                property("year", "Its year.") { type = SCT.integer }
                property("note", "A note.")
                if (keyed) uniqueTogether("title", "kind", "year")
            }
            trait("PicksEntry", "picks", setOf(GedraDataType.formDoc), "Genres liked.") {
                property("genres", "Genres.") { type = SCT.array; items { type = SCT.string } }
                property("kind", "Movie or series.") { option("movie"); option("series") }
                if (keyed) uniqueTogether("genres", "kind")
            }
        }
        GedraConfigService.get(cxt).writeConfig(asClient(client), config)
        GedraConfigReload.reloadClient(cxt, client)
    }

    fun owner(client: String, name: String = "owner"): TestUser = TestUser.create(cxt, "$name@$client.test", userClient = client)
    fun entry(title: String?, kind: String? = "series", year: Int? = 2026, note: String? = null) = mapOf(
        GE.traitId to "entry",
        GE.data to buildMap { title?.let { put("title", it) }; kind?.let { put("kind", it) }; year?.let { put("year", it) }; note?.let { put("note", it) } },
    )
    fun picks(vararg genres: String) = mapOf(GE.traitId to "picks", GE.data to mapOf("genres" to genres.toList(), "kind" to "movie"))
    fun TestUser.make(vararg entries: Map<String, Any?>): String =
        postItem(GEP.formDocCreate, mapOf(GDF.entries to entries.toList()))[GDF.gedraId].toOptStr()!!
    fun TestUser.refused(vararg entries: Map<String, Any?>) =
        expectError(EXC.badInput, GEP.formDocCreate, mapOf(GDF.entries to entries.toList()))
    fun formsOf(user: TestUser, client: String) = GedraDataService.get(cxt).listGedras(
        cxt, GedraDataType.formDoc, ReadScope.ofClient(client), Int.MAX_VALUE, rowFilter = { it.userId == user.userId },
    ).rows.size

    "one owner's forms cannot share a key's values together, whatever their case or punctuation; any one may differ" {
        val client = "unq2128a"
        setKey(client, true)
        val mine = owner(client)
        val held = mine.make(entry("The Paper Lighthouse"))
        val refusal = mine.refused(entry("the paper-lighthouse "))
        refusal[EP.errorMessage].toString() shouldContain
            "The values 'the paper-lighthouse · series · 2026' are already used together by another of your forms, as " +
            "'The Paper Lighthouse · series · 2026'. Change one of them."
        // Shown under the key's first field, naming the form that holds it.
        refusal[EP.extraData].toJsonMapOrEmpty().let {
            it[UNQ.field] shouldBe "title"
            it[GDF.gedraId] shouldBe held
        }
        mine.make(entry("The Paper Lighthouse", year = 2025))
        mine.make(entry("The Paper Lighthouse", kind = "movie"))
        // No year is a value of its own.
        mine.make(entry("The Paper Lighthouse", year = null))
        // A field outside the key makes no difference.
        mine.refused(entry("The Paper Lighthouse", note = "Again"))
        // Another owner's forms are theirs.
        owner(client, "other").make(entry("The Paper Lighthouse"))
        // A list is compared as a set.
        mine.make(picks("scifi", "drama"))
        mine.refused(picks("Drama", "scifi", "drama"))[EP.errorMessage].toString() shouldContain "already used together"
        mine.make(picks("scifi"))
    }

    "an edit that would make a form share another's key is refused, and one that keeps its own is not" {
        val client = "unq2128b"
        setKey(client, true)
        val mine = owner(client)
        mine.make(entry("Harbor Street"))
        val second = mine.make(entry("Harbor Street", year = 2023))
        fun edit(data: Map<String, Any?>) = mapOf(
            GPF.targets to mapOf(
                GedraDataType.formDoc.name to listOf(
                    mapOf(
                        GDF.gedraId to second,
                        GPF.edits to listOf(mapOf(GED.action to GedraEditAction.addOrMerge.name, GE.traitId to "entry", GE.data to data)),
                    ),
                ),
            ),
        )
        mine.expectError(EXC.badInput, GEP.patch, edit(mapOf("year" to 2026)))[EP.errorMessage].toString() shouldContain
            "already used together"
        mine.postItems(GEP.patch, edit(mapOf("note" to "Season two")))
        mine.postItems(GEP.patch, edit(mapOf("year" to 2024)))
    }

    "an import whose documents clash, with each other or with a stored form, stores none of them" {
        val client = "unq2128c"
        setKey(client, true)
        val mine = owner(client)
        mine.make(entry("Copper Road"))
        fun import(vararg docs: Map<String, Any?>) =
            mine.expectError(EXC.badInput, GEP.formDocImport, mapOf(GIF.data to mapOf(EP.items to docs.toList())))[EP.errorMessage].toString()
        import(mapOf(GDF.entries to listOf(entry("Quiet Valley"))), mapOf(GDF.entries to listOf(entry("Copper Road")))) shouldContain
            "already used together"
        import(mapOf(GDF.entries to listOf(entry("Quiet Valley"))), mapOf(GDF.entries to listOf(entry("quiet valley")))) shouldContain
            "already used together"
        formsOf(mine, client) shouldBe 1
    }

    "a form asks whether a key's values are taken as one of its fields is left" {
        val client = "unq2128d"
        setKey(client, true)
        val mine = owner(client)
        val held = mine.make(entry("Orbit Garden"))
        fun ask(field: String, data: Map<String, Any?>) = mine.getData(
            GEP.uniqueCheck,
            mapOf(UNQ.traitId to "entry", UNQ.field to field, UNQ.value to data.values.joinToString(" · "), UNQ.values to data.toJsonStr(compact = true)),
        )
        ask("year", mapOf("title" to "orbit garden", "kind" to "series", "year" to 2026)).let {
            it[UNQ.taken] shouldBe true
            it[GDF.gedraId] shouldBe held
            it[UNQ.message].toString() shouldContain "already used together"
        }
        ask("year", mapOf("title" to "orbit garden", "kind" to "series", "year" to 2027))[UNQ.taken] shouldBe false
        // A field in no key is never taken.
        ask("note", mapOf("title" to "orbit garden", "kind" to "series", "year" to 2026))[UNQ.taken] shouldBe false
    }

    "a key declared over forms that already share its values keeps them, and holds from then on" {
        val client = "unq2128e"
        setKey(client, false)
        val mine = owner(client)
        mine.make(entry("Static Moon"))
        mine.make(entry("static moon"))
        setKey(client, true)
        // Both are kept, and claimed by the reload's fill; a third is refused.
        UniqueClaims.fill(cxt, client) shouldBe 0
        formsOf(mine, client) shouldBe 2
        mine.refused(entry("Static Moon"))[EP.errorMessage].toString() shouldContain "already used together"
    }
})
