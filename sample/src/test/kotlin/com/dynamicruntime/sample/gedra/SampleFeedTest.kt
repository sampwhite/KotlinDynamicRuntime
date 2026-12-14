package com.dynamicruntime.sample.gedra

import com.dynamicruntime.common.page.FEED
import com.dynamicruntime.common.user.TestUser
import com.dynamicruntime.sample.SampleTestInstances
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe

/** Acme's planned visits (issue #2093): the sample's page feed, which is acme's alone. */
class SampleFeedTest : StringSpec({
    val cxt = SampleTestInstances.default("sampleFeed")
    val source = mapOf(FEED.source to SF.plannedVisits)

    "acme's people see its planned visits, and another client's see none" {
        val acme = TestUser.create(cxt, "visits@feed2093.test", userClient = SC.acme)
        acme.getItems(FEED.path, source).map { it[FEED.title] } shouldBe listOf("North Yard", "River Plant", "Hill Depot")
        TestUser.create(cxt, "visits@feed2093.test", userClient = SC.globex).getItems(FEED.path, source).shouldBeEmpty()
    }
})
