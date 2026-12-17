package com.example.autob1.script

/**
 * One step of a script. Steps are mutable and compared by identity, so the editor can
 * select, move and edit a particular step inside the tree.
 */
sealed class Step {
    /** Performs a recorded touch (see recorder.RecordedTouch), referenced by id. */
    class Touch(var touchId: Long) : Step()

    /** Pauses before the next step. */
    class Wait(var ms: Long) : Step()

    /** Runs [steps] [times] times in a row. Loops can contain loops. */
    class Loop(var times: Int, val steps: MutableList<Step> = mutableListOf()) : Step()

    /** Runs all steps of another script, then continues. Never allowed to lead back to the caller. */
    class RunScript(var scriptId: Long) : Step()

    fun deepCopy(): Step = when (this) {
        is Touch -> Touch(touchId)
        is Wait -> Wait(ms)
        is Loop -> Loop(times, steps.mapTo(mutableListOf()) { it.deepCopy() })
        is RunScript -> RunScript(scriptId)
    }
}

/**
 * A named list of steps. Every script has a time limit: when it is run (phase 3),
 * it is stopped once it has been running for [timeLimitMs], whatever step it is on.
 */
class Script(
    val id: Long,
    var name: String,
    var timeLimitMs: Long = DEFAULT_TIME_LIMIT_MS,
    val steps: MutableList<Step> = mutableListOf()
) {
    fun deepCopy() = Script(id, name, timeLimitMs, steps.mapTo(mutableListOf()) { it.deepCopy() })

    companion object {
        const val DEFAULT_TIME_LIMIT_MS = 60_000L
        const val MIN_TIME_LIMIT_MS = 1_000L
        const val MAX_TIME_LIMIT_MS = 24 * 60 * 60_000L
        const val MAX_LOOP_TIMES = 10_000
        const val MAX_WAIT_MS = 60 * 60_000L
    }
}
