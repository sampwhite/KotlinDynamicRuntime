package com.dynamicruntime.common.sql

import com.dynamicruntime.common.context.ENV
import com.dynamicruntime.common.context.KdrCxt
import com.dynamicruntime.common.context.KdrInstanceConfig
import com.dynamicruntime.common.context.KdrSchemaStore
import com.dynamicruntime.common.schema.SCT
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Several creators setting up the same tables in one database at once: each its own topic service over its own database
 * object, as concurrent specs sharing an in-memory database are. Each reads the database's catalog and then creates
 * what is missing, so without the process's one-creator-at-a-time lock, another could create the table or an index in
 * between, and H2 also fails outright when two sessions change its catalog together. Every creator must succeed.
 *
 * Creators in separate processes, nodes booting together against one fresh Postgres database, are met instead by a
 * second look at the catalog after a failed change. That was checked by hand against the multi-node harness's
 * database: six creators over 20 rounds, with the lock bypassed, failed 98 times before the change and never after.
 */
@Suppress("BlockingMethodInNonBlockingContext")
class SqlTableCreateRaceTest : StringSpec({
    "creators racing to set up the same tables all succeed" {
        val creators = 6
        val rounds = 20
        val tables = tableModule(cxt = KdrCxt.mkSimpleCxt("def"), namespace = "raceNs", topic = "raceWarm") {
            table("RaceWarm", "Opens each creator's connection before the race.") {
                column("warmKey", "Key of the row.")
                primaryKey("warmKey")
            }
        } + (1..rounds).flatMap { round ->
            tableModule(cxt = KdrCxt.mkSimpleCxt("def"), namespace = "raceNs", topic = "race$round") {
                table("RaceState$round", "A table every creator sets up at once.") {
                    column("stateKey", "Key of the row.")
                    column("counter", "A counter value.") { type = SCT.integer }
                    primaryKey("stateKey")
                    index("counter")
                    forClient()
                    withTransactions()
                }
            }
        }
        // One instance name, so one in-memory database; a config and a service apiece, so none of them knows what the
        // others have done but by asking the database. Each service is shut down at the end, closing its connections.
        val creatorsSetUp = ArrayList<Pair<KdrCxt, SqlTopicService>>()
        val pool = Executors.newFixedThreadPool(creators)
        try {
            for (i in 1..creators) {
                val cxt = KdrCxt.mkSimpleCxt("tableRace$i", KdrInstanceConfig("tableRace", ENV.unit, ENV.liveSource))
                cxt.instanceConfig.put(KdrSchemaStore.key, KdrSchemaStore(tables = tables.associateBy { t -> t.tableName }))
                val service = SqlTopicService()
                creatorsSetUp.add(cxt to service)
                cxt.instanceConfig.put(SqlTopicService.serviceName, service)
                service.checkInit(cxt)
                SqlTopicService.mkSqlCxt(cxt, "raceWarm")
            }
            val failures = (1..rounds).flatMap { round ->
                val barrier = CyclicBarrier(creators)
                creatorsSetUp.map { (cxt, _) ->
                    pool.submit<String?> {
                        barrier.await(10, TimeUnit.SECONDS)
                        runCatching { SqlTopicService.mkSqlCxt(cxt, "race$round") }
                            .exceptionOrNull()?.let { "round $round: $it <- ${it.cause}" }
                    }
                }.mapNotNull { it.get(30, TimeUnit.SECONDS) }
            }
            failures shouldBe emptyList()
        } finally {
            pool.shutdownNow()
            for ((cxt, service) in creatorsSetUp) service.onShutdown(cxt)
        }
    }
})
