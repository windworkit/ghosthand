package com.ghosthand.app.agent

import com.ghosthand.app.solver.PfPlan
import java.util.concurrent.Executors
import java.util.concurrent.Future

/** Runs one planning job at a time. The player keeps watching and launching meanwhile. */
interface PfThinker {
    val busy: Boolean
    fun start(job: () -> PfPlan)
    /** The finished plan, once. */
    fun take(): PfPlan?
}

/** Thinks on the spot; for tests. */
class PfNowThinker : PfThinker {
    private var done: PfPlan? = null
    override val busy get() = done != null
    override fun start(job: () -> PfPlan) { done = job() }
    override fun take() = done.also { done = null }
}

class PfBackThinker : PfThinker {
    private var work: Future<PfPlan>? = null
    override val busy get() = work != null
    override fun start(job: () -> PfPlan) { work = pool.submit(job) }
    override fun take(): PfPlan? {
        val w = work?.takeIf { it.isDone } ?: return null
        work = null
        return runCatching { w.get() }.getOrNull()
    }
    private companion object {
        val pool = Executors.newCachedThreadPool { r -> Thread(r, "pixelflow-plan").apply { isDaemon = true } }
    }
}
