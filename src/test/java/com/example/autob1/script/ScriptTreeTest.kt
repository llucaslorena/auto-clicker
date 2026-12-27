package com.example.autob1.script

import com.example.autob1.recorder.RecordedTouch
import com.example.autob1.recorder.TouchType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class ScriptTreeTest {

    /** Short text form of a tree, e.g. "T1 W100 L3[T2 T3]". */
    private fun show(list: List<Step>): String = list.joinToString(" ") {
        when (it) {
            is Step.Touch -> "T${it.touchId}"
            is Step.Loop -> "L${it.times}[${show(it.steps)}]"
            is Step.RunScript -> "S${it.scriptId}"
            is Step.Action -> "A"
            is Step.Switch -> if (it.isPause) "W${it.withinMs}" else "SW{${show(it.branches)}}"
            is Step.Branch -> "${it.condition?.let { c -> ActionCatalog.describe(c) } ?: "else"}[${show(it.steps)}]"
            is Step.While -> "WH[${show(it.steps)}]"
            is Step.On -> "ON[${show(it.steps)}]"
            is Step.Stop -> "STOP"
            is Step.Break -> "BRK"
            is Step.Comment -> "#"
        }
    }

    // ── Editing ──────────────────────────────────────────────────────────

    @Test
    fun wrapSiblingsInLoopKeepsOrderAndPosition() {
        val t1 = Step.Touch(1); val t2 = Step.Touch(2); val t3 = Step.Touch(3); val t4 = Step.Touch(4)
        val root = mutableListOf<Step>(t1, t2, t3, t4)
        val loop = ScriptTree.wrapInLoop(root, listOf(t3, t2), 3)
        assertEquals("T1 L3[T2 T3] T4", show(root))
        assertSame(loop, root[1])
    }

    @Test
    fun wrapRefusesStepsFromDifferentLists() {
        val inner = Step.Touch(2)
        val outer = Step.Touch(1)
        val root = mutableListOf<Step>(outer, Step.Loop(2, mutableListOf(inner)))
        assertNull(ScriptTree.wrapInLoop(root, listOf(outer, inner), 2))
        assertEquals("T1 L2[T2]", show(root))
    }

    @Test
    fun nestedLoops() {
        val a = Step.Touch(1); val b = Step.Touch(2)
        val root = mutableListOf<Step>(a, b)
        val inner = ScriptTree.wrapInLoop(root, listOf(a, b), 2)!!
        ScriptTree.wrapInLoop(root, listOf(inner), 3)
        assertEquals("L3[L2[T1 T2]]", show(root))
        assertEquals(listOf(0, 1, 2, 2), ScriptTree.flatten(root).map { it.depth })
    }

    @Test
    fun moveDownEntersLoopThenLeavesIt() {
        val t = Step.Touch(9)
        val root = mutableListOf<Step>(t, Step.Loop(2, mutableListOf(Step.Touch(1))), Step.Touch(5))
        assertTrue(ScriptTree.moveDown(root, t)); assertEquals("L2[T9 T1] T5", show(root))
        assertTrue(ScriptTree.moveDown(root, t)); assertEquals("L2[T1 T9] T5", show(root))
        assertTrue(ScriptTree.moveDown(root, t)); assertEquals("L2[T1] T9 T5", show(root))
        assertTrue(ScriptTree.moveDown(root, t)); assertEquals("L2[T1] T5 T9", show(root))
        assertFalse(ScriptTree.moveDown(root, t))
    }

    @Test
    fun moveUpEntersLoopThenLeavesIt() {
        val t = Step.Touch(9)
        val root = mutableListOf<Step>(Step.Loop(2, mutableListOf(Step.Touch(1))), t)
        assertTrue(ScriptTree.moveUp(root, t)); assertEquals("L2[T1 T9]", show(root))
        assertTrue(ScriptTree.moveUp(root, t)); assertEquals("L2[T9 T1]", show(root))
        assertTrue(ScriptTree.moveUp(root, t)); assertEquals("T9 L2[T1]", show(root))
        assertFalse(ScriptTree.moveUp(root, t))
    }

    @Test
    fun unwrapDeleteAndInsert() {
        val t1 = Step.Touch(1); val t2 = Step.Touch(2)
        val loop = Step.Loop(4, mutableListOf(t1, t2))
        val root = mutableListOf<Step>(Step.pause(10), loop)
        ScriptTree.insertAfter(root, t1, listOf(Step.pause(50)))
        assertEquals("W10 L4[T1 W50 T2]", show(root))
        assertTrue(ScriptTree.unwrap(root, loop))
        assertEquals("W10 T1 W50 T2", show(root))
        ScriptTree.delete(root, listOf(t1, t2))
        assertEquals("W10 W50", show(root))
        ScriptTree.insertAfter(root, null, listOf(Step.Touch(7)))
        assertEquals("W10 W50 T7", show(root))
    }

    // ── No recursion ─────────────────────────────────────────────────────

    @Test
    fun scriptsCanNeverRunThemselves() {
        // 1 runs 2, 2 runs 3 (inside a loop); 4 runs nothing.
        val scripts = mapOf(
            1L to listOf<Step>(Step.RunScript(2)),
            2L to listOf<Step>(Step.Loop(2, mutableListOf(Step.RunScript(3)))),
            3L to listOf<Step>(Step.Touch(1)),
            4L to listOf<Step>()
        )
        val stepsOf = { id: Long -> scripts[id] }
        assertFalse("itself", ScriptTree.canCall(1, 1, stepsOf))
        assertFalse("3 → 1 would loop through 1 → 2 → 3", ScriptTree.canCall(3, 1, stepsOf))
        assertFalse("2 → 1 would loop", ScriptTree.canCall(2, 1, stepsOf))
        assertTrue(ScriptTree.canCall(1, 3, stepsOf))
        assertTrue(ScriptTree.canCall(4, 1, stepsOf))
        assertTrue(ScriptTree.canCall(3, 4, stepsOf))
    }

    // ── Run time estimate ────────────────────────────────────────────────

    @Test
    fun estimateCountsLoopsAndCalledScripts() {
        val durations = mapOf(1L to 50L, 2L to 100L)
        val scripts = mapOf(9L to listOf<Step>(Step.pause(1000)))
        val root = listOf(
            Step.Touch(1),                                                     // 50
            Step.Loop(3, mutableListOf(Step.Touch(2), Step.pause(200))),         // 3 × 300
            Step.RunScript(9),                                                  // 1000
            Step.Touch(404)                                                     // deleted touch: 0
        )
        assertEquals(1950L, ScriptTree.estimateMs(root, { durations[it] }, { scripts[it] }))
    }

    @Test
    fun estimateSaturatesInsteadOfOverflowing() {
        var steps: MutableList<Step> = mutableListOf(Step.pause(Script.MAX_WAIT_MS))
        repeat(6) { steps = mutableListOf(Step.Loop(Script.MAX_LOOP_TIMES, steps)) }
        assertEquals(Long.MAX_VALUE, ScriptTree.estimateMs(steps, { null }, { null }))
    }

    // ── Touches → steps ──────────────────────────────────────────────────

    private fun touch(id: Long, session: Long, gap: Long, dur: Long) = RecordedTouch(
        id = id, sessionId = session, type = TouchType.TAP, x = 0, y = 0, endX = 0, endY = 0,
        durationMs = dur, gapBeforeMs = gap, recordedAt = 0
    )

    @Test
    fun copiedWaitsIncludeSkippedTouches() {
        // Recording A: #1 (60 ms) … 500 ms … #2 (40 ms) … 300 ms … #3. Recording B: #4.
        val all = listOf(touch(1, 100, 0, 60), touch(2, 100, 500, 40), touch(3, 100, 300, 70), touch(4, 200, 0, 50))
        val steps = ScriptTree.stepsFromTouches(listOf(all[2], all[0], all[3]), all, copyWaits = true, defaultGapMs = 500)
        // 1 → 3 skips #2: 500 + 40 + 300 = 840 ms. 3 → 4 crosses recordings: default 500 ms.
        assertEquals("T1 W840 T3 W500 T4", show(steps))
    }

    @Test
    fun withoutCopiedWaitsOnlyTouches() {
        val all = listOf(touch(1, 100, 0, 60), touch(2, 100, 500, 40))
        assertEquals("T1 T2", show(ScriptTree.stepsFromTouches(all, all, copyWaits = false, defaultGapMs = 500)))
    }

    @Test
    fun scriptsThatOnlyCallOtherScriptsCanRun() {
        val saved = mapOf<Long, List<Step>>(
            1L to listOf(Step.pause(100), Step.Touch(5)),        // has a touch
            2L to listOf(Step.Loop(2, mutableListOf(Step.RunScript(1)))), // only calls 1
            3L to listOf(Step.pause(100)),                       // only waits
            4L to listOf(Step.RunScript(3)),                    // calls a script with nothing to do
        )
        val stepsOf = { id: Long -> saved[id] }
        assertTrue(ScriptTree.hasRunnableSteps(listOf(Step.RunScript(2)), stepsOf))
        assertTrue(ScriptTree.hasRunnableSteps(listOf(Step.Key("HOME")), stepsOf))
        assertFalse(ScriptTree.hasRunnableSteps(listOf(Step.RunScript(4)), stepsOf))
        assertFalse(ScriptTree.hasRunnableSteps(listOf(Step.RunScript(99)), stepsOf)) // deleted script
        assertFalse(ScriptTree.hasRunnableSteps(emptyList(), stepsOf))
    }

    // ── Phase 8: switch, while, on ───────────────────────────────────────

    private fun sw(vararg branches: Step.Branch) = Step.Switch(30_000, branches.toMutableList())

    @Test
    fun stepsMoveIntoAndAcrossSwitchBranches() {
        val t1 = Step.Touch(1)
        val tap = Step.Branch(Condition.Tap)
        val orElse = Step.Branch(null, mutableListOf(Step.Touch(9)))
        val root = mutableListOf<Step>(t1, sw(tap, orElse), Step.Touch(2))
        assertTrue(ScriptTree.moveDown(root, t1))           // enters the first branch
        assertEquals("SW{tap[T1] else[T9]} T2", show(root))
        assertTrue(ScriptTree.moveDown(root, t1))           // last of its branch: into the next one
        assertEquals("SW{tap[] else[T1 T9]} T2", show(root))
        assertTrue(ScriptTree.moveUp(root, t1))             // first of else: back into tap
        assertTrue(ScriptTree.moveUp(root, t1))             // first of the first branch: out before the switch
        assertEquals("T1 SW{tap[] else[T9]} T2", show(root))
        val t2 = root[2]
        assertTrue(ScriptTree.moveUp(root, t2))             // from below: into the last branch
        assertEquals("T1 SW{tap[] else[T9 T2]}", show(root))
    }

    @Test
    fun branchesStayInTheirSwitchWithElseLast() {
        val a = Step.Branch(Condition.Tap); val b = Step.Branch(Condition.Button("VOLUME_UP")); val e = Step.Branch(null)
        val root = mutableListOf<Step>(sw(a, b, e))
        assertFalse(ScriptTree.moveDown(root, b))   // else stays last
        assertFalse(ScriptTree.moveUp(root, e))
        assertFalse(ScriptTree.moveUp(root, a))     // can't leave the switch
        assertTrue(ScriptTree.moveUp(root, b))
        assertEquals("SW{button VOLUME_UP[] tap[] else[]}", show(root))
        assertFalse(ScriptTree.areSiblings(root, listOf(a, b)))  // branches can't be put in a loop
    }

    @Test
    fun handlersGoToTheTopAndStepsGoInsideBranchesAndHandlers() {
        val t1 = Step.Touch(1)
        val tap = Step.Branch(Condition.Tap)
        val root = mutableListOf<Step>(t1, sw(tap))
        val on = Step.On(Condition.Button("VOLUME_DOWN"))
        ScriptTree.insertAfter(root, t1, listOf(on))
        assertEquals("ON[] T1 SW{tap[]}", show(root))
        ScriptTree.insertAfter(root, tap, listOf(Step.Touch(5)))
        ScriptTree.insertAfter(root, on, listOf(Step.Stop()))
        assertEquals("ON[STOP] T1 SW{tap[T5]}", show(root))
        assertTrue(ScriptTree.moveDown(root, on))           // swaps, never enters a block
        assertTrue(ScriptTree.moveDown(root, on))
        assertEquals("T1 SW{tap[T5]} ON[STOP]", show(root))
    }

    @Test
    fun problemsAreFound() {
        val strayBreak = Step.Break()
        val okBreak = Step.Break()
        val handlerBreak = Step.Break()
        val nestedOn = Step.On(Condition.Tap)
        val badSwitch = Step.Switch(1000, mutableListOf(Step.Branch(null), Step.Branch(Condition.Tap)))
        val root = mutableListOf<Step>(
            strayBreak, Step.While(Condition.Always, mutableListOf(okBreak, nestedOn)),
            Step.On(Condition.Tap, mutableListOf(handlerBreak)), badSwitch
        )
        val p = ScriptTree.problems(root)
        assertEquals(setOf<Step>(strayBreak, nestedOn, badSwitch), p.keys)
        assertEquals("else must be the last branch", p[badSwitch])
    }

    @Test
    fun estimatesForSwitchAndWhile() {
        val steps = listOf<Step>(
            Step.pause(500),
            Step.Switch(2000, mutableListOf(Step.Branch(Condition.Tap, mutableListOf(Step.pause(100))),
                Step.Branch(null, mutableListOf(Step.pause(300))))),   // 2000 + longest branch
            Step.On(Condition.Tap, mutableListOf(Step.pause(9999)))     // handlers don't count
        )
        assertEquals(500L + 2300L, ScriptTree.estimateMs(steps, { 0L }, { null }))
        assertEquals(Long.MAX_VALUE, ScriptTree.estimateMs(listOf(Step.While(Condition.Always)), { 0L }, { null }))
    }

    @Test
    fun scriptsCalledInsideBranchesAndHandlersAreFound() {
        val steps = listOf<Step>(
            Step.Switch(null, mutableListOf(Step.Branch(Condition.Tap, mutableListOf(Step.RunScript(4))))),
            Step.On(Condition.Tap, mutableListOf(Step.RunScript(5))),
            Step.While(Condition.Tap, mutableListOf(Step.RunScript(6)))
        )
        assertEquals(setOf(4L, 5L, 6L), ScriptTree.calledScripts(steps))
        assertFalse(ScriptTree.hasRunnableSteps(listOf(Step.pause(10), Step.Stop()), { null }))
        assertTrue(ScriptTree.hasRunnableSteps(listOf(Step.Switch(10, mutableListOf(Step.Branch(null, mutableListOf(Step.Touch(1)))))), { null }))
    }

    // ── ⇤ Out / ⇥ In ──────────────────────────────────────────────────────

    @Test
    fun outdentPutsStepsBeforeOrAfterTheirBlock() {
        val a = Step.Touch(1); val b = Step.Touch(2); val c = Step.Touch(3)
        val loop = Step.Loop(3, mutableListOf(a, b, c))
        val root = mutableListOf<Step>(Step.Touch(0), loop, Step.Touch(9))
        assertTrue(ScriptTree.outdent(root, listOf(b)))          // middle: after the loop
        assertEquals("T0 L3[T1 T3] T2 T9", show(root))
        assertTrue(ScriptTree.outdent(root, listOf(a)))          // start: before the loop
        assertEquals("T0 T1 L3[T3] T2 T9", show(root))
        assertTrue(ScriptTree.outdent(root, listOf(c)))          // the only one left is at the start too
        assertEquals("T0 T1 T3 L3[] T2 T9", show(root))      // the loop stays, empty
        assertFalse(ScriptTree.canOutdent(root, listOf(c)))      // already at the top
        assertFalse(ScriptTree.outdent(root, listOf(c)))
    }

    @Test
    fun outdentKeepsTheOrderAndGoesOneLevelOnly() {
        val a = Step.Touch(1); val b = Step.Touch(2); val c = Step.Touch(3); val d = Step.Touch(4)
        val inner = Step.Loop(2, mutableListOf(a, b, c, d))
        val root = mutableListOf<Step>(Step.Loop(5, mutableListOf(inner)))
        assertTrue(ScriptTree.outdent(root, listOf(d, b)))       // not at the start: after, in order
        assertEquals("L5[L2[T1 T3] T2 T4]", show(root))
        assertTrue(ScriptTree.outdent(root, listOf(c, a)))       // together at the start: before, in order
        assertEquals("L5[T1 T3 L2[] T2 T4]", show(root))
    }

    @Test
    fun outdentLeavesASwitchOrAHandler() {
        val t1 = Step.Touch(1); val t2 = Step.Touch(2)
        val root = mutableListOf<Step>(
            Step.On(Condition.Tap, mutableListOf(t1)),
            sw(Step.Branch(Condition.Tap), Step.Branch(null, mutableListOf(Step.Touch(8), t2)))
        )
        assertTrue(ScriptTree.outdent(root, listOf(t2)))         // out of else: after the whole switch
        assertEquals("ON[T1] SW{tap[] else[T8]} T2", show(root))
        assertTrue(ScriptTree.outdent(root, listOf(t1)))         // out of a handler: after the handlers
        assertEquals("ON[] T1 SW{tap[] else[T8]} T2", show(root))
        val branch = (root[2] as Step.Switch).branches[0]
        assertFalse(ScriptTree.canOutdent(root, listOf(branch))) // a branch row can't go out
    }

    @Test
    fun indentGoesIntoTheBlockAbove() {
        val a = Step.Touch(1); val b = Step.Touch(2); val c = Step.Touch(3)
        val loop = Step.Loop(2, mutableListOf(Step.Touch(0)))
        val root = mutableListOf<Step>(loop, a, b, c)
        assertTrue(ScriptTree.indent(root, listOf(c, a)))        // order kept, at the end of the loop
        assertEquals("L2[T0 T1 T3] T2", show(root))
        assertTrue(ScriptTree.indent(root, listOf(b)))
        assertEquals("L2[T0 T1 T3 T2]", show(root))
        assertFalse(ScriptTree.canIndent(root, listOf(loop)))    // first in its list: nothing above
        val t9 = Step.Touch(9)
        val plain = mutableListOf<Step>(Step.Touch(5), t9)
        assertFalse(ScriptTree.canIndent(plain, listOf(t9)))     // a touch above isn't a block
    }

    @Test
    fun indentEntersASwitchsLastBranchAWhileAndAHandler() {
        val t1 = Step.Touch(1); val t2 = Step.Touch(2); val t3 = Step.Touch(3)
        val root = mutableListOf<Step>(
            Step.On(Condition.Tap), t1,
            sw(Step.Branch(Condition.Tap), Step.Branch(null)), t2,
            Step.While(Condition.Always), t3,
            Step.pause(500)
        )
        assertTrue(ScriptTree.indent(root, listOf(t1)))
        assertTrue(ScriptTree.indent(root, listOf(t2)))
        assertTrue(ScriptTree.indent(root, listOf(t3)))
        assertEquals("ON[T1] SW{tap[] else[T2]} WH[T3] W500", show(root))
        val after = Step.Touch(4)
        root.add(after)
        assertFalse(ScriptTree.canIndent(root, listOf(after)))   // a plain wait (switch with no branches) above
        assertFalse(ScriptTree.canIndent(root, listOf(root[0]))) // handlers and branches don't move this way
    }

    @Test
    fun conditionsUsedAreFoundEverywhereAndInCalledScripts() {
        val area = Condition.TapIn(0, 0, 10, 10)
        val up = Condition.Button("VOLUME_UP")
        val color = Condition.Color(1, 2, 0x33CC66)
        val combo = Condition.all(listOf(up, Condition.Button("VOLUME_DOWN")))
        val other = mutableListOf<Step>(Step.While(color), Step.RunScript(1))   // calls back: a stale loop
        val main = mutableListOf<Step>(
            Step.On(combo),
            Step.Loop(2, mutableListOf(sw(Step.Branch(area), Step.Branch(null)))),
            Step.While(Condition.Tap, mutableListOf(Step.Video("0", 5000, follow = true))),
            Step.RunScript(2)
        )
        val stepsOf = { id: Long -> when (id) { 1L -> main; 2L -> other; else -> null } }
        assertEquals(setOf(combo, area, Condition.Tap, color), ScriptTree.conditionsUsed(main, stepsOf))
        assertTrue(ScriptTree.conditionsUsed(mutableListOf(Step.pause(100)), stepsOf).isEmpty())
    }

    @Test
    fun enclosingWhileFindsTheNearestWhileButNotThroughAHandler() {
        val v1 = Step.Video("0", 1000, follow = true)
        val v2 = Step.Video("0", 1000, follow = true)
        val v3 = Step.Video("0", 1000, follow = true)
        val inner = Step.While(Condition.Tap, mutableListOf(Step.Loop(2, mutableListOf(v1))))
        val outer = Step.While(Condition.Always, mutableListOf(inner, v2))
        val root = mutableListOf<Step>(Step.On(Condition.Tap, mutableListOf(v3)), outer)
        assertSame(inner, ScriptTree.enclosingWhile(root, v1))
        assertSame(outer, ScriptTree.enclosingWhile(root, v2))
        assertEquals(null, ScriptTree.enclosingWhile(root, v3))
        assertEquals("follow only works inside a while", ScriptTree.problems(root)[v3])
        assertEquals(null, ScriptTree.problems(root)[v1])
    }

    @Test
    fun aWhileWithATimeCountsThatTimeAndCommentsCountNothing() {
        val steps = mutableListOf<Step>(Step.Comment("x"), Step.While(Condition.Tap, mutableListOf(Step.pause(10)), forMs = 30_000))
        assertEquals(30_000L, ScriptTree.estimateMs(steps, { 0L }, { null }))
        assertEquals(Long.MAX_VALUE, ScriptTree.estimateMs(mutableListOf(Step.While(Condition.Tap)), { 0L }, { null }))
    }
}
