package com.example.autob1.script

import com.example.autob1.recorder.RecordedTouch
import com.example.autob1.recorder.TouchType
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class ScriptRunnerTest {

    /** Fake environment: a virtual clock that only moves when the runner waits or touches. */
    private class FakeEnv : ScriptRunner.Env {
        var now = 1_000L
        val log = mutableListOf<String>()
        val progress = mutableListOf<String>()
        var onPerform: suspend (RecordedTouch) -> Unit = {}
        override fun nowMs() = now
        override suspend fun sleep(ms: Long) {
            log.add("W$ms")
            onSleep?.let { onSleep = null; it() }
            now += ms
        }
        override suspend fun perform(touch: RecordedTouch) {
            log.add("T${touch.id}"); now += touch.durationMs; onPerform(touch)
        }
        val stepLeft = mutableListOf<Long?>()
        override fun onProgress(progress: ScriptRunner.Progress) {
            this.progress.add(progress.where)
            stepLeft.add(progress.stepLeftMs)
        }

        /** Each action takes [actionMs] (capped at the time left), and fails when [failing] says so. */
        var actionMs = 0L
        var failing: (Step.Action) -> String? = { null }
        val remainingSeen = mutableListOf<Long>()
        val stopWhenFalseSeen = mutableListOf<Condition?>()
        override suspend fun runAction(action: Step.Action, remainingMs: Long, stopWhenFalse: Condition?): String? {
            log.add(ActionCatalog.describe(action))
            remainingSeen.add(remainingMs)
            stopWhenFalseSeen.add(stopWhenFalse)
            now += minOf(actionMs, remainingMs)
            return failing(action)
        }

        /** How long until each condition happens; null: never (the switch uses all its time). */
        var happensAfter: (Condition) -> Long? = { null }
        val timeoutsSeen = mutableListOf<Long>()
        override suspend fun waitForAny(conditions: List<Condition>, timeoutMs: Long): Int? {
            timeoutsSeen.add(timeoutMs)
            val first = conditions.withIndex()
                .mapNotNull { (i, c) -> happensAfter(c)?.takeIf { it <= timeoutMs }?.let { i to it } }
                .minByOrNull { it.second }
            return if (first != null) {
                log.add("F${first.second}"); now += first.second; first.first
            } else {
                log.add("G$timeoutMs"); now += timeoutMs; null
            }
        }

        /** Whether a condition holds, given the fake time. */
        var holds: (Condition, Long) -> Boolean = { _, _ -> false }
        override suspend fun isTrue(condition: Condition) = holds(condition, now)

        /** Handler events: the test sends indexes here (e.g. from [onSleep]). */
        val events = Channel<Int>(Channel.UNLIMITED)
        /** The conditions the handlers asked to watch. */
        var watched: List<Condition> = emptyList()
        override fun events(conditions: List<Condition>): Flow<Int> { watched = conditions; return events.receiveAsFlow() }
        /** Runs once, inside the next sleep, before its time passes. */
        var onSleep: (suspend () -> Unit)? = null
    }

    private fun touch(id: Long, dur: Long = 10) = RecordedTouch(
        id = id, sessionId = 1, type = TouchType.TAP, x = 0, y = 0, endX = 0, endY = 0,
        durationMs = dur, gapBeforeMs = 0, recordedAt = 0
    )

    private val touches = (1L..20L).associateWith { touch(it) }

    private fun runner(env: FakeEnv, scripts: Map<Long, Script> = emptyMap()) =
        ScriptRunner({ touches[it] }, { scripts[it] }, env)

    @Test
    fun runsTheGoalExampleInOrder() = runBlocking {
        // tap #12, wait 800, loop 3 × (tap #15, wait 300, tap #16, wait 300), run "Close popup" (tap #1)
        val closePopup = Script(2, "Close popup", steps = mutableListOf(Step.Touch(1)))
        val main = Script(1, "Open and farm", steps = mutableListOf(
            Step.Touch(12), Step.pause(800),
            Step.Loop(3, mutableListOf(Step.Touch(15), Step.pause(300), Step.Touch(16), Step.pause(300))),
            Step.RunScript(2)
        ))
        val env = FakeEnv()
        val result = runner(env, mapOf(1L to main, 2L to closePopup)).run(main)

        assertEquals(
            "T12 W800 T15 W300 T16 W300 T15 W300 T16 W300 T15 W300 T16 W300 T1",
            env.log.joinToString(" ")
        )
        assertEquals(ScriptRunner.Outcome.FINISHED, result.outcome)
        assertEquals(8, result.touchesDone)
        assertEquals(800 + 6 * 300 + 8 * 10L, result.elapsedMs)
        assertTrue(env.progress.contains("loop 2/3 › step 3/4"))
        assertTrue(env.progress.contains("Close popup › step 1/1"))
    }

    @Test
    fun stopsExactlyAtTheTimeLimitInsideAWait() = runBlocking {
        val script = Script(1, "Long", timeLimitMs = 1_000, steps = mutableListOf(
            Step.Loop(100, mutableListOf(Step.Touch(1), Step.pause(230)))
        ))
        val env = FakeEnv()
        val result = runner(env).run(script)
        assertEquals(ScriptRunner.Outcome.TIME_LIMIT, result.outcome)
        assertEquals(1_000L, result.elapsedMs)
        // Each round takes 240 ms: the 5th touch ends at 970 ms, so its wait is cut to 30 ms.
        assertEquals(5, result.touchesDone)
        assertEquals("W30", env.log.last())
    }

    @Test
    fun nestedEmptyLoopsEndAtTheTimeLimit() = runBlocking {
        // Lots of rounds with nothing to do except a missing touch: must still end.
        val env = FakeEnv()
        var steps: MutableList<Step> = mutableListOf(Step.Touch(999), Step.pause(1))
        repeat(3) { steps = mutableListOf(Step.Loop(10_000, steps)) }
        val result = runner(env).run(Script(1, "Busy", timeLimitMs = 5_000, steps = steps))
        assertEquals(ScriptRunner.Outcome.TIME_LIMIT, result.outcome)
        assertEquals(5_000L, result.elapsedMs)
    }

    @Test
    fun skipsMissingTouchesAndScriptsAndNeverRecurses() = runBlocking {
        // Stale data: script 1 calls itself and script 2, which calls 1 again; script 404 is gone.
        val s2 = Script(2, "Two", steps = mutableListOf(Step.Touch(2), Step.RunScript(1)))
        val s1 = Script(1, "One", steps = mutableListOf(
            Step.Touch(1), Step.Touch(999), Step.RunScript(1), Step.RunScript(404), Step.RunScript(2)
        ))
        val env = FakeEnv()
        val result = runner(env, mapOf(1L to s1, 2L to s2)).run(s1)
        assertEquals("T1 T2", env.log.joinToString(" "))
        assertEquals(ScriptRunner.Outcome.FINISHED, result.outcome)
        assertEquals(4, result.stepsSkipped)  // touch 999, self-call, script 404, 2 → 1
    }

    @Test
    fun runsActionsInOrderAndCollectsProblems() = runBlocking {
        val script = Script(1, "Chat", steps = mutableListOf(
            Step.OpenApp("com.whatsapp"), Step.pause(1000), Step.Touch(1),
            Step.TypeText("hi"), Step.Key("ENTER"), Step.CloseApp("com.missing.app")
        ))
        val env = FakeEnv()
        env.failing = { if (it is Step.CloseApp) "app not found: ${it.packageName}" else null }
        val result = runner(env).run(script)
        assertEquals(
            "open com.whatsapp W1000 T1 type \"hi\" key ENTER close com.missing.app",
            env.log.joinToString(" ")
        )
        assertEquals(ScriptRunner.Outcome.FINISHED, result.outcome)
        assertEquals(4, result.actionsDone)
        assertEquals(1, result.touchesDone)
        assertEquals(listOf("app not found: com.missing.app"), result.problems)
        assertTrue(env.progress.contains("step 5/6 · key ENTER"))
    }

    @Test
    fun aSlowActionGetsOnlyTheTimeLeftThenTheRunStops() = runBlocking {
        val script = Script(1, "Slow", timeLimitMs = 2_000, steps = mutableListOf(
            Step.pause(500), Step.Shell("sleep 100"), Step.Touch(1)
        ))
        val env = FakeEnv()
        env.actionMs = 100_000
        val result = runner(env).run(script)
        assertEquals(listOf(1_500L), env.remainingSeen)
        assertEquals(ScriptRunner.Outcome.TIME_LIMIT, result.outcome)
        assertEquals(2_000L, result.elapsedMs)
        assertEquals(0, result.touchesDone)
    }

    @Test
    fun cancellingStopsTheRun() {
        val env = FakeEnv()
        env.onPerform = { if (it.id == 3L) currentCoroutineContext()[Job]!!.cancel() }
        val script = Script(1, "S", steps = (1L..6L).mapTo(mutableListOf()) { Step.Touch(it) })
        try {
            runBlocking { runner(env).run(script) }
            fail("expected the run to be cancelled")
        } catch (_: CancellationException) {}
        assertEquals("T1 T2 T3", env.log.joinToString(" "))
    }

    private fun branch(c: Condition?, vararg steps: Step) = Step.Branch(c, steps.toMutableList())

    @Test
    fun switchRunsTheBranchOfTheFirstConditionThatHappens() = runBlocking {
        val env = FakeEnv().apply { happensAfter = { if (it is Condition.Button) 200 else if (it == Condition.Tap) 400 else null } }
        val script = Script(1, "s", 10_000, mutableListOf(
            Step.Switch(5000, mutableListOf(branch(Condition.Tap, Step.Touch(1)),
                branch(Condition.Button("VOLUME_UP"), Step.Touch(2)), branch(null, Step.Touch(3)))),
            Step.Touch(4)))
        val r = runner(env).run(script)
        assertEquals(ScriptRunner.Outcome.FINISHED, r.outcome)
        assertEquals("F200 T2 T4", env.log.joinToString(" "))
        assertEquals(listOf(5000L), env.timeoutsSeen)
    }

    @Test
    fun switchRunsElseOrGoesOnWhenNothingHappens() = runBlocking {
        val env = FakeEnv()
        val script = Script(1, "s", 10_000, mutableListOf(
            Step.Switch(1000, mutableListOf(branch(Condition.Tap, Step.Touch(1)), branch(null, Step.Touch(3)))),
            Step.Switch(500, mutableListOf(branch(Condition.Tap, Step.Touch(1)))),
            Step.Touch(4)))
        val r = runner(env).run(script)
        assertEquals(ScriptRunner.Outcome.FINISHED, r.outcome)
        assertEquals("G1000 T3 G500 T4", env.log.joinToString(" "))
    }

    @Test
    fun switchWithoutTimeUsesTheTimeLeftAndElseStopEndsTheRun() = runBlocking {
        val env = FakeEnv()
        val script = Script(1, "s", 5000, mutableListOf(
            Step.pause(1000),
            Step.Switch(2000, mutableListOf(branch(Condition.Tap), branch(null, Step.Stop()))),
            Step.Touch(1)))
        val r = runner(env).run(script)
        assertEquals(ScriptRunner.Outcome.STOPPED_BY_SCRIPT, r.outcome)
        assertEquals("W1000 G2000", env.log.joinToString(" "))

        val env2 = FakeEnv()
        val r2 = runner(env2).run(Script(1, "s", 3000, mutableListOf(
            Step.pause(1000), Step.Switch(null, mutableListOf(branch(Condition.Tap))), Step.Touch(1))))
        assertEquals(ScriptRunner.Outcome.TIME_LIMIT, r2.outcome)
        assertEquals(listOf(2000L), env2.timeoutsSeen)
    }

    @Test
    fun switchNeverOutlastsTheTimeLimit() = runBlocking {
        val env = FakeEnv()
        val script = Script(1, "s", 3000, mutableListOf(
            Step.pause(1000), Step.Switch(60_000, mutableListOf(branch(Condition.Tap))), Step.Touch(1)))
        val r = runner(env).run(script)
        assertEquals(ScriptRunner.Outcome.TIME_LIMIT, r.outcome)
        assertEquals(listOf(2000L), env.timeoutsSeen)
        assertEquals("W1000 G2000", env.log.joinToString(" "))
    }

    @Test
    fun whileChecksBeforeEachRoundAndNotTurnsItAround() = runBlocking {
        // The color shows for the first 25 ms; each round is one 10 ms touch.
        val env = FakeEnv().apply { holds = { c, now -> c is Condition.Color && now < 1_025 } }
        val color = Condition.Color(1, 2, 0xFFFFFF)
        val script = Script(1, "s", 10_000, mutableListOf(
            Step.While(color, mutableListOf(Step.Touch(1))),
            Step.While(Condition.Not(color), mutableListOf(Step.Touch(2), Step.Break())),
            Step.Touch(3)))
        val r = runner(env).run(script)
        assertEquals(ScriptRunner.Outcome.FINISHED, r.outcome)
        assertEquals("T1 T1 T1 T2 T3", env.log.joinToString(" "))
    }

    @Test
    fun whileOneRunsUntilTheTimeLimitWithoutSpinning() = runBlocking {
        val env = FakeEnv()
        val r = runner(env).run(Script(1, "s", 1000, mutableListOf(Step.While(Condition.Always))))
        assertEquals(ScriptRunner.Outcome.TIME_LIMIT, r.outcome)
        assertEquals(1000L, r.elapsedMs)
        assertEquals(100, env.log.count { it == "W10" })
    }

    @Test
    fun breakLeavesOnlyTheNearestLoopAndStopEndsEverything() = runBlocking {
        val env = FakeEnv()
        val script = Script(1, "s", 10_000, mutableListOf(
            Step.Loop(3, mutableListOf(Step.Touch(1), Step.Loop(5, mutableListOf(Step.Touch(2), Step.Break())))),
            Step.Touch(3), Step.Stop(), Step.Touch(4)))
        val r = runner(env).run(script)
        assertEquals(ScriptRunner.Outcome.STOPPED_BY_SCRIPT, r.outcome)
        assertEquals("T1 T2 T1 T2 T1 T2 T3", env.log.joinToString(" "))
    }

    @Test
    fun aHandlerInterruptsRunsAndTheStepStartsAgain() = runBlocking {
        val env = FakeEnv()
        env.onSleep = { env.events.send(0); yield() }  // the button is pressed during the first wait
        val script = Script(1, "s", 10_000, mutableListOf(
            Step.On(Condition.Button("VOLUME_DOWN"), mutableListOf(Step.Touch(9))),
            Step.Touch(1), Step.pause(1000), Step.Touch(2)))
        val r = runner(env).run(script)
        assertEquals(ScriptRunner.Outcome.FINISHED, r.outcome)
        assertEquals("T1 W1000 T9 W1000 T2", env.log.joinToString(" "))
        assertEquals(1_000L + 30, r.elapsedMs)  // the interrupted wait took no time
    }

    @Test
    fun aHandlerCanStopTheRun() = runBlocking {
        val env = FakeEnv()
        env.onSleep = { env.events.send(0); yield() }
        val script = Script(1, "s", 10_000, mutableListOf(
            Step.On(Condition.Tap, mutableListOf(Step.Touch(9), Step.Stop())),
            Step.Loop(5, mutableListOf(Step.Touch(1), Step.pause(100)))))
        val r = runner(env).run(script)
        assertEquals(ScriptRunner.Outcome.STOPPED_BY_SCRIPT, r.outcome)
        assertEquals("T1 W100 T9", env.log.joinToString(" "))
    }

    @Test
    fun handlersOfTheSameConditionAllRunTopToBottom() = runBlocking {
        val env = FakeEnv()
        env.onSleep = { env.events.send(0); yield() }  // volume up during the first wait
        val script = Script(1, "s", 10_000, mutableListOf(
            Step.On(Condition.Button("VOLUME_UP"), mutableListOf(Step.Touch(8))),
            Step.Loop(5, mutableListOf(Step.Touch(1), Step.pause(100))),
            Step.On(Condition.Button("VOLUME_UP"), mutableListOf(Step.Touch(9), Step.Stop()))))
        val r = runner(env).run(script)
        assertEquals(ScriptRunner.Outcome.STOPPED_BY_SCRIPT, r.outcome)
        assertEquals("T1 W100 T8 T9", env.log.joinToString(" "))
        assertEquals(listOf<Condition>(Condition.Button("VOLUME_UP")), env.watched)  // watched once
    }

    @Test
    fun progressTellsHowLongEachStepCanTakeCappedAtTheLimit() = runBlocking {
        val script = Script(1, "x", timeLimitMs = 10_000, steps = mutableListOf(
            Step.pause(2000),
            Step.Switch(null, mutableListOf(Step.Branch(Condition.Tap))),   // no time: up to the limit
            Step.Key("BACK"),
            Step.Video("0", 30_000)                                       // longer than the time left
        ))
        val env = FakeEnv()
        env.happensAfter = { 500L }
        runner(env).run(script)
        // wait 2 s; the switch can take the 8 s left; a key has no known length; the video gets 7.5 s.
        assertEquals(listOf<Long?>(2000, 8000, null, 7500), env.stepLeft)
    }

    @Test
    fun aSwitchWithOnlyElseWaitsItsTimeThenRunsElse() = runBlocking {
        val script = Script(1, "x", steps = mutableListOf(
            Step.Switch(1500, mutableListOf(Step.Branch(null, mutableListOf(Step.Touch(1))))),
            Step.Touch(2)
        ))
        val env = FakeEnv()
        val result = runner(env).run(script)
        assertEquals(ScriptRunner.Outcome.FINISHED, result.outcome)
        assertEquals(listOf("W1500", "T1", "T2"), env.log)   // the wait, then else, then on
    }

    @Test
    fun commentsAreSkippedAndNotCounted() = runBlocking {
        val script = Script(1, "x", steps = mutableListOf(Step.Comment("note"), Step.Touch(1), Step.Comment("b"), Step.Touch(2)))
        val env = FakeEnv()
        val result = runner(env).run(script)
        assertEquals(listOf("T1", "T2"), env.log)
        assertEquals(0, result.stepsSkipped)
        assertTrue(env.progress.contains("step 2/2"))
    }

    @Test
    fun aWhileWithATimeEndsThenEvenInTheMiddleOfAWait() = runBlocking {
        val script = Script(1, "x", timeLimitMs = 60_000, steps = mutableListOf(
            Step.While(Condition.Always, mutableListOf(Step.pause(800)), forMs = 2_000),
            Step.Touch(1)
        ))
        val env = FakeEnv()
        val result = runner(env).run(script)
        assertEquals(ScriptRunner.Outcome.FINISHED, result.outcome)
        // 800 + 800, then the third wait is cut to 400 ms; the script goes on after the while.
        assertEquals(listOf("W800", "W800", "W400", "T1"), env.log)
        assertEquals(2_010L, result.elapsedMs)
    }

    @Test
    fun aVideoThatFollowsItsWhileGetsItsConditionAndTime() = runBlocking {
        val video = Step.Video("0", 60_000, follow = true)
        val script = Script(1, "x", timeLimitMs = 60_000, steps = mutableListOf(
            Step.While(Condition.Tap, mutableListOf(video, Step.Break()), forMs = 5_000),
            Step.Video("0", 1_000)
        ))
        val env = FakeEnv().apply { holds = { c, _ -> c == Condition.Tap } }
        runner(env).run(script)
        assertEquals(listOf<Condition?>(Condition.Tap, null), env.stopWhenFalseSeen)
        assertEquals(5_000L, env.remainingSeen.first())   // capped by the while's for time
    }

    @Test
    fun aHandlerIsNotCutByTheTimeOfTheWhileItInterrupts() = runBlocking {
        val env = FakeEnv()
        env.onSleep = { env.events.send(0); yield() }   // happens during the while's first wait
        val script = Script(1, "s", 10_000, mutableListOf(
            Step.On(Condition.Tap, mutableListOf(Step.pause(3_000), Step.Touch(9))),
            Step.While(Condition.Always, mutableListOf(Step.pause(500)), forMs = 1_000)))
        runner(env).run(script)
        // The handler's 3 s wait runs in full, although the while's 1 s is over by then.
        assertTrue(env.log.joinToString(" "), env.log.containsAll(listOf("W3000", "T9")))
    }
}
