package com.example.autob1.script

import com.example.autob1.recorder.RecordedTouch
import com.example.autob1.recorder.TouchType
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.runBlocking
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
        override suspend fun sleep(ms: Long) { log.add("W$ms"); now += ms }
        override suspend fun perform(touch: RecordedTouch) {
            log.add("T${touch.id}"); now += touch.durationMs; onPerform(touch)
        }
        override fun onProgress(progress: ScriptRunner.Progress) { this.progress.add(progress.where) }

        /** Each action takes [actionMs] (capped at the time left), and fails when [failing] says so. */
        var actionMs = 0L
        var failing: (Step.Action) -> String? = { null }
        val remainingSeen = mutableListOf<Long>()
        override suspend fun runAction(action: Step.Action, remainingMs: Long): String? {
            log.add(ActionCatalog.describe(action))
            remainingSeen.add(remainingMs)
            now += minOf(actionMs, remainingMs)
            return failing(action)
        }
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
            Step.Touch(12), Step.Wait(800),
            Step.Loop(3, mutableListOf(Step.Touch(15), Step.Wait(300), Step.Touch(16), Step.Wait(300))),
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
            Step.Loop(100, mutableListOf(Step.Touch(1), Step.Wait(230)))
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
        var steps: MutableList<Step> = mutableListOf(Step.Touch(999), Step.Wait(1))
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
            Step.OpenApp("com.whatsapp"), Step.Wait(1000), Step.Touch(1),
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
            Step.Wait(500), Step.Shell("sleep 100"), Step.Touch(1)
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
}
