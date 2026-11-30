package com.dynamicruntime.kdn

import com.dynamicruntime.common.http.client.OutboundHttpService
import com.dynamicruntime.common.http.request.RequestService
import com.dynamicruntime.common.job.JobService
import com.dynamicruntime.common.mail.MailService
import com.dynamicruntime.common.sql.SqlTopicService
import com.dynamicruntime.common.startup.InstanceRegistry
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe

/**
 * The order a node's services shut down in (issue #1921): the reverse of the order they were initialized in, so each
 * closes before what it was built on. Read off a booted instance, since the order is the components' declarations.
 */
class ShutdownOrderTest : StringSpec({
    val cxt = TestInstances.default("shutdownOrder1921")

    "the jobs and the requests stop before the mail and the outbound clients, and the database closes last" {
        val names = InstanceRegistry.shutdownOrder().single { it.first === cxt.instanceConfig }.second.map { it.serviceName }
        val order = listOf(
            JobService.serviceName, MailService.serviceName, RequestService.serviceName, OutboundHttpService.serviceName,
            SqlTopicService.serviceName,
        )
        order.map { names.indexOf(it) }.zipWithNext().all { (a, b) -> a in 0..<b } shouldBe true
    }
})
