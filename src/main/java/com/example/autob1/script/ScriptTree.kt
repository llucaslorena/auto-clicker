package com.example.autob1.script

import com.example.autob1.recorder.RecordedTouch

/**
 * Pure editing and analysis logic for script step trees (no Android dependencies,
 * so it is covered by JVM unit tests).
 */
object ScriptTree {

    /**
     * Where a step lives: the list holding it, the step owning that list (a block, or the switch
     * for its branches; null = top level) and its index.
     */
    class Location(val list: MutableList<Step>, val owner: Step?, val index: Int)

    /** A step as shown in the editor: nested steps get a larger [depth]. */
    class Row(val step: Step, val depth: Int)

    /** The steps directly inside [s]: a block's steps or a switch's branches. */
    fun children(s: Step): List<Step> = when (s) {
        is Step.Switch -> s.branches
        is Step.Block -> s.steps
        else -> emptyList()
    }

    @Suppress("UNCHECKED_CAST")
    private fun childList(s: Step): MutableList<Step>? = when (s) {
        is Step.Switch -> s.branches as MutableList<Step>   // only branches are ever put in it
        is Step.Block -> s.steps
        else -> null
    }

    /** Every step in [steps], at any depth (parents before their children). */
    fun all(steps: List<Step>): Sequence<Step> = sequence {
        for (s in steps) { yield(s); yieldAll(all(children(s))) }
    }

    fun locate(root: MutableList<Step>, step: Step): Location? {
        fun search(list: MutableList<Step>, owner: Step?): Location? {
            for ((i, s) in list.withIndex()) {
                if (s === step) return Location(list, owner, i)
                childList(s)?.let { c -> search(c, s)?.let { return it } }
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
                walk(children(s), depth + 1)
            }
        }
        walk(root, 0)
        return out
    }

    // ── Editing ──────────────────────────────────────────────────────────

    /** Where a step coming from above / below enters [target], or null when it doesn't enter it. */
    private fun entry(target: Step, fromAbove: Boolean): MutableList<Step>? = when (target) {
        is Step.Switch -> target.branches.let { b -> if (b.isEmpty()) null else (if (fromAbove) b.first() else b.last()).steps }
        is Step.On -> null   // handlers are only entered on purpose (insert inside them)
        is Step.Block -> target.steps
        else -> null
    }

    /**
     * Moves [step] one place up. If the step above is a block (loop, while, switch), it enters it at
     * the end (a switch: its last branch); if [step] is first in a block, it leaves it (a branch:
     * into the previous branch, or out before the switch). Branches move only among their switch's
     * branches, else stays last; handlers stay at the top level.
     */
    fun moveUp(root: MutableList<Step>, step: Step): Boolean {
        val loc = locate(root, step) ?: return false
        if (step is Step.Branch) {
            if (step.condition == null || loc.index == 0) return false
            loc.list.removeAt(loc.index); loc.list.add(loc.index - 1, step)
            return true
        }
        if (loc.index > 0) {
            val prev = loc.list[loc.index - 1]
            val into = if (step is Step.On) null else entry(prev, fromAbove = false)
            loc.list.removeAt(loc.index)
            if (into != null) into.add(step) else loc.list.add(loc.index - 1, step)
            return true
        }
        val owner = loc.owner ?: return false
        if (owner is Step.Branch) {
            val sw = locate(root, owner)!!
            if (sw.index > 0) {
                loc.list.removeAt(loc.index)
                (sw.list[sw.index - 1] as Step.Branch).steps.add(step)
                return true
            }
            val outer = locate(root, sw.owner!!) ?: return false
            loc.list.removeAt(loc.index)
            outer.list.add(outer.index, step)
            return true
        }
        val outer = locate(root, owner) ?: return false
        loc.list.removeAt(loc.index)
        outer.list.add(outer.index, step)
        return true
    }

    /** Moves [step] one place down, the mirror of [moveUp]. */
    fun moveDown(root: MutableList<Step>, step: Step): Boolean {
        val loc = locate(root, step) ?: return false
        if (step is Step.Branch) {
            if (step.condition == null || loc.index == loc.list.lastIndex) return false
            if ((loc.list[loc.index + 1] as Step.Branch).condition == null) return false  // else stays last
            loc.list.removeAt(loc.index); loc.list.add(loc.index + 1, step)
            return true
        }
        if (loc.index < loc.list.lastIndex) {
            val next = loc.list[loc.index + 1]
            val into = if (step is Step.On) null else entry(next, fromAbove = true)
            loc.list.removeAt(loc.index)
            if (into != null) into.add(0, step) else loc.list.add(loc.index + 1, step)
            return true
        }
        val owner = loc.owner ?: return false
        if (owner is Step.Branch) {
            val sw = locate(root, owner)!!
            if (sw.index < sw.list.lastIndex) {
                loc.list.removeAt(loc.index)
                (sw.list[sw.index + 1] as Step.Branch).steps.add(0, step)
                return true
            }
            val outer = locate(root, sw.owner!!) ?: return false
            loc.list.removeAt(loc.index)
            outer.list.add(outer.index + 1, step)
            return true
        }
        val outer = locate(root, owner) ?: return false
        loc.list.removeAt(loc.index)
        outer.list.add(outer.index + 1, step)
        return true
    }

    /** True when all [steps] sit directly in the same list (so they can be put in one loop). */
    fun areSiblings(root: MutableList<Step>, steps: Collection<Step>): Boolean {
        if (steps.isEmpty() || steps.any { it is Step.Branch || it is Step.On }) return false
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

    /** Replaces a loop or while by its own steps. */
    fun unwrap(root: MutableList<Step>, loop: Step): Boolean {
        if (loop !is Step.Loop && loop !is Step.While) return false
        val loc = locate(root, loop) ?: return false
        loc.list.removeAt(loc.index)
        loc.list.addAll(loc.index, (loop as Step.Block).steps)
        return true
    }

    /** Deletes [steps] (and everything inside deleted loops). */
    fun delete(root: MutableList<Step>, steps: Collection<Step>) {
        for (s in steps) locate(root, s)?.let { it.list.removeAt(it.index) }
    }

    /**
     * Inserts [newSteps] right after [anchor] in the same list, or at the end when [anchor] is null.
     * After a branch or handler row they go to the top of its steps. Handlers ([Step.On]) always go to the
     * top level, after the handlers already at the start.
     */
    fun insertAfter(root: MutableList<Step>, anchor: Step?, newSteps: List<Step>) {
        val (handlers, others) = newSteps.partition { it is Step.On }
        if (handlers.isNotEmpty()) root.addAll(root.indexOfFirst { it !is Step.On }.let { if (it < 0) root.size else it }, handlers)
        if (others.isEmpty()) return
        if (anchor is Step.Branch || anchor is Step.On) { (anchor as Step.Block).steps.addAll(0, others); return }
        val loc = anchor?.let { locate(root, it) }
        if (loc == null) root.addAll(others) else loc.list.addAll(loc.index + 1, others)
    }

    /**
     * Steps that are in a place where they can't work, with the reason: break outside any loop
     * (allowed in a handler: it leaves the loop the script is in), a handler not at the top level,
     * else not last or twice, and `1` / `not` outside a while.
     */
    fun problems(root: List<Step>): Map<Step, String> {
        val out = LinkedHashMap<Step, String>()
        fun walk(list: List<Step>, inLoop: Boolean, top: Boolean) {
            for (s in list) {
                when (s) {
                    is Step.Break -> if (!inLoop) out[s] = "break must be inside a loop, a while or an on"
                    is Step.On -> {
                        if (!top) out[s] = "on must be at the top level of the script"
                        if (s.condition.whileOnly) out[s] = "1 and not only work in while"
                    }
                    is Step.Switch -> {
                        val elses = s.branches.withIndex().filter { it.value.condition == null }
                        if (elses.size > 1) out[s] = "a switch can have only one else"
                        else if (elses.isNotEmpty() && elses[0].index != s.branches.lastIndex) out[s] = "else must be the last branch"
                        s.branches.firstOrNull { it.condition?.whileOnly == true }?.let { out[it] = "1 and not only work in while" }
                    }
                    else -> {}
                }
                val loop = s is Step.Loop || s is Step.While || s is Step.On
                walk(children(s), inLoop || loop, false)
            }
        }
        walk(root, inLoop = false, top = true)
        return out
    }

    // ── Analysis ─────────────────────────────────────────────────────────

    /** Ids of the scripts called anywhere in [steps] (inside loops too), not following them further. */
    fun calledScripts(steps: List<Step>): Set<Long> {
        val out = LinkedHashSet<Long>()
        for (s in all(steps)) if (s is Step.RunScript) out.add(s.scriptId)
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
                is Step.Switch -> hasRunnableSteps(s.branches, stepsOf, visiting)
                is Step.Loop, is Step.While, is Step.On, is Step.Branch ->
                    hasRunnableSteps((s as Step.Block).steps, stepsOf, visiting)
                is Step.RunScript -> s.scriptId !in visiting &&
                    hasRunnableSteps(stepsOf(s.scriptId) ?: emptyList(), stepsOf, visiting + s.scriptId)
                is Step.Stop, is Step.Break -> false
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
     * A switch counts its whole time plus its longest branch; a while runs up to the time limit, so it
     * gives Long.MAX_VALUE (shown as "up to the limit"). Handlers count as 0.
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
                is Step.Loop -> satMul(estimateMs(s.steps, touchDurationMs, stepsOf, visiting), s.times.toLong())
                is Step.Switch -> satAdd(s.withinMs ?: 0L,
                    s.branches.maxOfOrNull { estimateMs(it.steps, touchDurationMs, stepsOf, visiting) } ?: 0L)
                is Step.Branch -> estimateMs(s.steps, touchDurationMs, stepsOf, visiting)
                is Step.While -> Long.MAX_VALUE
                is Step.On, is Step.Stop, is Step.Break -> 0L
                is Step.RunScript ->
                    if (s.scriptId in visiting) 0L
                    else estimateMs(stepsOf(s.scriptId) ?: emptyList(), touchDurationMs, stepsOf, visiting + s.scriptId)
                // A video takes its recording time.
                is Step.Video -> s.durationMs
                // Other actions take an unknown, usually short time; scripts add waits after them.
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
                if (gap > 0) out.add(Step.pause(gap.coerceAtMost(Script.MAX_WAIT_MS)))
            }
            out.add(Step.Touch(touch.id))
        }
        return out
    }

    private fun satAdd(a: Long, b: Long): Long = if (Long.MAX_VALUE - a < b) Long.MAX_VALUE else a + b
    private fun satMul(a: Long, b: Long): Long = if (b != 0L && a > Long.MAX_VALUE / b) Long.MAX_VALUE else a * b
}
