package com.dynamicruntime.common.job

import com.dynamicruntime.common.context.ENVGRP
import com.dynamicruntime.common.context.EnvVarDef
import com.dynamicruntime.common.context.KdrCxt
import com.dynamicruntime.common.exception.EXC
import com.dynamicruntime.common.exception.KdrException
import com.dynamicruntime.common.gedra.ClientService
import com.dynamicruntime.common.startup.SchemaService
import com.dynamicruntime.common.startup.ServiceInitializer
import com.dynamicruntime.common.util.fmt
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration
import kotlin.time.Instant

/**
 * Runs this node's batch jobs (issue #869): the registry of job types, the node's job pool, and the launches in
 * progress. Launching goes through [launch]; what a launch does is [JobRun]'s, and who may work on what is
 * [JobStatusRows]'.
 *
 * **The pool and the drivers are this node's first background threads**, created on the first pooled launch and
 * not before, so a node that never runs a job starts none. They are daemon threads, and the node's shutdown
 * stops the scheduler ([onStopServing]) and then the runs ([onShutdown]): each run in progress is asked to stop and,
 * given a few seconds, lets its rows go, so another node can take the work up at once instead of waiting out the
 * lease -- before the database closes (issue #1921).
 */
class JobService : ServiceInitializer {
    override val serviceName: String = JobService.serviceName

    private var defs: Map<String, JobDef> = emptyMap()

    /** The pool's size, settled at boot so the node's configuration is read -- and reported -- up front. */
    private var poolSize: Int = 1
    private val runs = ConcurrentHashMap<String, Pair<JobRun, Thread?>>()

    @Volatile
    private var poolOrNull: ExecutorService? = null

    /** The scheduler's timer, when this node runs one (issue #870). */
    @Volatile
    private var scheduler: ScheduledExecutorService? = null

    /** Whether this node's scheduler is running: started by a serving node's boot, never by a script's (issue #1289). */
    val isSchedulerRunning: Boolean get() = scheduler != null
    private val poolLock = Any()

    override fun checkInit(cxt: KdrCxt) {
        poolSize = cxt.getEnvVar(poolThreadsVar)?.toIntOrNull()?.takeIf { it > 0 }
            ?: Runtime.getRuntime().availableProcessors()
        val registered = SchemaService.get(cxt).jobDefs()
        val dupes = registered.groupBy { it.jobType }.filterValues { it.size > 1 }.keys
        if (dupes.isNotEmpty()) {
            throw KdrException("Job types registered more than once: ${dupes.sorted().joinToString(", ")}.")
        }
        defs = registered.associateBy { it.jobType }
        JobConfig.check(cxt, defs.values)
    }

    /**
     * Starts the scheduler (issue #870) when this node runs one and some job has a schedule: a single daemon
     * thread that ticks every [JobConfig.tickInterval]. A node with no scheduled jobs starts no thread.
     */
    override fun checkReady(cxt: KdrCxt) {
        if (!JobConfig.schedulerEnabled(cxt) || defs.values.none { it.schedule != null }) return
        val interval = JobConfig.tickInterval(cxt).inWholeMilliseconds
        val tickCxt = KdrCxt.mkSimpleCxt("jobScheduler", cxt.instanceConfig)
        val timer = Executors.newSingleThreadScheduledExecutor { r ->
            Thread(r, "kdr-job-scheduler").also { it.isDaemon = true }
        }
        timer.scheduleWithFixedDelay({
            // A tick that fails is logged and the next one tries again; the scheduler thread must outlive any
            // one tick's trouble.
            try {
                scheduledTick(tickCxt)
            } catch (e: Exception) {
                LogJob.error(tickCxt, e) { "A job scheduler tick failed." }
            }
        }, interval, interval, TimeUnit.MILLISECONDS)
        scheduler = timer
        LogJob.info(cxt) { "Job scheduler started, ticking every ${interval}ms." }
    }

    /**
     * One look for scheduled work (issue #870): what the timer does each tick, and what a test calls directly with
     * a hand-driven clock. Takes the scheduled jobs in type order and launches the first whose slot's window is
     * open and whose slot is neither complete nor held live elsewhere -- **one at a time**: a node runs at most
     * one scheduled job, and scheduled jobs follow each other, so a tick with one running launches nothing.
     *
     * A launch takes the slot's name, so a node joining a slot another left unfinished adopts its work through
     * the launch row, and a run stops when its window closes. [mode] is [JobRunMode.async] from the timer; a
     * test passes [JobRunMode.pooledOnCaller] to have the run finish within the tick.
     */
    fun scheduledTick(cxt: KdrCxt, mode: JobRunMode = JobRunMode.async): List<JobTick> {
        if (runs.values.any { it.first.launch.kind == JobLaunchKind.scheduled }) {
            return listOf(JobTick(null, null, JobTickAction.nodeBusy))
        }
        val out = mutableListOf<JobTick>()
        for (def in defs.values.sortedBy { it.jobType }) {
            val schedule = def.schedule ?: continue
            val now = Instant.fromEpochMilliseconds(cxt.instanceNow().toEpochMilliseconds())
            val slot = schedule.openSlot(now)
            if (slot == null) {
                out.add(JobTick(def.jobType, null, JobTickAction.notInWindow))
                continue
            }
            val name = schedule.launchName(slot)
            val row = JobStatusRows.readLaunch(cxt, def.jobType, JobLaunchKind.scheduled)
            if (row != null && row.launchName == name && row.runStatus == JobRunStatus.complete) {
                out.add(JobTick(def.jobType, name, JobTickAction.complete))
                continue
            }
            if (row != null && row.isLive(now, def.profile.resolve(cxt).leaseTimeout)) {
                out.add(JobTick(def.jobType, name, JobTickAction.heldLive))
                continue
            }
            val result = launch(cxt, def.jobType, name, JobLaunchKind.scheduled, mode, deadline = slot + schedule.window)
            out.add(JobTick(def.jobType, name, JobTickAction.launched, result))
            if (result.outcome != JobLaunchOutcome.lockedOut && result.outcome != JobLaunchOutcome.alreadyComplete) break
        }
        return out
    }

    /** The registered job types, by type. */
    fun defs(): Collection<JobDef> = defs.values

    /** The job type [jobType], refusing one nobody registered. */
    fun def(jobType: String): JobDef =
        defs[jobType] ?: throw KdrException("No job type '$jobType' is registered.", code = EXC.notFound)

    /**
     * Launches [jobType] as [kind] under [name] (issue #869), on [clients] -- or every client this node carries
     * -- and runs it in [mode]. A synchronous launch is admitted only for a job that can count its tasks, and
     * only while the count is within its profile's cap; it is refused (400) otherwise, before anything is
     * claimed. A launch whose row another holds live answers [JobLaunchOutcome.lockedOut], and one whose named
     * work is already complete answers [JobLaunchOutcome.alreadyComplete]; neither runs anything. A
     * [JobLaunchKind.client] launch names exactly one client in [clients], which its launch row is kept for.
     */
    fun launch(
        cxt: KdrCxt,
        jobType: String,
        name: String,
        kind: JobLaunchKind = JobLaunchKind.endpoint,
        mode: JobRunMode = JobRunMode.async,
        clients: List<String>? = null,
        workAreas: List<String> = emptyList(),
        redoWindow: Duration? = null,
        dryRun: Boolean = false,
        trace: JobTraceLevel? = null,
        /** For a scheduled launch, when its slot's window closes (issue #870). */
        deadline: Instant? = null,
        /**
         * For a synchronous launch, its task count when the caller has already counted it (issue #1412): held to the
         * cap as it stands, rather than counted again.
         */
        countedTasks: Long? = null,
    ): JobLaunchResult {
        val def = def(jobType)
        val profile = def.profile.resolve(cxt)
        val runClients = resolveClients(cxt, clients)
        val launchClient = if (kind == JobLaunchKind.client) {
            runClients.singleOrNull() ?: throw KdrException.mkInput("A client launch of '$jobType' names exactly one client.")
        } else {
            null
        }
        val params = linkedMapOf(
            JOBP.clients to clients, JOBP.workAreas to workAreas, JOBP.redoWindowHours to redoWindow?.let { it.inWholeMilliseconds / 3_600_000.0 },
            JOBP.mode to mode.name, JOBP.launchedBy to cxt.userProfile.userId, JOBP.trace to trace?.name,
        )
        val launch = JobLaunch(jobType, kind, name, params, dryRun, redoWindow, launchClient)
        // The job works as the system user, on a context of its own: not the launching request's, which ends
        // with the request, nor its caller's identity, which is recorded above rather than acted as.
        val jobCxt = KdrCxt.mkSimpleCxt("job", cxt.instanceConfig)
        val counted = if (mode == JobRunMode.sync) admitSync(jobCxt, def, profile, launch, workAreas, runClients, countedTasks) else null
        val tracer = JobTracer(jobCxt, profile.traceLevel(cxt, trace), launch, profile.traceMaxEntries, profile.traceKeepLaunches)
        val lease = when (val claim = JobStatusRows.claimLaunch(jobCxt, launch, profile.leaseTimeout)) {
            is JobClaim.LockedOut -> {
                // The last heartbeat says whether to wait: a live holder's is recent, one about to lapse is not.
                val reason = "Launch '${claim.launchName}' holds it" + (claim.holder?.let { " on $it" } ?: "") +
                    (claim.heartbeatAt?.let { ", last heartbeat at ${it.fmt()}" } ?: "") + "."
                tracer.record(JobTraceEvent.launchLockedOut, message = reason)
                tracer.flush(final = true)
                return JobLaunchResult(JobLaunchOutcome.lockedOut, reason)
            }
            is JobClaim.AlreadyComplete -> {
                tracer.record(JobTraceEvent.launchAlreadyComplete, data = claim.counts.toJsonMap())
                tracer.flush(final = true)
                return JobLaunchResult(JobLaunchOutcome.alreadyComplete, counts = claim.counts)
            }
            is JobClaim.Claimed -> claim.lease
        }
        tracer.leaseId = lease.leaseId
        tracer.record(
            JobTraceEvent.launchClaimed,
            data = linkedMapOf(JOB.adopted to lease.adopted, JOB.generationId to lease.generationId, JOB.traceLevel to tracer.level.name),
        )
        val run = JobRun(def, profile, launch, runClients, workAreas, mode, jobCxt, ::pool, counted, tracer, deadline)
        val key = runKey(jobType, kind, launchClient, dryRun)
        if (mode != JobRunMode.async) {
            runs[key] = run to null
            try {
                return run.execute(lease)
            } finally {
                runs.remove(key)
            }
        }
        val driver = Thread.ofPlatform().daemon().name("kdr-job-$jobType").unstarted {
            try {
                run.execute(lease)
            } finally {
                runs.remove(key)
            }
        }
        runs[key] = run to driver
        driver.start()
        return JobLaunchResult(JobLaunchOutcome.started)
    }

    /**
     * Asks the launch of [jobType] as [kind] -- for [client], a client launch -- to abort. Recorded on its row, so
     * the holder's next heartbeat picks it up whichever node it runs on; a run on this node is also told at once.
     * Answers whether there was an active launch to ask.
     */
    fun abort(
        cxt: KdrCxt,
        jobType: String,
        kind: JobLaunchKind = JobLaunchKind.endpoint,
        dryRun: Boolean = false,
        client: String? = null,
    ): Boolean {
        def(jobType)
        runs[runKey(jobType, kind, client, dryRun)]?.first?.stop("Abort requested.")
        return JobStatusRows.requestAbort(cxt, jobType, kind, dryRun, client)
    }

    /** Stops the scheduler, so a node being stopped launches nothing more (issue #1921). */
    override fun onStopServing(cxt: KdrCxt) {
        scheduler?.shutdownNow()
    }

    /**
     * Stops every run on this node and lets its rows go, giving each up to five seconds, so another node adopts its
     * work at once (issue #872). Before the database closes, which is initialized before this service (issue #1921).
     */
    override fun onShutdown(cxt: KdrCxt) {
        scheduler?.shutdownNow()
        val active = runs.values.toList()
        active.forEach { it.first.shutDown() }
        active.mapNotNull { it.second }.forEach { runCatching { it.join(shutdownGraceMs) } }
        poolOrNull?.shutdownNow()
    }

    private fun resolveClients(cxt: KdrCxt, clients: List<String>?): List<String> {
        val service = ClientService.get(cxt)
        if (clients == null) return service.clients.keys.filter { service.isPresent(it) }.sorted()
        val unknown = clients.filterNot { service.isPresent(it) }
        if (unknown.isNotEmpty()) {
            throw KdrException.mkInput("This node carries no client ${unknown.joinToString(", ") { "'$it'" }}.")
        }
        return clients.distinct()
    }

    /**
     * Counts a synchronous launch's tasks -- or takes [counted], the caller's count -- and refuses it when it cannot be
     * counted or is over the cap.
     */
    private fun admitSync(
        cxt: KdrCxt,
        def: JobDef,
        profile: JobProfile,
        launch: JobLaunch,
        workAreas: List<String>,
        clients: List<String>,
        counted: Long?,
    ): Long {
        val counter = def.countTasks ?: throw KdrException.mkInput(
            "Job '${def.jobType}' cannot count its tasks ahead of time, so it cannot run synchronously; launch it " +
                "asynchronously.",
        )
        val total = counted ?: clients.sumOf { client ->
            counter(JobRunCxt(cxt.mkSubContext("job", client), launch, workAreas, client, 0, null) { null }, client).toLong()
        }
        if (total > profile.syncTaskCap) {
            throw KdrException.mkInput(
                "Job '${def.jobType}' has $total tasks, more than a synchronous run may do " +
                    "(${profile.syncTaskCap}); launch it asynchronously.",
            )
        }
        return total
    }

    private fun pool(): ExecutorService {
        poolOrNull?.let { return it }
        synchronized(poolLock) {
            poolOrNull?.let { return it }
            val n = AtomicInteger()
            val created = Executors.newFixedThreadPool(poolSize) { r ->
                Thread(r, "kdr-job-pool-${n.incrementAndGet()}").also { it.isDaemon = true }
            }
            poolOrNull = created
            return created
        }
    }

    private fun runKey(jobType: String, kind: JobLaunchKind, client: String?, dryRun: Boolean) =
        "$jobType/${kind.name}/${client ?: JOB.anyClient}/$dryRun"

    @Suppress("ConstPropertyName")
    companion object {
        const val serviceName = "JobService"

        /** How long a shutdown waits for each run to let its rows go. */
        private const val shutdownGraceMs = 5_000L

        val poolThreadsVar = EnvVarDef(
            "KDR_JOB_POOL_THREADS", group = ENVGRP.jobs, defaultDoc = "the number of processors",
            description = "The size of the node's batch-job thread pool, which every job's CPU-bound tasks " +
                "share (a job's profile says how many of them it may use at once). Created on the first pooled " +
                "launch, so a node that runs no jobs starts no threads.",
        )

        fun get(cxt: KdrCxt): JobService = cxt.instanceConfig.get(serviceName) as? JobService
            ?: throw KdrException("$serviceName is not registered.")
    }
}

/** Keys of a launch's recorded parameters. Each name matches its value. */
@Suppress("ConstPropertyName")
object JOBP {
    const val clients = "clients"
    const val workAreas = "workAreas"
    const val redoWindowHours = "redoWindowHours"
    const val mode = "mode"
    const val launchedBy = "launchedBy"
    const val trace = "trace"
}

/** What one scheduler tick did about a scheduled job (issue #870). */
@Suppress("EnumEntryName")
enum class JobTickAction {
    /** The job's latest slot has no open window: it is not due, or its window closed (abort is final). */
    notInWindow,

    /** The slot's launch is complete. */
    complete,

    /** Another launch holds the slot's row live -- on another node, or this one. */
    heldLive,

    /** A launch was made; [JobTick.result] says what became of it. */
    launched,

    /** A scheduled job is already running on this node, so the tick looked no further. */
    nodeBusy,
}

/** One decision of a scheduler tick: the job, the slot's launch name, what was done, and a launch's result. */
class JobTick(val jobType: String?, val slotName: String?, val action: JobTickAction, val result: JobLaunchResult? = null)
