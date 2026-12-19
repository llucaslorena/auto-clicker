package com.example.autob1.script

import com.example.autob1.recorder.RecordedTouch
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/**
 * Phase 3: plays a script's steps in order (no Android dependencies, so it is unit-tested).
 *
 * - Loops run their inner steps round by round; called scripts run in place.
 * - The script's time limit is enforced here: the run ends as soon as it is reached,
 *   even in the middle of a wait.
 * - Touches or scripts that were deleted are skipped. A called script that is already
 *   running further up is skipped too, so a stale save can never cause endless recursion.
 * - Cancelling the coroutine (the Stop button) ends the run at the next step or wait.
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
         * left before the script's limit). Returns a short problem description, or null when it worked.
         */
        suspend fun runAction(action: Step.Action, remainingMs: Long): String?
        /** Called before every touch, action and wait. */
        fun onProgress(progress: Progress) {}
    }

    /** Where the run is, e.g. "loop 2/3 › step 4/4", plus counters. */
    data class Progress(val where: String, val touchesDone: Int, val elapsedMs: Long)

    enum class Outcome { FINISHED, TIME_LIMIT }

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

    private var startMs = 0L
    private var deadlineMs = 0L
    private var touchesDone = 0
    private var actionsDone = 0
    private var skipped = 0
    private val problems = mutableListOf<String>()

    suspend fun run(script: Script): Result {
        startMs = env.nowMs()
        deadlineMs = startMs + script.timeLimitMs
        touchesDone = 0
        actionsDone = 0
        skipped = 0
        problems.clear()
        val outcome = try {
            runSteps(script.steps, "", setOf(script.id))
            Outcome.FINISHED
        } catch (_: TimeLimitReached) {
            Outcome.TIME_LIMIT
        }
        return Result(outcome, touchesDone, skipped, env.nowMs() - startMs, actionsDone, problems.toList())
    }

    private suspend fun runSteps(steps: List<Step>, path: String, running: Set<Long>) {
        for ((i, step) in steps.withIndex()) {
            checkContinue()
            val here = "${path}step ${i + 1}/${steps.size}"
            when (step) {
                is Step.Touch -> {
                    val touch = touchById(step.touchId)
                    if (touch == null) { skipped++; continue }
                    report(here)
                    env.perform(touch)
                    touchesDone++
                }
                is Step.Wait -> {
                    report("$here · wait ${formatDuration(step.ms)}")
                    sleepWithinLimit(step.ms)
                }
                is Step.Loop -> {
                    if (step.steps.isEmpty()) continue
                    for (round in 1..step.times) {
                        checkContinue()
                        runSteps(step.steps, "${path}loop $round/${step.times} › ", running)
                    }
                }
                is Step.RunScript -> {
                    val called = scriptById(step.scriptId)
                    if (called == null || called.id in running) { skipped++; continue }
                    runSteps(called.steps, "$path${called.name} › ", running + called.id)
                }
                is Step.Action -> {
                    report("$here · ${ActionCatalog.describe(step)}")
                    val problem = env.runAction(step, deadlineMs - env.nowMs())
                    actionsDone++
                    if (problem != null && problems.size < MAX_PROBLEMS) problems.add(problem)
                }
            }
        }
    }

    private suspend fun checkContinue() {
        currentCoroutineContext().ensureActive()
        if (env.nowMs() >= deadlineMs) throw TimeLimitReached()
    }

    private suspend fun sleepWithinLimit(ms: Long) {
        val remaining = deadlineMs - env.nowMs()
        if (ms >= remaining) {
            if (remaining > 0) env.sleep(remaining)
            throw TimeLimitReached()
        }
        env.sleep(ms)
    }

    private fun report(where: String) =
        env.onProgress(Progress(where, touchesDone, env.nowMs() - startMs))

    companion object {
        const val MAX_PROBLEMS = 5
    }
}
