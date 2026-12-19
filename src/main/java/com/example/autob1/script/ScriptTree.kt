package com.example.autob1.script

import com.example.autob1.recorder.RecordedTouch

/**
 * Pure editing and analysis logic for script step trees (no Android dependencies,
 * so it is covered by JVM unit tests).
 */
object ScriptTree {

    /** Where a step lives: the list holding it, the loop owning that list (null = top level) and its index. */
    class Location(val list: MutableList<Step>, val owner: Step.Loop?, val index: Int)

    /** A step as shown in the editor: nested steps get a larger [depth]. */
    class Row(val step: Step, val depth: Int)

    fun locate(root: MutableList<Step>, step: Step): Location? {
        fun search(list: MutableList<Step>, owner: Step.Loop?): Location? {
            for ((i, s) in list.withIndex()) {
                if (s === step) return Location(list, owner, i)
                if (s is Step.Loop) search(s.steps, s)?.let { return it }
            }
            return null
        }
        return search(root, null)
    }

    fun flatten(root: List<Step>): List<Row> {
        val out = ArrayList<Row>()
        fun walk(list: List<Step>, depth: Int) {
            for (s in list) {
                out.add(Row(s, depth))
                if (s is Step.Loop) walk(s.steps, depth + 1)
            }
        }
        walk(root, 0)
        return out
    }

    // ── Editing ──────────────────────────────────────────────────────────

    /**
     * Moves [step] one place up. If the step above is a loop, it enters that loop at the end;
     * if [step] is the first inside a loop, it leaves the loop and goes just before it.
     */
    fun moveUp(root: MutableList<Step>, step: Step): Boolean {
        val loc = locate(root, step) ?: return false
        if (loc.index > 0) {
            val prev = loc.list[loc.index - 1]
            loc.list.removeAt(loc.index)
            if (prev is Step.Loop) prev.steps.add(step) else loc.list.add(loc.index - 1, step)
            return true
        }
        val owner = loc.owner ?: return false
        val outer = locate(root, owner) ?: return false
        loc.list.removeAt(loc.index)
        outer.list.add(outer.index, step)
        return true
    }

    /**
     * Moves [step] one place down. If the step below is a loop, it enters that loop at the start;
     * if [step] is the last inside a loop, it leaves the loop and goes just after it.
     */
    fun moveDown(root: MutableList<Step>, step: Step): Boolean {
        val loc = locate(root, step) ?: return false
        if (loc.index < loc.list.lastIndex) {
            val next = loc.list[loc.index + 1]
            loc.list.removeAt(loc.index)
            if (next is Step.Loop) next.steps.add(0, step) else loc.list.add(loc.index + 1, step)
            return true
        }
        val owner = loc.owner ?: return false
        val outer = locate(root, owner) ?: return false
        loc.list.removeAt(loc.index)
        outer.list.add(outer.index + 1, step)
        return true
    }

    /** True when all [steps] sit directly in the same list (so they can be put in one loop). */
    fun areSiblings(root: MutableList<Step>, steps: Collection<Step>): Boolean {
        if (steps.isEmpty()) return false
        val lists = steps.map { locate(root, it)?.list ?: return false }
        return lists.all { it === lists[0] }
    }

    /** Puts sibling [steps] (kept in their current order) into a new loop placed where the first one was. */
    fun wrapInLoop(root: MutableList<Step>, steps: Collection<Step>, times: Int): Step.Loop? {
        if (!areSiblings(root, steps)) return null
        val locs = steps.map { locate(root, it)!! }.sortedBy { it.index }
        val list = locs[0].list
        val loop = Step.Loop(times, locs.mapTo(mutableListOf()) { it.list[it.index] })
        for (l in locs.sortedByDescending { it.index }) list.removeAt(l.index)
        list.add(locs[0].index, loop)
        return loop
    }

    /** Replaces [loop] by its own steps. */
    fun unwrap(root: MutableList<Step>, loop: Step.Loop): Boolean {
        val loc = locate(root, loop) ?: return false
        loc.list.removeAt(loc.index)
        loc.list.addAll(loc.index, loop.steps)
        return true
    }

    /** Deletes [steps] (and everything inside deleted loops). */
    fun delete(root: MutableList<Step>, steps: Collection<Step>) {
        for (s in steps) locate(root, s)?.let { it.list.removeAt(it.index) }
    }

    /** Inserts [newSteps] right after [anchor] in the same list, or at the end when [anchor] is null. */
    fun insertAfter(root: MutableList<Step>, anchor: Step?, newSteps: List<Step>) {
        val loc = anchor?.let { locate(root, it) }
        if (loc == null) root.addAll(newSteps) else loc.list.addAll(loc.index + 1, newSteps)
    }

    // ── Analysis ─────────────────────────────────────────────────────────

    /** Ids of the scripts called anywhere in [steps] (inside loops too), not following them further. */
    fun calledScripts(steps: List<Step>): Set<Long> {
        val out = LinkedHashSet<Long>()
        fun walk(list: List<Step>) {
            for (s in list) when (s) {
                is Step.RunScript -> out.add(s.scriptId)
                is Step.Loop -> walk(s.steps)
                else -> {}
            }
        }
        walk(steps)
        return out
    }

    /** True when running script [fromId] would (directly or through other scripts) run [targetId]. */
    fun reaches(fromId: Long, targetId: Long, stepsOf: (Long) -> List<Step>?): Boolean {
        val seen = HashSet<Long>()
        val todo = ArrayDeque(listOf(fromId))
        while (todo.isNotEmpty()) {
            val id = todo.removeFirst()
            if (!seen.add(id)) continue
            for (next in calledScripts(stepsOf(id) ?: continue)) {
                if (next == targetId) return true
                todo.add(next)
            }
        }
        return false
    }

    /**
     * True when running [steps] would do something on the screen: a touch or an action, directly,
     * inside a loop, or in a called script (at any depth). A script made only of calls to other
     * scripts is fine as long as one of them has something to do.
     */
    fun hasRunnableSteps(steps: List<Step>, stepsOf: (Long) -> List<Step>?, visiting: Set<Long> = emptySet()): Boolean =
        steps.any { s ->
            when (s) {
                is Step.Touch, is Step.Action -> true
                is Step.Loop -> hasRunnableSteps(s.steps, stepsOf, visiting)
                is Step.RunScript -> s.scriptId !in visiting &&
                    hasRunnableSteps(stepsOf(s.scriptId) ?: emptyList(), stepsOf, visiting + s.scriptId)
                is Step.Wait -> false
            }
        }

    /**
     * Script [hostId] may run [candidateId] only if that can never lead back to [hostId]:
     * scripts never run themselves, directly or indirectly.
     */
    fun canCall(hostId: Long, candidateId: Long, stepsOf: (Long) -> List<Step>?): Boolean =
        hostId != candidateId && !reaches(candidateId, hostId, stepsOf)

    /**
     * Estimated run time of [steps]: touch durations + waits, multiplied by loop counts, including
     * called scripts. Actions (keys, typing, apps, shell) count as 0. Called scripts already in [visiting] count as 0 (they cannot be run anyway).
     * Saturates at Long.MAX_VALUE instead of overflowing.
     */
    fun estimateMs(
        steps: List<Step>,
        touchDurationMs: (Long) -> Long?,
        stepsOf: (Long) -> List<Step>?,
        visiting: Set<Long> = emptySet()
    ): Long {
        var total = 0L
        for (s in steps) {
            val part = when (s) {
                is Step.Touch -> touchDurationMs(s.touchId) ?: 0L
                is Step.Wait -> s.ms
                is Step.Loop -> satMul(estimateMs(s.steps, touchDurationMs, stepsOf, visiting), s.times.toLong())
                is Step.RunScript ->
                    if (s.scriptId in visiting) 0L
                    else estimateMs(stepsOf(s.scriptId) ?: emptyList(), touchDurationMs, stepsOf, visiting + s.scriptId)
                // Actions take an unknown, usually short time; scripts add waits after them.
                is Step.Action -> 0L
            }
            total = satAdd(total, part)
        }
        return total
    }

    /**
     * Turns chosen recorded touches into steps, in recording order. With [copyWaits], a wait step
     * reproduces the real pause between two consecutive chosen touches of the same recording
     * (including the time spent on touches that were not chosen); touches from different recordings
     * get [defaultGapMs] between them.
     */
    fun stepsFromTouches(
        chosen: List<RecordedTouch>,
        allTouches: List<RecordedTouch>,
        copyWaits: Boolean,
        defaultGapMs: Long
    ): List<Step> {
        // Rebuild each recording's timeline: when every touch started and ended.
        val startEnd = HashMap<Long, Pair<Long, Long>>()
        for ((_, group) in allTouches.groupBy { it.sessionId }) {
            var t = 0L
            for (r in group.sortedBy { it.id }) {
                val start = t + r.gapBeforeMs
                val end = start + r.durationMs
                startEnd[r.id] = start to end
                t = end
            }
        }

        val ordered = chosen.sortedBy { it.id }
        val out = ArrayList<Step>()
        for ((i, touch) in ordered.withIndex()) {
            if (i > 0 && copyWaits) {
                val prev = ordered[i - 1]
                val a = startEnd[prev.id]
                val b = startEnd[touch.id]
                val gap = if (prev.sessionId == touch.sessionId && a != null && b != null) b.first - a.second
                          else defaultGapMs
                if (gap > 0) out.add(Step.Wait(gap.coerceAtMost(Script.MAX_WAIT_MS)))
            }
            out.add(Step.Touch(touch.id))
        }
        return out
    }

    private fun satAdd(a: Long, b: Long): Long = if (Long.MAX_VALUE - a < b) Long.MAX_VALUE else a + b
    private fun satMul(a: Long, b: Long): Long = if (b != 0L && a > Long.MAX_VALUE / b) Long.MAX_VALUE else a * b
}
