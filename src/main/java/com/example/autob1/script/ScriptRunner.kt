package com.example.autob1.script

import com.example.autob1.recorder.RecordedTouch
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.yield

/**
 * Phase 3: plays a script's steps in order (no Android dependencies, so it is unit-tested).
 *
 * - Loops run their inner steps round by round; called scripts run in place.
 * - The script's time limit is enforced here: the run ends as soon as it is reached,
 *   even in the middle of a wait.
 * - Touches or scripts that were deleted are skipped. A called script that is already
 *   running further up is skipped too, so a stale save can never cause endless recursion.
 * - Cancelling the coroutine (the Stop button) ends the run at the next step or wait.
 * - Phase 8: a switch waits for the first of its conditions (or its time), a while repeats while its
 *   condition holds, `stop` ends the run, `break` leaves a loop, and `on` handlers interrupt the
 *   step in progress, run, and then restart that step.
 *
 * The clock, the waits and the touches themselves come from [Env], so tests can use a fake clock.
 */
class ScriptRunner(
    private val touchById: (Long) -> RecordedTouch?,
    private val scriptById: (Long) -> Script?,
    private val env: Env
) {
    interface Env {
        fun nowMs(): Long
        suspend fun sleep(ms: Long)
        suspend fun perform(touch: RecordedTouch)
        /**
         * Performs a key / text / app / shell action. It must give up after [remainingMs] (the time
         * left before the script's limit, or before the `for` time of a while around it). Returns a
         * short problem description, or null when it worked. [stopWhenFalse]: for a video that
         * follows its while, that while's condition; the video stops early when it stops being true.
         */
        suspend fun runAction(action: Step.Action, remainingMs: Long, stopWhenFalse: Condition? = null): String?
        /**
         * Waits at most [timeoutMs] for the first of [conditions] (events: a tap, a button press, a
         * color appearing) and returns its index, or null when the time ran out. Never gets
         * [Condition.Always] or [Condition.Not]. Throws when a condition can't be watched at all.
         */
        suspend fun waitForAny(conditions: List<Condition>, timeoutMs: Long): Int?
        /** Whether [condition] holds right now (a finger down, a button held, the color shown). */
        suspend fun isTrue(condition: Condition): Boolean
        /** Emits the index of each of [conditions] that happens, for as long as it is collected. */
        fun events(conditions: List<Condition>): Flow<Int>
        /** Called before every touch, action and wait. */
        fun onProgress(progress: Progress) {}
    }

    /**
     * Where the run is, e.g. "loop 2/3 › step 4/4", plus counters. [stepLeftMs]: how long the current
     * step will take at most from now (a wait, a switch's time, a video), capped at the time limit;
     * null when it isn't known in advance.
     */
    data class Progress(val where: String, val touchesDone: Int, val elapsedMs: Long, val stepLeftMs: Long? = null)

    /** STOPPED_BY_SCRIPT: a `stop` step ended the run. */
    enum class Outcome { FINISHED, TIME_LIMIT, STOPPED_BY_SCRIPT }

    data class Result(
        val outcome: Outcome,
        val touchesDone: Int,
        val stepsSkipped: Int,
        val elapsedMs: Long,
        val actionsDone: Int = 0,
        /** Problems reported by actions (e.g. "app not found"), at most [MAX_PROBLEMS]. */
        val problems: List<String> = emptyList()
    )

    private class TimeLimitReached : Exception()
    private class StopRun : Exception()
    private class BreakLoop : Exception()
    /** The `for` time of [frame]'s while is over: that while ends, wherever it is in its round. */
    private class WhileTimeUp(val frame: WhileFrame) : Exception()

    /** A while being run, with the moment its `for` time ends (null: no time of its own). */
    private class WhileFrame(val step: Step.While, val endMs: Long?)
    /** Cancels the step in progress so a handler can run. */
    private class Interrupted : CancellationException("interrupted by a handler")

    private var startMs = 0L
    private var deadlineMs = 0L
    private var touchesDone = 0
    private var actionsDone = 0
    private var skipped = 0
    private val problems = mutableListOf<String>()
    /** The last report, sent again when a step starts over after a handler. */
    private var lastWhere = ""
    private var lastStepMs: Long? = null

    // Handlers: set from collector coroutines, read by the steps.
    private val lock = Any()
    private var handlerLevels = 0
    private var leafJob: Job? = null
    /** The handlers to run next: every handler of the condition that happened, in script order. */
    private var pending: List<Step.On>? = null
    private var handling = false
    /** The whiles being run, outermost first. Set aside while a handler runs. */
    private var whiles = mutableListOf<WhileFrame>()

    suspend fun run(script: Script): Result {
        startMs = env.nowMs()
        deadlineMs = startMs + script.timeLimitMs
        touchesDone = 0
        actionsDone = 0
        skipped = 0
        problems.clear()
        whiles = mutableListOf()
        val outcome = try {
            runScriptSteps(script.steps, "", setOf(script.id))
            Outcome.FINISHED
        } catch (_: TimeLimitReached) {
            Outcome.TIME_LIMIT
        } catch (_: StopRun) {
            Outcome.STOPPED_BY_SCRIPT
        }
        return Result(outcome, touchesDone, skipped, env.nowMs() - startMs, actionsDone, problems.toList())
    }

    /** One script's steps, with its handlers listening; a stray break ends just this script. */
    private suspend fun runScriptSteps(steps: List<Step>, path: String, running: Set<Long>) {
        val handlers = steps.filterIsInstance<Step.On>().filter { !it.condition.whileOnly }
        try {
            if (handlers.isEmpty()) runSteps(steps, path, running)
            else withHandlers(handlers.groupBy { it.condition }.values.toList(), running) { runSteps(steps, path, running) }
        } catch (_: BreakLoop) {}
    }

    /**
     * Runs [body] while listening for the handlers. [groups]: the handlers by condition, so that
     * several handlers of the same condition all run, top to bottom, when it happens.
     */
    private suspend fun withHandlers(groups: List<List<Step.On>>, running: Set<Long>, body: suspend () -> Unit) = coroutineScope {
        val collector = launch {
            try {
                env.events(groups.map { it.first().condition }).collect { i -> fire(groups[i]) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                addProblem("on: ${e.message ?: "can't watch it"}")
            }
        }
        yield() // let the collector start listening
        synchronized(lock) { handlerLevels++ }
        try { body() } finally {
            synchronized(lock) { handlerLevels-- }
            collector.cancel()
        }
    }

    private fun fire(handlers: List<Step.On>) = synchronized(lock) {
        if (handling || pending != null) return@synchronized
        pending = handlers
        leafJob?.cancel(Interrupted())
    }

    private suspend fun runSteps(steps: List<Step>, path: String, running: Set<Long>) {
        // Comments are notes: they don't run and don't count in "step 2/5".
        val total = steps.count { it !is Step.Comment }
        var n = 0
        for (step in steps) {
            if (step is Step.Comment) continue
            n++
            checkContinue()
            val here = "${path}step $n/$total"
            when (step) {
                is Step.Touch -> {
                    val touch = touchById(step.touchId)
                    if (touch == null) { skipped++; continue }
                    report(here, touch.durationMs)
                    leaf(running) { env.perform(touch) }
                    touchesDone++
                }
                is Step.Loop -> {
                    if (step.steps.isEmpty()) continue
                    try {
                        for (round in 1..step.times) {
                            checkContinue()
                            runSteps(step.steps, "${path}loop $round/${step.times} › ", running)
                        }
                    } catch (_: BreakLoop) {}
                }
                is Step.While -> {
                    var round = 1
                    val frame = WhileFrame(step, step.forMs?.let { env.nowMs() + it })
                    whiles.add(frame)
                    try {
                        while (true) {
                            checkContinue()
                            var holds = false
                            leaf(running) { holds = check(step.condition) }
                            if (!holds) break
                            val roundStart = env.nowMs()
                            runSteps(step.steps, "${path}while round $round › ", running)
                            // A round that takes no time would spin; give the phone a breath.
                            if (env.nowMs() - roundStart < MIN_ROUND_MS) sleepWithinLimit(MIN_ROUND_MS)
                            round++
                        }
                    } catch (_: BreakLoop) {
                    } catch (e: WhileTimeUp) {
                        if (e.frame !== frame) throw e // an outer while's time: it ends too
                    } finally {
                        whiles.remove(frame)
                    }
                }
                is Step.Switch -> runSwitch(step, here, path, running)
                is Step.RunScript -> {
                    val called = scriptById(step.scriptId)
                    if (called == null || called.id in running) { skipped++; continue }
                    runScriptSteps(called.steps, "$path${called.name} › ", running + called.id)
                }
                is Step.Action -> {
                    // A video's length is known unless it depends on a condition.
                    report("$here · ${ActionCatalog.describe(step)}", (step as? Step.Video)?.durationMs)
                    // A video that follows its while stops when that while's condition stops being true.
                    val stopWhenFalse = (step as? Step.Video)?.takeIf { it.follow }
                        ?.let { whiles.lastOrNull()?.step?.condition }?.takeIf { it != Condition.Always }
                    var problem: String? = null
                    leaf(running) { problem = env.runAction(step, endMs() - env.nowMs(), stopWhenFalse) }
                    actionsDone++
                    problem?.let { addProblem(it) }
                }
                is Step.Stop -> { report("$here · stop"); throw StopRun() }
                is Step.Break -> throw BreakLoop()
                // Handlers run only when their condition happens; branches live inside switches.
                is Step.On, is Step.Branch, is Step.Comment -> {}
            }
        }
    }

    private suspend fun runSwitch(step: Step.Switch, here: String, path: String, running: Set<Long>) {
        val cases = step.cases
        val orElse = step.elseBranch
        if (cases.isEmpty()) {
            report("$here · wait ${formatDuration(step.withinMs ?: (endMs() - env.nowMs()))}", step.withinMs ?: Long.MAX_VALUE)
            leaf(running) { sleepWithinLimit(step.withinMs ?: Long.MAX_VALUE) }
            orElse?.let { runSteps(it.steps, "${path}else › ", running) }
            return
        }
        report("$here · ${ActionCatalog.describeSwitch(step)}", step.withinMs ?: Long.MAX_VALUE)
        var chosen: Int? = null
        leaf(running) {
            val remaining = endMs() - env.nowMs()
            val timeout = step.withinMs?.coerceAtMost(remaining) ?: remaining
            chosen = if (timeout > 0) env.waitForAny(cases.map { it.condition!! }, timeout) else null
            if (chosen == null && env.nowMs() >= endMs()) checkContinue()
        }
        val branch = chosen?.let { cases.getOrNull(it) } ?: orElse ?: return
        val label = branch.condition?.let { ActionCatalog.describe(it) } ?: "else"
        runSteps(branch.steps, "$path$label › ", running)
    }

    private suspend fun check(c: Condition): Boolean = when (c) {
        Condition.Always -> true
        is Condition.Not -> !check(c.inner)
        else -> env.isTrue(c)
    }

    /**
     * Runs one step that a handler may interrupt: then the handler runs and the step starts again.
     * Without handlers it simply runs [block].
     */
    private suspend fun leaf(running: Set<Long>, block: suspend () -> Unit) {
        if (synchronized(lock) { handlerLevels == 0 || handling }) { block(); return }
        val where = lastWhere
        val stepMs = lastStepMs
        var again = false
        while (true) {
            val waiting = takePending()
            if (waiting != null) {
                // It happened between steps: run it before this step starts.
                runHandler(waiting, running)
                checkContinue()
                again = true
                continue
            }
            if (again) report(where, stepMs) // the step starts over: show it again, with its full time
            again = true
            val interrupted = coroutineScope {
                val job = async { block() }
                synchronized(lock) { if (pending != null) job.cancel(Interrupted()) else leafJob = job }
                try {
                    job.await()
                    false
                } catch (e: CancellationException) {
                    currentCoroutineContext().ensureActive()  // Stop: really cancelled
                    if (synchronized(lock) { pending } == null) throw e
                    true
                } finally {
                    synchronized(lock) { if (leafJob === job) leafJob = null }
                }
            }
            if (!interrupted) return
        }
    }

    private fun takePending(): List<Step.On>? = synchronized(lock) { pending }

    /** Runs the handlers of one condition, top to bottom (a stop or break in one ends them all). */
    private suspend fun runHandler(handlers: List<Step.On>, running: Set<Long>) {
        synchronized(lock) { handling = true }
        // A handler is not part of the while it interrupted: that while's time can't cut it.
        val aside = whiles
        whiles = mutableListOf()
        try {
            for (h in handlers) {
                report("on ${ActionCatalog.describe(h.condition)}")
                runSteps(h.steps, "on ${ActionCatalog.describe(h.condition)} › ", running)
            }
        } finally {
            whiles = aside
            synchronized(lock) { handling = false; pending = null }
        }
    }

    private fun addProblem(p: String) { if (problems.size < MAX_PROBLEMS) problems.add(p) }

    /** When the step in progress must end: the time limit, or sooner the `for` time of a while around it. */
    private fun endMs(): Long = whiles.mapNotNull { it.endMs }.fold(deadlineMs, ::minOf)

    private suspend fun checkContinue() {
        currentCoroutineContext().ensureActive()
        val now = env.nowMs()
        if (now >= deadlineMs) throw TimeLimitReached()
        // The outermost while whose time is over ends, with everything inside it.
        whiles.firstOrNull { it.endMs != null && now >= it.endMs }?.let { throw WhileTimeUp(it) }
    }

    private suspend fun sleepWithinLimit(ms: Long) {
        val remaining = endMs() - env.nowMs()
        if (ms >= remaining) {
            if (remaining > 0) env.sleep(remaining)
            checkContinue()
            return
        }
        env.sleep(ms)
    }

    private fun report(where: String, stepMs: Long? = null) {
        lastWhere = where
        lastStepMs = stepMs
        val now = env.nowMs()
        val left = stepMs?.coerceAtMost(endMs() - now)?.coerceAtLeast(0)
        env.onProgress(Progress(where, touchesDone, now - startMs, left))
    }

    companion object {
        const val MAX_PROBLEMS = 5
        /** A while round shorter than this is padded with a pause, so it never spins. */
        const val MIN_ROUND_MS = 10L
    }
}
